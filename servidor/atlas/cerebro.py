"""Cerebro de Jarvis: llamadas a Claude, bucle de herramientas, sesiones y resúmenes."""

import logging
import threading

import anthropic

from . import acciones, consultas, gasto, herramientas, personalidad, tiempo
from .config import Config
from .consultas import Situacion
from .gasolineras import Gasolineras
from .memoria import Memoria
from .spotify import Spotify
from .voz import Voz

log = logging.getLogger("jarvis")

# Máximo de idas y vueltas con herramientas en un mismo turno, para no quedarse en bucle.
MAX_VUELTAS = 8

HERRAMIENTAS = herramientas.HERRAMIENTAS + acciones.HERRAMIENTAS + consultas.HERRAMIENTAS

RESPUESTA_LIO = "Uf, me he liado con eso. ¿Me lo repites de otra forma?"
RESPUESTA_RECHAZO = "Con eso no te puedo ayudar."
RESPUESTA_TOPE = "Este mes he llegado al tope de gasto."

# Si Jarvis lleva este tiempo sin abrirse, el siguiente saludo es "de inicio de viaje" (con el tiempo).
HUECO_VIAJE_S = 2 * 60 * 60

# Herramientas cuyo contenido ya queda en la memoria, marcadas así en el texto que se resume.
GUARDADOS = {
    "guardar_dato": "YA GUARDADO EN MEMORIA, NO RESUMIR",
    "guardar_recordatorio": "RECORDATORIO YA GUARDADO, NO RESUMIR",
}


class Jarvis:
    def __init__(self, config: Config):
        self.config = config
        self.memoria = Memoria(config.base_de_datos, config.zona_horaria)
        self.cliente = anthropic.Anthropic(api_key=config.api_key)
        self._cerrojo_resumen = threading.Lock()
        # Un cerrojo por sesión: dos mensajes a la vez de la misma conversación se atienden por
        # turno. Si no, se guardan entrelazados y la API rechaza la sesión entera (los bloques de
        # pensamiento quedan ligados a un historial que ya no coincide).
        self._cerrojos: dict[int, threading.Lock] = {}
        self._cerrojo_cerrojos = threading.Lock()
        self.spotify = Spotify(*config.spotify) if config.spotify else None
        if self.spotify is None:
            log.info("Spotify sin vincular: la música no funcionará (ver spotify_login.py)")
        self.gasolineras = Gasolineras()
        self.gasolineras.precargar()
        self._ultimo_resumen = None
        self.voz = (
            Voz(config.voz_clave, config.voz_nombre, config.voz_velocidad,
                al_usar=lambda n: self.memoria.apuntar_uso("voz", caracteres=n),
                # Al gastar los caracteres gratis del mes, vuelve la voz del móvil (coste cero).
                permitido=lambda: self.gasto_del_mes()["caracteres_voz"] < config.voz_gratis_mes)
            if config.voz_clave else None
        )
        if self.voz is None:
            log.info("Sin GOOGLE_TTS_API_KEY: el móvil usará su propia voz")
        self.precios = consultas.Precios(
            config.tope_mensual_usd, config.precio_voz_millon, config.voz_gratis_mes
        )

    # ---------- Sesiones ----------

    def saludo(self, posicion=None, mensajes_de: list[str] | None = None) -> str:
        """Saludo al abrir Jarvis. La conversación no se crea hasta el primer mensaje.

        En el primer saludo de cada viaje (si hace rato que no se abre) va con el resumen: el
        tiempo y de quién hay mensajes. Si se abre a menudo, solo "Dime".
        """
        ahora = self.memoria.ahora()
        primero = self._ultimo_resumen is None or (ahora - self._ultimo_resumen).total_seconds() > HUECO_VIAJE_S
        tiempo_hoy = None
        if primero:
            self._ultimo_resumen = ahora
            if posicion is not None:
                tiempo_hoy = tiempo.resumen(posicion.latitud, posicion.longitud, str(self.config.zona_horaria))
        texto = personalidad.saludo(ahora, tiempo_hoy if primero else None, mensajes_de or [], completo=primero)
        if self.tope_superado():
            texto += " " + RESPUESTA_TOPE
        return texto

    def _sesion_utilizable(self, sesion_id: int | None) -> int | None:
        """Devuelve el id si la sesión existe, sigue abierta y no ha llegado al tope de turnos."""
        if sesion_id is None:
            return None
        sesion = self.memoria.obtener_sesion(sesion_id)
        if sesion is None or sesion["cerrada"]:
            return None
        if sesion["turnos"] >= self.config.max_turnos_por_sesion:
            # La conversación es ya muy larga: se cierra (se resumirá después) y se sigue en otra.
            self.memoria.cerrar_sesion(sesion_id)
            return None
        return sesion_id

    def _sistema(self, sesion_id: int) -> list[dict]:
        """Instrucciones fijas (en caché) más la memoria, congelada al primer mensaje de la sesión.

        Mantener el mismo `system` toda la sesión aprovecha la caché y evita editar el historial
        que ya vio el modelo.
        """
        sesion = self.memoria.obtener_sesion(sesion_id)
        contexto = sesion["contexto"]
        if contexto is None:
            contexto = personalidad.contexto_de_memoria(
                self.memoria,
                self.config.max_datos_en_contexto,
                self.config.max_resumenes_en_contexto,
            )
            self.memoria.fijar_contexto(sesion_id, contexto)
        return [
            {
                "type": "text",
                "text": personalidad.INSTRUCCIONES,
                "cache_control": {"type": "ephemeral"},
            },
            {"type": "text", "text": contexto},
        ]

    # ---------- Conversación ----------

    def gasto_del_mes(self) -> dict:
        return gasto.del_mes(self.memoria, self.precios.precio_voz_millon, self.precios.voz_gratis_mes)

    def tope_superado(self) -> bool:
        tope = self.precios.tope_mensual_usd
        return tope > 0 and self.gasto_del_mes()["total"] >= tope

    def responder(
        self,
        sesion_id: int | None,
        texto: str,
        recibidos: str | None = None,
        situacion: Situacion = Situacion(),
    ) -> tuple[int | None, str, list[dict]]:
        """Procesa lo que ha dicho el usuario.

        `recibidos` son los mensajes que han llegado al móvil desde la última vez, ya en texto.
        Devuelve el id de sesión (puede ser otro), la respuesta y las acciones para el móvil.
        La sesión se crea aquí, con el primer mensaje: abrir Jarvis sin decir nada no deja nada.
        """
        if self.tope_superado():
            log.warning("Tope de gasto del mes alcanzado: no se llama a la API")
            return sesion_id, RESPUESTA_TOPE, []
        sesion_id = self._sesion_utilizable(sesion_id) or self.memoria.crear_sesion()
        with self._cerrojo(sesion_id):
            try:
                return self._turno(sesion_id, texto, recibidos, situacion)
            except anthropic.BadRequestError as e:
                if not self.memoria.mensajes(sesion_id):
                    raise
                # Historial que la API ya no acepta: se cierra y se sigue en una sesión nueva
                # antes que dejar a Jarvis atascado hasta que se abra otra.
                log.error("Sesión %s rechazada por la API (%s); se sigue en otra", sesion_id, e.message)
                self.memoria.cerrar_sesion(sesion_id)
        sesion_id = self.memoria.crear_sesion()
        with self._cerrojo(sesion_id):
            return self._turno(sesion_id, texto, recibidos, situacion)

    def _cerrojo(self, sesion_id: int) -> threading.Lock:
        with self._cerrojo_cerrojos:
            return self._cerrojos.setdefault(sesion_id, threading.Lock())

    def _turno(
        self, sesion_id: int, texto: str, recibidos: str | None, situacion: Situacion
    ) -> tuple[int, str, list[dict]]:
        """Un turno completo en una sesión: llamadas a Claude y herramientas hasta la respuesta."""
        sistema = self._sistema(sesion_id)
        historial = self.memoria.mensajes(sesion_id)

        marca = personalidad.marca_de_tiempo(self.memoria.ahora())
        contenido_usuario = []
        if recibidos:
            contenido_usuario.append({"type": "text", "text": recibidos})
        contenido_usuario.append({"type": "text", "text": f"{marca} {texto}"})
        nuevos: list[dict] = [{"role": "user", "content": contenido_usuario}]
        para_el_movil: list[dict] = []

        for _ in range(MAX_VUELTAS):
            respuesta = self.cliente.messages.create(
                model=self.config.modelo,
                max_tokens=self.config.max_tokens,
                system=sistema,
                tools=HERRAMIENTAS,
                messages=historial + nuevos,
                output_config={"effort": self.config.esfuerzo},
                # Caché automática del historial: cada turno reutiliza lo ya enviado.
                cache_control={"type": "ephemeral"},
            )
            uso = respuesta.usage
            self._apuntar(respuesta)
            log.info(
                "modelo=%s stop=%s entrada=%s cache_leida=%s cache_escrita=%s salida=%s",
                respuesta.model,
                respuesta.stop_reason,
                uso.input_tokens,
                uso.cache_read_input_tokens,
                uso.cache_creation_input_tokens,
                uso.output_tokens,
            )

            # Se guarda el contenido completo (también los bloques de pensamiento) para
            # devolverlo sin cambios en los turnos siguientes.
            contenido = [bloque.to_dict() for bloque in respuesta.content]
            texto_respuesta = " ".join(
                b.text for b in respuesta.content if b.type == "text"
            ).strip()

            if respuesta.stop_reason == "tool_use":
                nuevos.append({"role": "assistant", "content": contenido})
                nuevos.append(
                    {
                        "role": "user",
                        "content": self._ejecutar_herramientas(respuesta, para_el_movil, situacion),
                    }
                )
                continue

            if respuesta.stop_reason == "end_turn":
                nuevos.append({"role": "assistant", "content": contenido})
                self.memoria.guardar_turno(sesion_id, nuevos)
                return sesion_id, texto_respuesta or "Hecho.", para_el_movil

            # refusal, max_tokens u otro: no se guarda el turno ni se hace nada en el móvil.
            log.warning("Turno no guardado, stop_reason=%s", respuesta.stop_reason)
            if respuesta.stop_reason == "refusal":
                return sesion_id, RESPUESTA_RECHAZO, []
            return sesion_id, texto_respuesta or RESPUESTA_LIO, []

        log.warning("Demasiadas vueltas con herramientas; turno no guardado")
        return sesion_id, RESPUESTA_LIO, []

    def _apuntar(self, respuesta) -> None:
        """Apunta los tokens de una llamada para el control del gasto."""
        u = respuesta.usage
        self.memoria.apuntar_uso(
            "claude",
            modelo=respuesta.model,
            entrada=u.input_tokens or 0,
            cache_leida=u.cache_read_input_tokens or 0,
            cache_escrita=u.cache_creation_input_tokens or 0,
            salida=u.output_tokens or 0,
        )

    def _ejecutar_herramientas(
        self, respuesta, para_el_movil: list[dict], situacion: Situacion
    ) -> list[dict]:
        """Ejecuta todas las herramientas pedidas y devuelve los resultados en un solo mensaje.

        Las del móvil no se ejecutan aquí: se añaden a `para_el_movil`.
        """
        resultados = []
        # Si en la misma respuesta pide navegar y buscar gasolinera, la gasolinera va de camino
        # a ese destino aunque Claude no se lo haya pasado.
        navegar_a = next(
            (b.input.get("destino") for b in respuesta.content
             if b.type == "tool_use" and b.name == "navegar"),
            None,
        )
        for bloque in respuesta.content:
            if bloque.type != "tool_use":
                continue
            # Copia: el historial guarda la petición tal cual la hizo Claude (si se tocara, la API
            # rechazaría la conversación).
            entrada = dict(bloque.input)
            if bloque.name == "buscar_gasolinera" and navegar_a and not entrada.get("destino"):
                entrada["destino"] = navegar_a
            resultado = {"type": "tool_result", "tool_use_id": bloque.id}
            try:
                if bloque.name in acciones.NOMBRES_MOVIL:
                    accion, resultado["content"] = acciones.preparar(bloque.name, bloque.input)
                    para_el_movil.append(accion)
                elif bloque.name in acciones.NOMBRES_MUSICA:
                    resultado["content"] = acciones.musica(self.spotify, bloque.name, bloque.input)
                elif bloque.name in consultas.NOMBRES:
                    resultado["content"] = consultas.ejecutar(
                        bloque.name, entrada, situacion, self.gasolineras, self.memoria,
                        self.precios, para_el_movil,
                    )
                else:
                    resultado["content"] = herramientas.ejecutar(
                        self.memoria, bloque.name, bloque.input
                    )
                log.info("herramienta %s %s -> ok", bloque.name, bloque.input)
            except herramientas.ErrorHerramienta as e:
                resultado["content"] = str(e)
                resultado["is_error"] = True
                log.info("herramienta %s %s -> error: %s", bloque.name, bloque.input, e)
            resultados.append(resultado)
        return resultados

    # ---------- Resúmenes ----------

    def resumir_pendientes(self, excepto: int | None = None) -> None:
        """Resume las conversaciones anteriores que aún no tienen resumen. Pensado para segundo plano."""
        with self._cerrojo_resumen:
            for sesion_id in self.memoria.sesiones_sin_resumir(excepto=excepto):
                try:
                    self._resumir(sesion_id)
                except anthropic.APIError:
                    # Se queda sin resumen y se reintenta la próxima vez.
                    log.exception("No se pudo resumir la sesión %s", sesion_id)

    def _resumir(self, sesion_id: int) -> None:
        lineas = []
        for mensaje in self.memoria.mensajes(sesion_id):
            quien = "Usuario" if mensaje["role"] == "user" else "Jarvis"
            for bloque in mensaje["content"]:
                if bloque.get("type") == "text" and bloque.get("text", "").startswith(
                    personalidad.ETIQUETA_RECIBIDOS
                ):
                    continue  # los mensajes de otras personas no van al resumen
                if bloque.get("type") == "text" and bloque.get("text", "").strip():
                    lineas.append(f"{quien}: {bloque['text']}")
                elif bloque.get("type") == "tool_use" and bloque.get("name") in GUARDADOS:
                    lineas.append(f"[{GUARDADOS[bloque['name']]}: {bloque['input'].get('texto', '')}]")
        if not lineas:
            self.memoria.guardar_resumen(sesion_id, "Conversación sin contenido.")
            return

        respuesta = self.cliente.messages.create(
            model=self.config.modelo_resumen,
            max_tokens=2048,
            system=personalidad.INSTRUCCIONES_RESUMEN,
            messages=[{"role": "user", "content": "\n".join(lineas)}],
            output_config={"effort": self.config.esfuerzo_resumen},
        )
        self._apuntar(respuesta)
        resumen = " ".join(b.text for b in respuesta.content if b.type == "text").strip()
        if respuesta.stop_reason != "end_turn" or not resumen:
            log.warning("Resumen de la sesión %s fallido (stop=%s)", sesion_id, respuesta.stop_reason)
            resumen = "Conversación sin resumen."
        self.memoria.guardar_resumen(sesion_id, resumen)
        log.info("Sesión %s resumida", sesion_id)
