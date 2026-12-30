"""Coordenadas de un pueblo o ciudad de España, con el geocodificador de Open-Meteo (gratis, sin clave).

Solo localidades, no calles: basta para saber hacia dónde vas al buscar gasolineras de camino.
"""

import logging
import httpx

from .gasolineras import Punto

log = logging.getLogger("jarvis")

URL = "https://geocoding-api.open-meteo.com/v1/search"

_encontradas: dict[str, Punto] = {}  # solo los aciertos: un fallo de red no se queda guardado


def localidad(nombre: str) -> Punto | None:
    nombre = nombre.strip()
    if not nombre:
        return None
    if nombre.lower() in _encontradas:
        return _encontradas[nombre.lower()]
    # "Granja Can Roger, Cardedeu" -> se prueba también con lo que va tras la última coma.
    for intento in dict.fromkeys([nombre, nombre.split(",")[-1].strip()]):
        try:
            r = httpx.get(
                URL,
                params={"name": intento, "count": 1, "language": "es", "countryCode": "ES"},
                timeout=4,
            )
            r.raise_for_status()
            resultados = r.json().get("results") or []
        except Exception as e:  # noqa: BLE001 - sin coordenadas, se busca alrededor
            log.warning("Sin coordenadas para %r: %s", intento, e)
            return None
        if resultados:
            punto = Punto(resultados[0]["latitude"], resultados[0]["longitude"])
            if len(_encontradas) < 500:
                _encontradas[nombre.lower()] = punto
            return punto
    return None
