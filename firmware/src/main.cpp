// GhostLink — firmware do módulo (ESP32 ou ESP8266).
// Recebe comandos JSON (serial USB ou BLE) e despacha para os módulos.
#include <Arduino.h>
#if defined(ESP32)
#include <WiFi.h>
#else
#include <ESP8266WiFi.h>
#endif

#include "config.h"
#include "modules.h"
#include "protocol.h"

using Handler = void (*)(int32_t id, JsonObjectConst args);

static void cmdPing(int32_t id, JsonObjectConst) {
  JsonDocument d;
  d["pong"] = true;
  d["uptime"] = millis();
  proto::ok(id, d.as<JsonVariantConst>());
}

static void fillInfo(JsonDocument& d) {
  d["fw"] = GL_FW_NAME;
  d["ver"] = GL_FW_VERSION;
#if defined(ESP32)
  d["name"] = blemod::name();
  d["chip"] = ESP.getChipModel();
  d["rev"] = ESP.getChipRevision();
  d["cores"] = ESP.getChipCores();
  d["flash"] = ESP.getFlashChipSize();
  d["ble_client"] = blemod::connected();
#else
  char name[20];
  snprintf(name, sizeof(name), "GhostLink-%04X", (unsigned)(ESP.getChipId() & 0xFFFF));
  d["name"] = name;
  d["chip"] = "ESP8266";
  d["rev"] = 0;
  d["cores"] = 1;
  d["flash"] = ESP.getFlashChipRealSize();
#endif
  d["mhz"] = ESP.getCpuFreqMHz();
  d["heap"] = ESP.getFreeHeap();
  d["mac"] = WiFi.macAddress();
  JsonObject pins = d["pins"].to<JsonObject>();
  pins["ir_rx"] = GL_PIN_IR_RX;
  pins["ir_tx"] = GL_PIN_IR_TX;
  pins["led"] = GL_PIN_LED;
  if (oledmod::present()) {
    pins["oled_sda"] = oledmod::pinSda();
    pins["oled_scl"] = oledmod::pinScl();
  }
  JsonArray mods = d["modules"].to<JsonArray>();
  mods.add("wifi");
  if (GL_HAS_BLE) mods.add("ble");
  mods.add("ir");
  if (oledmod::present()) mods.add("oled");
}

static void cmdInfo(int32_t id, JsonObjectConst) {
  JsonDocument d;
  fillInfo(d);
  proto::ok(id, d.as<JsonVariantConst>());
}

static void cmdStop(int32_t id, JsonObjectConst) {
  wifimod::stop();
  blemod::stop();
  irmod::stop();
  proto::ok(id);
}

static void cmdHelp(int32_t id, JsonObjectConst);

struct Command {
  const char* name;
  Handler handler;
};

static const Command commands[] = {
    {"ping", cmdPing},
    {"info", cmdInfo},
    {"help", cmdHelp},
    {"stop", cmdStop},
    {"wifi_scan", wifimod::cmdScan},
    {"wifi_sniff", wifimod::cmdSniff},
#if GL_HAS_BLE
    {"ble_scan", blemod::cmdScan},
#endif
    {"ir_listen", irmod::cmdListen},
    {"ir_send", irmod::cmdSend},
};

static void cmdHelp(int32_t id, JsonObjectConst) {
  JsonDocument d;
  JsonArray arr = d.to<JsonArray>();
  for (const auto& c : commands) arr.add(c.name);
  proto::ok(id, d.as<JsonVariantConst>());
}

static void handleLine(const String& line) {
  JsonDocument doc;
  DeserializationError err = deserializeJson(doc, line);
  if (err) return proto::error(-1, "bad_json");

  int32_t id = doc["id"] | 0;
  const char* cmd = doc["cmd"];
  if (!cmd) return proto::error(id, "missing_cmd");
  JsonObjectConst args = doc["args"];

  oledmod::onCommand(cmd);
  for (const auto& c : commands) {
    if (strcmp(c.name, cmd) == 0) return c.handler(id, args);
  }
  proto::error(id, "unknown_cmd");
}

void setup() {
  proto::begin();
  if (GL_PIN_LED >= 0) pinMode(GL_PIN_LED, OUTPUT);

  wifimod::begin();
  blemod::begin();
  irmod::begin();
  oledmod::begin();

  JsonDocument d;
  fillInfo(d);
  proto::event("hello", d.as<JsonVariantConst>());
}

void loop() {
  String line;
  if (proto::readSerialLine(line)) {
    oledmod::onHostLine();
    handleLine(line);
  }
  if (blemod::readLine(line)) handleLine(line);

  wifimod::loop();
  blemod::loop();
  irmod::loop();
  oledmod::loop();

  bool active = wifimod::busy() || blemod::busy() || irmod::busy();
  if (GL_PIN_LED >= 0) digitalWrite(GL_PIN_LED, GL_LED_INVERTED ? !active : active);
  delay(1);
}
