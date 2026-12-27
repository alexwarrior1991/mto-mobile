plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

/**
 * La configuración del entorno: `-Pmto.issuerUri=…` o `~/.gradle/gradle.properties`. Los valores por
 * defecto son los de la plataforma local (mto-platform) vista desde el emulador, donde `10.0.2.2` es
 * la máquina que lo ejecuta.
 */
fun environment(name: String, default: String): String = providers.gradleProperty(name).getOrElse(default)

val redirectScheme = "com.alejandro.mtomobile"

android {
    namespace = "com.alejandro.mtomobile"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt())
    }

    defaultConfig {
        applicationId = "com.alejandro.mtomobile"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // La versión la pone quien publica (`-Pmto.versionCode=12 -Pmto.versionName=1.2.0`): el flujo de publicación, desde su etiqueta.
        versionCode = environment("mto.versionCode", "1").toInt()
        versionName = environment("mto.versionName", "0.1.0")

        buildConfigField("String", "ISSUER_URI", "\"${environment("mto.issuerUri", "http://auth.mto.local:8082/realms/mto")}\"")
        buildConfigField("String", "API_BASE_URL", "\"${environment("mto.apiBaseUrl", "http://10.0.2.2:8090")}\"")
        // mto-field es gRPC y no va por el gateway: su propia dirección. En producción, con TLS.
        buildConfigField("String", "FIELD_HOST", "\"${environment("mto.fieldHost", "10.0.2.2")}\"")
        buildConfigField("int", "FIELD_PORT", environment("mto.fieldPort", "9094"))
        buildConfigField("boolean", "FIELD_TLS", environment("mto.fieldTls", "false"))
        // El fondo del mapa cartográfico, opcional: una URL XYZ de un solo host con {z}, {x} e {y}, y su atribución. Sin ella, fondo liso.
        buildConfigField("String", "MAP_TILES_URL", "\"${environment("mto.mapTilesUrl", "")}\"")
        buildConfigField("String", "MAP_TILES_ATTRIBUTION", "\"${environment("mto.mapTilesAttribution", "")}\"")
        buildConfigField("String", "OIDC_CLIENT_ID", "\"${environment("mto.clientId", "mto-mobile")}\"")
        buildConfigField("String", "REDIRECT_URI", "\"$redirectScheme:/oauth2redirect\"")
        manifestPlaceholders["redirectScheme"] = redirectScheme
    }

    // La firma de publicación llega de fuera (`mto.keystoreFile` y sus tres claves): el almacén de claves nunca va al repositorio.
    // Sin ella, la variante de publicación se compila sin firmar, que es lo que comprueba el CI.
    val keystoreFile = providers.gradleProperty("mto.keystoreFile").orNull
    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = environment("mto.keystorePassword", "")
                keyAlias = environment("mto.keyAlias", "")
                keyPassword = environment("mto.keyPassword", "")
            }
        }
    }
    buildTypes {
        release {
            if (keystoreFile != null) signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // Los idiomas de la aplicación: los que tienen su `values-xx`.
        localeFilters += listOf("en", "es")
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:auth"))
    implementation(project(":core:network"))
    implementation(project(":core:database"))
    implementation(project(":feature:production"))
    implementation(project(":feature:maintenance"))
    implementation(project(":feature:field"))
    implementation(project(":feature:inbox"))
    implementation(project(":feature:infrastructure"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
