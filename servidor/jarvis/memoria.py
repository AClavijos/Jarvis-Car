"""Memoria de Jarvis en SQLite: datos, recordatorios y conversaciones con su resumen."""

import json
import sqlite3
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path

ESQUEMA = """
CREATE TABLE IF NOT EXISTS sesiones (
    id        INTEGER PRIMARY KEY,
    creada    TEXT NOT NULL,
    turnos    INTEGER NOT NULL DEFAULT 0,
    cerrada   INTEGER NOT NULL DEFAULT 0,
    -- Contexto de memoria congelado al empezar la sesión (se manda a Claude igual en cada turno).
    contexto  TEXT,
    resumen   TEXT
);

CREATE TABLE IF NOT EXISTS mensajes (
    id         INTEGER PRIMARY KEY,
    sesion_id  INTEGER NOT NULL REFERENCES sesiones(id) ON DELETE CASCADE,
    rol        TEXT NOT NULL,
    -- Contenido tal cual se manda a la API (JSON), con los bloques de herramientas y de pensamiento.
    contenido  TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_mensajes_sesion ON mensajes(sesion_id, id);

CREATE TABLE IF NOT EXISTS datos (
    id      INTEGER PRIMARY KEY,
    texto   TEXT NOT NULL,
    creado  TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS recordatorios (
    id          INTEGER PRIMARY KEY,
    texto       TEXT NOT NULL,
    -- Fecha y hora local "AAAA-MM-DD HH:MM", o NULL si no tiene.
    fecha       TEXT,
    creado      TEXT NOT NULL,
    completado  INTEGER NOT NULL DEFAULT 0
);

-- Gasto: una fila por llamada a la API de Claude o a la voz de Google.
CREATE TABLE IF NOT EXISTS uso (
    id             INTEGER PRIMARY KEY,
    fecha          TEXT NOT NULL,
    servicio       TEXT NOT NULL,   -- 'claude' o 'voz'
    modelo         TEXT,
    entrada        INTEGER NOT NULL DEFAULT 0,
    cache_leida    INTEGER NOT NULL DEFAULT 0,
    cache_escrita  INTEGER NOT NULL DEFAULT 0,
    salida         INTEGER NOT NULL DEFAULT 0,
    caracteres     INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_uso_fecha ON uso(fecha);
"""

FORMATO_FECHA = "%Y-%m-%d %H:%M"


class Memoria:
    def __init__(self, ruta: Path, zona_horaria):
        self.ruta = ruta
        self.zona = zona_horaria
        ruta.parent.mkdir(parents=True, exist_ok=True)
        with self._conexion() as con:
            con.executescript(ESQUEMA)

    @contextmanager
    def _conexion(self):
        con = sqlite3.connect(self.ruta)
        con.row_factory = sqlite3.Row
        con.execute("PRAGMA foreign_keys = ON")
        try:
            with con:  # commit si todo va bien, rollback si hay excepción
                yield con
        finally:
            con.close()

    def ahora(self) -> datetime:
        return datetime.now(self.zona)

    def _marca(self) -> str:
        return self.ahora().strftime(FORMATO_FECHA)

    # ---------- Sesiones ----------

    def crear_sesion(self) -> int:
        with self._conexion() as con:
            cur = con.execute("INSERT INTO sesiones (creada) VALUES (?)", (self._marca(),))
            return cur.lastrowid

    def obtener_sesion(self, sesion_id: int) -> sqlite3.Row | None:
        with self._conexion() as con:
            return con.execute("SELECT * FROM sesiones WHERE id = ?", (sesion_id,)).fetchone()

    def fijar_contexto(self, sesion_id: int, contexto: str) -> None:
        with self._conexion() as con:
            con.execute("UPDATE sesiones SET contexto = ? WHERE id = ?", (contexto, sesion_id))

    def cerrar_sesion(self, sesion_id: int) -> None:
        with self._conexion() as con:
            con.execute("UPDATE sesiones SET cerrada = 1 WHERE id = ?", (sesion_id,))

    def sesiones_sin_resumir(self, excepto: int | None = None) -> list[int]:
        """Sesiones con conversación que aún no tienen resumen (salvo la indicada)."""
        with self._conexion() as con:
            filas = con.execute(
                "SELECT id FROM sesiones WHERE resumen IS NULL AND turnos > 0 AND id IS NOT ?",
                (excepto,),
            ).fetchall()
        return [f["id"] for f in filas]

    def guardar_resumen(self, sesion_id: int, resumen: str) -> None:
        with self._conexion() as con:
            con.execute(
                "UPDATE sesiones SET resumen = ?, cerrada = 1 WHERE id = ?", (resumen, sesion_id)
            )

    def ultimos_resumenes(self, limite: int) -> list[sqlite3.Row]:
        with self._conexion() as con:
            filas = con.execute(
                "SELECT creada, resumen FROM sesiones WHERE resumen IS NOT NULL "
                "ORDER BY id DESC LIMIT ?",
                (limite,),
            ).fetchall()
        return list(reversed(filas))

    # ---------- Mensajes ----------

    def mensajes(self, sesion_id: int) -> list[dict]:
        with self._conexion() as con:
            filas = con.execute(
                "SELECT rol, contenido FROM mensajes WHERE sesion_id = ? ORDER BY id", (sesion_id,)
            ).fetchall()
        return [{"role": f["rol"], "content": json.loads(f["contenido"])} for f in filas]

    def guardar_turno(self, sesion_id: int, nuevos: list[dict]) -> None:
        """Guarda de una vez todos los mensajes de un turno y suma un turno a la sesión."""
        with self._conexion() as con:
            con.executemany(
                "INSERT INTO mensajes (sesion_id, rol, contenido) VALUES (?, ?, ?)",
                [
                    (sesion_id, m["role"], json.dumps(m["content"], ensure_ascii=False))
                    for m in nuevos
                ],
            )
            con.execute("UPDATE sesiones SET turnos = turnos + 1 WHERE id = ?", (sesion_id,))

    # ---------- Datos ----------

    def guardar_dato(self, texto: str) -> int:
        with self._conexion() as con:
            cur = con.execute(
                "INSERT INTO datos (texto, creado) VALUES (?, ?)", (texto, self._marca())
            )
            return cur.lastrowid

    def borrar_dato(self, dato_id: int) -> bool:
        with self._conexion() as con:
            return con.execute("DELETE FROM datos WHERE id = ?", (dato_id,)).rowcount > 0

    def datos_recientes(self, limite: int) -> list[sqlite3.Row]:
        with self._conexion() as con:
            filas = con.execute(
                "SELECT id, texto, creado FROM datos ORDER BY id DESC LIMIT ?", (limite,)
            ).fetchall()
        return list(reversed(filas))

    # ---------- Recordatorios ----------

    def guardar_recordatorio(self, texto: str, fecha: str | None) -> int:
        with self._conexion() as con:
            cur = con.execute(
                "INSERT INTO recordatorios (texto, fecha, creado) VALUES (?, ?, ?)",
                (texto, fecha, self._marca()),
            )
            return cur.lastrowid

    def recordatorios_pendientes(self) -> list[sqlite3.Row]:
        with self._conexion() as con:
            # Primero los que tienen fecha, por orden; luego los que no tienen.
            return con.execute(
                "SELECT id, texto, fecha FROM recordatorios WHERE completado = 0 "
                "ORDER BY fecha IS NULL, fecha, id"
            ).fetchall()

    def completar_recordatorio(self, recordatorio_id: int) -> bool:
        with self._conexion() as con:
            cur = con.execute(
                "UPDATE recordatorios SET completado = 1 WHERE id = ? AND completado = 0",
                (recordatorio_id,),
            )
            return cur.rowcount > 0

    # ---------- Búsqueda ----------

    def buscar(self, consulta: str, limite: int = 10) -> dict[str, list[sqlite3.Row]]:
        """Busca palabras sueltas en datos, recordatorios y resúmenes (sin distinguir mayúsculas)."""
        palabras = [p for p in consulta.lower().split() if len(p) > 2] or [consulta.lower()]

        def filtro(columna: str) -> tuple[str, list[str]]:
            condiciones = " OR ".join(f"lower({columna}) LIKE ?" for _ in palabras)
            return f"({condiciones})", [f"%{p}%" for p in palabras]

        with self._conexion() as con:
            cond, args = filtro("texto")
            datos = con.execute(
                f"SELECT id, texto, creado FROM datos WHERE {cond} ORDER BY id DESC LIMIT ?",
                (*args, limite),
            ).fetchall()
            recordatorios = con.execute(
                f"SELECT id, texto, fecha, completado FROM recordatorios WHERE {cond} "
                "ORDER BY id DESC LIMIT ?",
                (*args, limite),
            ).fetchall()
            cond, args = filtro("resumen")
            conversaciones = con.execute(
                f"SELECT creada, resumen FROM sesiones WHERE resumen IS NOT NULL AND {cond} "
                "ORDER BY id DESC LIMIT ?",
                (*args, limite),
            ).fetchall()
        return {"datos": datos, "recordatorios": recordatorios, "conversaciones": conversaciones}

    # ---------- Gasto ----------

    def apuntar_uso(self, servicio: str, modelo: str | None = None, entrada: int = 0,
                    cache_leida: int = 0, cache_escrita: int = 0, salida: int = 0,
                    caracteres: int = 0) -> None:
        with self._conexion() as con:
            con.execute(
                "INSERT INTO uso (fecha, servicio, modelo, entrada, cache_leida, cache_escrita, "
                "salida, caracteres) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (self._marca(), servicio, modelo, entrada, cache_leida, cache_escrita, salida,
                 caracteres),
            )

    def uso_del_mes(self) -> list[sqlite3.Row]:
        """Totales de este mes por servicio y modelo."""
        with self._conexion() as con:
            return con.execute(
                "SELECT servicio, modelo, SUM(entrada) AS entrada, SUM(cache_leida) AS cache_leida, "
                "SUM(cache_escrita) AS cache_escrita, SUM(salida) AS salida, "
                "SUM(caracteres) AS caracteres FROM uso WHERE fecha >= ? GROUP BY servicio, modelo",
                (self.ahora().strftime("%Y-%m-01"),),
            ).fetchall()
