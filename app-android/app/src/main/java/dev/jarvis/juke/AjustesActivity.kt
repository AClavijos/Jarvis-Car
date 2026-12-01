package dev.jarvis.juke

import android.Manifest
import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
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
 * La pantalla de Jarvis en el móvil (no en el coche): permisos y estado del servidor.
 * Además le da a Jarvis un icono en el móvil, para que el asistente de Google sepa que existe.
 */
class AjustesActivity : Activity() {

    private val ambito = CoroutineScope(Dispatchers.Main)
    private lateinit var estadoNotificaciones: TextView
    private lateinit var estadoMicro: TextView
    private lateinit var estadoServidor: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // "Pon … en Jarvis" dicho al asistente: en vez de abrir esta pantalla, empieza a escuchar.
        if (intent?.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            Log.i("JarvisAjustes", "Búsqueda por voz: '${intent.getStringExtra(SearchManager.QUERY)}'")
            TarjetaJarvis.alPulsar?.invoke(TarjetaJarvis.Boton.EMPEZAR)
            finish()
            return
        }
        val margen = (24 * resources.displayMetrics.density).toInt()

        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margen, margen * 3, margen, margen)
            setBackgroundColor(getColor(R.color.jarvis_fondo))
        }
        raiz.addView(texto("Jarvis", 32f, getColor(R.color.jarvis_acento)))
        raiz.addView(texto("Versión ${packageManager.getPackageInfo(packageName, 0).versionName} · se usa desde Android Auto", 14f, GRIS))

        estadoNotificaciones = seccion(raiz, "Acceso a notificaciones", "Abrir ajustes") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        estadoMicro = seccion(raiz, "Micrófono", "Dar permiso") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        estadoServidor = seccion(raiz, "Servidor (${BuildConfig.SERVIDOR_URL})", "Probar") { probarServidor() }

        setContentView(raiz, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    override fun onResume() {
        super.onResume()
        estadoNotificaciones.text =
            if (Buzon.tieneAcceso(this)) "✓ Activado: puede leerte los mensajes" else "✗ Desactivado: no te leerá los mensajes"
        estadoMicro.text =
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                "✓ Concedido"
            } else {
                "✗ Sin permiso"
            }
        probarServidor()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onResume()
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
