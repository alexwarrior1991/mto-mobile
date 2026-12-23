# mto-mobile

La aplicación Android del dominio `MTO` para quien trabaja en la obra y en la vía: los partes diarios de
producción (`mto-production`) y, después, los turnos de mantenimiento (`mto-maintenance`) y el canal en
vivo de la posesión nocturna (`mto-field`). **Funciona sin cobertura**: lo que se necesita se guarda en el
dispositivo y lo que se escribe se sincroniza cuando vuelve la red.

Es un cliente, como `mto-frontend` y `mto-backoffice`: sin lógica de negocio. Las reglas las deciden los
servicios; aquí solo se evita ofrecer lo que va a fallar.

## Estado

| Fase | Contenido | Estado |
|---|---|---|
| 0 | Módulos, tema, entrada con Keycloak, sesión que aguanta sin cobertura, red con errores tipados, CI | hecha |
| 1 | Producción en lectura: datos de referencia y mis partes, en el dispositivo (Room), con su sincronización | hecha |
| 2 | Producción en escritura sin cobertura: crear un parte, quién trabajó, vehículos, avance (elementos y metros de un cantón), material, notas y enviar, con su cola de salida | hecha |
| 3 | Encargado: aprobar y rechazar partes (también sin cobertura), y el avance por vía con su tira | hecha |
| 4 | Mantenimiento: mis turnos con sus tareas sin cobertura; iniciar y cerrar el turno; iniciar y completar una tarea, con su checklist, sus defectos y su material; registrar un defecto o una inspección sobre un activo | hecha |
| 5 | `mto-field`: el canal en vivo del corte por gRPC, con la pantalla apagada: mensajes del supervisor, desalojo con acuse, «fuera de vía», kp y cuenta atrás | hecha (sin probar en un dispositivo) |
| 6 | Avisos: la bandeja de `mto-notification` en el móvil, con aviso del sistema de lo nuevo (preguntando, sin push). Publicación: variante firmada con R8 y su flujo por etiqueta | hecha (el push de verdad, pendiente de decidir) |

## Stack

Kotlin 2.3, Jetpack Compose con Material 3, una sola actividad, Navigation Compose con rutas tipadas,
ViewModel con `StateFlow`, **corrutinas y Flow en todo lo asíncrono**, Hilt, Room, WorkManager, Retrofit sobre
OkHttp, kotlinx.serialization y DataStore. Android 8 (API 26) como mínimo. Castellano e inglés.

## Qué hay en el dispositivo

Al entrar, y después cada cuatro horas mientras haya red, la aplicación trae de `mto-production` lo que la
persona necesita y lo guarda: sus equipos, las actividades, la flota, los elementos y los cantones de sus
paquetes, los nombres de las vías (de `mto-configuration`, con `config-read`) y los partes de los últimos
30 días, cada uno con su detalle. Quien figura en algún equipo trae lo de sus equipos; quien no figura en
ninguno, lo de todos: el mismo ámbito que aplica el servicio.

Las pantallas leen siempre de esa base, con cobertura o sin ella, y dicen de cuándo son los datos. Al salir
se borra todo; si entra otra persona, también.

## Probar en local

1. Abre el proyecto en Android Studio y deja que sincronice Gradle.
2. Levanta la plataforma: `cd ../mto-platform && docker compose --profile all up -d && ./keycloak/apply-partials.sh`.
3. El dispositivo tiene que resolver `auth.mto.local` hacia tu máquina, porque los servicios solo aceptan
   tokens con ese emisor y la entrada ocurre en el navegador del dispositivo:
   - **Emulador**: arráncalo con el sistema escribible y añade la línea a su fichero de hosts.

     ```bash
     emulator -avd <nombre> -writable-system
     ```

     ```bash
     adb root && adb remount && adb shell "echo '10.0.2.2 auth.mto.local' >> /system/etc/hosts"
     ```

   - **Dispositivo real**: que su DNS (el del router, por ejemplo) resuelva `auth.mto.local` a la IP de tu máquina.
4. Pulsa Run. Usuarios de desarrollo: los de `mto-platform`, contraseña `local`.

La configuración del entorno son propiedades de Gradle (en la línea de comandos o en `~/.gradle/gradle.properties`):

| Propiedad | Por defecto | Qué es |
|---|---|---|
| `mto.issuerUri` | `http://auth.mto.local:8082/realms/mto` | El realm de Keycloak |
| `mto.apiBaseUrl` | `http://10.0.2.2:8090` | `mto-gateway` (desde el emulador, `10.0.2.2` es tu máquina) |
| `mto.fieldHost` | `10.0.2.2` | `mto-field`: es gRPC y no va por el gateway |
| `mto.fieldPort` | `9094` | su puerto gRPC |
| `mto.fieldTls` | `false` | `true` donde `mto-field` corre con el perfil `grpc-tls` |
| `mto.clientId` | `mto-mobile` | El cliente OIDC del realm |

HTTP sin cifrar solo se admite en la variante de depuración.

## Comandos

```bash
./gradlew testDebugUnitTest
```

```bash
./gradlew lintDebug
```

```bash
./gradlew assembleDebug
```

El APK queda en `app/build/outputs/apk/debug/`.

## Licencias

JetBrains Mono va empaquetada bajo OFL-1.1 (`core/designsystem/JETBRAINS-MONO-OFL.txt`).

## Publicar una versión

Una etiqueta `v1.2.3` en GitHub lanza `.github/workflows/release.yml`: pasa los tests, compila la variante de
publicación (R8, firmada) y cuelga `mto-mobile-1.2.3.apk` de su release, de donde se instala a mano o desde un MDM.
Hace falta, una sola vez, en el repositorio:

| Dónde | Nombre | Qué es |
|---|---|---|
| Secreto | `MTO_KEYSTORE_BASE64` | el almacén de claves de firma, en base64 (`base64 -w0 mto.jks`) |
| Secreto | `MTO_KEYSTORE_PASSWORD`, `MTO_KEY_ALIAS`, `MTO_KEY_PASSWORD` | sus claves |
| Variable | `MTO_ISSUER_URI` | el realm de Keycloak, por HTTPS |
| Variable | `MTO_API_BASE_URL` | el gateway, por HTTPS |
| Variable | `MTO_FIELD_HOST`, `MTO_FIELD_PORT` | `mto-field` (gRPC con TLS; puerto 443 si no se dice) |

El almacén de claves se crea una vez y **se guarda fuera del repositorio**: una aplicación instalada solo se
actualiza con otra firmada con la misma clave.

```bash
keytool -genkeypair -keystore mto.jks -alias mto -keyalg RSA -keysize 4096 -validity 10000
```

En local, lo mismo con propiedades de Gradle (`-Pmto.keystoreFile=… -Pmto.keystorePassword=… -Pmto.keyAlias=…
-Pmto.keyPassword=… -Pmto.versionCode=… -Pmto.versionName=…`); sin ellas, `./gradlew :app:assembleRelease` deja
un APK sin firmar. La variante de publicación solo habla HTTPS.
