"""El tiempo para el saludo, con Open-Meteo (gratis y sin clave)."""

import logging

import httpx

log = logging.getLogger("jarvis")

URL = "https://api.open-meteo.com/v1/forecast"

# Códigos WMO de Open-Meteo, en pocas palabras.
_CIELO = {
    0: "despejado", 1: "casi despejado", 2: "algo nublado", 3: "nublado",
    45: "niebla", 48: "niebla",
    51: "llovizna", 53: "llovizna", 55: "llovizna", 56: "llovizna", 57: "llovizna",
    61: "lluvia", 63: "lluvia", 65: "lluvia fuerte", 66: "lluvia", 67: "lluvia fuerte",
    71: "nieve", 73: "nieve", 75: "nieve fuerte", 77: "nieve",
    80: "chubascos", 81: "chubascos", 82: "chubascos fuertes",
    85: "nieve", 86: "nieve fuerte",
    95: "tormenta", 96: "tormenta", 99: "tormenta",
}
_LLUVIA = {51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99}


def resumen(latitud: float, longitud: float, zona: str) -> str | None:
    """Algo como "Doce grados, nublado. Lluvia a las seis." o None si no se puede saber."""
    try:
        r = httpx.get(
            URL,
            params={
                "latitude": f"{latitud:.3f}",
                "longitude": f"{longitud:.3f}",
                "current": "temperature_2m,weather_code",
                "hourly": "weather_code",
                "forecast_hours": 8,
                "timezone": zona,
            },
            timeout=3,
        )
        r.raise_for_status()
        d = r.json()
    except Exception as e:  # noqa: BLE001 - sin tiempo, el saludo sale igual
        log.warning("Sin datos del tiempo: %s", e)
        return None

    actual = d["current"]
    grados = round(actual["temperature_2m"])
    codigo = actual["weather_code"]
    frase = f"{grados} grados, {_CIELO.get(codigo, 'nublado')}."
    if codigo not in _LLUVIA:
        # La primera hora con lluvia en las próximas ocho.
        for hora, c in zip(d["hourly"]["time"], d["hourly"]["weather_code"]):
            if c in _LLUVIA:
                h = int(hora[11:13])
                frase += f" {_CIELO[c].capitalize()} a las {h if h <= 12 else h - 12}."
                break
    return frase
