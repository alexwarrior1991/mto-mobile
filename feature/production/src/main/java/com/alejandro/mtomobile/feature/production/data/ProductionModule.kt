package com.alejandro.mtomobile.feature.production.data

import com.alejandro.mtomobile.feature.production.remote.ConfigurationApi
import com.alejandro.mtomobile.feature.production.remote.ProductionApi
import com.alejandro.mtomobile.feature.production.remote.StockApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ProductionModule {

    @Provides
    @Singleton
    fun productionApi(retrofit: Retrofit): ProductionApi = retrofit.create(ProductionApi::class.java)

    @Provides
    @Singleton
    fun configurationApi(retrofit: Retrofit): ConfigurationApi = retrofit.create(ConfigurationApi::class.java)

    @Provides
    @Singleton
    fun stockApi(retrofit: Retrofit): StockApi = retrofit.create(StockApi::class.java)

    @Provides
    fun pushRequester(scheduler: ProductionSyncScheduler): PushRequester = scheduler
}
