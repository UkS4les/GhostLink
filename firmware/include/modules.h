#pragma once
#include <ArduinoJson.h>

// Cada módulo expõe begin/loop, seus comandos e stop.
// Comandos de fluxo (scan, sniff, listen) respondem "ok" na hora,
// emitem eventos e terminam com um evento "done".

namespace wifimod {
void begin();
void loop();
bool busy();
void stop();
void cmdScan(int32_t id, JsonObjectConst args);
void cmdSniff(int32_t id, JsonObjectConst args);
}  // namespace wifimod

#if defined(ESP32)
#define GL_HAS_BLE 1
namespace blemod {
void begin();
void loop();
bool busy();
void stop();
bool connected();
const char* name();
bool readLine(String& out);
void cmdScan(int32_t id, JsonObjectConst args);
}  // namespace blemod
#else
// ESP8266 não tem Bluetooth: stubs para o main ficar igual.
#define GL_HAS_BLE 0
namespace blemod {
inline void begin() {}
inline void loop() {}
inline bool busy() { return false; }
inline void stop() {}
inline bool connected() { return false; }
inline bool readLine(String&) { return false; }
}  // namespace blemod
#endif

// Tela OLED (só ESP8266 por enquanto; detecta sozinha os pinos I2C).
// Sem tela, ou na ESP32, vira tudo no-op.
#if defined(ESP8266)
namespace oledmod {
void begin();
void loop();
bool present();
int pinSda();
int pinScl();
// Chamado a cada linha recebida do celular/PC: sai do modo bolso.
void onHostLine();
// Nome do comando que o host acabou de mandar (mostrado na tela).
void onCommand(const char* cmd);
}  // namespace oledmod
#else
namespace oledmod {
inline void begin() {}
inline void loop() {}
inline bool present() { return false; }
inline int pinSda() { return -1; }
inline int pinScl() { return -1; }
inline void onHostLine() {}
inline void onCommand(const char*) {}
}  // namespace oledmod
#endif

namespace irmod {
void begin();
void loop();
bool busy();
void stop();
void cmdListen(int32_t id, JsonObjectConst args);
void cmdSend(int32_t id, JsonObjectConst args);
}  // namespace irmod
