package com.alejandro.mtomobile.feature.field.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.FieldCommandEntity
import com.alejandro.mtomobile.core.database.TaskEventChannel
import com.alejandro.mtomobile.feature.field.R
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.grpc.okhttp.OkHttpChannelBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Los avisos del corte: uno fijo y callado mientras se está dentro, y uno con todo el ruido para una orden. */
@Singleton
class FieldNotifier @Inject constructor(@param:ApplicationContext private val context: Context) : FieldAlerts {

    private val manager get() = context.getSystemService(NotificationManager::class.java)

    private fun channels() {
        manager.createNotificationChannel(
            NotificationChannel(LIVE, context.getString(R.string.field_channel_live), NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(ALERT, context.getString(R.string.field_channel_alert), NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) },
        )
    }

    /** Abre la aplicación al tocar el aviso. */
    private fun open(): PendingIntent? = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun live(text: String): Notification {
        channels()
        return NotificationCompat.Builder(context, LIVE).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle(context.getString(R.string.field_live_title))
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).build()
    }

    /** Una orden nueva. Sin el permiso de avisos (Android 13) no sale: la pantalla del corte lo pide al entrar. */
    override fun onCommand(command: FieldCommandEntity) {
        channels()
        val evacuation = command.kind == FieldKinds.EVACUATE
        val title = context.getString(
            when (command.kind) {
                FieldKinds.EVACUATE -> R.string.field_evacuate_title
                FieldKinds.WINDOW -> R.string.field_window_title
                else -> R.string.field_message_title
            },
        )
        val notification = NotificationCompat.Builder(context, ALERT).setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle(title)
            .setContentText(command.text.orEmpty()).setStyle(NotificationCompat.BigTextStyle().bigText(command.text.orEmpty()))
            .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(if (evacuation) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_MESSAGE)
            // Un desalojo no se quita deslizando: se va al abrirlo.
            .setOngoing(evacuation).setAutoCancel(true).setContentIntent(open()).build()
        try {
            manager.notify(command.commandId.hashCode(), notification)
        } catch (_: SecurityException) {
        }
    }

    fun dismiss(commandId: String) = manager.cancel(commandId.hashCode())

    companion object {
        const val LIVE = "field_live"
        const val ALERT = "field_alert"
        const val LIVE_ID = 4201
    }
}

/** Arranca y para el servicio que mantiene el canal con la pantalla apagada. */
@Singleton
class FieldServicePresence @Inject constructor(@param:ApplicationContext private val context: Context) : FieldPresence {
    override fun onJoined() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, FieldLiveService::class.java))
        } catch (_: IllegalStateException) {
            // Arrancado con la aplicación en segundo plano y sin permiso para ello: el canal vive mientras viva el proceso.
        }
    }

    override fun onLeft() {
        context.stopService(Intent(context, FieldLiveService::class.java))
    }
}

/**
 * El servicio en primer plano de un corte: no hace el trabajo (eso es de [FieldLink]), solo mantiene el proceso
 * vivo y dice en su aviso cómo está el canal. Si el sistema lo reinicia, vuelve al corte en el que se estaba.
 */
@AndroidEntryPoint
class FieldLiveService : Service() {

    @Inject lateinit var link: FieldLink
    @Inject lateinit var notifier: FieldNotifier
    @Inject @ApplicationScope lateinit var scope: CoroutineScope
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, FieldNotifier.LIVE_ID, notifier.live(text(link.state.value)), type)
        if (watcher == null) {
            watcher = scope.launch {
                link.resume()
                link.state.collect { state ->
                    if (state is FieldLinkState.Idle || state is FieldLinkState.Stopped) {
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(FieldNotifier.LIVE_ID, notifier.live(text(state)))
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watcher?.cancel()
        super.onDestroy()
    }

    private fun text(state: FieldLinkState): String = getString(
        when (state) {
            FieldLinkState.Live -> R.string.field_state_live
            is FieldLinkState.Waiting -> if (state.why == FieldWait.NO_POSSESSION) R.string.field_state_no_possession else R.string.field_state_reconnecting
            else -> R.string.field_state_idle
        },
    )
}

@Module
@InstallIn(SingletonComponent::class)
object FieldModule {

    /** OkHttp por debajo, como el resto de la aplicación. El keepalive, dentro de lo que el servidor permite (10 s). */
    @Provides
    @Singleton
    fun channels(config: FieldConfig): FieldChannelFactory = FieldChannelFactory {
        OkHttpChannelBuilder.forAddress(config.host, config.port).apply { if (!config.tls) usePlaintext() }
            .keepAliveTime(20, TimeUnit.SECONDS).keepAliveTimeout(10, TimeUnit.SECONDS).build()
    }

    @Provides fun timings(): FieldTimings = FieldTimings()

    /** El canal, visto desde la cola de mantenimiento. */
    @Provides fun taskChannel(link: FieldLink): TaskEventChannel = link

    @Provides fun alerts(notifier: FieldNotifier): FieldAlerts = notifier

    @Provides fun presence(presence: FieldServicePresence): FieldPresence = presence

    @Provides
    fun deviceInfo(@ApplicationContext context: Context): FieldDeviceInfo = FieldDeviceInfo {
        context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 0
    }
}
