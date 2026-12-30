"""Herramientas de consulta que resuelve el servidor: gasolineras y gasto del mes."""

from dataclasses import dataclass

from . import gasto, lugares
from .gasolineras import COMBUSTIBLES, Gasolineras, Punto
from .herramientas import ErrorHerramienta
from .memoria import Memoria

HERRAMIENTAS = [
    {
        "name": "buscar_gasolinera",
        "description": (
            "Busca las gasolineras más baratas de camino, desde donde está ahora (la ubicación "
            "del móvil) hacia su destino, con los precios oficiales de hoy. Devuelve hasta tres, "
            "de más barata a más cara. Con poner_parada, la más barata se manda ya a Waze como "
            "parada (no hace falta anadir_parada)."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "combustible": {
                    "type": "string",
                    "enum": list(COMBUSTIBLES),
                    "description": "Lo que pide. Si no lo dice, mira en tu memoria qué gasta su coche.",
                },
                "desvio_max_min": {
                    "type": "integer",
                    "description": "Minutos que acepta desviarse. Si no lo dice, 10. Si no hay, se amplía solo.",
                },
                "precio_max": {
                    "type": "number",
                    "description": "Precio máximo por litro en euros, si lo dice (1.30 = uno treinta).",
                },
                "destino": {
                    "type": "string",
                    "description": (
                        "Pueblo o ciudad adonde va si lo ha dicho en esta conversación "
                        "('Badalona'), o el pueblo de la gasolinera que pregunta ('la Repsol de "
                        "Cardedeu' → 'Cardedeu'); sin él busca alrededor, y puede ser hacia atrás. "
                        "Cadena vacía solo si no ha dicho ningún pueblo (se usa el destino de Waze)."
                    ),
                },
                "poner_parada": {
                    "type": "boolean",
                    "description": "True para mandar la más barata como parada. False si quiere elegir él.",
                },
                "marca": {
                    "type": "string",
                    "description": (
                        "Solo las de esta marca o nombre si la pide ('Repsol', 'Bonarea', "
                        "'Plenoil'). Cadena vacía si le vale cualquiera."
                    ),
                },
            },
            "required": ["combustible", "desvio_max_min", "destino", "poner_parada", "marca"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "consultar_gasto",
        "description": "Cuánto lleva gastado Atlas este mes (Claude y la voz) y el tope mensual.",
        "input_schema": {"type": "object", "properties": {}, "additionalProperties": False},
        "strict": True,
    },
]
NOMBRES = {h["name"] for h in HERRAMIENTAS}


@dataclass(frozen=True)
class Situacion:
    """Lo que manda el móvil con cada mensaje: dónde estás y adónde vas (si lo sabe)."""

    posicion: Punto | None = None
    destino: Punto | None = None


@dataclass(frozen=True)
class Precios:
    tope_mensual_usd: float
    precio_voz_millon: float
    voz_gratis_mes: int


_UNIDADES = (
    "cero uno dos tres cuatro cinco seis siete ocho nueve diez once doce trece catorce quince "
    "dieciséis diecisiete dieciocho diecinueve veinte veintiuno veintidós veintitrés "
    "veinticuatro veinticinco veintiséis veintisiete veintiocho veintinueve"
).split()
_DECENAS = {3: "treinta", 4: "cuarenta", 5: "cincuenta", 6: "sesenta", 7: "setenta", 8: "ochenta", 9: "noventa"}


def _numero(n: int) -> str:
    if n < 30:
        return _UNIDADES[n]
    decena, unidad = divmod(n, 10)
    return _DECENAS[decena] + ("" if unidad == 0 else f" y {_UNIDADES[unidad]}")


def precio_dicho(precio: float) -> str:
    """1.239 -> 'uno veinticuatro' (así se dice el precio de la gasolina)."""
    centimos = round(precio * 100)
    euros, resto = divmod(centimos, 100)
    if resto == 0:
        return f"{_numero(euros)} euros"
    return f"{_numero(euros)} {_numero(resto)}"


def ejecutar(
    nombre: str,
    entrada: dict,
    situacion: Situacion,
    gasolineras: Gasolineras,
    memoria: Memoria,
    precios: Precios,
    para_el_movil: list[dict],
) -> str:
    if nombre == "buscar_gasolinera":
        if situacion.posicion is None:
            raise ErrorHerramienta(
                "El móvil no ha mandado la ubicación (¿falta el permiso de ubicación?)."
            )
        if not gasolineras.hay_datos():
            raise ErrorHerramienta(
                "Ahora no tengo los precios: la web del Ministerio no responde. Dile solo eso."
            )
        # El destino que dice ahora manda sobre el que tenga Waze.
        destino = situacion.destino
        nombre_destino = str(entrada.get("destino") or "").strip()
        if nombre_destino:
            destino = lugares.localidad(nombre_destino) or destino
        pedido = max(1, int(entrada.get("desvio_max_min") or 10))
        marca = str(entrada.get("marca") or "").strip()
        encontradas, desvio = gasolineras.buscar(
            combustible=str(entrada["combustible"]),
            posicion=situacion.posicion,
            destino=destino,
            desvio_max_min=pedido,
            precio_max=entrada.get("precio_max"),
            marca=marca or None,
        )
        if not encontradas:
            de_marca = f" de {marca}" if marca else ""
            return f"Ninguna{de_marca} cumple eso a menos de {desvio} minutos de su camino."
        lineas = [
            "Solo son las más baratas de su camino, no todas: no digas que una gasolinera no "
            "existe porque no esté aquí."
        ]
        if marca:
            lineas.append(f"Solo las de {marca}.")
        if destino is None:
            lineas.append("No sé adónde va: son las de alrededor.")
        if desvio > pedido:
            lineas.append(f"A {pedido} minutos no había ninguna; estas son a menos de {desvio}.")
        lineas.append("De más barata a más cara (precio: dilo tal cual entre comillas):")
        for e, precio, km in encontradas:
            horario = "" if "24H" in e.horario else f", horario {e.horario}"
            lineas.append(
                f"- {e.rotulo}, {e.direccion}, {e.municipio}: «{precio_dicho(precio)}» "
                f"({precio:.3f} €/l), a {km:.0f} km de aquí{horario}"
            )
        if entrada.get("poner_parada"):
            e = encontradas[0][0]
            para_el_movil.append({"accion": "anadir_parada", "lugar": f"{e.rotulo}, {e.direccion}, {e.municipio}"})
            lineas.append(
                f"La primera ({e.rotulo} de {e.municipio}) ya va a Waze como parada: di marca, "
                "pueblo y precio, y termina con 'Toca Añadir parada.'"
            )
        return "\n".join(lineas)

    if nombre == "consultar_gasto":
        g = gasto.del_mes(memoria, precios.precio_voz_millon, precios.voz_gratis_mes)
        return (
            f"Este mes: {gasto.en_palabras(g['total'])} en total "
            f"(Claude {gasto.en_palabras(g['claude'])}, voz {g['caracteres_voz']} caracteres, "
            f"{gasto.en_palabras(g['voz'])}). Tope mensual: {gasto.en_palabras(precios.tope_mensual_usd)}."
        )

    raise ErrorHerramienta(f"Herramienta desconocida: {nombre}")
