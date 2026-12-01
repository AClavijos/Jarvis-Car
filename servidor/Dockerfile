# Imagen del servidor de Jarvis. La construye GitHub Actions en cada push a main
# (para Intel/AMD y ARM) y el NAS la descarga con docker compose.
FROM python:3.13-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY jarvis/ jarvis/
# Configuración por defecto; en el NAS se monta encima la de su carpeta.
COPY config.toml .

EXPOSE 8000

HEALTHCHECK --interval=60s --timeout=5s --start-period=20s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/salud', timeout=4)"

CMD ["python", "-m", "uvicorn", "jarvis.main:app", "--host", "0.0.0.0", "--port", "8000"]
