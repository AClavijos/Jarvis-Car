"""Spotify por su API oficial: buscar y reproducir en el móvil, pausar, pasar canción.

Necesita en .env SPOTIFY_CLIENT_ID, SPOTIFY_CLIENT_SECRET y SPOTIFY_REFRESH_TOKEN (este último
lo saca una vez el script spotify_login.py). Requiere Spotify Premium.
"""

import logging
import random
import re
import threading
import time
import unicodedata
from difflib import SequenceMatcher

import httpx

log = logging.getLogger("atlas")

API = "https://api.spotify.com/v1"
TOKEN = "https://accounts.spotify.com/api/token"
# user-library-read: para "mis canciones que me gustan" (hay que volver a vincular con
# spotify_login.py si el refresh token se sacó antes de añadirlo).
PERMISOS = (
    "user-read-playback-state user-modify-playback-state playlist-read-private user-library-read"
)

TIPOS = {
    "cancion": ["track"],
    "artista": ["artist"],
    "album": ["album"],
    "playlist": ["playlist"],
    "podcast": ["show", "episode"],
    "cualquiera": ["track", "artist", "playlist", "show"],
}
NOMBRES_TIPO = {
    "track": "la canción", "artist": "el artista", "album": "el álbum",
    "playlist": "la playlist", "show": "el podcast", "episode": "el episodio",
}
# Cuántas canciones guardadas se mandan a la vez (la API admite unas 100 por petición).
MAX_GUARDADAS = 100
PREFERENCIA = {"artist": 3, "show": 3, "playlist": 2, "album": 2, "track": 1, "episode": 0}
# Por debajo de esto, lo encontrado no se parece a lo pedido y se avisa a Claude.
PARECIDO_MINIMO = 0.7

_SIN_PESO = {
    "de", "del", "la", "el", "los", "las", "y", "a", "en", "mi", "mis", "un", "una", "ponme",
    "pon", "cancion", "canciones", "playlist", "lista", "podcast", "album", "disco", "artista",
}


def _palabras(texto: str) -> list[str]:
    texto = unicodedata.normalize("NFKD", texto.lower())
    texto = "".join(c for c in texto if not unicodedata.combining(c))
    return [p for p in re.split(r"[^a-z0-9ñ]+", texto) if p]


def parecido(pedido: str, encontrado: str) -> float:
    """Qué parte de lo pedido (palabras con peso) aparece en lo encontrado, de 0 a 1."""
    pedidas = [p for p in _palabras(pedido) if p not in _SIN_PESO] or _palabras(pedido)
    halladas = _palabras(encontrado)
    if not pedidas:
        return 1.0
    aciertos = 0.0
    for p in pedidas:
        mejor = max((SequenceMatcher(None, p, h).ratio() for h in halladas), default=0.0)
        aciertos += 1.0 if mejor >= 0.8 else 0.0
    return aciertos / len(pedidas)


class ErrorSpotify(Exception):
    """Mensaje que se le devuelve a Claude para que se lo explique al usuario."""


class Spotify:
    def __init__(self, client_id: str, client_secret: str, refresh_token: str):
        self._id = client_id
        self._secreto = client_secret
        self._refresh = refresh_token
        self._token = ""
        self._caduca = 0.0
        self._cerrojo = threading.Lock()
        self._http = httpx.Client(timeout=10)

    # ---------- Órdenes ----------

    def poner(self, consulta: str, tipo: str) -> tuple[str, float]:
        """Busca y reproduce en el móvil. Devuelve qué ha puesto y cuánto se parece a lo pedido."""
        dispositivo = self._dispositivo()
        if tipo == "mis_canciones":
            return self._poner_guardadas(dispositivo), 1.0
        uri, nombre, parecido_ = self._buscar(consulta, tipo)
        cuerpo = (
            {"uris": [uri]}
            if uri.startswith(("spotify:track:", "spotify:episode:"))
            else {"context_uri": uri}
        )
        self._pedir("PUT", "/me/player/play", params={"device_id": dispositivo}, json=cuerpo)
        return nombre, parecido_

    def _poner_guardadas(self, dispositivo: str) -> str:
        """Sus canciones que le gustan, en aleatorio. La API no deja reproducir esa lista
        como tal, así que se mandan sus canciones (hasta MAX_GUARDADAS, al azar)."""
        uris: list[str] = []
        ruta, params = "/me/tracks", {"limit": 50, "market": "ES"}
        while ruta and len(uris) < 500:  # unas 500 bastan para elegir al azar
            r = self._pedir("GET", ruta, params=params).json()
            uris += [i["track"]["uri"] for i in r.get("items", []) if i and i.get("track")]
            siguiente = r.get("next")
            ruta, params = (siguiente.removeprefix(API), None) if siguiente else (None, None)
        if not uris:
            raise ErrorSpotify("No tiene canciones guardadas en Spotify (o falta volver a vincular Spotify).")
        random.shuffle(uris)
        self._pedir(
            "PUT", "/me/player/play", params={"device_id": dispositivo},
            json={"uris": uris[:MAX_GUARDADAS]},
        )
        return "sus canciones que le gustan, en aleatorio"

    def controlar(self, orden: str) -> None:
        rutas = {
            "pausar": ("PUT", "/me/player/pause"),
            "reanudar": ("PUT", "/me/player/play"),
            "siguiente": ("POST", "/me/player/next"),
            "anterior": ("POST", "/me/player/previous"),
        }
        if orden not in rutas:
            raise ErrorSpotify(f"Orden desconocida: {orden}.")
        metodo, ruta = rutas[orden]
        self._pedir(metodo, ruta, params={"device_id": self._dispositivo()})

    # ---------- Búsqueda ----------

    def _buscar(self, consulta: str, tipo: str) -> tuple[str, str, float]:
        """La URI, una descripción de lo encontrado y cuánto se parece a lo pedido.

        Se piden varios resultados por tipo y se queda el que más se parece a lo pedido (el
        primero de Spotify no siempre lo es: "Natos y Waor" daba "Hijos de la Ruina").
        """
        if tipo == "playlist":
            propia = self._playlist_propia(consulta)
            if propia:
                return propia[0], propia[1], 1.0

        if tipo == "cualquiera" and "podcast" in _palabras(consulta):
            tipo = "podcast"
        tipos = TIPOS.get(tipo, TIPOS["cualquiera"])
        r = self._pedir(
            "GET", "/search",
            params={"q": consulta, "type": ",".join(tipos), "limit": 5, "market": "ES"},
        ).json()
        pedido = " ".join(_palabras(consulta))
        # Orden: se parece más (palabras), luego nombre más exacto, luego el tipo (con el mismo
        # nombre, mejor el artista o el podcast que una canción suelta o un episodio), luego lo
        # primero de Spotify.
        mejor: tuple[float, float, int, int, str, str] | None = None
        orden = 0
        for t in tipos:
            for e in (r.get(f"{t}s") or {}).get("items", []) or []:
                if not e:
                    continue
                if t == "track":
                    artistas = ", ".join(a["name"] for a in e.get("artists", []))
                    texto, descripcion = f"{e['name']} {artistas}", f"la canción {e['name']} de {artistas}"
                else:
                    texto, descripcion = e["name"], f"{NOMBRES_TIPO[t]} {e['name']}"
                exacto = SequenceMatcher(None, pedido, " ".join(_palabras(e["name"]))).ratio()
                candidato = (
                    parecido(consulta, texto), round(exacto, 1), PREFERENCIA[t], -orden,
                    e["uri"], descripcion,
                )
                orden += 1
                if mejor is None or candidato[:4] > mejor[:4]:
                    mejor = candidato
        if mejor is None:
            raise ErrorSpotify(f"No he encontrado nada en Spotify para '{consulta}'.")
        return mejor[4], mejor[5], mejor[0]

    def _playlist_propia(self, consulta: str) -> tuple[str, str] | None:
        """Busca entre las playlists del usuario (las suyas y las que sigue)."""
        buscada = consulta.lower().removeprefix("mi playlist").strip()
        r = self._pedir("GET", "/me/playlists", params={"limit": 50}).json()
        for p in r.get("items", []):
            if p and buscada and buscada in p["name"].lower():
                return p["uri"], f"tu playlist {p['name']}"
        return None

    # ---------- Dispositivo ----------

    def _dispositivo(self) -> str:
        """El móvil (o el dispositivo activo) donde suena Spotify."""
        dispositivos = self._pedir("GET", "/me/player/devices").json().get("devices", [])
        if not dispositivos:
            raise ErrorSpotify(
                "Spotify no está abierto en el móvil. Que lo abra una vez y te lo vuelva a pedir."
            )
        movil = next((d for d in dispositivos if d.get("type") == "Smartphone"), None)
        activo = next((d for d in dispositivos if d.get("is_active")), None)
        return (movil or activo or dispositivos[0])["id"]

    # ---------- HTTP ----------

    def _pedir(self, metodo: str, ruta: str, **kwargs) -> httpx.Response:
        try:
            r = self._http.request(
                metodo, API + ruta, headers={"Authorization": f"Bearer {self._acceso()}"}, **kwargs
            )
        except httpx.HTTPError as e:
            log.warning("Spotify sin conexión: %s", e)
            raise ErrorSpotify("No llego a Spotify ahora mismo.") from None
        if r.status_code == 404 and ruta.startswith("/me/player"):
            raise ErrorSpotify("Spotify no está abierto en el móvil. Que lo abra y te lo vuelva a pedir.")
        if r.status_code == 403:
            log.warning("Spotify 403 en %s: %s", ruta, r.text[:300])
            raise ErrorSpotify("Spotify no me deja hacer eso ahora mismo.")
        if r.status_code >= 400:
            log.warning("Spotify %s en %s: %s", r.status_code, ruta, r.text[:300])
            raise ErrorSpotify("Spotify ha dado un error.")
        return r

    def _acceso(self) -> str:
        """Token de acceso, renovado con el refresh token cuando caduca (cada hora)."""
        with self._cerrojo:
            if time.time() < self._caduca - 60:
                return self._token
            try:
                r = self._http.post(
                    TOKEN,
                    data={"grant_type": "refresh_token", "refresh_token": self._refresh},
                    auth=(self._id, self._secreto),
                )
            except httpx.HTTPError:
                raise ErrorSpotify("No llego a Spotify ahora mismo.") from None
            if r.status_code != 200:
                log.error("Spotify no renueva el token (%s): %s", r.status_code, r.text[:300])
                raise ErrorSpotify("Tengo un problema con la cuenta de Spotify. Hay que volver a vincularla.")
            datos = r.json()
            self._token = datos["access_token"]
            self._caduca = time.time() + datos.get("expires_in", 3600)
            # Spotify puede dar un refresh token nuevo; el viejo sigue valiendo, así que basta con usarlo.
            self._refresh = datos.get("refresh_token", self._refresh)
            return self._token
