#!/bin/sh
# Descarga la última imagen de Jarvis y reinicia el contenedor solo si ha cambiado.
# En el NAS se programa cada 5 minutos (programador de tareas o cron).
set -e
cd "$(dirname "$0")"
docker compose pull --quiet
docker compose up -d --remove-orphans
docker image prune -f > /dev/null
