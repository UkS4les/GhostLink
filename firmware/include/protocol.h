#pragma once
#include <Arduino.h>
#include <ArduinoJson.h>

// Protocolo GhostLink: uma mensagem JSON por linha (veja PROTOCOL.md).
namespace proto {

// Destino extra de saída (ex.: BLE). A serial é sempre usada.
using Sink = void (*)(const char* data, size_t len);

// Observa toda mensagem que sai (mesmo com a saída silenciada). Usado pela tela OLED.
using Observer = void (*)(const JsonDocument& msg);

void begin();
void addSink(Sink sink);
void addObserver(Observer obs);
// Silencia a serial/BLE (modo bolso: os comandos internos não vazam para o host).
void setMuted(bool muted);

void send(const JsonDocument& doc);
void ok(int32_t id, JsonVariantConst data = JsonVariantConst());
void error(int32_t id, const char* msg);
void event(const char* name, JsonVariantConst data);
void done(const char* cmd, int32_t id, JsonVariantConst data = JsonVariantConst());

// Lê uma linha completa da serial, se houver.
bool readSerialLine(String& out);

}  // namespace proto
