"""Gasolineras más baratas de camino, con los precios oficiales del Ministerio de Industria.

Los datos (unas 11.500 estaciones, 12 MB) se descargan de la API pública del Geoportal de
Gasolineras, sin clave, y se guardan en memoria. Se renuevan en segundo plano cuando tienen más
de media hora; mientras tanto se usan los anteriores.

"De camino" es aproximado: el servidor no conoce la ruta de Waze, solo dónde estás y adónde vas.
Se buscan las estaciones cerca de la línea recta entre los dos puntos, por delante de ti. Sin
destino, las de alrededor.
"""

import logging
import math
import threading
import time
from dataclasses import dataclass

import httpx

log = logging.getLogger("atlas")

URL = (
    "https://sedeaplicaciones.minetur.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/"
    "EstacionesTerrestres/"
)
RENOVAR_CADA_S = 30 * 60

COMBUSTIBLES = {
    "gasolina95": "Precio Gasolina 95 E5",
    "gasolina98": "Precio Gasolina 98 E5",
    "diesel": "Precio Gasoleo A",
}

# Velocidad media supuesta para pasar minutos de desvío a kilómetros. Desviarse d km de la
# línea y volver son unos 2·d km: a ~50 km/h, 10 minutos dan para unos 4 km de separación.
KM_POR_MINUTO_DE_DESVIO = 0.4
MAX_DESVIO_MIN = 20


@dataclass(frozen=True)
class Punto:
    latitud: float
    longitud: float


@dataclass(frozen=True)
class Estacion:
    rotulo: str
    direccion: str
    municipio: str
    horario: str
    punto: Punto
    precios: dict[str, float]


def _municipio(texto: str) -> str:
    """'Garriga (La)' -> 'La Garriga'."""
    texto = texto.strip()
    if texto.endswith(")") and " (" in texto:
        nombre, articulo = texto[:-1].split(" (", 1)
        return f"{articulo} {nombre}"
    return texto


def _numero(texto: str) -> float | None:
    texto = (texto or "").strip().replace(",", ".")
    try:
        return float(texto) if texto else None
    except ValueError:
        return None


def _estacion(fila: dict) -> Estacion | None:
    lat = _numero(fila.get("Latitud", ""))
    lng = _numero(fila.get("Longitud (WGS84)", ""))
    if lat is None or lng is None or fila.get("Tipo Venta") != "P":  # R = solo para socios
        return None
    precios = {}
    for nombre, campo in COMBUSTIBLES.items():
        precio = _numero(fila.get(campo, ""))
        if precio:
            precios[nombre] = precio
    if not precios:
        return None
    return Estacion(
        rotulo=fila.get("Rótulo", "").strip().title(),
        direccion=fila.get("Dirección", "").strip().title(),
        municipio=_municipio(fila.get("Municipio", "")),
        horario=fila.get("Horario", "").strip(),
        punto=Punto(lat, lng),
        precios=precios,
    )


class Gasolineras:
    def __init__(self):
        self._estaciones: list[Estacion] = []
        self._descargadas = 0.0
        self._cerrojo = threading.Lock()
        self._descargando = False

    def precargar(self) -> None:
        """Descarga los datos en segundo plano (al arrancar el servidor)."""
        self._renovar_en_segundo_plano()

    def _renovar_en_segundo_plano(self) -> None:
        with self._cerrojo:
            if self._descargando:
                return
            self._descargando = True
        threading.Thread(target=self._descargar, name="gasolineras", daemon=True).start()

    def _descargar(self) -> None:
        try:
            r = httpx.get(URL, headers={"Accept": "application/json"}, timeout=60)
            r.raise_for_status()
            estaciones = [e for f in r.json()["ListaEESSPrecio"] if (e := _estacion(f))]
            with self._cerrojo:
                self._estaciones = estaciones
                self._descargadas = time.time()
            log.info("Gasolineras actualizadas: %s", len(estaciones))
        except Exception as e:  # noqa: BLE001 - un fallo aquí no debe tumbar nada
            log.warning("No se pudieron descargar las gasolineras: %s", e)
        finally:
            with self._cerrojo:
                self._descargando = False

    def _datos(self) -> list[Estacion]:
        if time.time() - self._descargadas > RENOVAR_CADA_S:
            if not self._estaciones:
                self._descargar()  # primera vez: hay que esperar
            else:
                self._renovar_en_segundo_plano()
        return self._estaciones

    def hay_datos(self) -> bool:
        """False si no se han podido descargar los precios (la web del Ministerio a veces cae)."""
        return bool(self._datos())

    def buscar(
        self,
        combustible: str,
        posicion: Punto,
        destino: Punto | None,
        desvio_max_min: int,
        precio_max: float | None,
        cuantas: int = 3,
        marca: str | None = None,
    ) -> tuple[list[tuple[Estacion, float, float]], int]:
        """Las más baratas de camino y el desvío con el que se han encontrado (minutos).

        Si con el desvío pedido no hay ninguna, se amplía solo (hasta 20 minutos) en vez de
        volver a preguntar a Claude: cada vuelta son segundos de espera.
        """
        desvio = desvio_max_min
        while True:
            encontradas = self._buscar(combustible, posicion, destino, desvio, precio_max, cuantas, marca)
            if encontradas or desvio >= MAX_DESVIO_MIN:
                return encontradas, desvio
            desvio = min(MAX_DESVIO_MIN, desvio * 2)

    def _buscar(
        self,
        combustible: str,
        posicion: Punto,
        destino: Punto | None,
        desvio_max_min: int,
        precio_max: float | None,
        cuantas: int,
        marca: str | None = None,
    ) -> list[tuple[Estacion, float, float]]:
        """(estación, precio, km desde aquí), de más barata a más cara."""
        margen_km = max(1.0, desvio_max_min * KM_POR_MINUTO_DE_DESVIO)
        buscada = marca.lower().strip() if marca else None
        candidatas = []
        for e in self._datos():
            precio = e.precios.get(combustible)
            if precio is None or (precio_max is not None and precio > precio_max):
                continue
            if buscada and buscada not in e.rotulo.lower():
                continue
            if destino is None:
                distancia = _km(posicion, e.punto)
                # Sin destino: alrededor, con el doble de margen (no hay que volver a la ruta).
                if distancia <= margen_km * 2:
                    candidatas.append((e, precio, distancia))
                continue
            avance, separacion = _sobre_el_tramo(posicion, destino, e.punto)
            if -0.5 <= avance and separacion <= margen_km:
                candidatas.append((e, precio, _km(posicion, e.punto)))
        candidatas.sort(key=lambda c: (c[1], c[2]))
        return candidatas[:cuantas]


def _xy(origen: Punto, p: Punto) -> tuple[float, float]:
    """Kilómetros al este y al norte de `origen` (aproximación plana, vale para unas decenas de km)."""
    x = (p.longitud - origen.longitud) * 111.32 * math.cos(math.radians(origen.latitud))
    y = (p.latitud - origen.latitud) * 110.57
    return x, y


def _km(a: Punto, b: Punto) -> float:
    x, y = _xy(a, b)
    return math.hypot(x, y)


def _sobre_el_tramo(a: Punto, b: Punto, p: Punto) -> tuple[float, float]:
    """Cuánto avanza p a lo largo del tramo a→b (km, desde a) y a qué distancia queda de él (km)."""
    bx, by = _xy(a, b)
    px, py = _xy(a, p)
    largo = math.hypot(bx, by)
    if largo < 0.1:
        return 0.0, math.hypot(px, py)
    ux, uy = bx / largo, by / largo
    avance = px * ux + py * uy
    if avance > largo:  # pasado el destino: distancia al destino
        return avance, math.hypot(px - bx, py - by)
    return avance, abs(px * uy - py * ux)
