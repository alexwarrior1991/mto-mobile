package com.alejandro.mtomobile.feature.maintenance.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.alejandro.mtomobile.feature.maintenance.remote.MaintenanceApi
import com.alejandro.mtomobile.core.database.TaskEventOutcomes
import dagger.Module
import dagger.Provides
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** La sincronización entera de mantenimiento, en segundo plano y solo con red. */
@HiltWorker
class MaintenanceSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val synchronizer: MaintenanceSynchronizer,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = when (synchronizer.sync()) {
        MaintenanceSyncOutcome.Success, MaintenanceSyncOutcome.NotAllowed, MaintenanceSyncOutcome.SignedOut -> Result.success()
        MaintenanceSyncOutcome.Offline -> Result.retry()
        is MaintenanceSyncOutcome.Failed -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}

/** Sube lo hecho en el dispositivo, sin traer nada: lo que corre tras cada cambio. */
@HiltWorker
class MaintenancePushWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val outbox: MaintenanceOutbox,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = when (outbox.push()) {
        MaintenancePush.DONE, MaintenancePush.SIGNED_OUT -> Result.success()
        MaintenancePush.OFFLINE -> Result.retry()
    }
}

/** Cuándo se sincroniza mantenimiento: al entrar, cada pocas horas, y una subida tras cada cambio. */
@Singleton
class MaintenanceSyncScheduler @Inject constructor(@param:ApplicationContext private val context: Context) : MaintenancePushRequester {

    private val onlyWithNetwork = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule() {
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            NOW, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<MaintenanceSyncWorker>().setConstraints(onlyWithNetwork).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build(),
        )
        workManager.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MaintenanceSyncWorker>(PERIOD_HOURS, TimeUnit.HOURS).setConstraints(onlyWithNetwork).build(),
        )
    }

    /** Detrás de la subida que esté corriendo: esa pudo pasar ya por la tarea que se acaba de tocar. */
    override fun requestPush() {
        WorkManager.getInstance(context).enqueueUniqueWork(
            PUSH, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<MaintenancePushWorker>().setConstraints(onlyWithNetwork).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build(),
        )
    }

    fun cancel() {
        val workManager = WorkManager.getInstance(context)
        listOf(NOW, PUSH, PERIODIC).forEach(workManager::cancelUniqueWork)
    }

    private companion object {
        const val NOW = "maintenance-sync"
        const val PUSH = "maintenance-push"
        const val PERIODIC = "maintenance-sync-periodic"
        const val PERIOD_HOURS = 4L
    }
}

@Module
@InstallIn(SingletonComponent::class)
object MaintenanceModule {

    @Provides
    @Singleton
    fun maintenanceApi(retrofit: Retrofit): MaintenanceApi = retrofit.create(MaintenanceApi::class.java)

    @Provides
    fun pushRequester(scheduler: MaintenanceSyncScheduler): MaintenancePushRequester = scheduler

    /** La cola de mantenimiento, vista desde el canal en vivo del corte: adonde vuelve una tarea que el canal no lleva. */
    @Provides
    fun taskEventOutcomes(outbox: MaintenanceOutbox): TaskEventOutcomes = outbox
}
