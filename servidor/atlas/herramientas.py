"""Herramientas de la fase 1 que Claude puede usar, y su ejecución contra la memoria."""

from datetime import datetime

from .memoria import FORMATO_FECHA, Memoria

HERRAMIENTAS = [
    {
        "name": "guardar_recordatorio",
        "description": (
            "Guarda un recordatorio. Úsala cuando te pida que le recuerdes algo. "
            "Si menciona un momento ('mañana a las 9', 'el viernes'), conviértelo a fecha "
            "y hora exactas usando la fecha actual del mensaje. Si da un día sin hora, usa las 09:00."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "texto": {
                    "type": "string",
                    "description": "Qué hay que recordar, en una frase corta.",
                },
                "fecha": {
                    "type": "string",
                    "description": "Fecha y hora local con el formato AAAA-MM-DD HH:MM. Omítela si no hay momento.",
                },
            },
            "required": ["texto"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "listar_recordatorios",
        "description": "Devuelve los recordatorios pendientes, con su id y su fecha si la tienen.",
        "input_schema": {
            "type": "object",
            "properties": {},
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "completar_recordatorio",
        "description": (
            "Marca un recordatorio como hecho o lo quita. Úsala cuando diga que ya lo hizo o que "
            "lo borres. Si no sabes el id, llama antes a listar_recordatorios."
        ),
        "input_schema": {
            "type": "object",
            "properties": {"id": {"type": "integer", "description": "Id del recordatorio."}},
            "required": ["id"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "guardar_dato",
        "description": (
            "Guarda un dato duradero sobre el usuario o su vida: gustos, personas, planes, "
            "costumbres, datos del coche. Úsala cuando te pida que recuerdes algo o cuando cuente "
            "algo personal que claramente te servirá más adelante. No guardes trivialidades ni "
            "cosas que ya estén en tu memoria."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "texto": {
                    "type": "string",
                    "description": "El dato en una frase que se entienda por sí sola, en tercera persona.",
                }
            },
            "required": ["texto"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "olvidar_dato",
        "description": "Borra un dato guardado que ya no es cierto o que te pide olvidar.",
        "input_schema": {
            "type": "object",
            "properties": {"id": {"type": "integer", "description": "Id del dato."}},
            "required": ["id"],
            "additionalProperties": False,
        },
        "strict": True,
    },
    {
        "name": "buscar_memoria",
        "description": (
            "Busca en todo lo guardado: datos, recordatorios (también los ya hechos) y resúmenes "
            "de conversaciones anteriores. Úsala cuando pregunte por algo que no tengas en tu "
            "memoria de arriba."
        ),
        "input_schema": {
            "type": "object",
            "properties": {
                "consulta": {
                    "type": "string",
                    "description": "Palabras clave que buscar, por ejemplo 'dentista' o 'cumpleaños Laura'.",
                }
            },
            "required": ["consulta"],
            "additionalProperties": False,
        },
        "strict": True,
    },
]


class ErrorHerramienta(Exception):
    """Error que se devuelve a Claude como tool_result con is_error, para que lo corrija."""


def ejecutar(memoria: Memoria, nombre: str, entrada: dict) -> str:
    if nombre == "guardar_recordatorio":
        texto = str(entrada.get("texto", "")).strip()
        if not texto:
            raise ErrorHerramienta("El texto del recordatorio está vacío.")
        fecha = entrada.get("fecha")
        if fecha:
            try:
                fecha = datetime.strptime(fecha.strip(), FORMATO_FECHA).strftime(FORMATO_FECHA)
            except ValueError:
                raise ErrorHerramienta(
                    f"Fecha '{fecha}' no válida: usa el formato AAAA-MM-DD HH:MM."
                ) from None
        rid = memoria.guardar_recordatorio(texto, fecha or None)
        return f"Recordatorio {rid} guardado" + (f" para {fecha}." if fecha else " sin fecha.")

    if nombre == "listar_recordatorios":
        filas = memoria.recordatorios_pendientes()
        if not filas:
            return "No hay recordatorios pendientes."
        return "\n".join(
            f"[{f['id']}] {f['fecha'] or 'sin fecha'}: {f['texto']}" for f in filas
        )

    if nombre == "completar_recordatorio":
        if memoria.completar_recordatorio(int(entrada["id"])):
            return "Recordatorio marcado como hecho."
        raise ErrorHerramienta("No hay ningún recordatorio pendiente con ese id.")

    if nombre == "guardar_dato":
        texto = str(entrada.get("texto", "")).strip()
        if not texto:
            raise ErrorHerramienta("El dato está vacío.")
        return f"Dato {memoria.guardar_dato(texto)} guardado."

    if nombre == "olvidar_dato":
        if memoria.borrar_dato(int(entrada["id"])):
            return "Dato borrado."
        raise ErrorHerramienta("No hay ningún dato con ese id.")

    if nombre == "buscar_memoria":
        r = memoria.buscar(str(entrada.get("consulta", "")))
        lineas = [f"Dato [{f['id']}] ({f['creado']}): {f['texto']}" for f in r["datos"]]
        lineas += [
            f"Recordatorio [{f['id']}] {'hecho' if f['completado'] else 'pendiente'}, "
            f"{f['fecha'] or 'sin fecha'}: {f['texto']}"
            for f in r["recordatorios"]
        ]
        lineas += [f"Conversación del {f['creada']}: {f['resumen']}" for f in r["conversaciones"]]
        return "\n".join(lineas) if lineas else "No he encontrado nada guardado sobre eso."

    raise ErrorHerramienta(f"Herramienta desconocida: {nombre}")
