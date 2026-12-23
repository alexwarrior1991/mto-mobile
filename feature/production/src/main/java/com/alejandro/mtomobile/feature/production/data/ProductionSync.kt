package com.alejandro.mtomobile.feature.production.data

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
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * La sincronización como trabajo del sistema: corre cuando hay red, también con la aplicación cerrada, y
 * sobrevive a un reinicio del dispositivo. Un `CoroutineWorker`: su `doWork` es `suspend` y se cancela con
 * el trabajo.
 */
@HiltWorker
class ProductionSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val synchronizer: ProductionSynchronizer,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = when (synchronizer.sync()) {
        SyncOutcome.Success, SyncOutcome.NotAllowed, SyncOutcome.SignedOut -> Result.success()
        // Sin respuesta: el sistema lo reintenta con su espera creciente cuando vuelva a haber red.
        SyncOutcome.Offline -> Result.retry()
        is SyncOutcome.Failed -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}

/** Sube lo escrito en el dispositivo, sin traer nada: lo que corre tras cada cambio. */
@HiltWorker
class ProductionPushWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val outbox: ProductionOutbox,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = when (outbox.push()) {
        PushOutcome.DONE, PushOutcome.SIGNED_OUT -> Result.success()
        // Sin respuesta: el sistema lo reintenta con su espera creciente cuando vuelva a haber red.
        PushOutcome.OFFLINE -> Result.retry()
    }
}

/** Cuándo se sincroniza: al entrar, y después cada pocas horas mientras haya red. */
@Singleton
class ProductionSyncScheduler @Inject constructor(@param:ApplicationContext private val context: Context) : PushRequester {

    private val onlyWithNetwork = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule() {
        val workManager = WorkManager.getInstance(context)
        // Si ya hay una esperando red, vale esa: no se apilan.
        workManager.enqueueUniqueWork(
            NOW,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ProductionSyncWorker>()
                .setConstraints(onlyWithNetwork)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ProductionSyncWorker>(PERIOD_HOURS, TimeUnit.HOURS).setConstraints(onlyWithNetwork).build(),
        )
    }

    /**
     * Tras cada cambio hecho en el dispositivo. Espera a que haya red, y si ya hay una subida en marcha
     * se pone detrás de ella: la que corre pudo pasar ya por el parte que se acaba de tocar.
     */
    override fun requestPush() {
        WorkManager.getInstance(context).enqueueUniqueWork(
            PUSH,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<ProductionPushWorker>()
                .setConstraints(onlyWithNetwork)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build(),
        )
    }

    /** Al salir: nadie dentro, nada que traer. */
    fun cancel() {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(NOW)
        workManager.cancelUniqueWork(PUSH)
        workManager.cancelUniqueWork(PERIODIC)
    }

    private companion object {
        const val NOW = "production-sync"
        const val PUSH = "production-push"
        const val PERIODIC = "production-sync-periodic"
        const val PERIOD_HOURS = 4L
    }
}
