#pragma once

// Tudo aqui pode ser sobrescrito com build_flags no platformio.ini,
// ex.: build_flags = -DGL_PIN_IR_RX=27

#define GL_FW_NAME "GhostLink"
#define GL_FW_VERSION "0.1.0"

#ifndef GL_SERIAL_BAUD
#define GL_SERIAL_BAUD 115200
#endif

// LED de atividade (GPIO 2 na maioria dos DevKits). -1 desativa.
#ifndef GL_PIN_LED
#define GL_PIN_LED 2
#endif

// LED aceso em nível baixo (ESP8266/ESP-12F: GPIO 2 invertido).
#ifndef GL_LED_INVERTED
#define GL_LED_INVERTED 0
#endif

// Botão do modo bolso (FLASH/BOOT = GPIO 0 nas placas comuns).
#ifndef GL_PIN_BUTTON
#define GL_PIN_BUTTON 0
#endif

// Sem comando do host por este tempo após ligar → modo bolso (só com tela).
#ifndef GL_STANDALONE_AFTER_MS
#define GL_STANDALONE_AFTER_MS 8000
#endif

// Receptor IR (TSOP reciclado), saída de dados.
#ifndef GL_PIN_IR_RX
#define GL_PIN_IR_RX 14
#endif

// Emissor IR (LED IR via transistor).
#ifndef GL_PIN_IR_TX
#define GL_PIN_IR_TX 4
#endif

// Tamanho máximo de uma linha de comando JSON.
#ifndef GL_MAX_LINE
#define GL_MAX_LINE 4096
#endif

// Sniffer Wi-Fi: intervalo de troca de canal e último canal varrido.
#ifndef GL_SNIFF_HOP_MS
#define GL_SNIFF_HOP_MS 300
#endif
#ifndef GL_SNIFF_MAX_CH
#define GL_SNIFF_MAX_CH 13
#endif

// Senha de pareamento BLE (6 dígitos). TROQUE antes de usar.
#ifndef GL_BLE_PASSKEY
#define GL_BLE_PASSKEY 123456
#endif
