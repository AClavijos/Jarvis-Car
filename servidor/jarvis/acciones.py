"""Herramientas de la fase 2: música (Spotify), navegación y mensajes.

La música la hace el servidor con la API de Spotify. La navegación y los mensajes los hace el
móvil: el servidor los devuelve como "acciones" junto a la respuesta y la app las hace después de
decir la respuesta en voz alta.
"""

from .herramientas import ErrorHerramienta
from .spotify import ErrorSpotify, Spotify

MUSICA = [
    {
        "name": "poner_musica",
        "description": (
            "Pone música en Spotify en el móvil: una canción, un artista, un álbum o una playlist "
            "(también las suyas). Devuelve lo que ha puesto."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "consulta": {
                    "type": "string",
                    "description": (
                        "Lo que hay que buscar, como se escribiría en el buscador de Spotify: "
                        "'Estopa', 'Como Camarón Estopa', 'mi playlist Coche'."
                    ),
                },
                "tipo": {
                    "type": "string",
                    "enum": ["cancion", "artista", "album", "playlist", "cualquiera"],
                    "description": "Qué es lo que pide. 'cualquiera' si no está claro.",
                },
            },
            "required": ["consulta", "tipo"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "controlar_musica",
        "description": "Controla la música que suena: pausar, reanudar, siguiente o anterior.",
        "input_schema": {
            "type": "object",
            "properties": {
                "orden": {
                    "type": "string",
                    "enum": ["pausar", "reanudar", "siguiente", "anterior"],
                }
            },
            "required": ["orden"],
            "additionalProperties": False,
        },
        "strict": True,
    },
]

MOVIL = [
    {
        "name": "navegar",
        "description": (
            "Abre la navegación del coche (Waze) hacia un destino. Se abre cuando acabes de hablar."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "destino": {
                    "type": "string",
                    "description": (
                        "Dirección o lugar como se buscaría en un mapa, lo más concreto posible: "
                        "'Calle Mayor 5, Alcalá de Henares', 'Mercadona Torrejón de Ardoz'."
                    ),
                }
            },
            "required": ["destino"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "anadir_parada",
        "description": (
            "Añade una parada antes del destino en la ruta que ya lleva en marcha (por ejemplo, "
            "pasar por una gasolinera). Waze solo admite una parada y le pregunta si es una "
            "parada o un viaje nuevo: él tiene que tocar 'Añadir parada'."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "lugar": {
                    "type": "string",
                    "description": (
                        "Un sitio concreto como se buscaría en un mapa ('Badalona', 'Mercadona "
                        "Granollers'), o solo el tipo de sitio si le vale cualquiera de camino "
                        "('gasolinera', 'gasolinera Repsol', 'cafetería'): sin ciudad, para que "
                        "Waze lo busque cerca de donde va, no en el destino."
                    ),
                }
            },
            "required": ["lugar"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "responder_mensaje",
        "description": (
            "Contesta por texto a una conversación de la lista de mensajes recibidos (WhatsApp, "
            "Telegram, Discord…). El móvil le lee el mensaje y le pide confirmación antes de "
            "enviarlo; tú no lo confirmes ni digas que ya está enviado."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "conversacion": {
                    "type": "string",
                    "description": "Id de la conversación, tal como sale en la lista (por ejemplo 'c2').",
                },
                "texto": {
                    "type": "string",
                    "description": (
                        "El mensaje tal cual lo escribiría él, en primera persona: 'Llego en diez "
                        "minutos', no 'dile que llega en diez minutos'. Sin emojis salvo que los pida."
                    ),
                },
            },
            "required": ["conversacion", "texto"],
            "additionalProperties": False,
        },
        "strict": True,
    },
]

HERRAMIENTAS = MUSICA + MOVIL
NOMBRES_MUSICA = {h["name"] for h in MUSICA}
NOMBRES_MOVIL = {h["name"] for h in MOVIL}

_RESULTADOS = {
    "navegar": (
        "Enviado al móvil: abrirá la navegación cuando termines de hablar. Aún no sabes si ha "
        "ido bien, así que no lo afirmes: di solo algo como 'Vamos para allá'."
    ),
    "anadir_parada": (
        "Enviado al móvil: Waze le preguntará en pantalla cuando termines de hablar. Dile solo, "
        "en pocas palabras, que toque 'Añadir parada' (por ejemplo: 'Te la pongo, toca Añadir "
        "parada'). No digas que ya está añadida."
    ),
    "responder_mensaje": (
        "Preparado: el móvil le leerá el mensaje y le pedirá confirmación. No añadas nada: "
        "contesta solo 'Vale'."
    ),
}


def musica(spotify: Spotify | None, nombre: str, entrada: dict) -> str:
    """Ejecuta poner_musica o controlar_musica en Spotify y devuelve el resultado para Claude."""
    if spotify is None:
        raise ErrorHerramienta(
            "Spotify todavía no está vinculado con Jarvis (falta configurarlo en el servidor)."
        )
    try:
        if nombre == "poner_musica":
            puesto = spotify.poner(str(entrada["consulta"]).strip(), str(entrada["tipo"]))
            return f"Sonando {puesto}. Confírmalo en pocas palabras."
        spotify.controlar(str(entrada["orden"]))
        return "Hecho. Confírmalo en una o dos palabras."
    except ErrorSpotify as e:
        raise ErrorHerramienta(str(e)) from None


def preparar(nombre: str, entrada: dict) -> tuple[dict, str]:
    """Comprueba la petición y devuelve la acción para el móvil y el resultado para Claude."""
    valores = {k: str(v).strip() for k, v in entrada.items()}
    vacios = [k for k, v in valores.items() if not v]
    if vacios:
        raise ErrorHerramienta(f"Falta {', '.join(vacios)}.")
    return {**valores, "accion": nombre}, _RESULTADOS[nombre]
