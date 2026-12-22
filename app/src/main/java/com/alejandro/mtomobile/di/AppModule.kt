package com.alejandro.mtomobile.di

import com.alejandro.mtomobile.BuildConfig
import com.alejandro.mtomobile.core.auth.AuthConfig
import com.alejandro.mtomobile.core.network.ApiConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** La configuración del entorno, que llega del build (`app/build.gradle.kts`). */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun authConfig(): AuthConfig = AuthConfig(
        issuer = BuildConfig.ISSUER_URI,
        clientId = BuildConfig.OIDC_CLIENT_ID,
        redirectUri = BuildConfig.REDIRECT_URI,
    )

    @Provides
    @Singleton
    fun apiConfig(): ApiConfig = ApiConfig(baseUrl = BuildConfig.API_BASE_URL)
}
