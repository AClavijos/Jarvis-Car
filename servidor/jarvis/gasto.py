"""Cuánto lleva gastado Jarvis este mes (Claude y la voz de Google) y el tope mensual.

Es una estimación con los tokens y caracteres que devuelve cada llamada; la factura real está en
platform.claude.com y en la consola de Google Cloud.
"""

from .memoria import Memoria

# Dólares por millón de tokens (entrada, salida), precios de la API de Anthropic.
# Haiku 5.5: hasta 100K tokens de entrada por petición (las de Jarvis no llegan ni de lejos).
PRECIOS_CLAUDE = {
    "claude-haiku-5-5": (0.10, 0.50),
    "claude-sonnet-5-5": (2.00, 10.00),
    "claude-opus-5-5": (4.00, 20.00),
}
# Escribir en la caché cuesta 1,25 veces la entrada (5 minutos); leer de ella, 0,1 veces.
FACTOR_CACHE_ESCRITA = 1.25
FACTOR_CACHE_LEIDA = 0.10


def del_mes(memoria: Memoria, precio_voz_millon: float, voz_gratis_mes: int) -> dict:
    """Gasto estimado del mes: {'claude': $, 'voz': $, 'caracteres_voz': n, 'total': $}."""
    claude = 0.0
    caracteres = 0
    for fila in memoria.uso_del_mes():
        if fila["servicio"] == "voz":
            caracteres += fila["caracteres"] or 0
            continue
        entrada, salida = PRECIOS_CLAUDE.get(fila["modelo"], PRECIOS_CLAUDE["claude-opus-5-5"])
        claude += (
            (fila["entrada"] or 0) * entrada
            + (fila["cache_escrita"] or 0) * entrada * FACTOR_CACHE_ESCRITA
            + (fila["cache_leida"] or 0) * entrada * FACTOR_CACHE_LEIDA
            + (fila["salida"] or 0) * salida
        ) / 1_000_000
    voz = max(0, caracteres - voz_gratis_mes) * precio_voz_millon / 1_000_000
    return {"claude": claude, "voz": voz, "caracteres_voz": caracteres, "total": claude + voz}


def en_palabras(dolares: float) -> str:
    """0.4321 -> 'cuarenta y tres céntimos'; 2.5 -> '2,50 dólares' (lo lee la voz)."""
    if dolares < 1:
        centimos = max(1, round(dolares * 100)) if dolares > 0 else 0
        return "nada" if centimos == 0 else f"{centimos} céntimos de dólar"
    return f"{dolares:.2f}".replace(".", ",") + " dólares"
