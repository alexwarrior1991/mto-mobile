package com.alejandro.mtomobile.core.auth.oidc

import javax.inject.Qualifier

/** El cliente HTTP que habla con Keycloak: sin Bearer y con los plazos de las otras aplicaciones (2 s / 5 s). */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class AuthHttpClient
