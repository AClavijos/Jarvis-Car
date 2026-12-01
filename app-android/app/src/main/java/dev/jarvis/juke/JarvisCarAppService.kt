package dev.jarvis.juke

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/** Punto de entrada de Android Auto: crea la sesión y la pantalla de Jarvis. */
class JarvisCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // En las versiones de prueba se acepta cualquier anfitrión (también el emulador DHU).
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(): Session = object : Session() {
        private var pantalla: JarvisScreen? = null

        override fun onCreateScreen(intent: Intent): Screen = JarvisScreen(carContext).also { pantalla = it }

        // Jarvis ya estaba abierto y lo vuelven a abrir (por ejemplo, "abre Jarvis" a Gemini).
        override fun onNewIntent(intent: Intent) {
            pantalla?.alAbrir()
        }
    }
}
