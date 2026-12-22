# CLAUDE.md

Guía para Claude Code al trabajar en este repositorio.

## Proyecto

`mto-mobile`: la aplicación **Android** del dominio `MTO` (Kotlin, Jetpack Compose) para operarios y
encargados: los partes de producción (`mto-production`), después los turnos de mantenimiento
(`mto-maintenance`) y el canal en vivo de `mto-field`. **Tiene que funcionar sin cobertura.** `README.md`
dice qué fase está hecha y cómo probarla.

Es un **cliente**, como `mto-frontend` y `mto-backoffice`: sin lógica de negocio. Lo que una pantalla
necesita y la API no da bien se arregla en el servicio, no aquí. Las reglas copiadas de un servicio son
solo para no ofrecer lo que va a fallar; manda su respuesta.

⚠️ Los servicios, `mto-gateway` y `mto-platform` son **repos hermanos independientes**. El cliente OIDC
`mto-mobile` del realm vive en `mto-platform`.

Documentación y comentarios en castellano, código en inglés, commits en castellano.

## Comandos

```bash
./gradlew testDebugUnitTest          # todo en JVM: ni emulador ni dispositivo
./gradlew :core:auth:testDebugUnitTest --tests '*AuthLayerTest'
./gradlew lintDebug
./gradlew assembleDebug
```

El daemon de Gradle pide JDK 25 (`gradle/gradle-daemon-jvm.properties`). Maven Central limita las
peticiones (429) en algunos entornos: `--no-parallel --max-workers=2` y reintentar.

## Arquitectura

Módulos Gradle; las versiones, en `gradle/libs.versions.toml` y en ningún otro sitio (también
`compileSdk`, `minSdk` y `targetSdk`).

- `:app` — la composición: `MtoApplication` (Hilt), `MainActivity` (la única), `MainViewModel` (la sesión y
  la entrada), `navigation/MtoApp` (la raíz y las rutas tipadas), `ui/` (pantallas), `di/AppModule` (la
  configuración del entorno, que llega por `BuildConfig`).
- `:core:common` — `coroutines/` (los dispatchers inyectados y el ámbito de aplicación) y
  `network/ConnectivityMonitor`.
- `:core:designsystem` — `Brand` (el verde y JetBrains Mono, los valores de las otras dos aplicaciones) y `MtoTheme`.
- `:core:auth` — OIDC contra Keycloak: `oidc/` (`Pkce`, `OidcClient` sobre OkHttp, `JwtClaims`), `store/`
  (`TokenStore` cifrado con una clave del Keystore) y `SessionManager`.
- `:core:network` — el cliente HTTP hacia `mto-gateway`: `ApiException` y `ApiProblem` (los errores
  tipados), los tres interceptores y `NetworkModule`.

Cada fase añade su `:feature:<módulo>`, y la 1, `:core:database` (Room) y `:core:sync` (WorkManager).

### Reglas que no se rompen

- **Todo lo asíncrono es una corrutina.** `suspend` para una operación, `Flow` para lo que cambia. Nada de
  callbacks sueltos ni de hilos a mano: un callback del sistema se envuelve (`callbackFlow`,
  `suspendCancellableCoroutine`) y cancela lo suyo al cancelarse.
- **Concurrencia estructurada.** Una pantalla lanza en `viewModelScope`; lo que tiene que sobrevivirla, en
  el `@ApplicationScope`. Nunca `GlobalScope`. Una `CancellationException` no se traga: se relanza.
- **Los dispatchers se inyectan** (`@Dispatcher(IO)`), no se escriben: un test pone el suyo. Una función
  `suspend` es segura para el hilo principal: quien bloquea cambia de dispatcher dentro.
- **Una pantalla tiene un `StateFlow` de estado**, expuesto con `stateIn(WhileSubscribed(5_000))` si se
  combina de varias fuentes, y se colecciona con `collectAsStateWithLifecycle`. Lo que se atiende una vez
  (abrir el navegador) va por un `Channel`. Los composables de pantalla no tienen estado propio.
- **`runBlocking` solo existe en `BearerInterceptor`**, porque un interceptor de OkHttp es síncrono y corre
  en un hilo de OkHttp. En ningún otro sitio.
- **Keycloak que no contesta no es una sesión caducada.** Solo lo es `invalid_grant`. Sin cobertura la
  persona sigue dentro (`AccessToken.Unreachable`), con lo que hay en el dispositivo.
- **El token se renueva bajo demanda y en un solo vuelo** (`SessionManager`, un `Mutex`): cuando le quedan
  menos de 10 s o cuando un servicio responde 401, una vez.
- **La sesión se guarda cifrada en el dispositivo** (AES-GCM con una clave del Keystore) y no entra en
  ninguna copia de seguridad. Se pide `offline_access`: la inactividad de la sesión SSO son 30 minutos, y
  una noche sin cobertura dura más. Un token nunca llega a un log (`TokenSet.toString`).
- **Los permisos son roles de cliente del access token** (`resource_access`), nunca de realm, y son lo que
  la pantalla ofrece; manda el 403 del servicio. Supervisar pide además escribir, como en los servicios.
- **La entrada es Authorization Code con PKCE en una Custom Tab**: la aplicación nunca ve la contraseña. Se
  comprueban el `state` y el `nonce`.
- **Los errores se tipan en `:core:network`**, no en las pantallas, con las mismas dos distinciones que las
  otras aplicaciones: `Unreachable` (la petición no llegó a salir: reintentar es seguro) y `Unanswered`
  (salió y no hubo respuesta, también el 504: el servicio pudo hacerla). Lo ambiguo cae del lado de
  `Unanswered`. Un cuerpo HTML nunca se enseña.
- **Cada llamada lleva un `X-Correlation-Id` nuevo**: es la referencia de un error.
- **HTTP sin cifrar solo en depuración** (`app/src/debug/res/xml/network_security_config.xml`).
- **Todo texto de pantalla es un recurso**, en `values` (inglés) y `values-es`. Un idioma nuevo va también
  a `locales_config.xml` y a `localeFilters`.
- **Solo licencias libres** (Apache-2.0, MIT, BSD, y OFL-1.1 para la fuente).

### Tests

Una clase por capa; se añaden casos, no clases: `AuthLayerTest` (PKCE, los claims, el cliente OIDC contra un
Keycloak simulado con MockWebServer y el gestor de sesión con dobles), `NetworkLayerTest` (la cadena de
interceptores real contra un gateway simulado) y `ViewLayerTest` (lo que deciden los ViewModel). Todo corre
en JVM; las corrutinas, con `runTest` y su planificador. Lo que necesita un dispositivo (el Keystore, la
Custom Tab) queda detrás de una interfaz con su doble.
