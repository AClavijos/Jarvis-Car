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

**App Android (Kotlin + Car App Library)**: código en `app-android/`, escrito pero sin compilar todavía

- [x] Proyecto con un CarAppService y una pantalla simple con botón de micrófono
- [x] Grabar del micro del coche con CarAudioRecord (permiso RECORD\_AUDIO)
- [x] Pasar la voz a texto con el reconocimiento del propio Android
- [x] Enviar el texto al servidor y recibir la respuesta
- [x] Leer la respuesta en voz alta con el TextToSpeech de Android por los altavoces del coche
- [ ] Compilar en Android Studio y corregir errores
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
3. En `app-android/gradle.properties`, cambiar `jarvis.servidor=http://CAMBIA-ESTO:8000` por la dirección de Tailscale del PC.
4. Dejar que sincronice Gradle y compilar. Este paso no se ha hecho nunca: es normal que salga algún error y haya que corregirlo.
5. Instalar en el Pixel por USB. La app no tiene pantalla en el móvil, así que en la configuración de ejecución hay que poner Launch: Nothing.
6. Probar primero en el PC con el Desktop Head Unit (DHU) de Android Studio, que simula la pantalla del coche, y luego en el Juke con el modo desarrollador de Android Auto y Fuentes desconocidas activado.

**Versiones elegidas (noviembre 2026):** AGP 9.5.3, Gradle 9.9.3, Car App Library 1.7.0, compileSdk 36, minSdk 33 (Android 13). AGP 9 compila Kotlin por su cuenta, así que no se aplica el plugin `org.jetbrains.kotlin.android`. Si Android Studio propone actualizar versiones, se puede aceptar.

**Puntos de la app que hay que vigilar en las primeras pruebas**

- **Reconocimiento de voz:** el audio del micro del coche se pasa al reconocimiento de Android por una tubería, una función de Android 13 en modo por segmentos. Si no devuelve texto, es lo primero que hay que revisar (log `JarvisOido`).
- **Fin de la frase:** lo detecta la propia app por el volumen: 1,3 s de silencio después de hablar. Si te corta o tarda en reaccionar, se ajustan las constantes de `DetectorDeSilencio` en `Oido.kt`.
- **Categoría:** la app se declara como categoría IOT para que Android Auto la acepte. Para pruebas con Fuentes desconocidas basta; publicarla en Play sería otro tema.
- **Pantalla:** lleva una sola fila de texto y un botón Hablar. Si Android Auto se queja de demasiados cambios de pantalla, mirar las reglas de refresco de plantillas.

## Próximos pasos

1. Compilar la app en el otro PC y probarla con el DHU.
2. Probarla en el Juke.
3. Docker para el servidor y llevarlo al NAS (falta saber qué NAS es).
4. Fase 2: Spotify y Waze.

## Preparación antes de programar

Seis cosas que dejar listas antes de escribir código:

1. **Clave de Claude:** entrar en [platform.claude.com](https://platform.claude.com), cargar unos 5 $ de crédito, poner un límite de gasto mensual y crear una clave llamada `jarvis-nas`.
2. **Tailscale:** instalarlo en el NAS y en el Pixel para que se vean desde cualquier sitio.
3. **NAS:** confirmar que puede ejecutar Docker.
4. **Android Studio:** actualizado, con la librería `androidx.car.app` (pendiente de instalar en el otro PC).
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
- [ ] Decidir si basta la voz del móvil o probar una voz de pago más adelante
- [ ] Antes de la fase 3: comprobar con Car Scanner qué datos y módulos lee el Juke
