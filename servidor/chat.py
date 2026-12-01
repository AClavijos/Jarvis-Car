"""Cliente de terminal para probar Jarvis contra el servidor, como hará la app del coche.

Uso:  python chat.py                      (servidor en http://127.0.0.1:8000)
      python chat.py http://nas:8000      (otro servidor)
Escribe "salir" para terminar o "nueva" para empezar otra conversación.
"""

import json
import sys
import urllib.error
import urllib.request

URL = (sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8000").rstrip("/")


def post(ruta: str, datos: dict | None = None) -> dict:
    peticion = urllib.request.Request(
        URL + ruta,
        data=json.dumps(datos or {}).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(peticion, timeout=120) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        detalle = json.load(e).get("detail", e.reason)
        return {"error": f"{e.code}: {detalle}"}


def main() -> None:
    try:
        r = post("/sesion")
    except urllib.error.URLError:
        sys.exit(f"No se puede conectar con {URL}. ¿Está arrancado el servidor?")
    sesion_id = r["sesion_id"]
    print(f"Jarvis: {r['respuesta']}\n")

    while True:
        try:
            texto = input("Tú: ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            break
        if not texto:
            continue
        if texto.lower() == "salir":
            break
        if texto.lower() == "nueva":
            r = post("/sesion")
            sesion_id = r["sesion_id"]
            print(f"\n--- conversación nueva ---\nJarvis: {r['respuesta']}\n")
            continue

        r = post("/mensaje", {"texto": texto, "sesion_id": sesion_id})
        if "error" in r:
            print(f"[error {r['error']}]\n")
            continue
        sesion_id = r["sesion_id"]
        print(f"Jarvis: {r['respuesta']}")
        for accion in r.get("acciones", []):
            print(f"  [para el móvil: {json.dumps(accion, ensure_ascii=False)}]")
        print()


if __name__ == "__main__":
    main()
