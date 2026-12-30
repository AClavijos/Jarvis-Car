"""Carga config.toml y la clave de API del .env."""

import os
import tomllib
from dataclasses import dataclass
from pathlib import Path
from zoneinfo import ZoneInfo

from dotenv import load_dotenv

CARPETA_SERVIDOR = Path(__file__).resolve().parent.parent


@dataclass(frozen=True)
class Config:
    api_key: str
    modelo: str
    esfuerzo: str
    max_tokens: int
    modelo_resumen: str
    esfuerzo_resumen: str
    base_de_datos: Path
    max_datos_en_contexto: int
    max_resumenes_en_contexto: int
    max_turnos_por_sesion: int
    zona_horaria: ZoneInfo
    # (client_id, client_secret, refresh_token), o None si Spotify no está vinculado.
    spotify: tuple[str, str, str] | None = None
    # Gasto: tope mensual en dólares (0 = sin tope) y precio de la voz de Google.
    tope_mensual_usd: float = 5.0
    precio_voz_millon: float = 30.0
    voz_gratis_mes: int = 1_000_000
    # Voz de Google Cloud: clave (None = el móvil usa su voz), nombre y velocidad.
    voz_clave: str | None = None
    voz_nombre: str = "es-ES-Chirp3-HD-Charon"
    voz_velocidad: float = 1.0


def _spotify() -> tuple[str, str, str] | None:
    claves = ("SPOTIFY_CLIENT_ID", "SPOTIFY_CLIENT_SECRET", "SPOTIFY_REFRESH_TOKEN")
    valores = tuple(os.environ.get(c, "").strip() for c in claves)
    return valores if all(valores) else None


def cargar_config() -> Config:
    load_dotenv(CARPETA_SERVIDOR / ".env")
    api_key = os.environ.get("JARVIS_API_KEY", "").strip()
    if not api_key:
        raise RuntimeError(
            "Falta JARVIS_API_KEY. Copia .env.example como .env y pon tu clave."
        )

    ruta = Path(os.environ.get("JARVIS_CONFIG", CARPETA_SERVIDOR / "config.toml"))
    with open(ruta, "rb") as f:
        datos = tomllib.load(f)

    cerebro = datos["cerebro"]
    memoria = datos["memoria"]
    general = datos["general"]
    gasto = datos.get("gasto", {})
    voz = datos.get("voz", {})

    return Config(
        api_key=api_key,
        modelo=cerebro["modelo"],
        esfuerzo=cerebro["esfuerzo"],
        max_tokens=int(cerebro["max_tokens"]),
        modelo_resumen=cerebro.get("modelo_resumen", cerebro["modelo"]),
        esfuerzo_resumen=cerebro.get("esfuerzo_resumen", "low"),
        base_de_datos=CARPETA_SERVIDOR / memoria["base_de_datos"],
        max_datos_en_contexto=int(memoria["max_datos_en_contexto"]),
        max_resumenes_en_contexto=int(memoria["max_resumenes_en_contexto"]),
        max_turnos_por_sesion=int(memoria["max_turnos_por_sesion"]),
        zona_horaria=ZoneInfo(general["zona_horaria"]),
        spotify=_spotify(),
        tope_mensual_usd=float(gasto.get("tope_mensual_usd", 5.0)),
        precio_voz_millon=float(gasto.get("precio_voz_millon", 30.0)),
        voz_gratis_mes=int(gasto.get("voz_gratis_mes", 1_000_000)),
        voz_clave=os.environ.get("GOOGLE_TTS_API_KEY", "").strip() or None,
        voz_nombre=voz.get("nombre", "es-ES-Chirp3-HD-Charon"),
        voz_velocidad=float(voz.get("velocidad", 1.0)),
    )
