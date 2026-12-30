"""La voz de Jarvis con Google Cloud Text-to-Speech (voces Chirp 3 HD).

La clave va en .env (GOOGLE_TTS_API_KEY), nunca en la app: el móvil pide el audio al servidor.
Sin clave, o si Google falla, el móvil usa su voz de siempre.
"""

import base64
import logging
import threading

import httpx

log = logging.getLogger("jarvis")

URL = "https://texttospeech.googleapis.com/v1/text:synthesize"
MAX_CARACTERES = 2000  # una respuesta de Jarvis nunca debería acercarse a esto


class Voz:
    def __init__(self, clave: str, nombre: str, velocidad: float, al_usar=None, permitido=None):
        self._clave = clave
        self._nombre = nombre
        self._velocidad = velocidad
        # Para contar los caracteres del mes (control del gasto).
        self._al_usar = al_usar
        # Si devuelve False (cupo gratis del mes gastado), no se pide a Google: el móvil usa su voz.
        self._permitido = permitido
        # Frases cortas que se repiten mucho ("Dime.", "A mandar."): se guardan para no pagarlas otra vez.
        self._cache: dict[str, bytes] = {}
        self._cerrojo = threading.Lock()

    def sintetizar(self, texto: str) -> bytes | None:
        """El texto en MP3, o None si no se ha podido."""
        texto = texto.strip()[:MAX_CARACTERES]
        if not texto:
            return None
        corta = len(texto) <= 40
        if corta:
            with self._cerrojo:
                if texto in self._cache:
                    return self._cache[texto]
        if self._permitido and not self._permitido():
            return None
        try:
            r = httpx.post(
                URL,
                headers={"X-Goog-Api-Key": self._clave},
                json={
                    "input": {"text": texto},
                    "voice": {"languageCode": self._nombre[:5], "name": self._nombre},
                    "audioConfig": {"audioEncoding": "MP3", "speakingRate": self._velocidad},
                },
                timeout=10,
            )
            if r.status_code != 200:
                log.warning("Google TTS %s: %s", r.status_code, r.text[:300])
                return None
            audio = base64.b64decode(r.json()["audioContent"])
        except Exception as e:  # noqa: BLE001 - sin voz de Google, el móvil usa la suya
            log.warning("Google TTS no responde: %s", e)
            return None
        if self._al_usar:
            self._al_usar(len(texto))
        if corta:
            with self._cerrojo:
                if len(self._cache) < 200:
                    self._cache[texto] = audio
        return audio
