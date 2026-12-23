package com.alejandro.mtomobile.feature.inbox

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.InboxDao
import com.alejandro.mtomobile.core.database.InboxItemEntity
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.database.SyncStateDao
import com.alejandro.mtomobile.core.database.SyncStateEntity
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.core.network.PageDto
import dagger.Module
import dagger.Provides
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.time.Clock
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/* La bandeja de avisos de la persona (mto-notification, detrás del gateway): a quién va cada aviso lo decide el servicio con el token. */

@Serializable
data class InboxItemDto(
    val id: String,
    val category: String? = null,
    val severity: String? = null,
    val title: String = "",
    val body: String? = null,
    val link: String? = null,
    val createdAt: String? = null,
    val read: Boolean = false,
)

interface InboxApi {
    /** La bandeja solo se ordena por su fecha: el servicio no admite el id para desempatar. */
    @GET("api/notifications/inbox?sort=createdAt,desc")
    suspend fun inbox(@Query("page") page: Int, @Query("size") size: Int): PageDto<InboxItemDto>

    /** Marcar como leído se puede repetir: es el estado propio. */
    @POST("api/notifications/inbox/{id}/read")
    suspend fun markRead(@Path("id") id: String): InboxItemDto
}

/** Dice a la persona un aviso nuevo con un aviso del sistema. En los tests, uno que apunta. */
fun interface InboxAnnouncer {
    fun announce(item: InboxItemEntity)
}

enum class InboxSync { DONE, OFFLINE, SIGNED_OUT, NOT_ALLOWED, FAILED }

/**
 * Trae lo más reciente de la bandeja y dice lo nuevo. No hay push: se pregunta cada cuarto de hora con red
 * (lo mínimo que deja Android) y al abrir la aplicación; lo urgente de un corte no va por aquí, va por su canal
 * en vivo. Primero sube lo leído en el dispositivo, después baja. La primera vez no suena nada de lo que ya había.
 */
@Singleton
class InboxSynchronizer @Inject constructor(
    private val api: InboxApi,
    private val dao: InboxDao,
    private val syncStateDao: SyncStateDao,
    private val owner: LocalDataOwner,
    private val sessions: SessionManager,
    private val announcer: InboxAnnouncer,
    private val clock: Clock,
) {
    private val mutex = Mutex()

    suspend fun sync(): InboxSync = mutex.withLock {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return InboxSync.SIGNED_OUT
        if (!session.has(NOTIFICATION_API, "notification-inbox")) return InboxSync.NOT_ALLOWED
        try {
            owner.claim(session.userId)
            for (id in dao.pendingReads()) {
                try {
                    api.markRead(id)
                    dao.readConfirmed(id)
                } catch (_: ApiException.NotFound) {
                    // Ya no es suya (NTF-404): no hay nada que marcar.
                    dao.delete(id)
                }
            }
            val first = syncStateDao.state(RESOURCE).first()?.lastSyncedAt == null
            val items = api.inbox(0, WINDOW).content.map {
                InboxItemEntity(
                    id = it.id, category = it.category, severity = it.severity, title = it.title, body = it.body, link = it.link,
                    createdAt = it.createdAt?.let { at -> runCatching { Instant.parse(at).toEpochMilli() }.getOrNull() } ?: 0, read = it.read,
                )
            }
            dao.merge(items, silent = first)
            val fresh = dao.toNotify()
            fresh.forEach(announcer::announce)
            dao.markNotified(fresh.map { it.id })
            syncStateDao.save(SyncStateEntity(RESOURCE, lastSyncedAt = clock.millis(), lastError = null))
            InboxSync.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when (e) {
                is ApiException.Unreachable, is ApiException.Unanswered, is ApiException.Unavailable -> InboxSync.OFFLINE
                is ApiException.SessionExpired -> InboxSync.SIGNED_OUT
                is ApiException.Forbidden -> InboxSync.NOT_ALLOWED
                else -> InboxSync.FAILED
            }
        } catch (e: SerializationException) {
            InboxSync.FAILED
        }
    }

    companion object {
        const val RESOURCE = "inbox"
        const val NOTIFICATION_API = "mto-notification-api"
        /** Lo más reciente de la bandeja: lo que cabe en una pantalla de móvil con sentido. */
        const val WINDOW = 100
    }
}

/** Un aviso tal como lo pinta su pantalla. */
data class InboxItem(val id: String, val title: String, val body: String?, val severity: String?, val at: Instant, val read: Boolean)

@Singleton
class InboxRepository @Inject constructor(
    private val dao: InboxDao,
    private val synchronizer: InboxSynchronizer,
    sessions: SessionManager,
    private val scheduler: InboxSyncRequester,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    val allowed: Flow<Boolean> = sessions.state.map { (it as? SessionState.SignedIn)?.session?.has(InboxSynchronizer.NOTIFICATION_API, "notification-inbox") == true }

    val items: Flow<List<InboxItem>> = dao.items().map { rows -> rows.map { InboxItem(it.id, it.title, it.body, it.severity, Instant.ofEpochMilli(it.createdAt), it.read) } }

    val unread: Flow<Int> = dao.unreadCount()

    fun refresh() {
        scope.launch { synchronizer.sync() }
    }

    /** Leído aquí al momento; al servicio se le dice en cuanto haya red. */
    suspend fun markRead(id: String) = dao.markRead(id).also { scheduler.requestSync() }

    suspend fun markAllRead() = dao.markAllRead().also { scheduler.requestSync() }
}

fun interface InboxSyncRequester {
    fun requestSync()
}

@HiltWorker
class InboxSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val synchronizer: InboxSynchronizer,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = if (synchronizer.sync() == InboxSync.OFFLINE) Result.retry() else Result.success()
}

/** Cuándo se pregunta por la bandeja: al entrar, tras leer algo, y cada cuarto de hora con red. */
@Singleton
class InboxSyncScheduler @Inject constructor(@param:ApplicationContext private val context: Context) : InboxSyncRequester {
    private val onlyWithNetwork = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule() {
        requestSync()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<InboxSyncWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).setConstraints(onlyWithNetwork).build(),
        )
    }

    override fun requestSync() {
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<InboxSyncWorker>().setConstraints(onlyWithNetwork).build())
    }

    fun cancel() {
        val workManager = WorkManager.getInstance(context)
        listOf(NOW, PERIODIC).forEach(workManager::cancelUniqueWork)
        context.getSystemService(NotificationManager::class.java).cancelAll()
    }

    private companion object {
        const val NOW = "inbox-sync"
        const val PERIODIC = "inbox-sync-periodic"
        /** El mínimo de WorkManager. */
        const val PERIOD_MINUTES = 15L
    }
}

/** El aviso del sistema de un aviso de la bandeja. Sin el permiso de avisos (Android 13) no sale: su pantalla lo pide. */
@Singleton
class InboxNotifier @Inject constructor(@param:ApplicationContext private val context: Context) : InboxAnnouncer {
    override fun announce(item: InboxItemEntity) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.inbox_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(item.title)
            .setContentText(item.body.orEmpty()).setStyle(NotificationCompat.BigTextStyle().bigText(item.body.orEmpty()))
            .setPriority(if (item.severity == "CRITICAL") NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true).setContentIntent(open).build()
        try {
            manager.notify(item.id.hashCode(), notification)
        } catch (_: SecurityException) {
        }
    }

    private companion object {
        const val CHANNEL = "inbox"
    }
}

@Module
@InstallIn(SingletonComponent::class)
object InboxModule {
    @Provides
    @Singleton
    fun inboxApi(retrofit: Retrofit): InboxApi = retrofit.create(InboxApi::class.java)

    @Provides fun announcer(notifier: InboxNotifier): InboxAnnouncer = notifier

    @Provides fun requester(scheduler: InboxSyncScheduler): InboxSyncRequester = scheduler
}
