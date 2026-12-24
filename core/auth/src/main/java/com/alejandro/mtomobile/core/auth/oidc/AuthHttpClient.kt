package com.alejandro.mtomobile.core.auth.oidc

import javax.inject.Qualifier

/** El cliente HTTP que habla con Keycloak: sin Bearer y con sus plazos de móvil (10 s para conectar, 20 s la llamada). */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class AuthHttpClient
