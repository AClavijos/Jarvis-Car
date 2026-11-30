"""Servidor HTTP de Jarvis (FastAPI).

Rutas:
  POST /sesion   -> abre una conversación nueva y devuelve el saludo.
  POST /mensaje  -> recibe lo que dice el usuario y devuelve la respuesta de Jarvis.
  GET  /salud    -> comprobar que el servidor está vivo.
"""

import logging
from contextlib import asynccontextmanager

import anthropic
from fastapi import BackgroundTasks, FastAPI, HTTPException
from pydantic import BaseModel, Field

from .cerebro import Jarvis
from .config import cargar_config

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


class RespuestaSesion(BaseModel):
    sesion_id: int
    respuesta: str


class PeticionMensaje(BaseModel):
    texto: str = Field(min_length=1, max_length=4000)
    sesion_id: int | None = None


@app.get("/salud")
def salud():
    return {"ok": True, "modelo": estado["jarvis"].config.modelo}


@app.post("/sesion", response_model=RespuestaSesion)
def abrir_sesion(tareas: BackgroundTasks):
    jarvis = estado["jarvis"]
    sesion_id, saludo = jarvis.abrir_sesion()
    # Las conversaciones anteriores se resumen después de contestar, para no retrasar el saludo.
    tareas.add_task(jarvis.resumir_pendientes, excepto=sesion_id)
    return RespuestaSesion(sesion_id=sesion_id, respuesta=saludo)


@app.post("/mensaje", response_model=RespuestaSesion)
def mensaje(peticion: PeticionMensaje, tareas: BackgroundTasks):
    jarvis = estado["jarvis"]
    try:
        sesion_id, respuesta = jarvis.responder(peticion.sesion_id, peticion.texto.strip())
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
    return RespuestaSesion(sesion_id=sesion_id, respuesta=respuesta)
