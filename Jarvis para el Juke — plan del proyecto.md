# Jarvis para el Juke — plan del proyecto

Nov 30, 2026 · @Arnau

## Qué es

Jarvis es una app propia para Android Auto en el Pixel 9a que funciona en paralelo al asistente Gemini del Nissan Juke. El botón del volante y "Hey Google" siguen siendo de Gemini; Jarvis tiene su propio icono en la pantalla del coche, su personalidad y su memoria.

- **Cerebro:** Claude Haiku 5.5 por API, intercambiable por otro modelo.
- **Centro de mando:** el NAS de casa.
- **Coste previsto:** céntimos al mes.

## Arquitectura

&#91;embedded content: arquitectura · 4 piezas + 2 extras por fases\]

El móvil solo escucha y habla; el NAS guarda la memoria, decide qué hacer y llama a Claude. Las líneas discontinuas son las fases 2 y 3.

## Cómo se activa

Al principio se abre con el botón del volante diciendo "abre Jarvis"; más adelante, con "Hey Jarvis".

1. **Ahora:** pulsar el botón de voz del volante y decir "abre Jarvis", o tocar su icono en Android Auto.
2. **Más adelante:** "Hey Jarvis" detectado en el propio móvil (openWakeWord), activo solo cuando el móvil está conectado al coche.

Reasignar el botón del volante a Jarvis no es posible con Android Auto conectado.

## Fases

Tres fases: primero que hable y recuerde, luego música y navegación, y por último los datos del coche.

| Fase | Qué incluye | Qué hace falta |
| --- | --- | --- |
| 1 | Charla con personalidad; memoria y recordatorios | Clave de API de Claude, NAS con Docker, Tailscale |
| 2 | Spotify (canciones, playlists y artistas concretos; pausa y siguiente) y Waze ("llévame a…") | Spotify Premium (ya lo tienes), app registrada en el portal de desarrolladores de Spotify, comprobar que la orden de navegación abre Waze y no Maps |
| 3 | OBD-II: leer y explicar la luz de motor, temperatura, revoluciones, tensión de batería | Lector Vgate iCar Pro BLE 4.0 (unos 30 €) |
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
- [ ] Voz de Google Cloud (Chirp 3 HD) en vez de la del móvil: ver «Voz de Jarvis»
- [ ] Probar en el Juke con el modo desarrollador de Android Auto

**Servidor (Python + FastAPI)**: código en `servidor/`, funcionando en el PC y probado con la API real

- [x] Servicio con rutas `/sesion` (abre conversación y saluda), `/mensaje` y `/salud`
- [x] Llamada a Claude Haiku 5.5 con la personalidad de Jarvis
- [x] Modelo intercambiable en `servidor/config.toml`
- [x] Memoria en SQLite: datos, recordatorios y resumen de cada conversación
- [x] Herramientas: guardar, listar y completar recordatorios; guardar y olvidar datos; buscar en la memoria
- [x] Caché de las instrucciones y del historial de cada conversación
- [x] Clave de API en `servidor/.env` como `JARVIS_API_KEY`, fuera de GitHub
- [x] Cliente de terminal (`servidor/chat.py`) para probar sin el coche
- [ ] Meterlo en Docker y llevarlo al NAS

En la fase 1 los recordatorios solo salen cuando preguntas; que te avise él solo, sin preguntar, queda para más adelante.

## Personalidad de Jarvis (decidida)

- Colega cercano, en castellano y de tú; no te llama de ninguna forma ("señor", "jefe" o tu nombre).
- Alguna broma suelta, sin que estorbe; opina con sinceridad cuando se lo pides.
- Longitud según la pregunta; nada de listas, símbolos ni emojis, porque todo se oye.
- Usa lo que recuerda de ti cuando viene a cuento.
- Al abrir: saluda y se pone a escuchar. Después de cada respuesta espera a que pulses Hablar.

Las instrucciones están en `servidor/jarvis/personalidad.py`.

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

Copia `.env.example` como `.env` y pon la clave en `JARVIS_API_KEY`. El `.env` no está en GitHub, así que hay que crearlo en cada PC.

Para probar solo en el PC (en Git Bash, `.venv/Scripts/python.exe`):

```
.venv\Scripts\python -m uvicorn jarvis.main:app --port 8000
.venv\Scripts\python chat.py           (en otra terminal)
```

Para que llegue el móvil hay que escuchar en todas las interfaces:

```
.venv\Scripts\python -m uvicorn jarvis.main:app --host 0.0.0.0 --port 8000
```

La memoria (`servidor/datos/jarvis.db`) tampoco está en GitHub: en un PC nuevo, Jarvis empieza sin recuerdos.

**3. Tailscale**

- Instalarlo en el PC del servidor y en el Pixel, con la misma cuenta.
- Apuntar el nombre del PC en Tailscale (o su IP `100.x.y.z`).
- Si Windows pregunta por el firewall al arrancar el servidor, permitir el acceso. Si el móvil no llega, abrir el puerto 8000 para Python en el Firewall de Windows.
- Comprobarlo abriendo `http://<nombre-del-pc>:8000/salud` en el navegador del Pixel.

**4. App Android**

1. Instalar Android Studio (la versión estable más reciente).
2. Abrir la carpeta `app-android/` con Open, no con New project.
3. En `app-android/gradle.properties`, `jarvis.servidor` apunta al PC de sobremesa por Tailscale (`http://desktop-o92ukmo:8000`). Si el servidor corre en otra máquina (otro PC, el NAS), cambiarlo por su nombre en Tailscale.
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

- **Reconocimiento de voz:** el audio del micro del coche se pasa al reconocimiento de Android por una tubería, una función de Android 13 en modo por segmentos. Si no devuelve texto, es lo primero que hay que revisar (log `JarvisOido`).
- **Fin de la frase:** lo detecta la propia app por el volumen: 1,3 s de silencio después de hablar. Si te corta o tarda en reaccionar, se ajustan las constantes de `DetectorDeSilencio` en `Oido.kt`.
- **Categoría:** la app se declara como categoría IOT para que Android Auto la acepte. Para pruebas con Fuentes desconocidas basta; publicarla en Play sería otro tema.
- **Pantalla:** es siempre la misma plantilla de mensaje con la misma cabecera, para que cada cambio de estado cuente como refresco. Si Android Auto se queja de demasiados cambios de pantalla, volver a la plantilla de panel (la versión anterior de `JarvisScreen.kt`).
- **Al irte a otra app:** Jarvis termina la frase que estaba diciendo, pero deja de escuchar.

## Próximos pasos

1. Elegir la voz de Google Cloud y montarla (ver «Voz de Jarvis»).
2. Probar la pantalla nueva en el DHU.
3. Probarla en el Juke.
4. Docker para el servidor y llevarlo al NAS (falta saber qué NAS es).
5. Fase 2: Spotify y Waze.

## Diseño (decidido)

Propuestas en el lienzo de diseño: [Jarvis — icono y pantalla de Android Auto](https://claude.ai/artifact/KmtCUMmr76MA5Kmy4UZLgP).

- **Icono:** A, "Anillo": dos arcos finos, un aro interior y un núcleo, en cian `#4FD1FF` sobre azul noche `#0E1726`. No tiene nada que ver con el Juke.
- **Pantalla:** B, icono grande que cambia con el estado (escuchando, pensando, hablando, esperando), el texto debajo y los botones Hablar/Listo y Parar.
- Android Auto no deja dibujar una interfaz propia: solo plantillas, y él pone letra y colores. La única excepción son las apps de navegación, y declarar Jarvis así le quitaría el sitio a Waze, así que se descarta.

## Voz de Jarvis

Las voces del motor de Google del móvil no convencen. Plan: **Google Cloud Text-to-Speech con una voz Chirp 3 HD** en castellano de España.

- **Precio:** 1 millón de caracteres gratis al mes en Chirp 3 HD; después, 30 $ por millón. Jarvis gastaría unos 45.000 al mes (diez respuestas al día): 0 €. Hay que activar la facturación del proyecto aunque no se gaste nada. Precios: [cloud.google.com/text-to-speech/pricing](https://cloud.google.com/text-to-speech/pricing).
- **Cómo irá:** el servidor pide el audio a Google y se lo manda al móvil junto con el texto; si falla, el móvil usa su propia voz como respaldo.
- **Protecciones:** presupuesto con aviso en Google Cloud y tope de caracteres al mes en el servidor (al llegar, vuelve a la voz del móvil).
- **Pendiente:** elegir la voz (nombre exacto, tipo `es-ES-Chirp3-HD-…`, y velocidad) en el cuadro de prueba de [cloud.google.com/text-to-speech](https://cloud.google.com/text-to-speech); crear el proyecto de Google Cloud con la API Cloud Text-to-Speech activada y una clave de API, que irá en `servidor/.env`.
- Descartadas por ahora: ElevenLabs (la más natural, pero de pago, unos 5 $ al mes) y Azure (también gratis a este uso). No se clona la voz de ninguna persona real.

## Preparación antes de programar

Seis cosas que dejar listas antes de escribir código:

1. **Clave de Claude:** entrar en [platform.claude.com](https://platform.claude.com), cargar unos 5 $ de crédito, poner un límite de gasto mensual y crear una clave llamada `jarvis-nas`.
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

- **Batería:** "Hey Jarvis" solo activo con el móvil conectado al coche; la conexión con la API solo abierta mientras hablas. En verano, vigilar que el móvil no se caliente.
- **Datos móviles:** con Claude solo viaja texto, así que el gasto es mínimo.
- **Sin cobertura:** Jarvis no puede contestar.
- **Memoria:** mandar a Claude un resumen y los datos importantes, no todo el historial.

Precios de Claude: [platform.claude.com/docs/en/about-claude/pricing](https://platform.claude.com/docs/en/about-claude/pricing)

## Pendientes

Nada de esto bloquea empezar la fase 1, salvo confirmar que el NAS ejecuta Docker.

- [ ] Marca y modelo del NAS, y si ejecuta Docker
- [x] Definir la personalidad de Jarvis: cómo habla, cómo te llama, qué carácter tiene
- [ ] Decidir si añadir un mando Bluetooth propio en el volante
- [x] Decidir la voz: Google Cloud Chirp 3 HD (falta elegir cuál)
- [x] Icono y pantalla: propuesta A y pantalla B
- [ ] Antes de la fase 3: comprobar con Car Scanner qué datos y módulos lee el Juke
