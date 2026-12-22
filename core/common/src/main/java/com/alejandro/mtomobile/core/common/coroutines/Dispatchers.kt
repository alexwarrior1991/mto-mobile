package com.alejandro.mtomobile.core.common.coroutines

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/** Los dispatchers de la aplicación. Nadie escribe `Dispatchers.IO` a mano: se inyecta, y un test pone el suyo. */
enum class MtoDispatcher { IO, DEFAULT }

@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class Dispatcher(val dispatcher: MtoDispatcher)

/** El ámbito de lo que tiene que sobrevivir a una pantalla (guardar la sesión, la cola de sincronización). */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object CoroutinesModule {

    @Provides
    @Dispatcher(MtoDispatcher.IO)
    fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Dispatcher(MtoDispatcher.DEFAULT)
    fun defaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    /** `SupervisorJob`: el fallo de una tarea no cancela a las demás. */
    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(@Dispatcher(MtoDispatcher.DEFAULT) dispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatcher)
}
