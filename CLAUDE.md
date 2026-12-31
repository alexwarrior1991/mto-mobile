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

- `:core:database` — Room: las fotos de lo que da `mto-production` (`Entities.kt`), sus DAO, `MtoDatabase` y
  `LocalDataOwner` (de quién son los datos). El esquema de cada versión se versiona en `schemas/`.
- `:feature:production` — `remote/` (Retrofit: `ProductionApi`, `ConfigurationApi` y sus DTO), `data/`
  (`ProductionSynchronizer`, `ProductionRepository`, `ProductionSyncWorker` y su planificador), `model/` (lo
  que pintan las pantallas) y `ui/` (la lista de partes y la ficha de uno).
- `:core:fieldproto` — el contrato gRPC de `mto-field` generado para Android (mensajes «lite» y stubs de
  corrutinas). Un módulo de JVM a propósito: el plugin de protobuf genera sin depender del de Android.
  `field_service.proto` es una **copia** del de `mto-field`: un cambio allí se trae aquí. gRPC Kotlin va en la
  1.4.x porque la 1.5 exige Java 17 y los módulos compilan para 11.
- `:feature:field` — el corte en vivo: `data/FieldLink` (el canal del equipo), `data/FieldSupervisor` (lo del
  responsable: abrir, cerrar, ordenar y el tablero), `data/FieldAndroid.kt` (el servicio en primer plano, los avisos
  y el módulo de Hilt) y `ui/` (su pantalla). Sus tablas, en `core/database/FieldStore.kt`; el puente con la cola
  de mantenimiento, que es de otro módulo, en `core/database/TaskEvents.kt`.
- `:feature:inbox` — la bandeja de avisos de `mto-notification` (`Inbox.kt`: la API, la sincronización, el aviso
  del sistema y su planificador; `InboxScreen.kt`). Su tabla, en `core/database/InboxStore.kt`.
- `:feature:infrastructure` — la consulta de los maestros de `mto-configuration` (`Infrastructure.kt`: la API, la
  sincronización, el repositorio y su planificador; `InfraModels.kt`, lo que se lee de cada maestro; `InfraGeometry.kt`,
  las cuentas puras de los dos dibujos; `InfraDrawings.kt`, los dibujos; `InfraViewModels.kt` e `InfraScreens.kt`),
  y el mapa cartográfico (`InfraGeoMap.kt`, sus cuentas puras: el modelo, la proyección y las teselas;
  `InfraGeoMapData.kt`, la API, el repositorio, el cargador de teselas y el ViewModel; `InfraGeoMapScreen.kt`, el
  dibujo). Sus tablas, en `core/database/InfraStore.kt`.
- `:feature:maintenance` — lo mismo para `mto-maintenance`: `remote/` (`MaintenanceApi` y sus DTO), `data/`
  (`MaintenanceSynchronizer`, `MaintenanceOutbox`, `MaintenanceRepository`, sus dos `Worker` y su planificador),
  `model/` y `ui/` (turnos, un turno, una tarea). No depende de producción; lo que comparten (`MtoTopBar`,
  `MtoChoice`…, el `Decimal` y la `PageDto` de un servicio) vive en `:core:designsystem` y `:core:network`.

`:app` lleva además `SessionDataCoordinator`, que ata los datos del dispositivo a la sesión. Cada fase
añade su `:feature:<módulo>`.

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
- **Las pantallas leen de la base del dispositivo, nunca de la red.** Un repositorio expone `Flow` de Room;
  la red solo escribe en la base (`ProductionSynchronizer`), y la pantalla se repinta sola. Con cobertura o
  sin ella se ve lo mismo, y se dice de cuándo es.
- **Una pasada de sincronización a la vez** (`Mutex`), lo independiente a la vez (`async`) y el detalle de
  los partes de cuatro en cuatro (`Semaphore`). Cada cosa se guarda en su transacción, entera o nada. Sin
  respuesta no es un error que enseñar: lo guardado sigue valiendo (`SyncOutcome.Offline`).
- **El ámbito de lo que se trae es el del servicio** (`ProductionScope` de `mto-production`): quien figura
  en algún equipo, lo de sus equipos; quien no figura en ninguno, lo de todos.
- **Solo se pide el detalle de un parte que cambió**: la lista trae su `version`, y `detailVersion` dice
  con cuál se guardó el detalle.
- **Lo guardado son fotos, no un modelo**: los enumerados van como la cadena leída (uno nuevo en el servicio
  no rompe nada; en pantalla es `UNKNOWN` y no abre nada), los DTO son un subconjunto con valores por
  defecto, y lo que no se sabe nombrar se dice por su id (`#7`).
- **Un decimal no pasa por coma flotante**: se lee del literal del JSON (`DecimalSerializer`), es
  `BigDecimal` en memoria y texto en la base. Una cantidad es `numeric(19,6)` y un `Double` guarda 15 cifras.
- **Los datos del dispositivo son de una persona** (`LocalDataOwner`): salir los borra, y si entra otra,
  también. Una sesión caducada no borra nada: la persona no ha salido.
- **Un cambio de esquema es una versión nueva de la base con su migración**, y su JSON en `schemas/`. La 1 solo
  guardaba copias del servicio y se tira al pasar a la 2 (`fallbackToDestructiveMigrationFrom(1)`); desde la 2 hay
  trabajo sin sincronizar, y una migración destructiva lo perdería: la 3 es una `AutoMigration` (solo añade), y
  `DatabaseLayerTest` abre con la versión de ahora una base de la 2 con un parte local y su cola.
- **Lo que se escribe se guarda primero en el dispositivo y después sale** (`ProductionOutbox`). Cada acción cambia
  lo que se ve y apunta una operación en `pending_operation`, las dos cosas en una transacción de Room: la pantalla
  responde igual con cobertura que sin ella, y nada se pierde si la aplicación se cierra.
  - **Un parte tiene dos ids**: `id`, el del dispositivo, que no cambia nunca y es el que usan las pantallas y las
    demás tablas, y `serverId`, el de `mto-production` (`null` mientras solo exista aquí). La lista del servicio
    reconoce un parte por su `serverId`.
  - **La cola sale en su orden dentro de cada parte**, una pasada a la vez (`Mutex`), y lo que no se puede repetir
    sin duplicar (crear un parte, registrar avance) lleva su `Idempotency-Key`, que nace con la operación y es la
    misma en cada intento. Una escritura nueva de ese tipo la lleva también, en la app y en el servicio.
  - **Sin respuesta, la operación se queda y la pasada para** (`ApiException.Unreachable`, `Unanswered`,
    `Unavailable`, 429). **Un no del servicio no se pierde ni se reintenta solo**: queda `REJECTED` con su código y
    su motivo, y la persona la descarta o la reintenta. Lo demás del parte sigue; un parte con algo rechazado no se
    envía, y uno que el servicio no dejó crear no manda nada más.
  - **«Ya está hecho» no es un rechazo**: quitar una línea que no existe (404), o enviar un parte que ya no es un
    borrador (409, comprobado leyéndolo), es la respuesta perdida de un intento anterior.
  - **Una lista entera sustituye a la anterior** (quién trabajó, los vehículos: un `PUT` que se puede repetir, sin
    clave): si hay una de la misma clase esperando, viaja solo la última (`coalesce`).
  - **El material se apunta con el catálogo de `mto-stock` que hay en el dispositivo** (`stock_material`,
    `stock_warehouse`, que la sincronización trae solo con `stock-read`; sin él no se ofrece). Sale del almacén al
    enviar el parte, en el servicio. Solo se quita una línea que seguro no salió (pendiente o rechazada).
  - **Lo que nunca salió se deshace sin viajar**: quitar una línea pendiente la saca de su operación, y las notas de
    un parte aún sin crear nacen con él. Pero **una operación en el aire no se toca** (`inFlight`, que se fija y se
    lee dentro de una transacción de escritura): quien la quiere cambiar apunta otra, o se le dice que espere.
  - **Primero sube, después baja**, y la sincronización no pisa ni borra un parte con algo en la cola
    (`replaceSummaries(keep)`). Con la cola de un parte vacía, lo pintado de memoria se sustituye por lo que guardó
    el servicio; descartar un cambio marca el parte para volver a traerlo (`markStale`).
  - **Tras cada cambio se pide una subida** (`PushRequester` → `ProductionPushWorker`, WorkManager con red y
    `APPEND_OR_REPLACE`: detrás de la que esté corriendo). Los tests ponen el suyo.
  - **Cerrar sesión con algo en la cola se pregunta antes** (borra lo del dispositivo). Una sesión caducada no borra
    nada.
- **Aprobar y rechazar pasan por la misma cola** y piden `production-supervise` **y** `production-write`, como en
  el servicio. Solo se revisa un parte enviado que el servicio ya tiene y sin nada a medias en el dispositivo
  (`reviewable`). El dispositivo lo enseña ya aprobado, o en borrador con su motivo; si la respuesta se perdió, el
  409 del reintento es «ya está hecho» solo si el parte quedó como se pidió (aprobado; o rechazado con ese mismo
  motivo). Descartar una revisión que el servicio no aceptó devuelve el parte a enviado y lo vuelve a traer.
- **Lo puesto a mano se dice** (`CellState.MANUAL`): en la tira de una vía, una celda hecha que trae su `markingId`
  se puso a mano en la web («Marcar avance»), sin parte; cuenta como hecha y lleva su punto, y los metros de un cantón
  dicen cuántos son a mano (`manual`). Marcar a mano no se hace desde el móvil.
- **El avance no se calcula aquí: se pinta lo que da el servicio** (`track_progress`, el resumen de cada vía, y
  `track_strip`, la tira de una vía, guardada como JSON con cuándo se trajo). La tira pesa: quien figura en algún
  equipo se lleva la de sus vías al sincronizar; quien lo ve todo trae el resumen de todas y la tira de la vía que
  abre (`refreshStrip`). Sin cobertura se ve la guardada, y la pantalla dice de cuándo es. Un estado de celda que no
  se conoce se pinta como pendiente; una fila de la tira se dibuja en un solo `Canvas`, no una casilla por elemento.
- **Mantenimiento tiene su propia cola** (`maintenance_operation`, `MaintenanceOutbox`), con las reglas de la de
  producción (primero en el dispositivo, en orden, una pasada a la vez, sin respuesta se queda, un no queda a la
  vista, primero sube y después baja, un turno con algo en la cola no se pisa) y una diferencia: **ni iniciar ni
  completar una tarea son idempotentes en `mto-maintenance`, y no llevan clave**. Un reintento tras una respuesta
  perdida es un 409 `TRN-001`, y se reconcilia **leyendo la tarea**: iniciada o ya completada (para un inicio),
  completada (para completar), era la respuesta perdida; cualquier otro estado es un rechazo de verdad. Es lo que
  hace `mto-field` con las mismas dos llamadas. Un punto del checklist viaja como merge-patch sin versión (lo
  vacío, a `null`; el número, como literal): varias ediciones del mismo punto son una operación.
- **Un alta de mantenimiento no se repite a ciegas.** Un defecto y una inspección no llevan clave en
  `mto-maintenance`. La operación que salió y se quedó sin respuesta queda en duda (`inDoubt`), y antes de
  repetirla se busca lo que el servicio ya creó: el defecto de ese activo detectado en ese instante (la hora la
  pone el dispositivo y viaja en `detectedAt`) con esa descripción; la inspección de ese activo, ese día, ese
  turno, ese resultado y esa descripción, que no sea ya de otro registro local. Una inspección sale en una sola
  operación: el alta y, detrás, cada punto contestado por su **código** (los puntos son los que el servicio copia
  de la plantilla activa; los del dispositivo, `maintenance_template_item`, son solo para contestar sin
  cobertura); su id se apunta en la operación en cuanto se tiene, para que un reintento siga por los puntos.
  Iniciar y cerrar un turno se reconcilian como una tarea: el 409 de un reintento, leyendo el turno.
- **El catálogo del almacén es uno** (`stock_material`, `stock_warehouse`, `StockApi` en `:core:network`): lo
  trae producción a quien la lee y mantenimiento a quien no. El material de una tarea viaja al completarla.
- **El corte en vivo es un stream para toda la noche** (`FieldLink`, el `TeamChannel` de `mto-field`, directo a su
  puerto gRPC: no va por el gateway).
  - Lo que el dispositivo dice (un acuse, «fuera de vía») **se guarda antes de mandarse**, con su secuencia, que
    nunca retrocede (`field_device.nextSequence`, que el `Welcome` sube si el servicio va por delante). Lo que el
    servicio no ha confirmado se vuelve a mandar al reanudar; él descarta lo repetido.
  - Cada orden se guarda **con la marca `lastCommandSequence` en la misma transacción**, y el `Join` de una
    reanudación la lleva: ninguna orden se pierde ni se repite. Un `EventResult` también toma número.
  - Un corte de red se reintenta solo, con espera creciente; un corte que aún no está abierto, también. Paran el
    enlace que el corte se cierre (el stream acaba sin error) y un no del servicio (`TEAM_NOT_ALLOWED`,
    `DEVICE_NOT_YOURS`, `SUPERSEDED`). `UNAUTHENTICATED` es pedir otro token y volver a entrar.
  - El motivo de un cierre viaja en los detalles binarios del estado (`google.rpc.ErrorInfo`), que con los
    mensajes «lite» no se desempaquetan: `FieldLink.reasonOf` lo busca por su nombre. Un motivo nuevo se añade ahí.
  - El id del dispositivo se crea aquí y se borra con los datos de la persona: otro usuario es otro dispositivo
    para `mto-field`, que ata cada uno a quien entró primero con él.
  - Mientras se está en un corte vive `FieldLiveService` (primer plano, uso especial), que solo mantiene el
    proceso; el trabajo es del enlace. Salir de la sesión sale del corte.
  - **El dispositivo dice en qué vehículo del turno va y en qué vía está** (`FieldLink.travelIn`,
    `field_session.vehicleId`/`trackId`): el vehículo viaja en el `Join` (cambiarlo es volver a entrar) y la vía en
    cada latido (0 es «la única del turno»). Con eso `mto-field` publica su kp como la posición del vehículo. Un
    vehículo que no es del turno lo dice el servicio con un `EventResult` de secuencia 0 (`VEHICLE_NOT_IN_SHIFT`):
    se deja de mandar y se dice (`vehicleRefused`).
  - **Un corte cerrado se olvida** (`forgetPossession`): el siguiente del mismo turno es otro, y sus órdenes se
    numeran desde el principio.
- **Una tarea se dice a `mto-maintenance` por un solo camino** (`TaskEvents.kt`): su API, o el canal del corte.
  - La cola de mantenimiento **ofrece** al canal cada inicio y cada completado (`TaskEventChannel.offer`), y el
    canal se lo queda solo con el dispositivo dentro del corte de ese turno (sesión activa y corte conocido). Lo que
    el canal no sabe llevar (un completado con material o con texto de defectos; el checklist) va por la API.
  - Lo que se queda el canal se guarda como un evento más, con su secuencia, y la misma operación ofrecida dos
    veces viaja una (`field_event.operationId`, único). La tarea no se relee del servicio hasta que el canal dice
    cómo fue (`applied`).
  - **Lo que el canal no lleva vuelve a la cola de mantenimiento, en la misma transacción**
    (`TaskEventOutcomes.returned`): un no del servicio, rechazado y a la vista con su código, como cualquier otro;
    y lo que quedó sin llevar al cerrarse el corte, pararse el enlace o salir la persona, pendiente, que sale por
    la API. Si aun así algo llegara por los dos caminos no se duplica: los dos leen la tarea ante un 409.
  - **Lo atrasado con tareas sube por `SyncBufferedEvents`**, con su `Join` delante y en orden, antes de seguir en
    vivo; si acaba sin error, el servicio lo tiene todo. `BACKLOG_PENDING` en vivo no es un no: la tarea sigue por
    subir, el stream se reabre y desde entonces las tareas van por la subida (`gapped`), que admite el hueco.
- **Lo del responsable del corte** (`FieldSupervisor`, con `field-supervise`; el tablero, también con `field-watch`).
  - **Una orden se guarda antes de mandarse** (`field_outgoing`), y su clave es su clave de idempotencia, la misma
    en cada intento. Se reintenta sola, en su orden, pero **solo durante `FieldTimings.orderTtl`** (dos minutos):
    pasado ese plazo queda rechazada a la vista (`EXPIRED`) y no sale. Un desalojo emitido una hora tarde es otra
    decisión, y la toma una persona.
  - **Abrir y cerrar no se guardan**: son de quien está delante y con cobertura. «Ya no está abierto» al cerrar es
    estar cerrado (la respuesta perdida de un intento anterior); con equipos en la vía el servicio dice cuáles
    (`POSSESSION_NOT_ALL_CLEAR`) y solo se cierra a la fuerza con su motivo.
  - **El tablero no se guarda en la base**: es un `Flow` que vive mientras la pantalla lo mira (la excepción a
    «las pantallas leen de la base»: es lo que hay ahora, y viejo no vale). Sin conexión se enseña el último con
    su hora; se acaba cuando el corte se cierra o sin permiso.
  - El dispositivo conoce el corte de un turno (`field_session.possessionId`) cuando lo abre o cuando entra en su
    canal (`Welcome`): `mto-field` no tiene cómo preguntarlo.
- **Los avisos se preguntan, no se empujan** (`InboxSynchronizer`): no hay push. La bandeja se trae al entrar, al
  abrirla y cada 15 minutos con red (el mínimo de WorkManager), y lo nuevo sin leer sale como aviso del sistema
  **una vez** (`inbox_item.notified`, que solo sabe el dispositivo; la primera vez no suena nada de lo que ya
  había). Leer es local al momento y se le dice al servicio después (`pendingRead`); su 404 es que ya no es de la
  persona. Lo urgente de un corte no va por aquí: va por el canal en vivo.
- **La firma y la versión de publicación llegan de fuera** (`mto.keystoreFile`…, `mto.versionCode`,
  `mto.versionName`): el almacén de claves nunca va al repositorio. Una dependencia que use reflexión añade su
  regla a `app/proguard-rules.pro`; el CI compila la variante de publicación para que R8 no se rompa en silencio.
- **En mantenimiento solo se ofrece lo que el dispositivo sabe que cabe**: iniciar, una tarea pendiente; completar,
  una abierta con lo que exige medida ya contestado; las dos, con su turno en curso; iniciar el turno, uno
  planificado con su jefe y dos linemen; una inspección, en un turno en curso o cerrado y nunca correcta con un
  punto en defecto. Lo demás (la orden en curso,
  el corte del turno, el equipo que exige un tipo de tarea, el ámbito por EP) lo dice el servicio, y vuelve como
  un rechazo con su código (`TRN-001`, `SHF-001`, `SCP-403`).
- **Las reglas del servicio se copian solo para no ofrecer lo que va a rechazar** (`ProgressRules`: qué elemento
  admite una actividad, `WorkElement.admits`; dónde se ancla la catenaria; a qué tramos aplica una actividad de
  tendido; un parte por equipo, fecha y turno), porque sin cobertura no se le puede preguntar. Decide el servicio:
  una regla nueva allí se copia aquí, y lo que aun así no valga vuelve rechazado con su motivo.
- **La infraestructura es de consulta, y se baja lo que se pide** (`InfrastructureSynchronizer`, con
  `config-read`). Va en dos partes, porque la obra entera no cabe en una espera ni en la memoria de un móvil:
  - **Lo de siempre** (`sync`): paquetes, estaciones y vías. Son pocos y se guardan en cuanto llegan: con ellos ya
    se navega. Se traen al entrar, cada 12 horas con red y con «Actualizar».
  - **Lo de cada paquete** (`download`): sus perfiles, seccionadores, aisladores y accesos, filtrados **en el
    servicio** por `executionPackageId`. Solo los paquetes que la persona pide (desde el paquete, una vía o una
    estación suyas); `sync` vuelve a traer los ya descargados, y «Quitar del dispositivo» se lleva lo suyo.
  - **Cada página se guarda según llega** (`dao.upsert`), de cuatro en cuatro (`Semaphore`) y los perfiles de 100
    en 100: en memoria solo están las páginas en vuelo, y la pantalla dice por dónde va (`InfraProgress`). Antes
    se guardaba todo al final: tardaba minutos sin enseñar nada y el proceso se quedaba sin memoria. Un paquete
    solo cuenta como descargado (`sync_state` `infrastructure:package:<id>`) cuando ha llegado entero, y entonces
    lo suyo que el servicio ya no dio se va (`dropUnseen`). Todo lo de un paquete se guarda a su nombre
    (`packageId`), también un perfil, que no dice el suyo.
  - **Sin respuesta se dice** (`NO_ANSWER` en el estado): lo guardado sigue valiendo, pero la persona pidió algo y
    no se queda esperando en silencio.

  Cada fila de `infra_item` lleva lo que
  pide una lista (nombre, detalle, vía, estación, paquete, KP, orden) y el JSON del maestro tal como llegó, que es
  de donde sale su ficha: una clave nueva del servicio no cambia el esquema. Un seccionador en un poste se guarda
  con la vía y el KP de su poste. No hay cola de salida: aquí no se escribe nada.
  - **Los dos dibujos son los de la web, y sus cuentas son puras** (`InfraGeometry.kt`, sin Android): la sección de
    un perfil es `profileDrawing.js` de mto-frontend (a escala, las unidades del maestro, lo que falta a trazos y
    sin cota, lo que se sale en su tope) y el esquema de una vía sigue las reglas de `schematicLayout.js` (un KP va
    a su vano; un tramo de más de 1.000 m entre postes no es un vano; a más de 500 m de los extremos no es de la
    vía). Un cambio allí se trae aquí. La estación de cada poste se calcula en el dispositivo, de lo primero a lo
    último de lo suyo en la vía (seccionadores, aisladores y accesos), porque `stationZones` solo lo da el esquema
    del servicio y sin cobertura no se le puede pedir.
  - **Qué sujeta la catenaria decide qué se dibuja en la sección** (`supportStructure`, `SupportStructure`, las
    reglas de `supportStructure` de mto-frontend): lo dice el tipo de soporte (`supportType.code`) y, si no, el de
    poste. Un poste con su macizo; un pendolón colgado del dintel de un pórtico (`S1`, `S2`, `S3`, `C-272`…,
    `SF-2PR`, `Beam Support`, `CANOPY`) o de la bóveda de un túnel (`S1T`, `S2T`, `S3T`); un soporte en un muro
    (`S-1T-W/H/R/L`, o sin código y con la base por encima del carril); y la catenaria rígida (`OCR SUPPORT`, o todas
    sus ménsulas de tipo `OCR`), que no lleva poste, ménsula ni sustentador: de la bóveda cuelgan las varillas, el
    travesaño, el aislador y el carril conductor con el hilo en su boca (`SectionArm.rigid`), y sus cotas son solo la
    altura de cada hilo y su descentramiento. El título y la nota de la ficha son los de su estructura. Un código
    nuevo de soporte se añade a `structureOfCode`, aquí y en las dos webs.
  - **El esquema es una casilla por poste en una lista perezosa** (`TrackSchematicRow`): una vía tiene cientos de
    postes y solo se dibujan los que se ven. Un KP se dice en km+m (`formatKp`) y un número, como lo dio el
    servicio (`NumberText`), sin pasar por coma flotante.
  - **Las pantallas se adaptan al ancho**: las listas son rejillas (`GridCells.Adaptive`) y la ficha de un perfil
    pone el dibujo junto a los datos desde 840 dp. Se usa en teléfonos y en tabletas.
- **El mapa cartográfico dibuja lo que da el servicio, y aquí solo se pinta** («Mapa», en Infraestructura, con
  `config-read`; el port de `geoMapModel.js` de mto-frontend, que es la referencia: un cambio allí se trae a
  `InfraGeoMap.kt`).
  - `GET /api/configuration/tracks/map` (`GeoMapApi`) da, de la selección, cada vía con sus postes situados en su
    orden físico, sus totales y los accesos a vía con coordenadas. La selección es «Paquete» (vacío, toda la obra) y
    «Vías» (varias; ninguna, todas; viajan como `trackId` repetido); cambiar de paquete olvida las vías.
  - **Nada se calcula aquí**: la línea une cada poste con el anterior solo si el servicio lo dice (`joinsPrevious`),
    y los recuentos («118 de 120 postes», «12 vías · 873 de 2.400 postes situados») son los suyos. Lo único propio es
    pasar de una latitud y una longitud a un píxel (Web Mercator, `GeoViewport`).
  - «Por vía», un color por vía en el orden de la respuesta (`GeoColors.TRACKS`, en ciclo). «Avance» existe solo con
    `production-read`: pide `GET /api/production/tracks/{id}/map` de cada vía con algún poste situado, cuatro a la
    vez como mucho; cada poste toma el estado del de producción con su mismo código (si se repite, el de su KP), y
    cada tramo, el del vano cuyos dos postes son esos códigos. Los colores y los nombres son los del mapa de
    producción de las webs (`STATE_COLORS`, el trazo; `MAP_STATE`). Lo que no casa, o un vano sin cantón, va en gris
    a trazos y el poste hueco, «Sin datos de obra»; mientras llega, gris; la vía que falla se queda en gris y lo dice
    su fila, sin aviso aparte. El porcentaje es el `ratio` del servicio.
  - «Mantenimiento» existe solo con `maintenance-read`: pide `GET /api/maintenance/reports/map` de la selección (sin
    fechas: el servicio pone este año) y lo guarda en `geo_map` con su propia clave. Es el port de
    `geoMapMaintenance.js` de mto-frontend (`MaintenanceIndex`): cada poste se casa por el id de su perfil
    (`sourceEntityId`) y va, con el vano que sale de él, del color de su revisión (los de las webs: revisado, en curso,
    pendiente); los seccionadores y aisladores son cuadrados en su sitio (se ven con los postes) y los defectos de
    cada sitio, un aviso siempre a la vista, del color del más grave de los abiertos, con cuántos son. Dónde va cada
    cosa lo dice el servicio (`position`, sobre los postes de su vía): aquí solo se pasa a coordenadas, entre los dos
    postes que la tienen en medio; lo que no tiene sitio no se pinta. La tarjeta de un poste dice su revisión, cuándo
    le toca y sus defectos. Si no llega, lo dice cada vía en su fila; una vía de la que mantenimiento no dice nada se
    queda «Sin datos de mantenimiento», que no es un fallo.
  - «Cómo llegar», en la tarjeta de un poste, de un acceso o de una marca, abre su punto en la aplicación de mapas del
    teléfono (`directionsUri`, un `geo:`); sin ninguna, se dice en la tarjeta.
  - **«Mi posición» es del teléfono y no sale de él** (`GeoLocator`, el `LocationManager` del sistema, sin servicios
    de terceros): el permiso de ubicación se pide al tocar el botón, nunca al entrar; la posición solo se pregunta
    mientras se ha pedido y alguien mira la pantalla (va en el `StateFlow` de la pantalla, con `WhileSubscribed`), y no
    se guarda ni se manda a ningún servicio. Sin permiso, se dice en el mapa.
  - **La ficha de un poste necesita su paquete en el dispositivo**: si no está descargado, la tarjeta del poste no
    ofrece «Ficha» sino descargar el paquete ahí mismo (la descarga de siempre, con su avance), y nunca abre una ficha
    vacía.
  - **«Guardar fondo» baja las teselas de lo que se ve** (`tilesToSave`: el zoom de la cámara y los tres siguientes,
    600 como mucho, de dos en dos) a ficheros del dispositivo (`filesDir/map-tiles`), que la caché no desaloja y que
    `GeoTileLoader` mira antes que la red: esa zona se ve sin cobertura. Es una descarga acotada a propósito (un
    servidor de teselas no es para bajarse una región); lo guardado de más se va por lo más viejo. Solo existe con
    teselas del entorno.
  - El dibujo es un `Canvas` de Compose, **sin librería de mapas**: cada tramo con su borde blanco debajo; los
    postes, círculos, ocultos por debajo del zoom 14, más grandes desde el 17 y con su código desde el 18 donde no
    pise a otro; uno desactivado, más tenue; los accesos, rombos, con su interruptor; leyenda y escala métrica.
    Tocar un poste dice sus datos y abre su ficha, la de siempre; «Buscar un poste» (`findPoles`, por su código,
    entre los del mapa) lleva el mapa a él, al zoom 18 al menos, y dice lo mismo; tocar una vía de la lista la encuadra; las que no
    tienen ningún poste situado van al final, atenuadas. Sin ningún poste situado no hay mapa sino un aviso.
  - **La pantalla lee de la base del dispositivo, como todas**: lo que responde cada servicio se guarda tal cual
    (`geo_map`, por selección, y `geo_map_progress`, por vía) y la pantalla lee eso, con de cuándo es. Se pide al
    entrar, al cambiar la selección y con «Actualizar»; sin sondeo. Un fallo se dice en su sitio con «Reintentar»
    (un 403, como cualquier otro: con lo que dice el servicio y su referencia) y lo guardado se sigue viendo.
  - **Las teselas del fondo son del entorno, y opcionales** (`mto.mapTilesUrl` y `mto.mapTilesAttribution`,
    `GeoMapConfig`): una URL XYZ `http(s)` de un solo host con `{z}`, `{x}` e `{y}` y ningún otro hueco
    (`tileTemplate`). Sin ella, o con una que no vale, fondo liso y nada se pide fuera. `GeoTileLoader` las baja con
    **su propio cliente HTTP, nunca el de la API** (a ese host no va el token), con caché en disco; la atribución se
    pinta siempre. Todo lo que llega de un servicio se pinta como texto.
- **Todo texto de pantalla es un recurso**, en `values` (inglés) y `values-es`. Un idioma nuevo va también
  a `locales_config.xml` y a `localeFilters`.
- **Solo licencias libres** (Apache-2.0, MIT, BSD, y OFL-1.1 para la fuente).

### Tests

Una clase por capa; se añaden casos, no clases: `AuthLayerTest` (PKCE, los claims, el cliente OIDC contra un
Keycloak simulado con MockWebServer y el gestor de sesión con dobles), `NetworkLayerTest` (la cadena de
interceptores real contra un gateway simulado), `DatabaseLayerTest` (los DAO contra SQLite de verdad, con
Robolectric), `ProductionLayerTest` (producción de punta a punta: Retrofit contra un gateway simulado y la
base de verdad; se comprueba lo que queda en el dispositivo y lo que se pidió; el gateway simulado se cae,
pierde la respuesta de una escritura ya aplicada y rechaza, y así se prueba la cola de salida: una vez, en orden,
con su clave, y lo rechazado con su motivo), `MaintenanceLayerTest` (lo mismo contra un `mto-maintenance`
simulado, que como el de verdad no repite un inicio ni un completado; y lo que el canal del corte se queda y
devuelve), `FieldLayerTest` (el stub de verdad contra
un `mto-field` simulado en proceso: órdenes, acuses, cortes de red, reanudación y cada cierre; el responsable, que
abre, ordena una vez aunque la respuesta se pierda, mira el tablero y cierra; el vehículo y la vía; y las tareas
por el canal, con lo atrasado subido en orden), `InboxLayerTest`
(la bandeja: lo nuevo suena una vez, lo leído sin cobertura sube después), `InfrastructureLayerTest` (la
infraestructura contra un `mto-configuration` simulado: lo de siempre al momento, un paquete cuando se pide y
filtrado por su id, lo que queda en el dispositivo, la búsqueda, una descarga a medias que no borra nada, quitar
un paquete, las cuentas de la sección y del esquema, y el mapa cartográfico: dónde se corta la línea, el cruce
con el avance, las vías sin coordenadas, la proyección, las teselas y su repositorio), `InfrastructureScreensTest` (la excepción
planeada: sus pantallas compuestas y pintadas de verdad con Robolectric a tamaño de teléfono y de tableta; con
`MTO_SCREENSHOTS=<carpeta>` deja una imagen de cada una) y `ViewLayerTest` (lo que
deciden los ViewModel). Todo corre en JVM; las corrutinas, con `runTest` y su planificador. Lo que necesita un dispositivo (el Keystore, la
Custom Tab) queda detrás de una interfaz con su doble.
