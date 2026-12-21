# Detecta a porta COM do ESP32-S3 e confirma chip/flash/PSRAM com o esptool.
# Requisito: Python 3 e "pip install esptool". Uso: powershell -ExecutionPolicy Bypass -File detect-esp32.ps1
$ports = Get-CimInstance Win32_PnPEntity | Where-Object { $_.Name -match '\(COM\d+\)' }
if (-not $ports) { Write-Host "Nenhuma porta COM encontrada. Use um cabo USB com dados e instale o driver CP210x/CH340 se for a porta UART."; exit 1 }
$ports | ForEach-Object { Write-Host ("Encontrada: " + $_.Name + "  [" + $_.PNPDeviceID + "]") }
foreach ($p in $ports) {
  if ($p.Name -match '\((COM\d+)\)') {
    $com = $Matches[1]
    Write-Host "`n== Testando $com =="
    python -m esptool --port $com flash_id
    if ($LASTEXITCODE -eq 0) { Write-Host "`nUse a porta: $com   (esperado: ESP32-S3, 16MB de flash, PSRAM 8MB)"; exit 0 }
  }
}
Write-Host "Nenhuma porta respondeu como ESP32. Segure BOOT, aperte RESET, solte BOOT e rode de novo."; exit 1
