"""Vincula Jarvis con tu cuenta de Spotify (una sola vez).

Antes: crea una app en https://developer.spotify.com/dashboard con la Redirect URI
http://127.0.0.1:8888/callback y pon en .env SPOTIFY_CLIENT_ID y SPOTIFY_CLIENT_SECRET.

Uso:  .venv\\Scripts\\python spotify_login.py
Abre el navegador, aceptas, y guarda SPOTIFY_REFRESH_TOKEN en .env (no lo muestra en pantalla).
"""

import http.server
import os
import secrets
import sys
import urllib.parse
import webbrowser
from pathlib import Path

import httpx
from dotenv import load_dotenv, set_key

from jarvis.spotify import PERMISOS, TOKEN

ENV = Path(__file__).resolve().parent / ".env"
REDIRECCION = "http://127.0.0.1:8888/callback"


def main() -> None:
    load_dotenv(ENV)
    client_id = os.environ.get("SPOTIFY_CLIENT_ID", "").strip()
    secreto = os.environ.get("SPOTIFY_CLIENT_SECRET", "").strip()
    if not client_id or not secreto:
        sys.exit("Faltan SPOTIFY_CLIENT_ID y SPOTIFY_CLIENT_SECRET en .env.")

    estado = secrets.token_urlsafe(16)
    url = "https://accounts.spotify.com/authorize?" + urllib.parse.urlencode({
        "client_id": client_id,
        "response_type": "code",
        "redirect_uri": REDIRECCION,
        "scope": PERMISOS,
        "state": estado,
    })
    recibido: dict[str, str] = {}

    class Manejador(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            q = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(self.path).query))
            recibido.update(q)
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write("Listo. Ya puedes cerrar esta pestaña.".encode())

        def log_message(self, *args):
            pass

    print("Abriendo el navegador para que aceptes el acceso de Jarvis a Spotify…")
    webbrowser.open(url)
    with http.server.HTTPServer(("127.0.0.1", 8888), Manejador) as servidor:
        while "code" not in recibido and "error" not in recibido:
            servidor.handle_request()

    if recibido.get("state") != estado or "code" not in recibido:
        sys.exit(f"No se ha podido vincular: {recibido.get('error', 'respuesta no válida')}.")

    r = httpx.post(
        TOKEN,
        data={"grant_type": "authorization_code", "code": recibido["code"], "redirect_uri": REDIRECCION},
        auth=(client_id, secreto),
    )
    if r.status_code != 200:
        sys.exit(f"Spotify ha rechazado el código ({r.status_code}): {r.text[:200]}")
    set_key(str(ENV), "SPOTIFY_REFRESH_TOKEN", r.json()["refresh_token"])
    print("Hecho: Spotify vinculado y guardado en .env. Reinicia el servidor de Jarvis.")


if __name__ == "__main__":
    main()
