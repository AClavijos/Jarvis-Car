# Prepara la carpeta para el NAS: nas\paquete\ y nas\atlas-nas.zip (los dos fuera de GitHub).
# Copia el .env del servidor (sin enseñarlo) y la memoria actual. Uso, desde la raíz del repo:
#   powershell -ExecutionPolicy Bypass -File nas\preparar.ps1
# Antes, pon en servidor\.env la línea TS_AUTHKEY=tskey-auth-... (clave de Tailscale).
$ErrorActionPreference = "Stop"
$raiz = Split-Path -Parent $PSScriptRoot
$paquete = Join-Path $PSScriptRoot "paquete"
$env_ = Join-Path $raiz "servidor\.env"
$db = Join-Path $raiz "servidor\datos\atlas.db"

if (-not (Select-String -Path $env_ -Pattern '^TS_AUTHKEY=tskey-' -Quiet)) {
    Write-Host "Falta TS_AUTHKEY en servidor\.env (Tailscale -> Settings -> Keys -> Generate auth key)."
    exit 1
}
if (Test-Path $paquete) { Remove-Item $paquete -Recurse -Force }
New-Item -ItemType Directory -Force (Join-Path $paquete "datos") | Out-Null
Copy-Item (Join-Path $PSScriptRoot "docker-compose.yml"), (Join-Path $PSScriptRoot "LEEME.txt") $paquete
Copy-Item $env_ (Join-Path $paquete ".env")
# Copia segura de la base de datos aunque el servidor del PC esté encendido.
& (Join-Path $raiz "servidor\.venv\Scripts\python.exe") -c "import sqlite3,sys; a=sqlite3.connect(sys.argv[1]); b=sqlite3.connect(sys.argv[2]); a.backup(b); b.close()" $db (Join-Path $paquete "datos\atlas.db")
$zip = Join-Path $PSScriptRoot "atlas-nas.zip"
if (Test-Path $zip) { Remove-Item $zip -Force }
Compress-Archive -Path (Join-Path $paquete "*") -DestinationPath $zip
Write-Host "Listo: $zip"
