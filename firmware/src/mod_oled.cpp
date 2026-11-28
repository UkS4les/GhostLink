// Tela OLED (SSD1306 128x64, I2C) do ESP8266.
//
// - Detecta sozinha os pinos I2C das placas mais comuns (12/14, 14/12, 4/5, 5/4).
// - Ligado ao celular/PC: mostra o que o host está fazendo (comando, contadores, último evento).
// - Sem host por alguns segundos após ligar: "modo bolso" — scanner Wi-Fi sozinho, com páginas
//   trocadas pelo botão FLASH (GPIO 0): Redes → Sniffer → Info.
// Tudo que a tela observa vem dos próprios eventos do protocolo (proto::addObserver).
#if defined(ESP8266)
#include <ESP8266WiFi.h>
#include <SSD1306Wire.h>
#include <Wire.h>

#include "config.h"
#include "modules.h"
#include "protocol.h"

namespace oledmod {

static SSD1306Wire* oled = nullptr;
static int sda = -1, scl = -1;

enum class Mode { Waiting, Host, Pocket };
static Mode mode = Mode::Waiting;
enum class Page { Networks, Sniffer, Info };
static Page page = Page::Networks;

// ---- dados observados ----
struct Ap {
  char ssid[18];
  int8_t rssi;
  uint8_t ch;
  bool open;
};
static constexpr int kMaxAps = 24;
static Ap aps[kMaxAps], building[kMaxAps];
static int apCount, buildingCount, apTotal;

static char lastCmd[16] = "-";
static char lastEvt[40] = "";
static char activity[24] = "ocioso";
static uint32_t probes, uniques, beacons;
static uint8_t sniffCh;
static char lastProbes[3][18];
static int lastProbeNext;
static uint32_t irCount;

static uint32_t lastDraw, nextScanAt, bootAt;
static bool scanRunning, sniffRunning;
static bool btnPrev = true;
static uint32_t btnAt;

static bool probe(int s, int c, uint8_t& addr) {
  Wire.begin(s, c);
  for (uint8_t a : {0x3C, 0x3D}) {
    Wire.beginTransmission(a);
    if (Wire.endTransmission() == 0) {
      addr = a;
      return true;
    }
  }
  return false;
}

bool present() { return oled != nullptr; }
int pinSda() { return sda; }
int pinScl() { return scl; }

static void copyStr(char* dst, size_t n, const char* src) {
  strncpy(dst, src ? src : "", n - 1);
  dst[n - 1] = 0;
}

// Recebe cada mensagem que o firmware manda (mesmo silenciada).
static void observe(const JsonDocument& m) {
  const char* evt = m["evt"];
  if (!evt) return;
  JsonVariantConst d = m["data"];
  if (strcmp(evt, "wifi_ap") == 0) {
    if (buildingCount < kMaxAps) {
      Ap& a = building[buildingCount++];
      const char* s = d["ssid"] | "";
      copyStr(a.ssid, sizeof(a.ssid), *s ? s : "<oculta>");
      a.rssi = d["rssi"] | -100;
      a.ch = d["ch"] | 0;
      a.open = strcmp(d["enc"] | "", "open") == 0;
    }
    apTotal++;
  } else if (strcmp(evt, "wifi_probe") == 0) {
    const char* s = d["ssid"] | "";
    copyStr(lastProbes[lastProbeNext], sizeof(lastProbes[0]), *s ? s : "<qualquer>");
    lastProbeNext = (lastProbeNext + 1) % 3;
    snprintf(lastEvt, sizeof(lastEvt), "probe: %s", *s ? s : "<qualquer>");
  } else if (strcmp(evt, "wifi_stats") == 0) {
    probes = d["probes"] | 0;
    uniques = d["unique"] | 0;
    beacons = d["beacons"] | 0;
    sniffCh = d["ch"] | 0;
    snprintf(activity, sizeof(activity), "sniffer ch %u", sniffCh);
  } else if (strcmp(evt, "ir_rx") == 0) {
    irCount++;
    snprintf(lastEvt, sizeof(lastEvt), "IR %s %s", (const char*)(d["proto"] | "?"), (const char*)(d["value"] | ""));
  } else if (strcmp(evt, "done") == 0) {
    const char* cmd = m["cmd"] | "";
    if (strcmp(cmd, "wifi_scan") == 0) {
      // ordena por sinal e publica a lista
      for (int i = 1; i < buildingCount; i++)
        for (int j = i; j > 0 && building[j].rssi > building[j - 1].rssi; j--) std::swap(building[j], building[j - 1]);
      memcpy(aps, building, sizeof(Ap) * buildingCount);
      apCount = buildingCount;
      snprintf(lastEvt, sizeof(lastEvt), "%d redes", apTotal);
      buildingCount = 0;
      apTotal = 0;
      scanRunning = false;
    } else if (strcmp(cmd, "wifi_sniff") == 0) {
      sniffRunning = false;
    }
    copyStr(activity, sizeof(activity), "ocioso");
  }
}

void begin() {
  bootAt = millis();
  // Placas tipo Heltec ligam o reset da tela no GPIO 16.
  pinMode(16, OUTPUT);
  digitalWrite(16, LOW);
  delay(5);
  digitalWrite(16, HIGH);

  const int cand[][2] = {{12, 14}, {14, 12}, {4, 5}, {5, 4}};
  uint8_t addr = 0;
  for (auto& c : cand) {
    if (c[0] == GL_PIN_IR_RX || c[1] == GL_PIN_IR_RX || c[0] == GL_PIN_IR_TX || c[1] == GL_PIN_IR_TX) continue;
    if (probe(c[0], c[1], addr)) {
      sda = c[0];
      scl = c[1];
      break;
    }
  }
  if (sda < 0) return;  // sem tela: módulo fica inativo

  oled = new SSD1306Wire(addr, sda, scl, GEOMETRY_128_64);
  oled->init();
  oled->flipScreenVertically();
  oled->setFont(ArialMT_Plain_10);
  oled->clear();
  oled->setTextAlignment(TEXT_ALIGN_CENTER);
  oled->drawString(64, 18, "GhostLink");
  oled->drawString(64, 34, "ESP8266");
  oled->display();
  oled->setTextAlignment(TEXT_ALIGN_LEFT);

  proto::addObserver(observe);
  pinMode(GL_PIN_BUTTON, INPUT_PULLUP);
}

void onHostLine() {
  if (mode == Mode::Pocket) {
    wifimod::stop();  // ainda silenciado: o host não vê os "done" internos
    scanRunning = sniffRunning = false;
    proto::setMuted(false);
  }
  mode = Mode::Host;
}

// ---- modo bolso ----

static void pocketStartPage() {
  JsonDocument none;
  wifimod::stop();
  scanRunning = sniffRunning = false;
  if (page == Page::Sniffer) {
    JsonDocument a;
    a["ch"] = 0;
    a["secs"] = 600;
    probes = uniques = beacons = 0;
    memset(lastProbes, 0, sizeof(lastProbes));
    wifimod::cmdSniff(0, a.as<JsonObjectConst>());
    sniffRunning = true;
  } else {
    nextScanAt = 0;
  }
}

static void pocketLoop() {
  // botão: borda de descida com debounce
  bool b = digitalRead(GL_PIN_BUTTON);
  if (!b && btnPrev && millis() - btnAt > 250) {
    btnAt = millis();
    page = page == Page::Networks ? Page::Sniffer : page == Page::Sniffer ? Page::Info : Page::Networks;
    pocketStartPage();
  }
  btnPrev = b;

  if (page == Page::Networks && !scanRunning && !wifimod::busy() && (int32_t)(millis() - nextScanAt) >= 0) {
    JsonDocument none;
    wifimod::cmdScan(0, none.as<JsonObjectConst>());
    scanRunning = true;
    nextScanAt = millis() + 10000;
  }
  if (page == Page::Sniffer && !sniffRunning) pocketStartPage();  // reinicia após 10 min
}

// ---- desenho ----

static void header(const char* title) {
  oled->drawString(0, 0, title);
  oled->drawHorizontalLine(0, 12, 128);
}

static void drawNetworks() {
  char t[32];
  snprintf(t, sizeof(t), "Redes: %d%s", apCount, scanRunning ? "  ..." : "");
  header(t);
  for (int i = 0; i < apCount && i < 5; i++) {
    char line[48];
    snprintf(line, sizeof(line), "%4d %2u%s %.17s", aps[i].rssi, aps[i].ch, aps[i].open ? "*" : " ", aps[i].ssid);
    oled->drawString(0, 13 + i * 10, line);
  }
}

static void drawSniffer() {
  char t[40];
  snprintf(t, sizeof(t), "Sniffer  ch %u", sniffCh);
  header(t);
  snprintf(t, sizeof(t), "probes %lu  unicos %lu", (unsigned long)probes, (unsigned long)uniques);
  oled->drawString(0, 13, t);
  snprintf(t, sizeof(t), "beacons %lu", (unsigned long)beacons);
  oled->drawString(0, 23, t);
  for (int i = 0; i < 3; i++) {
    const char* s = lastProbes[(lastProbeNext + 2 - i) % 3];
    if (*s) oled->drawString(0, 33 + i * 10, s);
  }
}

static void drawInfo() {
  header("GhostLink " GL_FW_VERSION);
  char t[40];
  oled->drawString(0, 13, WiFi.macAddress());
  snprintf(t, sizeof(t), "RAM livre %u KB", ESP.getFreeHeap() / 1024);
  oled->drawString(0, 23, t);
  snprintf(t, sizeof(t), "IR rx %d  tx %d", GL_PIN_IR_RX, GL_PIN_IR_TX);
  oled->drawString(0, 33, t);
  oled->drawString(0, 43, "Ligue no Poco p/ o app");
  oled->drawString(0, 53, "FLASH = proxima tela");
}

static void drawHost() {
  header("GhostLink  [conectado]");
  char t[40];
  snprintf(t, sizeof(t), "cmd: %s", lastCmd);
  oled->drawString(0, 13, t);
  oled->drawString(0, 23, activity);
  if (strncmp(activity, "sniffer", 7) == 0) {
    snprintf(t, sizeof(t), "probes %lu  unicos %lu", (unsigned long)probes, (unsigned long)uniques);
    oled->drawString(0, 33, t);
  } else if (apCount > 0) {
    snprintf(t, sizeof(t), "melhor: %s %d", aps[0].ssid, aps[0].rssi);
    oled->drawString(0, 33, t);
  }
  oled->drawString(0, 43, lastEvt);
  snprintf(t, sizeof(t), "IR capturados: %lu", (unsigned long)irCount);
  oled->drawString(0, 53, t);
}

void loop() {
  if (!oled) return;
  if (mode == Mode::Waiting && millis() - bootAt > GL_STANDALONE_AFTER_MS) {
    mode = Mode::Pocket;
    proto::setMuted(true);
    pocketStartPage();
  }
  if (mode == Mode::Pocket) pocketLoop();

  // I2C de tela cheia leva ~25 ms: 4 quadros/s basta e não atrapalha a serial.
  if (millis() - lastDraw < 250) return;
  lastDraw = millis();
  oled->clear();
  if (mode == Mode::Host) drawHost();
  else if (mode == Mode::Waiting) header("GhostLink  aguardando...");
  else if (page == Page::Networks) drawNetworks();
  else if (page == Page::Sniffer) drawSniffer();
  else drawInfo();
  oled->display();
}

void onCommand(const char* cmd) {
  copyStr(lastCmd, sizeof(lastCmd), cmd);
  if (strcmp(cmd, "wifi_scan") == 0) copyStr(activity, sizeof(activity), "varrendo redes");
  else if (strcmp(cmd, "ir_listen") == 0) copyStr(activity, sizeof(activity), "ouvindo IR");
}

}  // namespace oledmod

#endif  // ESP8266
