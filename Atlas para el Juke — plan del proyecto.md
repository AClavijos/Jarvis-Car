# Atlas para el Juke — plan del proyecto

Nov 30, 2026 · @Arnau

## Qué es

Atlas es una app propia para Android Auto en el Pixel 9a que funciona en paralelo al asistente Gemini del Nissan Juke. El botón del volante y "Hey Google" siguen siendo de Gemini; Atlas tiene su propio icono en la pantalla del coche, su personalidad y su memoria.

- **Cerebro:** Claude Haiku 5.5 por API, intercambiable por otro modelo.
- **Centro de mando:** el NAS de casa.
- **Coste previsto:** céntimos al mes.
- **Coche:** Nissan Juke, probablemente de 2021, es decir, segunda generación (F16). En España casi todos llevan el motor 1.0 DIG-T de gasolina, con cambio manual o automático de doble embrague (DCT), no CVT. Confirmar año y motor con el permiso de circulación o con el bastidor que lee Car Scanner.

## Arquitectura

&#91;embedded content: arquitectura · 4 piezas + 2 extras por fases\]

El móvil solo escucha y habla; el NAS guarda la memoria, decide qué hacer y llama a Claude. Las líneas discontinuas son las fases 2 y 3.

## Cómo se activa

Al principio se abre con el botón del volante diciendo "abre Atlas"; más adelante, con "Hey Atlas".

1. **Ahora:** pulsar el botón de voz del volante y decir "abre Atlas", o tocar su icono en Android Auto.
2. **Más adelante:** "Hey Atlas" detectado en el propio móvil (openWakeWord), activo solo cuando el móvil está conectado al coche.

Reasignar el botón del volante a Atlas no es posible con Android Auto conectado.

## Fases

Tres fases: primero que hable y recuerde, luego música y navegación, y por último los datos del coche.

| Fase | Qué incluye | Qué hace falta |
| --- | --- | --- |
| 1 | Charla con personalidad; memoria y recordatorios | Clave de API de Claude, NAS con Docker, Tailscale |
| 2 | Spotify (canciones, playlists y artistas concretos; pausa y siguiente), Waze ("llévame a…"), y mensajes: leer notificaciones (WhatsApp, Discord…) y responder por texto con confirmación | Spotify Premium (ya lo tienes) y app en developer.spotify.com (hecho), permiso de acceso a notificaciones en el móvil |
| 3 | OBD-II: leer y explicar la luz de motor, temperatura, revoluciones, tensión de batería | Lector Vgate iCar Pro BLE 4.0 (unos 30 €); más adelante, uno propio con ESP32 (ver «Lector OBD») |
| Extra | Frenada automática y otros módulos propios de Nissan | Códigos propios de Nissan; probar antes con Car Scanner qué módulos lee el Juke |

## Fase 1: qué hay que programar

Dos piezas: la app del móvil hace de oído y boca, y el servidor del NAS hace de cabeza.

**App Android (Kotlin + Car App Library)**: código en `app-android/`, compila y funciona en el DHU

- [x] Proyecto con un CarAppService y una pantalla simple con botón de micrófono
- [x] Grabar del micro del coche con CarAudioRecord (permiso RECORD\_AUDIO)
- [x] Pasar la voz a texto con el reconocimiento del propio Android
- [x] Enviar el texto al servidor y recibir la respuesta
- [x] Leer la respuesta en voz alta con el TextToSpeech de Android por los altavoces del coche
- [x] Compilar en Android Studio y corregir errores (faltaba la dependencia `app-projected`, necesaria para CarAudioRecord en Android Auto)
- [x] Probar en el PC con el DHU: saluda, escucha, responde y usa herramientas
- [x] Icono propio (propuesta A, "Anillo") como icono adaptativo con versión monocroma
- [x] Pantalla nueva (propuesta B): plantilla de mensaje con un icono grande por estado y botones Hablar/Listo y Parar
- [ ] Probar la pantalla nueva en el DHU (sobre todo que Android Auto no se queje de demasiados cambios de pantalla)
- [ ] Voz de Google Cloud (Chirp 3 HD) en vez de la del móvil: ver «Voz de Atlas»
- [x] Probar en el Juke (1 de diciembre de 2026): saluda, entiende, contesta y abre Waze. Instalada con UnknownAuto (ver «Instalar en el Pixel para el coche»)

**Servidor (Python + FastAPI)**: código en `servidor/`, funcionando en el PC y probado con la API real

- [x] Servicio con rutas `/sesion` (abre conversación y saluda), `/mensaje` y `/salud`
- [x] Llamada a Claude Haiku 5.5 con la personalidad de Atlas
- [x] Modelo intercambiable en `servidor/config.toml`
- [x] Memoria en SQLite: datos, recordatorios y resumen de cada conversación
- [x] Herramientas: guardar, listar y completar recordatorios; guardar y olvidar datos; buscar en la memoria
- [x] Caché de las instrucciones y del historial de cada conversación
- [x] Clave de API en `servidor/.env` como `ATLAS_API_KEY`, fuera de GitHub
- [x] Cliente de terminal (`servidor/chat.py`) para probar sin el coche
- [ ] Meterlo en Docker y llevarlo al NAS

En la fase 1 los recordatorios solo salen cuando preguntas; que te avise él solo, sin preguntar, queda para más adelante.

## Personalidad de Atlas (decidida)

- Colega cercano, en castellano y de tú; no te llama de ninguna forma ("señor", "jefe" o tu nombre).
- Alguna broma suelta, sin que estorbe; opina con sinceridad cuando se lo pides.
- Longitud según la pregunta; nada de listas, símbolos ni emojis, porque todo se oye.
- Usa lo que recuerda de ti cuando viene a cuento.
- Al abrir: saluda y se pone a escuchar. Después de cada respuesta espera a que pulses Hablar.

Las instrucciones están en `servidor/atlas/personalidad.py`.

## Cómo seguir en otro PC

**1. Traer el código**

```
git clone <url-del-repo-privado>
```

**2. Servidor**

Necesita Python 3.11 o superior. Desde la carpeta `servidor/`:

```
python -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt     (Windows)
.venv/bin/python -m pip install -r requirements.txt         (Linux/Mac)
```

Copia `.env.example` como `.env` y pon la clave en `ATLAS_API_KEY`. El `.env` no está en GitHub, así que hay que crearlo en cada PC.

Para probar solo en el PC (en Git Bash, `.venv/Scripts/python.exe`):

```
.venv\Scripts\python -m uvicorn atlas.main:app --port 8000
.venv\Scripts\python chat.py           (en otra terminal)
```

Para que llegue el móvil hay que escuchar en todas las interfaces:

```
.venv\Scripts\python -m uvicorn atlas.main:app --host 0.0.0.0 --port 8000
```

La memoria (`servidor/datos/atlas.db`) tampoco está en GitHub: en un PC nuevo, Atlas empieza sin recuerdos.

**3. Tailscale**

- Instalarlo en el PC del servidor y en el Pixel, con la misma cuenta.
- Apuntar el nombre del PC en Tailscale (o su IP `100.x.y.z`).
- Si Windows pregunta por el firewall al arrancar el servidor, permitir el acceso. Si el móvil no llega, abrir el puerto 8000 para Python en el Firewall de Windows.
- Comprobarlo abriendo `http://<nombre-del-pc>:8000/salud` en el navegador del Pixel.

**4. App Android**

1. Instalar Android Studio (la versión estable más reciente).
2. Abrir la carpeta `app-android/` con Open, no con New project.
3. En `app-android/gradle.properties`, `atlas.servidor` apunta al PC de sobremesa por Tailscale (`http://desktop-o92ukmo:8000`). Si el servidor corre en otra máquina (otro PC, el NAS), cambiarlo por su nombre en Tailscale.
4. Dejar que sincronice Gradle y compilar. Desde la terminal también se puede: `gradlew installDebug` con `JAVA_HOME` apuntando al Java de Android Studio (`C:\Program Files\Android\Android Studio\jbr`).
5. Instalar en el Pixel por USB. La app no tiene pantalla en el móvil, así que en la configuración de ejecución hay que poner Launch: Nothing.
6. Probar primero en el PC con el Desktop Head Unit (DHU) de Android Studio, que simula la pantalla del coche, y luego en el Juke con el modo desarrollador de Android Auto y Fuentes desconocidas activado.

**Versiones elegidas (noviembre 2026):** AGP 9.5.3, Gradle 9.9.3, Car App Library 1.7.0, compileSdk 37, targetSdk 36, minSdk 33 (Android 13). AGP 9 compila Kotlin por su cuenta, así que no se aplica el plugin `org.jetbrains.kotlin.android`. Si Android Studio propone actualizar versiones, se puede aceptar.

**Probar con el DHU (pantalla del coche en el PC)**

1. En el móvil, en los ajustes de Android Auto (en inglés si el móvil está en inglés): activar el modo desarrollador tocando 10 veces en la versión, luego menú ⋮ → *Developer settings* → *Unknown sources*, y menú ⋮ → *Start head unit server*.
2. Móvil conectado por USB con depuración USB aceptada. Si Windows solo lo ve por Bluetooth, es el cable o el puerto.
3. En el PC: `adb forward tcp:5277 tcp:5277` y abrir `%LOCALAPPDATA%\Android\Sdk\extras\google\auto\desktop-head-unit.exe` en su propia ventana (si se lanza sin consola, se cierra al momento).
4. El micro del PC hace de micro del coche; el permiso de micrófono se acepta en el móvil.

**Puntos de la app que hay que vigilar en las primeras pruebas**

- **Reconocimiento de voz:** el audio del micro del coche se pasa al reconocimiento de Android por una tubería, una función de Android 13 en modo por segmentos. Si no devuelve texto, es lo primero que hay que revisar (log `AtlasOido`).
- **Fin de la frase:** lo detecta la propia app por el volumen: 1,3 s de silencio después de hablar. Si te corta o tarda en reaccionar, se ajustan las constantes de `DetectorDeSilencio` en `Oido.kt`.
- **Categoría:** la app se declara como categoría IOT para que Android Auto la acepte. Para pruebas con Fuentes desconocidas basta; publicarla en Play sería otro tema.
- **Pantalla:** es siempre la misma plantilla de mensaje con la misma cabecera, para que cada cambio de estado cuente como refresco. Si Android Auto se queja de demasiados cambios de pantalla, volver a la plantilla de panel (la versión anterior de `AtlasScreen.kt`).
- **Al irte a otra app:** Atlas termina la frase que estaba diciendo, pero deja de escuchar.

## Instalar en el Pixel para el coche (UnknownAuto)

En el Juke, Android Auto no enseña la app de coche de Atlas si se instala desde Android Studio, ni con Fuentes desconocidas activado: solo aparecía la parte de música, vacía («No items»). Hace falta que Android crea que viene de Google Play, y eso lo hace UnknownAuto (con Shizuku).

1. En Android Auto: modo desarrollador y **Fuentes desconocidas** activado (sin esto, ni siquiera sale la parte de música).
2. Compilar: Build → Generate App Bundles or APKs → **Generate APKs**. El bueno es `app/build/outputs/apk/debug/app-debug.apk` (unos 11 MB, paquete `dev.atlas.juke`). **No** el de `androidTest` (unos 50 KB, paquete `dev.atlas.juke.test`): ese no tiene pantalla ni icono.
3. Pasar el APK al Pixel. Si la firma cambia (compilado en otro PC), desinstalar antes el Atlas que haya.
4. Shizuku en marcha (depuración inalámbrica → Start; tras reiniciar el móvil hay que volver a darle a Start).
5. UnknownAuto → Load APK… → comprobar que el paquete es `dev.atlas.juke` → Install → Play Protect: Más detalles → Instalar sin analizar → tiene que salir ✔.
6. Abrir Atlas una vez en el móvil y dar los permisos. Para leer mensajes: Ajustes → Aplicaciones → Atlas → ⋮ → **Permitir ajustes restringidos**, y luego Acceso a notificaciones → Atlas.
7. **Cada vez que cambie el código** hay que reinstalar con UnknownAuto: "Run" desde Android Studio quita la marca de Play y el coche deja de verla.
8. **Comprobado el 11 de diciembre de 2026: `adb install -i com.android.vending` NO basta.** Android Auto solo enseñó "Atlas · tarjeta". Hay que usar siempre UnknownAuto.

## Prueba en el Juke y arreglos pendientes

Primera prueba en el coche el 1 de diciembre de 2026: funciona. Revisadas las conversaciones en `servidor/datos/atlas.db`.

- [x] **Herramienta `anadir_parada` (prioridad; sin ñ porque la API de Claude no la admite en nombres de herramienta).** Waze solo admite una parada por ruta, y sus enlaces (`waze.com/ul`) no la aceptan. Probar la orden estándar de navegación de Android Auto (la misma que usa `navegar`, `androidx.car.app.action.NAVIGATE`) añadiendo `intent=add_a_stop`, como hace Gemini con las apps de mapas: por ejemplo `geo:0,0?q=<lugar>&intent=add_a_stop`, y también con coordenadas (`geo:lat,lng?q=lat,lng&intent=add_a_stop`). Probar en el DHU con una ruta ya en marcha: si Waze la añade como parada, perfecto; si cambia el destino, no sirve con Waze. En ese caso, probar con Google Maps y decidir. **Probado con Waze en el DHU (1 de diciembre de 2026):** con una ruta en marcha, una búsqueda por nombre (`geo:0,0?q=Badalona`) hace que Waze pregunte «New drive / Add a stop», y tocando «Add a stop» la parada queda bien. `intent=add_a_stop` no cambia nada (pregunta igual sin él). Con coordenadas (`geo:lat,lng`, `geo:lat,lng?q=lat,lng` o `geo:0,0?q=lat,lng`) cambia el destino sin preguntar. O sea: con Waze, parada con un toque y sin poder saltarlo por orden de otra app. **Google Maps** con `geo:0,0?q=Badalona&intent=add_a_stop` la añade sola, sin preguntar. **Decidido:** seguir con Waze y tocar «Añadir parada»; saltar el toque solo sería posible pulsando el botón con el servicio de accesibilidad (frágil, y no se sabe si llega a la pantalla del coche), descartado por ahora. **Hecho:** herramienta `anadir_parada` en el servidor (Atlas dice «Te la pongo, toca Añadir parada») y en la app (`Accion.Parada`, manda `geo:0,0?q=<lugar>&intent=add_a_stop` por nombre, sin coordenadas). Probado por voz en el DHU ("méteme cualquier gasolinera…"): Atlas dice «toca Añadir parada» y Waze pregunta. Para un tipo de sitio («gasolinera», «cafetería») manda solo el tipo, sin ciudad, para que Waze busque cerca y no en el destino. Si en la misma frase pide destino y parada, la app abre el destino y 4 s después manda la parada (pendiente de probar). Para probar sin hablar hay un gancho solo en la versión de depuración: `adb shell am broadcast -a dev.atlas.juke.PRUEBA_NAVEGAR --es uri "'geo:0,0?q=...'"` (Atlas tiene que haberse abierto antes). Ajustar la personalidad: con Waze, una sola parada, y no puede elegir rutas alternativas (eso sigue siendo a mano).
- [ ] **La primera frase llega mal:** "EPA hola Atlas" se transcribió como "Pepa hola service", y otra vez salió "Fernan acocha". Parece que se pierde el principio. Probar: un pitido o un "dime" justo cuando ya escucha de verdad, idioma fijo `es-ES`, y "Atlas" como palabra preferente en el reconocimiento (`EXTRA_BIASING_STRINGS`, Android 13+). Revisar el log `AtlasOido`.
- [x] **Sesiones vacías (arreglado el 2 de diciembre de 2026):** la conversación se crea con el primer mensaje, no al abrir Atlas. Antes: quedaron sesiones abiertas con 0 turnos (las 12, 13 y 14), de las pruebas en que la app se quedaba tiesa. Crear la sesión con el primer mensaje, o cerrar sola la que quede vacía.
- [x] **La memoria no guarda nada (arreglado el 2 de diciembre de 2026, probado en el servidor):** Atlas guarda solo, sin preguntar ni ofrecerlo, los sitios (con el formato «Sitio «clase»: …»), el coche y su combustible, gustos y personas. Antes: `datos` y `recordatorios` siguen vacías. Atlas ofreció guardar la dirección de la EMT Granollers y no lo hizo; además la llamó "trabajo" y es donde Arnau estudia. Que guarde por su cuenta los datos útiles (sitios habituales) o que pregunte "¿lo guardo?" y lo haga si dice que sí.
- [x] **"La API ha rechazado la petición" (1 de diciembre de 2026):** al pulsar Hablar mientras Atlas pensaba, llegaron dos mensajes a la vez de la misma conversación y se guardaron entrelazados; la API rechaza entonces toda la sesión (los bloques de pensamiento quedan ligados a otro historial). Arreglado en `cerebro.py`: un cerrojo por sesión (se atienden de uno en uno) y, si aun así la API rechaza el historial, se cierra la sesión y se sigue en una nueva.
- [x] **Al ir a Waze, a veces deja de escuchar (error 11 del reconocedor):** al pasar del micro del coche al del móvil, el reconocedor nuevo fallaba nada más empezar y cortaba la conversación. Arreglado en la app: se ignora lo que llega de un reconocedor de un turno anterior, y si falla al cambiar de micro se vuelve a intentar una vez. Pendiente de comprobar.
- [ ] **Parte de música vacía («No items»):** que muestre un elemento "Hablar con Atlas" que arranque la conversación al tocarlo.

## Revisión de las conversaciones del 2 de diciembre de 2026

Revisadas las sesiones 18 a 31 de `servidor/datos/atlas.db` (en el coche). Funciona: `anadir_parada` (Waze pregunta y basta un toque), la memoria ya guarda (gasolina 95, «casa», «clase»), Spotify pone la playlist, los precios de las gasolineras son reales y se leen bien. Coste del día: 85 llamadas a Haiku, unos 1,5 céntimos (el 98 % de la entrada sale de caché). Arreglos, por orden:

- [x] **Cambiar el nombre a Atlas** (hecho el 11 de diciembre de 2026). "Jarvis" se transcribía fatal ("service", "yarris", "yarbis") y Gemini lo confundía: "la aplicación service no está instalada" era Gemini al decirle "abre Jarvis". Cambiado en todo, ver «Cambio de nombre a Atlas». Pendiente: probar "Hey Google, abre Atlas" en el coche.
- [ ] **No decir "hecho" a lo que no puede hacer.** Al pedirle el cambio de nombre contestó «Hecho. Atlas.» sin poder cambiarse nada. Regla en la personalidad: si no tiene una herramienta para hacerlo, decirlo ("eso lo tienes que cambiar en la app") en vez de darlo por hecho.
- [ ] **Gasolineras por marca o nombre.** Pidió "la Repsol de Cardedeu" y Atlas dijo «No veo ninguna Repsol», pero la herramienta solo le pasa las 3 más baratas y una Repsol casi nunca está entre ellas. Añadir a `buscar_gasolinera` un filtro de marca o nombre (por ejemplo `marca: "Repsol"`) y, en el texto que devuelve, dejar claro cuando la lista está recortada, para que no afirme que algo no existe.
- [ ] **"Voy a X pasando por Y" de una vez.** Dijo "tengo que ir a clase pero iré por detrás por el Farma Office" y Atlas navegó solo a la EMT; la parada llegó después y se lió. Cuando la frase trae destino y paso intermedio, llamar a `navegar(X)` y `anadir_parada(Y)` en el mismo turno (la app ya espera 4 s entre las dos; probar que funcione).
- [ ] **Gasolineras "de camino".** Busca alrededor de donde está el móvil, no a lo largo de la ruta: para ir de casa a Badalona ofrecía las de La Garriga, casi en dirección contraria, y decía «no puedo buscar desde Cardedeu». Primer paso: aceptar un origen (un sitio guardado como «casa») además del destino. Paso completo (opcional): calcular la ruta real (por ejemplo con OSRM, gratis) y filtrar por desvío sobre esa ruta.
- [x] **Silenciar los servidores de Discord:** descartado; Arnau lo configura a mano en Discord.
- [ ] **Filtrar avisos de sistema.** La notificación de WhatsApp «Checking for new messages» llega como si fuera un mensaje. Ignorar las notificaciones de sistema (sin remitente, o con título igual al nombre de la app).

## Prueba en el Juke del 2 de diciembre de 2026 y cambios pendientes

Primera prueba con la voz de Google, las respuestas cortas, los sitios guardados y las gasolineras (conversaciones 28 a 34 de `servidor/datos/atlas.db`). Funcionó: guardó solo «clase» (EMT Granollers) y la usó, contestó corto, puso "Canciones que te gustan" en Spotify, abrió rutas y paradas en Waze.

**Cambio de nombre: hecho, ver «Cambio de nombre a Atlas».** "Jarvis" se entendía mal ("service", "yarbis", "Darby", "derbi") y Gemini lo confundía con "service". (En el coche dijo "Hecho. Atlas" sin poder hacerlo: ver punto 7.)

Cambios pendientes:
1. **"Llévame a Cardedeu" fue a casa** (casa está en Cardedeu). Si dice un pueblo, ir al pueblo, no a un sitio guardado de ese pueblo.
2. **"Ir a casa pasando por Cardedeu"**: destino casa y parada Cardedeu a la vez (ya lo hace la app), sin preguntar "¿por dónde?".
3. **"Canciones que me gustan" de Spotify:** la segunda vez puso la playlist "Yo". No es una playlist en la API: tratarla aparte (`/me/tracks`, permiso `user-library-read`), lo que obliga a volver a vincular Spotify una vez con `spotify_login.py`.
4. **Gasolinera concreta:** "el precio de la Repsol de Cardedeu" no lo sabe hacer (solo busca las más baratas). Añadir buscar por marca o por pueblo y decir su precio.
5. **Avisos basura de WhatsApp:** "Checking for new messages" llega como mensaje. Filtrarlo en `OyenteNotificaciones`.
6. **Discord:** Arnau no quiere los avisos de los servidores; dejar solo los mensajes privados.
7. **Confirma cosas que no ha hecho** ("Hecho. Atlas"). Recordarle en la personalidad que solo confirme lo que haya hecho una herramienta.
8. Sin registro del móvil de esta prueba (estaba desconectado del PC): revisar en la próxima si el saludo con el tiempo, la voz de Google y el aviso de "Coche aparcado" funcionaron en el coche, y si el Juke vio la app instalada por cable "como de Play".

## Prueba del 3 de diciembre y lo que pasó el 11 de diciembre

Del 3 (conversaciones 34 a 39): Waze volvió a llevar a casa al pedir "el pabellón de Les Franqueses" (Claude mandó bien el destino: el fallo es la búsqueda por texto de Waze; arreglo: geocodificar en el servidor y mandar coordenadas). "Mis canciones que me gustan" puso playlists públicas con ese nombre. Habló sin que lo llamaran ("no te he llamado, calla"). Artistas raros mal entendidos ("Walls" hubo que deletrearlo): si el resultado no se parece a lo pedido, preguntar antes. Se le enciende una luz del coche: mirarla con el OBD.

El 11: no funcionó porque **el PC se reinició (actualización de Windows) y el servidor se cerró**, y además se entró por la parte de música de la app, cuyos botones no hacen nada sin la pantalla de Atlas abierta (el micro y la conversación viven en `AtlasScreen`). Hecho: la parte de música se llama ahora "Atlas · tarjeta" y, sin la pantalla abierta, enseña "Abre Atlas desde su icono, no desde la música." en vez de quedarse muerta. Pendiente: que el servidor arranque solo al encender el PC; más adelante (con el cambio a Atlas), valorar que la conversación funcione también desde la parte de música (con el micro del móvil).

## Cambio de nombre a Atlas (11 de diciembre de 2026)

Hecho en todo menos en la carpeta y el repositorio de GitHub, que siguen llamándose `Jarvis-Car` (cambiarlos es aparte: renombrar el repo en GitHub y la carpeta con el editor cerrado).
- App: nombre "Atlas" (y "Atlas · tarjeta" la parte de música), paquete `dev.atlas.juke` (es otra app para Android: se instaló nueva, se dieron los permisos por adb, se copió el Bluetooth del coche elegido y se desinstaló la vieja `dev.jarvis.juke`), clases `AtlasScreen`, `ClienteAtlas`, `TarjetaAtlas`, `AtlasCarAppService`, etiquetas del log `Atlas…`, propiedad `atlas.servidor` en `gradle.properties`. El reconocimiento de voz tiene "Atlas" como palabra preferente (`EXTRA_BIASING_STRINGS`).
- Servidor: paquete `servidor/atlas` (se arranca con `uvicorn atlas.main:app`), base de datos `datos/atlas.db` (la misma memoria, renombrada), variables `ATLAS_API_KEY` y `ATLAS_CONFIG` (también en `.env`), personalidad "Eres Atlas", ventana "Servidor de Atlas (no cerrar)", imagen Docker `ghcr.io/aclavijos/atlas-servidor` y contenedor `atlas` en el NAS.
- Este documento: "Atlas para el Juke — plan del proyecto.md". Las notas antiguas dicen Atlas donde entonces era Jarvis.
- Pendiente de probar en el coche: "Hey Google, abre Atlas", y que Android Auto enseñe la app nueva (si no sale, en Android Auto → Personalizar menú de aplicaciones).

## Viaje a Andorra del 11 de diciembre (conversaciones 40 a 48)

Primer uso como Atlas: el nombre se entiende bien ("dime Atlas", "hola Atlas"), rutas, parada en un McDonald's y música normal, bien. Fallos:
1. **Podcasts:** `poner_musica` no busca programas ni episodios de Spotify. "Crims" acabó en una canción y luego en una playlist; "Podium Podcast" puso la canción "Podium". Añadir el tipo `podcast` (búsqueda `show`/`episode`). Descargar no se puede por la API.
2. **"Natos y Waor" sonó "Hijos de la Ruina"** y dijo "Hecho, Natos y Waor". Si el resultado no coincide con lo pedido, decirlo (punto 7 de la lista del 2 de diciembre).
3. **"No, ponme música" pausó la música.**
4. **"Atlas, puedes llamarme a Alex flan"** era una llamada y lo guardó como apodo (dato 4 de la memoria, erróneo). No hay herramienta de llamadas: añadirla (contacto → `tel:` desde la app) y, mientras, que diga que no puede llamar.
5. Siguen los avisos basura ("Checking for new calls" de WhatsApp, "Te has unido al canal de voz" de Discord).
6. "Llévame a mi instituto" preguntó la dirección teniendo guardado «clase» (EMT Granollers): que relacione sitios parecidos o pregunte "¿clase?".

## Arreglos del 30 de diciembre de 2026

Hecho (servidor probado en local; app compilada, falta instalarla con UnknownAuto y probarla en el coche):
- **Spotify:** tipo `podcast` (programas y episodios), tipo `mis_canciones` (sus canciones que le gustan, en aleatorio; hubo que volver a vincular Spotify con `user-library-read`, ya hecho), y la búsqueda pide 5 resultados por tipo y se queda con el que más se parece a lo pedido ("Natos y Waor" ya da Natos y Waor, "Crims" da el podcast, "Estopa" el artista). Si lo que suena no se parece a lo pedido, el resultado se lo dice a Claude para que no diga "hecho" a lo que no es.
- **Personalidad:** "pon música" sin decir qué = sus canciones; "no, ponme música" nunca pausa; un pueblo es el pueblo aunque haya un sitio guardado allí; "a X pasando por Y" = navegar y parada en el mismo turno; sitios parecidos ("instituto" → "¿A clase?"); "llama a…" es una llamada; confirmar solo lo que diga la herramienta. Probado: las cinco frases de prueba dan lo esperado.
- **Llamadas:** herramienta `llamar` (servidor) y `Contactos.kt` (app): busca el contacto en la agenda (permiso de contactos, nuevo en Ajustes) y abre la llamada en Android Auto (`ACTION_DIAL`).
- **Gasolineras:** parámetro `marca` ("la Repsol de Cardedeu"), aviso de que la lista son solo las más baratas, y si la web del Ministerio no responde (dio 503 el 30 de diciembre) lo dice en vez de "no hay ninguna".
- **Waze:** el geocodificador del móvil pide 5 resultados y elige el más cercano a donde estás; el log `AtlasLugares` dice qué ha elegido (para ver la próxima vez por qué mandaba a casa).
- **Avisos basura:** se ignoran las notificaciones de sistema (categorías de servicio, llamada, progreso…), las que tienen el nombre de la app como título, "Checking for new messages/calls" y "canal de voz" de Discord.
- **Servidor al encender el PC:** `Servidor de Atlas.cmd` en la carpeta Inicio de Windows (se puede borrar cuando vaya el NAS).
- **Memoria:** borrado el dato erróneo «Alex flan» (era una llamada) y corregido el resumen de esa conversación.

Pendiente: los botones de la parte de música sin la pantalla abierta (necesita mover la conversación a un servicio), que hablara sin llamarlo (mirar con logs), el lector OBD (lo explora Arnau con Car Scanner).

## Servidor en el NAS: paquete para Docker (30 de diciembre de 2026)

El NAS es del padre de Arnau y ya usa Docker; quiere "un archivo y que funcione". Carpeta `nas/`:
- `nas/docker-compose.yml`: tres contenedores. **atlas** (la imagen de GitHub, memoria en `./datos`), **tailscale** (Atlas entra en Tailscale como la máquina `atlas`; en el NAS no hay que instalar nada ni abrir puertos; modo userspace, sin `/dev/net/tun`) y **watchtower** (fork mantenido `nickfedor/watchtower`, el original se archivó en 2025; cada 5 minutos pone la versión nueva, solo en los contenedores con la etiqueta).
- `nas/preparar.ps1`: crea `nas/atlas-nas.zip` (fuera de GitHub) con el compose, el `.env` del servidor y una copia de la memoria. Necesita antes `TS_AUTHKEY` en `servidor/.env`.
- `nas/LEEME.txt`: instrucciones de dos líneas para el padre.
- Quitados `servidor/docker-compose.yml` y `servidor/actualizar.sh` (los sustituye esto).

Pasos:
1. Commit y push → GitHub Actions construye `ghcr.io/aclavijos/atlas-servidor`.
2. En GitHub → Packages → atlas-servidor → Package settings → **Change visibility → Public** (la imagen no lleva claves; así el NAS no necesita token).
3. Tailscale → Settings → Keys → **Generate auth key** (reusable no, ephemeral no) → añadir `TS_AUTHKEY=…` a `servidor/.env`.
4. `powershell -ExecutionPolicy Bypass -File nas\preparar.ps1` → pasar `nas/atlas-nas.zip` al padre (por un sitio privado: lleva las claves).
5. Cuando `atlas` salga en Tailscale: en Tailscale, a esa máquina, **Disable key expiry**; apagar el servidor del PC (y quitar `Servidor de Atlas.cmd` de Inicio); cambiar `atlas.servidor=http://atlas:8000` en `gradle.properties` e instalar la app con UnknownAuto.

## Lector OBD: primeros pasos con el Vgate (2 de diciembre de 2026)

El Vgate iCar Pro BLE ya está montado en el Juke. Siguiente:
1. Contacto puesto, mejor con el motor en marcha.
2. No emparejarlo en los ajustes de Bluetooth del móvil: es Bluetooth LE y se conecta desde Car Scanner → Ajustes → Adaptador OBD → Bluetooth LE → el Vgate ("vLinker", "IOS-Vlink" o parecido) → Conectar.
3. Apuntar (capturas): qué sensores en directo da (RPM, velocidad, temperatura, combustible, consumo…), si lee los códigos de avería, si calcula el consumo y qué módulos ve además del motor (ABS, airbag, caja DCT).
4. Con eso se deciden los avisos de Atlas (averías, temperatura, consumo al acabar el viaje).

## Próximos pasos

0. Hacer los arreglos de «Revisión de las conversaciones del 2 de diciembre de 2026», empezando por el cambio a Atlas, y los que quedan de «Prueba en el Juke y arreglos pendientes».
1. Probar el modo conversación con la tarjeta del lateral en el DHU y en el Juke (ver «Atlas sin tapar Waze»).
2. Probar en el DHU lo que falta de la fase 2: Spotify por la API, que Waze arranque la ruta solo y contestar un WhatsApp.
3. Replicar lo demás de Gemini (ver «Atlas como único asistente»).
4. Elegir la voz de Google Cloud y montarla (ver «Voz de Atlas»).
5. Probarlo todo en el Juke.
6. Llevar el servidor al NAS: los ficheros de Docker ya están; falta la información del NAS (ver «Servidor en el NAS»).

## Respuestas cortas (decidido el 2 de diciembre de 2026)

Atlas contesta con las menos palabras posibles: casi siempre de una a ocho, una frase. Confirma con "Hecho." o "Marchando.", da solo el dato que se pide, sin relleno, consejos ni avisos, y solo se alarga si le pides que explique algo (tres frases como mucho). Está en `personalidad.py` (sección «Habla lo mínimo») y en los textos que devuelven las herramientas. Probado en el servidor: "¿qué hora es?" → "Las doce y ocho."; "llévame a Badalona" → "Marchando."

## Ideas aprobadas (2 de diciembre de 2026)

- **Gasolinera más barata de camino (hecho, probado en el servidor):** `servidor/atlas/gasolineras.py` descarga los precios oficiales del Ministerio (unas 11.500 estaciones, 12 MB, se renuevan cada media hora en segundo plano) y la herramienta `buscar_gasolinera` (combustible, minutos de desvío, precio máximo) da las tres más baratas. "De camino" es aproximado: cerca de la línea recta entre donde estás y el destino que se mandó a Waze (el servidor no ve la ruta de Waze); sin destino, las de alrededor. Atlas pone la más barata como parada sin preguntar: "Bonarea de Badalona, a uno dieciocho y medio. Toca Añadir parada." La app manda la posición (permiso de ubicación) y el destino con cada pregunta. **Mejoras tras la prueba en el DHU (2 de diciembre de 2026):** el destino se puede decir en la frase ("voy a Badalona") y el servidor lo localiza con el geocodificador de Open-Meteo (`lugares.py`, solo pueblos y ciudades); si pide navegar a la vez, se usa ese destino. Si no hay ninguna con el desvío pedido, la búsqueda lo amplía sola (hasta 20 minutos) y la parada sale de la misma herramienta (`poner_parada`), así que es una sola vuelta con Claude: unos 5 a 8 segundos. El precio llega ya escrito como se dice ("uno veinticuatro"). Sin destino busca alrededor, y puede proponer una que quede hacia atrás.
- **Sitios guardados (hecho, probado en el servidor):** con el arreglo de la memoria. "Llévame a clase" usa la dirección guardada; si no la tiene, la pregunta y la guarda.
- **Dónde he aparcado (hecho, sin probar):** en la pantalla de Atlas del móvil se elige el Bluetooth del Juke; al desconectarse, `AlBajarDelCoche` guarda la ubicación con su dirección y saca un aviso "Coche aparcado" que abre el mapa. También se ve en la pantalla del móvil. Necesita ubicación «Permitir todo el tiempo» y permiso de notificaciones. Solo en el móvil, no va al servidor.
- **Saludo con resumen (hecho, probado en el servidor):** en el primer saludo del viaje (si Atlas lleva más de dos horas sin abrirse): "Buenos días. 12 grados, algo nublado. Mensajes de Laura." El tiempo es de Open-Meteo (gratis, sin clave). Los mensajes de las dos últimas horas se quedan pendientes y van con la siguiente pregunta, por si dices "léemelos". Si no es el primero, solo "Dime.". Pendiente: la primera clase del día, cuando esté el calendario.
- **Avisos del coche con el OBD (fase 3):** códigos de avería, temperatura del motor y consumo al acabar el viaje ("6,1 litros a los 100, unos 4 €"). El Vgate llega el 2 de diciembre de 2026.
- **Control del gasto (hecho, probado en el servidor):** cada llamada a Claude y a la voz se apunta en la tabla `uso` de la base de datos. "¿Cuánto llevas gastado?" lo calcula con los precios de la API (Haiku 5.5: 0,10 $ por millón de tokens de entrada y 0,50 $ de salida). Tope mensual en `config.toml` (`tope_mensual_usd`, 5 $ por defecto): al llegar, Atlas deja de llamar a la API y lo dice. Es una estimación; la factura real está en platform.claude.com.
- **Para cuando esté todo acabado:** que el coche vea a Atlas sin UnknownAuto. Firmar la app no basta (Android Auto mira que venga de Google Play); las opciones son instalar por cable marcándola como de Play (`adb install -i com.android.vending`, pendiente de comprobar en el Juke) o subirla a la prueba interna de Google Play (cuenta de desarrollador, 25 $ una vez).
- **Descartado:** respuesta automática mientras conduce ("voy conduciendo, te contesto luego").

## Diseño (decidido)

Propuestas en el lienzo de diseño: [Atlas — icono y pantalla de Android Auto](https://claude.ai/artifact/KmtCUMmr76MA5Kmy4UZLgP).

- **Icono:** A, "Anillo": dos arcos finos, un aro interior y un núcleo, en cian `#4FD1FF` sobre azul noche `#0E1726`. No tiene nada que ver con el Juke.
- **Pantalla:** B, icono grande que cambia con el estado (escuchando, pensando, hablando, esperando), el texto debajo y los botones Hablar/Listo y Parar.
- Android Auto no deja dibujar una interfaz propia: solo plantillas, y él pone letra y colores. La única excepción son las apps de navegación, y declarar Atlas así le quitaría el sitio a Waze, así que se descarta.

## Voz de Atlas

Las voces del motor de Google del móvil no convencen. Plan: **Google Cloud Text-to-Speech con una voz Chirp 3 HD** en castellano de España.

- **Precio:** 1 millón de caracteres gratis al mes en Chirp 3 HD; después, 30 $ por millón. Atlas gastaría unos 45.000 al mes (diez respuestas al día): 0 €. Hay que activar la facturación del proyecto aunque no se gaste nada. Precios: [cloud.google.com/text-to-speech/pricing](https://cloud.google.com/text-to-speech/pricing).
- **Cómo irá:** el servidor pide el audio a Google y se lo manda al móvil junto con el texto; si falla, el móvil usa su propia voz como respaldo.
- **Protecciones:** presupuesto con aviso en Google Cloud y tope de caracteres al mes en el servidor (al llegar, vuelve a la voz del móvil).
- **Hecho (2 de diciembre de 2026, sin probar con la voz de verdad):** `servidor/atlas/voz.py` pide el MP3 a Google y lo manda en la respuesta (`audio` en `/sesion` y `/mensaje`); las frases que dice el móvil ("Dime.", los mensajes que te lee) las pide a `/voz`, y las cortas se guardan en el servidor y en el móvil para no pagarlas dos veces. Sin clave, o si Google falla, el móvil usa su voz. Al llegar a los caracteres gratis del mes (`voz_gratis_mes` en `config.toml`) vuelve a la del móvil, así que no cuesta nada. Voz y velocidad en `config.toml`, sección `[voz]` (por defecto `es-ES-Chirp3-HD-Charon` a 1,1).
- **Pendiente (Arnau):** elegir la voz en el cuadro de prueba de [cloud.google.com/text-to-speech](https://cloud.google.com/text-to-speech); en [console.cloud.google.com](https://console.cloud.google.com) crear un proyecto, activar la facturación y la API "Cloud Text-to-Speech", crear una clave de API restringida a esa API y ponerla en `servidor/.env` como `GOOGLE_TTS_API_KEY`. Reiniciar el servidor: `/salud` dirá `"voz": true`.
- Descartadas por ahora: ElevenLabs (la más natural, pero de pago, unos 5 $ al mes) y Azure (también gratis a este uso). No se clona la voz de ninguna persona real.

## Mensajes (fase 2, decidido)

- **Leer notificaciones:** la app de Atlas pide en el móvil el permiso "Acceso a notificaciones" y lee lo que llega de las apps que elijas (WhatsApp, Discord, Telegram…), solo con el móvil conectado al coche. De los audios recibidos solo puede decir quién y cuánto dura, no el contenido.
- **Responder por texto, con confirmación:** usando el botón "Responder" de la notificación. Antes de enviar, Atlas repite el mensaje y espera un sí ("¿Le mando a Laura: 'llego en diez minutos'?"). Se guarda el botón Responder de los chats recientes para poder contestar aunque ya no esté la notificación. Discord: comprobar que sus notificaciones traen ese botón.
- **No se hace:** escribir por WhatsApp a quien no te ha escrito (no hay API para cuentas personales), SMS (descartado) ni enviar audios (sin forma de hacerlo sin tocar la pantalla).
- **Privacidad:** el texto de los mensajes pasa por el servidor y por Claude (y por Google si se usa su voz). Opción de que ciertos chats los lea el móvil con su propia voz, sin enviarlos fuera.
- **Lectura duplicada:** desactivar en los ajustes de Android Auto que lea él los mensajes, para no oírlos dos veces.

## Fase 2: cómo está hecha

Programada (app 0.2). Probada el 1 de diciembre de 2026 en el DHU: la navegación abre Waze; Spotify desde el móvil no funcionó y se pasó a la API (pendiente de volver a probar).

- **Cómo funciona:** Claude tiene cuatro herramientas nuevas (`poner_musica`, `controlar_musica`, `navegar`, `responder_mensaje`). La música la hace el servidor; la navegación y los mensajes los devuelve como `acciones` junto a la respuesta, y la app los hace después de decir la respuesta.
- **Spotify (por la API oficial):** Spotify ignora las órdenes de "buscar y reproducir" de otras apps del móvil (probadas la sesión multimedia y el intent `MEDIA_PLAY_FROM_SEARCH`: ninguna hace nada). Por eso lo hace el servidor (`servidor/atlas/spotify.py`): busca (en el mercado `ES`; `from_token` da error de permisos) y reproduce en el móvil, que es el dispositivo "Smartphone" de Spotify Connect. Busca también entre tus playlists. Necesita Premium y Spotify abierto en el móvil. App "Atlas" creada en developer.spotify.com con la Redirect URI `http://127.0.0.1:8888/callback`; claves en `servidor/.env` (`SPOTIFY_CLIENT_ID`, `SPOTIFY_CLIENT_SECRET` y `SPOTIFY_REFRESH_TOKEN`, que saca `spotify_login.py`). Vinculado el 1 de diciembre de 2026. En el NAS hay que copiar esas tres líneas al `.env`.
- **Navegación:** la orden estándar de Android Auto para navegar (`ACTION_NAVIGATE`). Abre Waze (comprobado). Con `geo:0,0?q=destino` Waze solo enseña la lista de resultados, así que la app busca antes las coordenadas con el geocodificador de Android (`Lugares.kt`, gratis y sin clave, limitado a España) y manda `geo:lat,lng`. Pendiente de comprobar que así arranque la ruta sola. Paradas (`anadir_parada`): se mandan por nombre, y Waze pregunta «viaje nuevo o parada»; hay que tocar «Añadir parada» (ver «Prueba en el Juke y arreglos pendientes»).
- **Mensajes:** `OyenteNotificaciones` lee las de WhatsApp, WhatsApp Business, Telegram, Discord y Signal (lista en `Buzon.APPS`). Solo en memoria, nada se guarda. Lo que llegó antes de abrir Atlas no se lee. Tras leer un mensaje de una persona (no de un grupo) Atlas escucha por si quieres contestar. Los mensajes van al servidor solo con tu siguiente pregunta, y no entran en los resúmenes.
- **Confirmación:** antes de enviar, Atlas dice "¿Le mando a Laura: …?" y escucha. Sí, vale, mándalo… envía; no, cancela, déjalo… no envía; otra cosa ("no, dile mejor que…") se trata como una petición nueva. Si no oye nada, no envía. En pantalla salen también los botones Enviar y No enviar.
- **Permiso necesario (una vez):** en el Pixel, Ajustes → Notificaciones → Acceso a notificaciones → Atlas. Si falta, Atlas lo avisa al saludar. Por USB también vale: `adb shell cmd notification allow_listener dev.atlas.juke/dev.atlas.juke.OyenteNotificaciones`.
- **Probar:** que Spotify suene con artista, canción y playlist propia; que Waze arranque la ruta solo; que las notificaciones de Discord traigan el botón Responder; desactivar la lectura de mensajes de Android Auto para no oírlos dos veces.
- **Atlas tiene que estar abierto** (aunque sea en segundo plano) para leer los mensajes: si no lo abres en el viaje, no los lee.

## Atlas sin tapar Waze (decidido, pruebas hechas el 1 de diciembre de 2026)

Idea: que Atlas no ocupe toda la pantalla. Durante la conversación ocupa la tarjeta de música del lateral en lugar de Spotify; al acabar, Spotify vuelve.

**Pruebas en el DHU:**

| Prueba | Resultado |
| --- | --- |
| A. Seguir escuchando con el micro del coche al cambiar a otra app | No: Android Auto cierra el micro del coche en el mismo instante en que Atlas pasa a segundo plano |
| B. Abrir el micro del coche con Atlas ya en segundo plano | No: lo cierra al abrirlo, sin pasar audio |
| C. Micro del móvil en segundo plano (servicio en primer plano de tipo micrófono, con aviso) | Sí: grabó 5 s de audio real. A WhatsApp Android sí se lo bloquea; a Atlas no, seguramente porque Android Auto lo mantiene conectado |
| D. Atlas como app de música en la tarjeta del lateral | Sí: la tarjeta pasa a Atlas (título, imagen y botones propios), le llegan las pulsaciones (micro, anillo, pausa) y al soltar el foco de audio Spotify vuelve a sonar por donde iba y recupera la tarjeta |

| E. Gemini: "déjame hablar con Atlas", "pon Atlas", "reproduce Atlas", "abre Atlas" | No: Gemini dice que Atlas no está instalada (no tenía icono en el móvil); "reproduce Atlas" pone una playlist de Spotify que se llama así; "déjame hablar con…" lo entiende como llamar a un contacto. Se añadió la pantalla de Atlas en el móvil (`AjustesActivity`) por si con icono Gemini la encuentra: pendiente de volver a probar |

**Cómo está hecho (app 0.2, programado el 1 de diciembre de 2026, pendiente de probar):**
- **Modo conversación:** después de cada respuesta Atlas vuelve a escuchar, hasta "gracias gordito" (u otra despedida: gracias, ya está, nada más, deja de escuchar, adiós…, con relleno como "vale", "tío", "Atlas") o 15 segundos de silencio. La despedida la detecta la app (`Despedida.kt`), sin ir al servidor, y Atlas contesta algo corto ("A mandar."). Empieza al abrir Atlas, al pulsar Hablar o tras leerte un mensaje de una persona.
- **Con la pantalla de Atlas delante:** micro del coche. **En segundo plano:** micro del móvil (`ServicioEscucha`, aviso "Atlas te escucha" en el móvil mientras escucha). Si cambias a Waze mientras te escucha, pasa al micro del móvil sin cortar la conversación.
- **Tarjeta del lateral (`TarjetaAtlas.kt`):** icono de estado (escuchando, pensando, hablando) y lo que dices tú ("Tú: …"); las respuestas de Atlas solo se oyen. Botones: pausa y anillo = Parar (termina la conversación), micro = Hablar. Spotify se pausa durante la conversación y vuelve después. El botón de pausa/play del volante también va a Atlas mientras dura la conversación.
- **Pendiente:** pasar de `androidx.media` (obsoleta) a Media3 cuando todo funcione.
- **Cómo se empieza sin tocar la pantalla (funciona, 1 de diciembre de 2026):** botón de voz del volante y "abre Atlas" a Gemini. Gemini la reconoce desde que Atlas tiene icono en el móvil. Al abrirse, Atlas espera 0,7 s (para que Gemini suelte el micro) y saluda y escucha; si ya estaba abierto por detrás, dice "Dime" y escucha (también al tocar su icono o volver desde Waze). Falta probar "pon algo en Atlas" (`MEDIA_PLAY_FROM_SEARCH`). Para más adelante: "Hey Atlas" con el micro del móvil.
- **Arreglado:** la petición de sonido de la tarjeta y la de la voz de Atlas compartían identificador en Android; al acabar de hablar se soltaban las dos, Spotify volvía y cortaba el micro. Ahora cada una tiene su oyente.
- **Pantalla en el móvil (`AjustesActivity`):** icono "Atlas" en el móvil con el estado del acceso a notificaciones, del permiso de micro y del servidor, con botones para arreglarlos.

## Atlas como único asistente (decidido)

No usar dos asistentes: Atlas replica lo que hace Gemini y después se personaliza y amplía.

| Gemini hace | Atlas | Estado |
| --- | --- | --- |
| Charlar | Sí | Hecho |
| Spotify | Por la API de Spotify | Hecho, falta probar |
| Waze | Coordenadas y `ACTION_NAVIGATE` | Hecho, falta probar que arranque solo |
| Leer y contestar mensajes recibidos | Notificaciones y botón Responder | Hecho, falta probar |
| Buscar en internet (tiempo, tráfico, noticias) | Herramienta de búsqueda web de Claude | Por hacer, fácil |
| Llamar | Contactos del móvil y llamada por Android Auto | Por hacer, fácil |
| Calendario | Calendario del móvil | Por hacer |
| Recordatorios que avisan solos | Aviso en el móvil y en voz si vas en el coche | Por hacer |
| Paradas en la ruta | Waze pregunta «viaje nuevo o parada» y hay que tocar «Añadir parada» (Google Maps la añade sola) | Hecho, pendiente de probar por voz |
| WhatsApp a quien no te ha escrito | Solo con el servicio de accesibilidad (frágil) | Por decidir |
| SMS | — | Descartado (decidirlo de nuevo si hace falta) |

## Servidor en el NAS (plan)

Objetivo: no volver a tocar el NAS. Haces push a `main` y en unos minutos Atlas va con la versión nueva, sin el PC encendido.

- **Ya se sabe:** 38 TB libres, encendido 24 h y con Docker.
- **Falta:** marca y modelo, sistema y versión, procesador (Intel/AMD o ARM), RAM, un usuario administrador con SSH, permiso para Tailscale y para la actualización automática, y si las carpetas tienen copia de seguridad.
- **Ficheros hechos:** `servidor/Dockerfile`, `servidor/docker-compose.yml`, `servidor/actualizar.sh` (descarga la imagen nueva y reinicia; se programa cada 5 minutos en el NAS) y `.github/workflows/servidor.yml` (construye la imagen para Intel y ARM en cada push que toque `servidor/` y la sube a `ghcr.io/aclavijos/atlas-servidor`). Sin probar aún: Docker Desktop en este PC necesita `wsl --install --no-distribution` como administrador y reiniciar (la virtualización SVM de la BIOS ya está activada).
- **Watchtower descartado:** el proyecto original está abandonado; el script programado hace lo mismo.
- **En el NAS, una sola vez:** Tailscale (paquete oficial en Synology y QNAP; contenedor en los demás) y copiar `servidor/.env` a mano.
- **Ficheros:** `Dockerfile` y `docker-compose.yml`. La base de datos (`datos/atlas.db`) y `config.toml` van en carpetas del NAS, fuera del contenedor, para no perder la memoria y poder cambiar el modelo sin reconstruir. El contenedor se reinicia solo.
- **Actualización automática:** GitHub Actions construye la imagen en cada push y `actualizar.sh`, programado en el NAS, la descarga y reinicia el contenedor. Como el repositorio es privado, el NAS necesita un token de GitHub de solo lectura (`read:packages`) para descargar la imagen.
- **App:** cambiar `atlas.servidor` al nombre del NAS en Tailscale e instalarla una última vez.

## Lector OBD (fase 3, decidido)

Primero el **Vgate iCar Pro BLE 4.0**, para hacer la parte de Atlas. Más adelante, un **lector propio con ESP32** que imite al Vgate (órdenes de ELM327), para que la app no cambie al sustituirlo.

**Pedido el 1 de diciembre de 2026** (Amazon, variante PRO4.0, 36,69 €; llega el 2 de diciembre). Primer paso al recibirlo: probarlo en el Juke con Car Scanner para ver qué datos y módulos lee.

Por qué hacerlo propio después: funciona sin el móvil (guarda datos de cada viaje y avisa él solo), va más rápido, puede ser de solo lectura por diseño (no borra códigos ni escribe en las centralitas) y se le pueden añadir sensores.

**Piezas para el propio** (búsquedas en Amazon; en AliExpress más barato), unos 30–40 €:

| Pieza | Buscar |
| --- | --- |
| Placa | `ESP32-C3 SuperMini` (pequeña, cabe en la carcasa OBD; trae Bluetooth y CAN) |
| Transceptor CAN | `SN65HVD230 módulo CAN` (no MCP2515 ni TJA1050) |
| Alimentación | `MP1584EN reductor DC-DC` (ajustar a 5 V con el multímetro antes de conectar) |
| Conector de pruebas | `cable OBD2 macho 16 pines cables sueltos` |
| Conector final | `conector OBD2 macho carcasa DIY` |
| Protección | `1N5819` (polaridad), `kit diodos TVS P6KE` (picos), `fusible rearmable PTC 500mA` |
| Para montar | protoboard, cables dupont, placa perforada, multímetro, soldador |
| Opcional | `cable extensión OBD2 plano` para esconderlo; `LilyGO T-CAN485` para prototipar más rápido |

- **Pines OBD:** 4 y 5 masa, 6 CAN-H, 14 CAN-L, 16 +12 V (siempre con corriente, también con el coche apagado: el ESP32 tiene que dormirse con el motor parado).
- **Tamaño:** el prototipo va suelto en el asiento solo mientras se prueba; el final, soldado dentro de la carcasa del conector, ocupa lo mismo que el Vgate.
- **Primer paso:** solo escuchar el bus, sin enviar nada, para confirmar que va a 500 kbps.

## Preparación antes de programar

Seis cosas que dejar listas antes de escribir código:

1. **Clave de Claude:** entrar en [platform.claude.com](https://platform.claude.com), cargar unos 5 $ de crédito, poner un límite de gasto mensual y crear una clave llamada `atlas-nas`.
2. **Tailscale:** instalarlo en el NAS y en el Pixel para que se vean desde cualquier sitio.
3. **NAS:** confirmar que puede ejecutar Docker.
4. **Android Studio:** instalado en el PC de sobremesa (`DESKTOP-O92UKMO`), con el DHU.
5. **Modo desarrollador de Android Auto en el Pixel:** Ajustes → Aplicaciones → Android Auto → Ajustes adicionales en la aplicación → tocar 10 veces en la versión → menú de tres puntos → Ajustes para desarrolladores → activar Fuentes desconocidas. Si la app no aparece en el coche: la herramienta UnknownAuto o una pista de pruebas interna de Google Play.
6. **Repositorio privado en GitHub** para el código de la app y del servidor.

## Costes, batería y límites

El coste fijo es casi cero; lo único con precio claro es el lector OBD de la fase 3.

| Concepto | Coste aproximado |
| --- | --- |
| Claude Haiku 5.5 (0,10 $ de entrada y 0,50 $ de salida por millón de tokens) | Céntimos al mes con unas 10 preguntas al día |
| Voz a texto y texto a voz del móvil | Gratis |
| Tailscale (uso personal) | Gratis |
| Spotify Premium | Ya lo tienes |
| Vgate iCar Pro BLE 4.0 (fase 3) | Unos 30 €, una vez |

- **Batería:** "Hey Atlas" solo activo con el móvil conectado al coche; la conexión con la API solo abierta mientras hablas. En verano, vigilar que el móvil no se caliente.
- **Datos móviles:** con Claude solo viaja texto, así que el gasto es mínimo.
- **Sin cobertura:** Atlas no puede contestar.
- **Memoria:** mandar a Claude un resumen y los datos importantes, no todo el historial.

Precios de Claude: [platform.claude.com/docs/en/about-claude/pricing](https://platform.claude.com/docs/en/about-claude/pricing)

## Pendientes

Nada de esto bloquea empezar la fase 1, salvo confirmar que el NAS ejecuta Docker.

- [ ] Marca y modelo del NAS, y si ejecuta Docker
- [x] Definir la personalidad de Atlas: cómo habla, cómo te llama, qué carácter tiene
- [ ] Decidir si añadir un mando Bluetooth propio en el volante
- [x] Decidir la voz: Google Cloud Chirp 3 HD (falta elegir cuál)
- [x] Icono y pantalla: propuesta A y pantalla B
- [ ] Antes de la fase 3: comprobar con Car Scanner qué datos y módulos lee el Juke
- [x] Lector OBD: Vgate primero (pedido, variante BLE 4.0), uno propio con ESP32 después
