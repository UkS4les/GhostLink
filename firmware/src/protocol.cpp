#include "protocol.h"

#include "config.h"

namespace proto {

static constexpr int kMaxSinks = 2;
static Sink sinks[kMaxSinks];
static int sinkCount = 0;

static constexpr int kMaxObservers = 2;
static Observer observers[kMaxObservers];
static int observerCount = 0;
static bool muted = false;

static String serialBuf;
static bool serialOverflow = false;

void begin() {
#if defined(ESP8266)
  // Buffer padrão (256 B) estoura com comandos ir_send grandes enquanto a tela atualiza.
  Serial.setRxBufferSize(GL_MAX_LINE);
#endif
  Serial.begin(GL_SERIAL_BAUD);
  serialBuf.reserve(256);
}

void addSink(Sink sink) {
  if (sinkCount < kMaxSinks) sinks[sinkCount++] = sink;
}

void addObserver(Observer obs) {
  if (observerCount < kMaxObservers) observers[observerCount++] = obs;
}

void setMuted(bool m) { muted = m; }

void send(const JsonDocument& doc) {
  for (int i = 0; i < observerCount; i++) observers[i](doc);
  if (muted) return;
  String out;
  serializeJson(doc, out);
  out += '\n';
  Serial.print(out);
  for (int i = 0; i < sinkCount; i++) sinks[i](out.c_str(), out.length());
}

void ok(int32_t id, JsonVariantConst data) {
  JsonDocument doc;
  doc["id"] = id;
  doc["ok"] = true;
  if (!data.isNull()) doc["data"] = data;
  send(doc);
}

void error(int32_t id, const char* msg) {
  JsonDocument doc;
  doc["id"] = id;
  doc["ok"] = false;
  doc["error"] = msg;
  send(doc);
}

void event(const char* name, JsonVariantConst data) {
  JsonDocument doc;
  doc["evt"] = name;
  doc["data"] = data;
  send(doc);
}

void done(const char* cmd, int32_t id, JsonVariantConst data) {
  JsonDocument doc;
  doc["evt"] = "done";
  doc["cmd"] = cmd;
  doc["id"] = id;
  if (!data.isNull()) doc["data"] = data;
  send(doc);
}

bool readSerialLine(String& out) {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\r') continue;
    if (c == '\n') {
      if (serialOverflow) {
        serialOverflow = false;
        serialBuf = "";
        error(-1, "line_too_long");
        continue;
      }
      if (serialBuf.isEmpty()) continue;
      out = serialBuf;
      serialBuf = "";
      return true;
    }
    if (serialBuf.length() >= GL_MAX_LINE) {
      serialOverflow = true;
      continue;
    }
    serialBuf += c;
  }
  return false;
}

}  // namespace proto
