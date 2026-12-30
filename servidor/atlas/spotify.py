"""Spotify por su API oficial: buscar y reproducir en el móvil, pausar, pasar canción.

Necesita en .env SPOTIFY_CLIENT_ID, SPOTIFY_CLIENT_SECRET y SPOTIFY_REFRESH_TOKEN (este último
lo saca una vez el script spotify_login.py). Requiere Spotify Premium.
"""

import logging
import threading
import time

import httpx

log = logging.getLogger("jarvis")

API = "https://api.spotify.com/v1"
TOKEN = "https://accounts.spotify.com/api/token"
PERMISOS = "user-read-playback-state user-modify-playback-state playlist-read-private"

TIPOS = {"cancion": "track", "artista": "artist", "album": "album", "playlist": "playlist"}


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

    def poner(self, consulta: str, tipo: str) -> str:
        """Busca y reproduce en el móvil. Devuelve qué ha puesto."""
        dispositivo = self._dispositivo()
        uri, nombre = self._buscar(consulta, tipo)
        cuerpo = {"uris": [uri]} if uri.startswith("spotify:track:") else {"context_uri": uri}
        self._pedir("PUT", "/me/player/play", params={"device_id": dispositivo}, json=cuerpo)
        return nombre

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

    def _buscar(self, consulta: str, tipo: str) -> tuple[str, str]:
        """Devuelve la URI y una descripción de lo encontrado."""
        if tipo == "playlist":
            propia = self._playlist_propia(consulta)
            if propia:
                return propia

        tipos = [TIPOS[tipo]] if tipo in TIPOS else ["track", "artist", "playlist"]
        r = self._pedir(
            "GET", "/search",
            params={"q": consulta, "type": ",".join(tipos), "limit": 1, "market": "ES"},
        ).json()
        for t in tipos:
            elementos = [e for e in r.get(f"{t}s", {}).get("items", []) if e]
            if elementos:
                e = elementos[0]
                if t == "track":
                    artistas = ", ".join(a["name"] for a in e.get("artists", []))
                    return e["uri"], f"la canción {e['name']} de {artistas}"
                nombres = {"artist": "el artista", "album": "el álbum", "playlist": "la playlist"}
                return e["uri"], f"{nombres[t]} {e['name']}"
        raise ErrorSpotify(f"No he encontrado nada en Spotify para '{consulta}'.")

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
