package dev.atlas.juke

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * La pantalla de Atlas en el móvil (no en el coche): permisos y estado del servidor.
 * Además le da a Atlas un icono en el móvil, para que el asistente de Google sepa que existe.
 */
class AjustesActivity : Activity() {

    private val ambito = CoroutineScope(Dispatchers.Main)
    private lateinit var estadoNotificaciones: TextView
    private lateinit var estadoMicro: TextView
    private lateinit var estadoServidor: TextView
    private lateinit var estadoUbicacion: TextView
    private lateinit var estadoContactos: TextView
    private lateinit var estadoCoche: TextView
    private lateinit var estadoAparcado: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // "Pon … en Atlas" dicho al asistente: en vez de abrir esta pantalla, empieza a escuchar.
        if (intent?.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            Log.i("AtlasAjustes", "Búsqueda por voz: '${intent.getStringExtra(SearchManager.QUERY)}'")
            TarjetaAtlas.alPulsar?.invoke(TarjetaAtlas.Boton.EMPEZAR)
            finish()
            return
        }
        val margen = (24 * resources.displayMetrics.density).toInt()

        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margen, margen * 3, margen, margen)
            setBackgroundColor(getColor(R.color.atlas_fondo))
        }
        raiz.addView(texto("Atlas", 32f, getColor(R.color.atlas_acento)))
        raiz.addView(texto("Versión ${packageManager.getPackageInfo(packageName, 0).versionName} · se usa desde Android Auto", 14f, GRIS))

        estadoNotificaciones = seccion(raiz, "Acceso a notificaciones", "Abrir ajustes") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        estadoMicro = seccion(raiz, "Micrófono", "Dar permiso") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        estadoUbicacion = seccion(raiz, "Ubicación", "Dar permiso") { pedirUbicacion() }
        estadoContactos = seccion(raiz, "Contactos (para llamar)", "Dar permiso") {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 5)
        }
        estadoCoche = seccion(raiz, "Bluetooth del coche", "Elegir") { elegirCoche() }
        estadoAparcado = seccion(raiz, "Dónde has aparcado", "Ver en el mapa") {
            Aparcamiento.ultimo(this)?.let { startActivity(Aparcamiento.intentMapa(it)) }
        }
        estadoServidor = seccion(raiz, "Servidor (${BuildConfig.SERVIDOR_URL})", "Probar") { probarServidor() }

        val desplazable = android.widget.ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.atlas_fondo))
            addView(raiz, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        setContentView(desplazable, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    override fun onResume() {
        super.onResume()
        estadoContactos.text = if (Contactos.tienePermiso(this)) "✓ Concedido" else "✗ Sin permiso: no podrá llamar"
        estadoNotificaciones.text =
            if (Buzon.tieneAcceso(this)) "✓ Activado: puede leerte los mensajes" else "✗ Desactivado: no te leerá los mensajes"
        estadoMicro.text =
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                "✓ Concedido"
            } else {
                "✗ Sin permiso"
            }
        estadoUbicacion.text = when {
            Ubicacion.tienePermisoSiempre(this) -> "✓ Todo el tiempo"
            Ubicacion.tienePermiso(this) ->
                "Solo con Atlas abierto: para guardar dónde aparcas, pon «Permitir todo el tiempo»"
            else -> "✗ Sin permiso: sin gasolineras de camino ni el tiempo"
        }
        estadoCoche.text = Aparcamiento.nombreCoche(this)?.let { "✓ $it" }
            ?: "Sin elegir: elige el Bluetooth del Juke para guardar dónde aparcas"
        estadoAparcado.text = Aparcamiento.ultimo(this)?.let {
            (it.direccion ?: "Sin dirección") + " · " +
                DateUtils.getRelativeTimeSpanString(it.hora, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        } ?: "Todavía nada"
        probarServidor()
    }

    private fun pedirUbicacion() {
        if (!Ubicacion.tienePermiso(this)) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 2,
            )
        } else if (!Ubicacion.tienePermisoSiempre(this)) {
            // Android lleva a los ajustes de la app: hay que elegir «Permitir todo el tiempo».
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 3)
        }
    }

    private fun elegirCoche() {
        val faltan = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (faltan.isNotEmpty()) {
            requestPermissions(faltan.toTypedArray(), 4)
            return
        }
        val emparejados = try {
            getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty().toList()
        } catch (e: SecurityException) {
            emptyList()
        }
        if (emparejados.isEmpty()) {
            estadoCoche.text = "No hay dispositivos Bluetooth emparejados"
            return
        }
        val nombres = emparejados.map { d ->
            try {
                d.name ?: d.address
            } catch (e: SecurityException) {
                d.address
            }
        }
        AlertDialog.Builder(this)
            .setTitle("¿Cuál es el coche?")
            .setItems(nombres.toTypedArray()) { _, i ->
                Aparcamiento.elegirCoche(this, emparejados[i].address, nombres[i])
                onResume()
            }
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onResume()
        // Tras dar los permisos de Bluetooth, sigue con la elección del coche.
        if (requestCode == 4 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            elegirCoche()
        }
    }

    override fun onDestroy() {
        ambito.cancel()
        super.onDestroy()
    }

    private fun probarServidor() {
        estadoServidor.text = "Comprobando…"
        ambito.launch {
            val resultado = withContext(Dispatchers.IO) {
                runCatching {
                    val con = URL(BuildConfig.SERVIDOR_URL.trimEnd('/') + "/salud").openConnection() as HttpURLConnection
                    con.connectTimeout = 5_000
                    con.readTimeout = 5_000
                    try {
                        con.responseCode
                    } finally {
                        con.disconnect()
                    }
                }
            }
            estadoServidor.text = when {
                resultado.getOrNull() == 200 -> "✓ Conectado"
                resultado.isSuccess -> "✗ Responde con error ${resultado.getOrNull()}"
                else -> "✗ No llega (¿Tailscale activado? ¿servidor encendido?)"
            }
        }
    }

    /** Título, línea de estado y botón. Devuelve la línea de estado. */
    private fun seccion(raiz: LinearLayout, titulo: String, boton: String, alPulsar: () -> Unit): TextView {
        raiz.addView(texto(titulo, 18f, Color.WHITE).apply { setPadding(0, 48, 0, 8) })
        val estado = texto("", 15f, GRIS)
        raiz.addView(estado)
        raiz.addView(
            Button(this).apply {
                text = boton
                setOnClickListener { alPulsar() }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 16 },
        )
        return estado
    }

    private fun texto(t: String, tam: Float, color: Int) = TextView(this).apply {
        text = t
        textSize = tam
        setTextColor(color)
        gravity = Gravity.START
    }

    private companion object {
        const val GRIS = 0xFFB8C4D6.toInt()
    }
}
