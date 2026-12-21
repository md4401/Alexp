# Grava o firmware pré-compilado (sem instalar o ESP-IDF).  Uso: .\flash.ps1 -Port COM5
param([Parameter(Mandatory = $true)][string]$Port)
$bin = Join-Path $PSScriptRoot "..\..\firmware\prebuilt\jarvis_button-esp32s3-merged.bin"
python -m esptool --chip esp32s3 --port $Port --baud 460800 write_flash 0x0 $bin
if ($LASTEXITCODE -eq 0) { Write-Host "Gravado. Desconecte do PC e ligue no carregador." }
