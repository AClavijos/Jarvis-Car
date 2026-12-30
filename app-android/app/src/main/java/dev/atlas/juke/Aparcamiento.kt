package dev.jarvis.juke

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** Dónde aparcaste: se guarda al desconectarse el móvil del Bluetooth del coche. Todo en el móvil. */
object Aparcamiento {

    private const val TAG = "JarvisAparcamiento"
    private const val PREFS = "aparcamiento"
    private const val CANAL = "aparcamiento"
    private const val AVISO = 2

    data class Sitio(val punto: Punto, val direccion: String?, val hora: Long)

    // ---------- El coche ----------

    /** Dirección Bluetooth del coche elegido, o null. */
    fun coche(context: Context): String? = prefs(context).getString("coche", null)

    fun nombreCoche(context: Context): String? = prefs(context).getString("coche_nombre", null)

    fun elegirCoche(context: Context, direccion: String, nombre: String) {
        prefs(context).edit().putString("coche", direccion).putString("coche_nombre", nombre).apply()
    }

    // ---------- El sitio ----------

    fun ultimo(context: Context): Sitio? {
        val p = prefs(context)
        if (!p.contains("lat")) return null
        return Sitio(
            Punto(p.getFloat("lat", 0f).toDouble(), p.getFloat("lng", 0f).toDouble()),
            p.getString("direccion", null),
            p.getLong("hora", 0),
        )
    }

    /** Abre el mapa con el coche marcado. */
    fun intentMapa(sitio: Sitio): Intent {
        val (lat, lng) = sitio.punto.let { String.format(Locale.US, "%.6f", it.latitud) to String.format(Locale.US, "%.6f", it.longitud) }
        return Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lng?q=$lat,$lng(Coche)"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Guarda dónde está el móvil ahora como sitio del coche y lo avisa con una notificación. */
    suspend fun guardar(context: Context) {
        val punto = Ubicacion.actual(context, maxMs = 8_000)
        if (punto == null) {
            Log.w(TAG, "Bajada del coche, pero sin ubicación (¿permiso «todo el tiempo»?)")
            return
        }
        val direccion = direccion(context, punto)
        val sitio = Sitio(punto, direccion, System.currentTimeMillis())
        prefs(context).edit()
            .putFloat("lat", punto.latitud.toFloat())
            .putFloat("lng", punto.longitud.toFloat())
            .putString("direccion", direccion)
            .putLong("hora", sitio.hora)
            .apply()
        Log.i(TAG, "Coche aparcado en ${direccion ?: punto}")
        avisar(context, sitio)
    }

    private suspend fun direccion(context: Context, punto: Punto): String? =
        withTimeoutOrNull(4_000) {
            suspendCancellableCoroutine { cont ->
                try {
                    Geocoder(context, Locale.forLanguageTag("es-ES"))
                        .getFromLocation(punto.latitud, punto.longitud, 1) { lista ->
                            val a = lista.firstOrNull()
                            val texto = a?.let { listOfNotNull(it.thoroughfare, it.subThoroughfare).joinToString(" ").ifBlank { null } }
                                ?.let { calle -> listOfNotNull(calle, a.locality).joinToString(", ") }
                            if (cont.isActive) cont.resume(texto)
                        }
                } catch (e: Exception) {
                    Log.w(TAG, "Sin dirección", e)
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    private fun avisar(context: Context, sitio: Sitio) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL, "Dónde has aparcado", NotificationManager.IMPORTANCE_LOW),
        )
        val abrir = PendingIntent.getActivity(
            context, 0, intentMapa(sitio), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            AVISO,
            NotificationCompat.Builder(context, CANAL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Coche aparcado")
                .setContentText(sitio.direccion ?: "Toca para verlo en el mapa")
                .setContentIntent(abrir)
                .setAutoCancel(false)
                .build(),
        )
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Avisa cuando el móvil se desconecta de un Bluetooth; si es el del coche, guarda el sitio. */
class AlBajarDelCoche : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        val dispositivo = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (dispositivo.address != Aparcamiento.coche(context)) return
        val pendiente = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                Aparcamiento.guardar(context.applicationContext)
            } finally {
                pendiente.finish()
            }
        }
    }
}
