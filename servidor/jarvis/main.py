"""Servidor HTTP de Jarvis (FastAPI).

Rutas:
  POST /sesion   -> saludo al abrir Jarvis (la conversación se crea con el primer mensaje).
  POST /mensaje  -> recibe lo que dice el usuario y devuelve la respuesta de Jarvis.
  POST /voz      -> un texto en MP3 con la voz de Google (para las frases que dice el móvil).
  GET  /salud    -> comprobar que el servidor está vivo.
"""

import base64
import logging
from contextlib import asynccontextmanager

import anthropic
from fastapi import BackgroundTasks, FastAPI, HTTPException, Response
from pydantic import BaseModel, Field

from . import personalidad
from .cerebro import Jarvis
from .config import cargar_config
from .consultas import Situacion
from .gasolineras import Punto

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
log = logging.getLogger("jarvis")

estado: dict[str, Jarvis] = {}


@asynccontextmanager
async def ciclo_de_vida(app: FastAPI):
    config = cargar_config()
    estado["jarvis"] = Jarvis(config)
    log.info("Jarvis listo con el modelo %s (esfuerzo %s)", config.modelo, config.esfuerzo)
    yield


app = FastAPI(title="Jarvis", lifespan=ciclo_de_vida)


class Posicion(BaseModel):
    latitud: float = Field(ge=-90, le=90)
    longitud: float = Field(ge=-180, le=180)

    def punto(self) -> Punto:
        return Punto(self.latitud, self.longitud)


class PeticionSesion(BaseModel):
    posicion: Posicion | None = None
    # De quién hay mensajes sin leer en el móvil (para el saludo).
    mensajes_de: list[str] = Field(default_factory=list, max_length=20)
    con_voz: bool = False


class RespuestaSesion(BaseModel):
    # None hasta el primer mensaje: abrir Jarvis sin decir nada no crea conversación.
    sesion_id: int | None
    respuesta: str
    # La respuesta en MP3 (base64) con la voz de Google, si la hay y se ha pedido.
    audio: str | None = None


class PeticionVoz(BaseModel):
    texto: str = Field(min_length=1, max_length=2000)


class MensajeRecibido(BaseModel):
    """Un mensaje que ha llegado al móvil (WhatsApp, Telegram, Discord…)."""

    conversacion: str = Field(max_length=20)
    app: str = Field(max_length=40)
    chat: str = Field(max_length=200)
    grupo: bool = False
    de: str = Field(max_length=200)
    texto: str = Field(max_length=2000)
    hora: str = Field(max_length=10)
    se_puede_responder: bool = True


class PeticionMensaje(BaseModel):
    texto: str = Field(min_length=1, max_length=4000)
    sesion_id: int | None = None
    # Dónde está el coche y adónde va (si Jarvis lo sabe): para las gasolineras de camino.
    posicion: Posicion | None = None
    destino: Posicion | None = None
    con_voz: bool = False
    # Mensajes que han llegado al móvil desde la petición anterior.
    recibidos: list[MensajeRecibido] = Field(default_factory=list, max_length=30)


class RespuestaMensaje(RespuestaSesion):
    # Lo que tiene que hacer el móvil después de decir la respuesta (música, navegación…).
    acciones: list[dict] = Field(default_factory=list)


def _audio(jarvis: Jarvis, texto: str, con_voz: bool) -> str | None:
    if not con_voz or jarvis.voz is None:
        return None
    mp3 = jarvis.voz.sintetizar(texto)
    return base64.b64encode(mp3).decode("ascii") if mp3 else None


@app.get("/salud")
def salud():
    jarvis = estado["jarvis"]
    return {"ok": True, "modelo": jarvis.config.modelo, "voz": jarvis.voz is not None}


@app.post("/sesion", response_model=RespuestaSesion)
def abrir_sesion(tareas: BackgroundTasks, peticion: PeticionSesion | None = None):
    jarvis = estado["jarvis"]
    peticion = peticion or PeticionSesion()
    saludo = jarvis.saludo(
        peticion.posicion.punto() if peticion.posicion else None,
        [n[:100] for n in peticion.mensajes_de],
    )
    # Las conversaciones anteriores se resumen después de contestar, para no retrasar el saludo.
    tareas.add_task(jarvis.resumir_pendientes)
    return RespuestaSesion(sesion_id=None, respuesta=saludo, audio=_audio(jarvis, saludo, peticion.con_voz))


@app.post("/voz")
def voz(peticion: PeticionVoz):
    jarvis = estado["jarvis"]
    mp3 = jarvis.voz.sintetizar(peticion.texto) if jarvis.voz else None
    if not mp3:
        raise HTTPException(503, "Sin voz de Google.")
    return Response(content=mp3, media_type="audio/mpeg")


@app.post("/mensaje", response_model=RespuestaMensaje)
def mensaje(peticion: PeticionMensaje, tareas: BackgroundTasks):
    jarvis = estado["jarvis"]
    recibidos = personalidad.texto_recibidos([m.model_dump() for m in peticion.recibidos])
    try:
        situacion = Situacion(
            posicion=peticion.posicion.punto() if peticion.posicion else None,
            destino=peticion.destino.punto() if peticion.destino else None,
        )
        sesion_id, respuesta, acciones = jarvis.responder(
            peticion.sesion_id, peticion.texto.strip(), recibidos, situacion
        )
    except anthropic.AuthenticationError:
        log.error("Clave de API no válida (revisa JARVIS_API_KEY)")
        raise HTTPException(500, "Tengo un problema con la clave de la API.") from None
    except anthropic.NotFoundError:
        log.error("Modelo no encontrado: %s", jarvis.config.modelo)
        raise HTTPException(500, "El modelo configurado no existe. Revisa config.toml.") from None
    except anthropic.RateLimitError:
        raise HTTPException(503, "Voy un poco saturado. Pregúntame otra vez en un momento.") from None
    except anthropic.BadRequestError as e:
        log.error("Petición rechazada por la API: %s", e.message)
        raise HTTPException(500, "La API ha rechazado la petición. Mira el log del servidor.") from None
    except anthropic.APIStatusError as e:
        log.error("Error de la API (%s): %s", e.status_code, e.message)
        raise HTTPException(503, "Ahora mismo no puedo pensar. Prueba en un momento.") from None
    except anthropic.APIConnectionError:
        log.error("Sin conexión con la API")
        raise HTTPException(503, "No llego a internet. Prueba en un momento.") from None

    # Si la conversación anterior se cerró por larga, se resume en segundo plano.
    tareas.add_task(jarvis.resumir_pendientes, excepto=sesion_id)
    return RespuestaMensaje(
        sesion_id=sesion_id,
        respuesta=respuesta,
        acciones=acciones,
        audio=_audio(jarvis, respuesta, peticion.con_voz),
    )
