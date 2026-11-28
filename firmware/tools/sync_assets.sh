#!/usr/bin/env bash
# Compila o firmware da ESP32 e do ESP8266 e copia os .bin para o app Android,
# que grava o módulo pelo OTG (Aba Módulo → Gravar firmware).
#   uso: firmware/tools/sync_assets.sh
set -euo pipefail
FW="$(cd "$(dirname "$0")/.." && pwd)"
ASSETS="$FW/../android/app/src/main/assets/firmware"
PIO="${PIO:-pio}"
command -v "$PIO" >/dev/null || PIO="$HOME/.venvs/ghostlink/bin/pio"

(cd "$FW" && "$PIO" run -e esp32 -e esp8266)
B="$FW/.pio/build"
cp "$B/esp32/bootloader.bin" "$B/esp32/partitions.bin" "$B/esp32/firmware.bin" "$ASSETS/esp32/"
cp "$B/esp8266/firmware.bin" "$ASSETS/esp8266/"
echo "firmware copiado para $ASSETS"
