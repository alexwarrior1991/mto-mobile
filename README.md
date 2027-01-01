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
| 5 | `mto-field`: el canal en vivo del corte por gRPC, con la pantalla apagada: mensajes del supervisor, desalojo con acuse, «fuera de vía», kp y cuenta atrás; el responsable abre y cierra el corte, da sus órdenes y ve el tablero; el vehículo y la vía del dispositivo; las tareas por el canal mientras se está en el corte | hecha (sin probar en un dispositivo) |
| 6 | Avisos: la bandeja de `mto-notification` en el móvil, con aviso del sistema de lo nuevo (preguntando, sin push). Publicación: variante firmada con R8 y su flujo por etiqueta | hecha (el push de verdad, pendiente de decidir) |

| 7 | Infraestructura de consulta: paquetes, estaciones, vías, perfiles, seccionadores, aisladores y accesos de `mto-configuration` en el dispositivo, con el esquema de cada vía y la sección de cada perfil dibujados, en teléfono y en tableta | hecha (sin probar en un dispositivo) |

### Consultar la infraestructura

Con `config-read`, Inicio ofrece **Infraestructura**. Al entrar (y cada 12 horas con red, o con «Actualizar») se
traen los paquetes, las estaciones y las vías de `mto-configuration`, que son pocos y se ven al momento. Lo demás
(perfiles, seccionadores, aisladores y accesos) se **descarga por paquete, cuando se pide**: el paquete, cualquier
vía o cualquier estación suyas ofrecen «Descargar EP…», con su avance («Descargando EP1 · 1200 de 8200»). Lo
descargado se consulta sin cobertura, dice de cuándo es, se vuelve a traer solo al actualizar y se puede quitar
del dispositivo.

- **Buscar** por nombre, código o lo que acompaña a cada cosa (sin mayúsculas ni tildes), o recorrer vías,
  estaciones y paquetes.
- **Una vía**: sus estaciones, su **esquema** (un poste por perfil en su orden físico, el hilo de contacto con su
  descentramiento, el segundo hilo de un solape, los vanos, los seccionadores de cada poste, los aisladores de
  sección entre sus postes y la banda de cada estación; se desliza hacia los lados y tocar un poste abre su perfil)
  y sus perfiles, seccionadores, aisladores y accesos.
- **Un perfil**: su **sección a escala** con sus cotas (el dibujo de la ficha de la web) y todos sus datos: poste,
  medidas, cimentación y anclajes, cada ménsula con su color, y sus seccionadores; abajo, el anterior y el
  siguiente de su vía.
- **El mapa** («Mapa», arriba): los postes que tienen coordenadas, unidos vía a vía, de un paquete, de unas vías o
  de toda la obra, como en las dos webs. Por vía (un color cada una) o, con `production-read`, por avance (hecho,
  en curso, pendiente o sin datos de obra). Se arrastra, se pellizca y con doble toque se acerca; tocar un poste
  dice sus datos, abre su ficha y ofrece «Cómo llegar» (su punto en la aplicación de mapas del teléfono). Con
  `maintenance-read`, «Mantenimiento» pinta cómo va la revisión de cada poste, sus seccionadores y aisladores y los
  defectos de cada sitio. «Mi posición» enseña dónde está el teléfono (pide el permiso de
  ubicación al tocarlo; la posición no sale del dispositivo), y con fondo cartográfico, «Guardar fondo» baja el de lo
  que se ve para verlo sin cobertura. Si el paquete de un poste no está descargado, su tarjeta ofrece descargarlo en
  vez de la ficha. «Buscar un poste» lleva el mapa al que se elija, y tocar una vía de la lista la
  encuadra. El último mapa leído de cada selección
  se ve sin cobertura. El fondo cartográfico es opcional (ver «Configuración»); sin él, fondo liso.
- En una tableta las listas ganan columnas, la sección de un perfil se queda al lado de sus datos y el mapa, al
  lado de su lista de vías.

Es solo consulta: los maestros se cambian en la web.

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

Hace falta Android Studio, Docker y los repositorios del dominio como carpetas hermanas (`mto-platform` y los
servicios). Los pasos 1 a 5 se hacen una vez; después basta con el 2 (si la plataforma está parada), arrancar
el emulador como en el 5 y el 6.

### 1. Traer el código

```bash
cd mto-platform && git checkout master && git pull
```

```bash
cd ../mto-mobile && git checkout master && git pull
```

### 2. Levantar la plataforma

Con Docker en marcha, desde `mto-platform`:

```bash
docker compose --profile all up -d && ./keycloak/apply-partials.sh
```

`apply-partials.sh` va cada vez que Keycloak empieza de cero: ensambla el realm y da a los usuarios de
desarrollo el rol por defecto del realm, con `offline_access`. Sin él la entrada acaba en «No se ha podido
completar la entrada (not_allowed)».

El cliente `mto-mobile` no lo trae ese guion, sino el realm base (`keycloak/mto-realm-local.json` de
`mto-platform`), que Keycloak solo importa al crear su contenedor. Si tu Keycloak es anterior al cliente, su
página de entrada dice «Cliente no encontrado» y hay que crearlo de nuevo:

```bash
docker compose up -d --force-recreate --wait keycloak && ./keycloak/apply-partials.sh
```

Las dos órdenes tocan solo Keycloak, no los datos de los servicios, pero los usuarios que hayas creado tú en
el realm se pierden con la primera. Repetir solo `apply-partials.sh` los conserva, aunque les quita sus
perfiles, porque los vuelve a crear: hay que asignárselos otra vez.

### 3. Abrir el proyecto

1. En Android Studio, **File > Open** y la carpeta `mto-mobile`.
2. Espera a que termine la sincronización de Gradle. La primera vez descarga las dependencias y tarda
   varios minutos.
3. Si se queja de la versión de Java: **Settings > Build, Execution, Deployment > Build Tools > Gradle >
   Gradle JDK**, y un JDK 21 o posterior (el CI usa el 25).

### 4. Crear el emulador

1. **Tools > Device Manager > + > Create Virtual Device**.
2. Un teléfono cualquiera (un Pixel 8, por ejemplo).
3. En **API**, la **35** (Android 15). A la aplicación le vale cualquiera desde la 26, pero el emulador avisa de
   que sus gráficos son inestables por encima de la 35, y con la 37 se queda colgado.
4. En **Services**, **«Google APIs»** y no «Google Play Store»: las de Google Play no dejan ser root, y el
   paso 5 lo necesita. La imagen se descarga al pulsar **Finish**.
5. Un nombre sin espacios, por ejemplo `mto`.

### 5. Que el emulador encuentre Keycloak

Los servicios solo aceptan tokens emitidos por `auth.mto.local`, y la entrada ocurre en el navegador del
dispositivo, así que el dispositivo tiene que resolver ese nombre hacia tu máquina (`10.0.2.2` desde el
emulador). No vale cambiar `mto.issuerUri` a `10.0.2.2`: se entraría, pero cada llamada sería un 401.

`emulator` y `adb` están en el SDK de Android (`emulator/` y `platform-tools/`; la ruta del SDK, en
**Settings > Languages & Frameworks > Android SDK**). Las órdenes de abajo las llaman por su ruta, con `SDK`
definida **en cada terminal** que se abra. En Windows, con una terminal de bash (MobaXterm, Cygwin):

```bash
SDK="$(cygpath "$LOCALAPPDATA")/Android/Sdk"
```

En Linux o macOS es `SDK="$HOME/Android/Sdk"` o `SDK="$HOME/Library/Android/sdk"`, y los programas no llevan
`.exe`.

1. Cierra el emulador si está abierto y arráncalo **desde una terminal**, con el sistema escribible. No con
   el ▷ de Device Manager, que arranca sin esa opción. La terminal se queda ocupada mientras el emulador
   esté abierto (Ctrl+C lo cierra):

   ```bash
   "$SDK/emulator/emulator.exe" -avd mto -writable-system
   ```

2. Cuando llegue a la pantalla de inicio de Android, en **otra terminal** (con su `SDK`), comprueba que
   `adb` lo ve (`emulator-5554   device`):

   ```bash
   "$SDK/platform-tools/adb.exe" devices
   ```

3. Hazte root y deja el sistema escribible:

   ```bash
   "$SDK/platform-tools/adb.exe" root
   ```

   ```bash
   "$SDK/platform-tools/adb.exe" remount
   ```

   La primera vez `remount` no termina: dice «Now reboot your device», o se queda parado tras «Successfully
   disabled verity» (Ctrl+C). Reinicia, espera a la pantalla de inicio y repite `root` y `remount` hasta
   leer **«Remount succeeded»**:

   ```bash
   "$SDK/platform-tools/adb.exe" reboot
   ```

4. Añade la línea y compruébala. Si responde «Read-only file system», falta el «Remount succeeded» del
   paso anterior:

   ```bash
   "$SDK/platform-tools/adb.exe" shell "echo '10.0.2.2 auth.mto.local' >> /system/etc/hosts"
   ```

   ```bash
   "$SDK/platform-tools/adb.exe" shell cat /system/etc/hosts
   ```

5. Abre Chrome en el emulador y entra en `http://auth.mto.local:8082`: sale Keycloak.

Los pasos 3 a 5 se hacen una vez por emulador; el 1, cada vez: el cambio solo se ve arrancándolo con
`-writable-system`.

**Si el emulador se queda colgado o en negro** y su terminal escribe errores de gráficos (`gles`,
`glReadPix`, `glTexImage2D`), es el controlador gráfico del equipo. Se cierra (Ctrl+C en su terminal, o
`"$SDK/platform-tools/adb.exe" emu kill`) y se arranca con gráficos por software, algo más lentos:

```bash
"$SDK/emulator/emulator.exe" -avd mto -writable-system -no-snapshot-load -gpu swiftshader_indirect
```

#### En un móvil de verdad (más rápido que el emulador)

Con el teléfono por USB, Android Studio instala cada cambio en segundos, y los de Compose se ven al momento
(Live Edit):

1. En el teléfono: **Ajustes > Acerca del teléfono**, siete toques en «Número de compilación»; después
   **Opciones de desarrollador > Depuración USB** (o «Depuración inalámbrica», Android 11 o posterior).
2. Conéctalo y acéptale la huella a tu máquina. Sale arriba, en la lista de dispositivos, en vez del emulador.
3. Lo que el teléfono tiene que alcanzar de tu máquina. El gateway y `mto-field` pueden ir por el propio cable:

   ```bash
   "$SDK/platform-tools/adb.exe" reverse tcp:8090 tcp:8090
   ```

   ```bash
   "$SDK/platform-tools/adb.exe" reverse tcp:9094 tcp:9094
   ```

   y entonces, en `local.properties`, `mto.apiBaseUrl=http://localhost:8090` y `mto.fieldHost=localhost`. Se
   repiten cada vez que se reconecta el teléfono. Sin cable (o sin `reverse`), esas dos propiedades llevan la
   IP de tu máquina en la wifi.
4. **Keycloak no va por ahí**: el emisor de los tokens es `auth.mto.local`, y en un teléfono no hay fichero de
   hosts que tocar. Su DNS tiene que resolver `auth.mto.local` a la IP de tu máquina (una entrada en el DNS del
   router, por ejemplo), con el teléfono y la máquina en la misma red y el 8082 abierto en el cortafuegos.
   Cambiar `mto.issuerUri` por una IP no vale: se entraría, pero cada llamada sería un 401.

### 6. Ejecutar

1. Arriba, la configuración `app` y tu emulador como dispositivo.
2. **Run**. Compila, instala y abre la aplicación.
3. Al entrar se abre el navegador con el login de Keycloak. Los usuarios de desarrollo son los de
   `mto-platform`, todos con la contraseña `local`:

| Usuario | Para probar |
|---|---|
| `produccion.encargado` | los partes de producción |
| `produccion.responsable` | aprobar y rechazar partes |
| `mantenimiento.tecnico` | los turnos y las tareas de mantenimiento |
| `equipo.supervisor` | el corte en vivo, en el turno de cualquier equipo: abrirlo, dar órdenes, el tablero y cerrarlo |

Al corte se entra desde un turno, así que hace falta ver los turnos (`maintenance-read`) además del canal
(`field-team`). `campo.tecnico1` y `campo.responsable` solo tienen el canal: aquí no llegan al corte. Quien no
lleva `field-supervise`, como un jefe de equipo, entra solo en los turnos de cuya dotación forma parte.

### 7. Qué probar

1. **Producción**: al entrar se descargan los datos. Sin equipos de construcción ni vías en la plataforma la
   lista sale vacía: se crean antes desde `mto-frontend` o `mto-backoffice`.
2. **Sin cobertura**: con el modo avión del emulador, crea un parte y registra avance; al quitarlo, lo
   pendiente sube solo y aparece en la web.
3. **Mantenimiento**: lo mismo con un turno que tenga tareas.
4. **Corte en vivo**: necesita además `mto-field` levantado. Desde un turno en curso, «Corte en vivo»:
   - Quien lleva `field-supervise` ve «Responsable del corte»: **abre el corte** del turno (hasta su fin
     previsto), manda un mensaje, ordena el desalojo (con su motivo y en cuántos minutos hay que estar fuera),
     cambia el final y lo cierra; si queda un equipo en la vía, el servicio dice cuál y solo se cierra a la
     fuerza con su motivo. Debajo, el **tablero**: cada equipo con si está conectado, su kp, su batería y si
     está fuera de la vía, y de cada desalojo quién falta por acusarlo.
   - Quien lleva `field-team` entra en el corte y recibe las órdenes, como antes. Dentro, puede decir **en qué
     vehículo del turno va** (y en qué vía, si el turno tiene varias): con eso su kp se publica como la
     posición del vehículo y sale en el tablero de flota de Recursos.
   - Dentro del corte, **iniciar y completar una tarea van por el canal** (`mto-field` las pasa a
     mantenimiento); con material apuntado, o fuera del corte, van por la API como siempre.
   - Un corte abierto desde otro sitio (`grpcurl`, otro dispositivo) se lleva desde aquí entrando en él: el
     dispositivo conoce el corte de un turno cuando lo abre o cuando entra en su canal. Por eso quien solo
     lleva `field-watch` no llega hoy al tablero desde el móvil: `mto-field` no tiene cómo preguntar el corte
     de un turno.

Si algo falla, la pestaña **Logcat** de Android Studio, filtrada por `com.alejandro.mtomobile`, enseña el error.
Si la entrada acaba en «No se ha podido contactar con el servidor», el motivo (el error de red, o lo que
respondió Keycloak) queda apuntado con la etiqueta `MtoAuth`:

```bash
"$SDK/platform-tools/adb.exe" logcat -d -s MtoAuth
```

### 8. El mapa con su fondo cartográfico

Sin configurar nada, el mapa de Infraestructura se dibuja sobre un fondo liso y no pide nada fuera. Para verlo
sobre cartografía se le dice de dónde bajar las teselas con dos propiedades de Gradle. El dispositivo necesita salida
a internet para bajarlas.

1. En `~/.gradle/gradle.properties` (en Windows, `C:\Users\<tú>\.gradle\gradle.properties`), para que valgan también
   al ejecutar desde Android Studio:

   ```properties
   mto.mapTilesUrl=https://tile.openstreetmap.org/{z}/{x}/{y}.png
   mto.mapTilesAttribution=(c) OpenStreetMap contributors
   ```

   Se escribe `(c)` y no `©`: ese fichero se lee en ISO-8859-1 y el símbolo saldría mal. La URL lleva `{z}`, `{x}` e
   `{y}` y ningún otro hueco (no vale `{s}`), de un solo host.

2. Volver a instalar: las propiedades entran en la aplicación al compilar, no se leen en marcha.

   ```bash
   ./gradlew :app:installDebug
   ```

3. Entrar con un usuario con `config-read`, **Infraestructura → Mapa**, y elegir un paquete que tenga postes con
   coordenadas (con otro sale el aviso de que ningún poste las tiene, en vez del mapa). Debe verse la cartografía de
   fondo, con su atribución arriba a la izquierda, bajo la escala.

Si el fondo sale liso:

- **No aparece la atribución**: la URL no ha llegado a la aplicación. La propiedad está mal escrita, la URL no vale, o
  no se ha vuelto a instalar.
- **Aparece la atribución pero no las teselas**: el dispositivo no llega al servidor de teselas, o el servidor las
  rechaza. La aplicación se identifica ante él como `mto-mobile` (su `User-Agent`); el token de la API no se le manda
  nunca.

Lo ya visto queda en la caché del dispositivo, y «Guardar fondo» baja a propósito el de lo que se ve (ese zoom y los
tres siguientes, 600 teselas como mucho por vez), así que esa zona se ve después sin cobertura. El servidor público de
OpenStreetMap es para pruebas y uso ligero: para la obra, un proveedor propio o contratado, que se cambia con la misma
propiedad.

### 9. Los streams del corte en vivo

El corte habla con `mto-field` por gRPC, sin pasar por el gateway. Para ver sus streams hace falta un turno de
mantenimiento **en curso**, el dispositivo dentro de su corte y alguien que mande órdenes.

1. La plataforma levantada con `--profile all` (paso 2) trae `mto-field` en el 9094. En un móvil de verdad, además
   de lo del gateway, `adb reverse tcp:9094 tcp:9094` y `mto.fieldHost=localhost` (paso 5, «En un móvil de
   verdad»); en el emulador vale lo que viene por defecto.
2. Desde `mto-frontend` o `mto-backoffice`, un turno con su jefe y al menos 2 linemen, **iniciado**: sin dotación
   no se inicia.
3. En el móvil, con `equipo.supervisor` (contraseña `local`): el turno, «Corte en vivo», «Abrir el corte» y
   «Entrar en el corte». Lleva `field-supervise` y `field-team`, así que un solo dispositivo abre el corte y entra
   en él. `campo.responsable` y `campo.tecnico1` no valen aquí: no ven los turnos.

Qué probar, stream por stream:

| Stream | Cómo provocarlo | Qué se ve |
|---|---|---|
| `TeamChannel` (bidireccional, toda la noche) | Dentro del corte, desde «Responsable del corte»: un mensaje y un desalojo | «Conectado con el responsable»; la orden llega, también con la pantalla apagada, y se acusa con «Recibido» |
| La reconexión | Modo avión unos segundos con el corte abierto; mientras, otra orden desde fuera (abajo); quitar el modo avión | «Sin conexión · reintentando» y, al volver, la orden pendiente llega una sola vez |
| `SyncBufferedEvents` (lo atrasado) | En modo avión, iniciar y completar una tarea del turno dentro del corte | «N sin enviar»; al volver la red sube en orden y la tarea queda completada en mantenimiento |
| `WatchPossessionBoard` (el tablero) | En «Responsable del corte», con otro dispositivo en el corte: escribir su KP, cortarle la red | El equipo pasa de conectado a desconectado, con su KP, y en cada desalojo quién falta por acusarlo |

Con un solo móvil, las órdenes que tienen que salir mientras él está sin red se mandan desde tu máquina con
`grpcurl` contra `localhost:9094`: `docs/grpc/field-api.md` de `mto-field` trae cómo sacar el token y cada llamada
(`IssueCommand`, `WatchPossessionBoard`...). Con dos dispositivos (el móvil y el emulador, por ejemplo) es más
cómodo: uno de responsable y otro con un usuario de la dotación del turno.

Si no conecta: Logcat filtrado por `com.alejandro.mtomobile`, y los logs del contenedor de `mto-field`.

### Configuración

La configuración del entorno son propiedades de Gradle (en la línea de comandos o en `~/.gradle/gradle.properties`):

| Propiedad | Por defecto | Qué es |
|---|---|---|
| `mto.issuerUri` | `http://auth.mto.local:8082/realms/mto` | El realm de Keycloak |
| `mto.apiBaseUrl` | `http://10.0.2.2:8090` | `mto-gateway` (desde el emulador, `10.0.2.2` es tu máquina) |
| `mto.fieldHost` | `10.0.2.2` | `mto-field`: es gRPC y no va por el gateway |
| `mto.fieldPort` | `9094` | su puerto gRPC |
| `mto.fieldTls` | `false` | `true` donde `mto-field` corre con el perfil `grpc-tls` |
| `mto.clientId` | `mto-mobile` | El cliente OIDC del realm |
| `mto.mapTilesUrl` | *(vacío)* | Las teselas del fondo del mapa: una URL XYZ de un solo host con `{z}`, `{x}` e `{y}` (`https://tile.openstreetmap.org/{z}/{x}/{y}.png`). Vacío: fondo liso, y el mapa no pide nada fuera |
| `mto.mapTilesAttribution` | *(vacío)* | La atribución de esas teselas (`© OpenStreetMap contributors`), siempre a la vista |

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
