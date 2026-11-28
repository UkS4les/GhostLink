// Módulo Wi-Fi: varredura de redes e sniffer passivo de probe requests.
// Somente recepção — nada é transmitido além da varredura padrão.
#if defined(ESP32)
#include <WiFi.h>
#include <esp_wifi.h>

#include "config.h"
#include "modules.h"
#include "protocol.h"

namespace wifimod {

enum class State { Idle, Scanning, Sniffing };
static State state = State::Idle;
static int32_t activeId = 0;

struct ProbeEvt {
  uint8_t mac[6];
  char ssid[33];
  int8_t rssi;
  uint8_t ch;
};

// Quadro de deauth/disassoc capturado (detecção de ataque — IDS passivo).
struct AttackEvt {
  uint8_t src[6];
  uint8_t dst[6];
  uint8_t bssid[6];
  uint16_t reason;
  int8_t rssi;
  uint8_t ch;
  bool disassoc;
};

static QueueHandle_t probeQueue;
static QueueHandle_t attackQueue;
static volatile uint32_t cntMgmt, cntData, cntBeacon, cntProbe, cntDeauth;
static uint32_t cntUnique;
static uint8_t fixedCh, curCh;
static uint32_t sniffEndAt, lastHopAt, lastStatsAt;

// Deduplicação simples (MAC + SSID) dentro de uma sessão.
static constexpr int kSeenSize = 128;
static uint32_t seen[kSeenSize];
static int seenCount, seenNext;

static void macToStr(const uint8_t* mac, char* out) {
  snprintf(out, 18, "%02x:%02x:%02x:%02x:%02x:%02x", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
}

static const char* authName(wifi_auth_mode_t mode) {
  switch (mode) {
    case WIFI_AUTH_OPEN: return "open";
    case WIFI_AUTH_WEP: return "wep";
    case WIFI_AUTH_WPA_PSK: return "wpa";
    case WIFI_AUTH_WPA2_PSK: return "wpa2";
    case WIFI_AUTH_WPA_WPA2_PSK: return "wpa/wpa2";
    case WIFI_AUTH_WPA2_ENTERPRISE: return "wpa2-ent";
    case WIFI_AUTH_WPA3_PSK: return "wpa3";
    case WIFI_AUTH_WPA2_WPA3_PSK: return "wpa2/wpa3";
    default: return "unknown";
  }
}

static uint32_t fnv1a(const uint8_t* data, size_t len, uint32_t h = 2166136261u) {
  for (size_t i = 0; i < len; i++) h = (h ^ data[i]) * 16777619u;
  return h;
}

static bool markSeen(const ProbeEvt& e) {
  uint32_t h = fnv1a(e.mac, 6);
  h = fnv1a((const uint8_t*)e.ssid, strlen(e.ssid), h);
  for (int i = 0; i < seenCount; i++)
    if (seen[i] == h) return false;
  seen[seenNext] = h;
  seenNext = (seenNext + 1) % kSeenSize;
  if (seenCount < kSeenSize) seenCount++;
  return true;
}

// Roda na task do Wi-Fi: só copia dados para a fila, sem serial.
static void onPacket(void* buf, wifi_promiscuous_pkt_type_t type) {
  if (type == WIFI_PKT_DATA) {
    cntData++;
    return;
  }
  if (type != WIFI_PKT_MGMT) return;
  cntMgmt++;

  auto* pkt = (const wifi_promiscuous_pkt_t*)buf;
  const uint8_t* f = pkt->payload;
  uint16_t len = pkt->rx_ctrl.sig_len;
  uint8_t subtype = (f[0] >> 4) & 0x0F;

  if (subtype == 8) {
    cntBeacon++;
    return;
  }
  // 12 = deauth, 10 = disassociation. Ninguém legítimo manda isso em rajada:
  // é o ataque de deauth clássico. Só detectamos e avisamos (não transmitimos).
  if ((subtype == 12 || subtype == 10) && len >= 24) {
    cntDeauth++;
    AttackEvt a = {};
    memcpy(a.dst, f + 4, 6);
    memcpy(a.src, f + 10, 6);
    memcpy(a.bssid, f + 16, 6);
    if (len >= 26) a.reason = f[24] | (f[25] << 8);
    a.rssi = pkt->rx_ctrl.rssi;
    a.ch = pkt->rx_ctrl.channel;
    a.disassoc = (subtype == 10);
    xQueueSend(attackQueue, &a, 0);
    return;
  }
  if (subtype != 4 || len < 26) return;  // 4 = probe request
  cntProbe++;

  ProbeEvt e = {};
  memcpy(e.mac, f + 10, 6);
  uint8_t tag = f[24], tagLen = f[25];
  if (tag == 0 && tagLen <= 32 && 26 + tagLen <= len) {
    for (uint8_t i = 0; i < tagLen; i++) {
      uint8_t c = f[26 + i];
      e.ssid[i] = (c < 0x20 || c == 0x7F) ? '?' : (char)c;
    }
  }
  e.rssi = pkt->rx_ctrl.rssi;
  e.ch = pkt->rx_ctrl.channel;
  xQueueSend(probeQueue, &e, 0);
}

static void setChannel(uint8_t ch) {
  curCh = ch;
  esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);
}

static void emitStats() {
  JsonDocument d;
  d["ch"] = curCh;
  d["mgmt"] = cntMgmt;
  d["data"] = cntData;
  d["beacons"] = cntBeacon;
  d["probes"] = cntProbe;
  d["unique"] = cntUnique;
  d["deauth"] = cntDeauth;
  proto::event("wifi_stats", d.as<JsonVariantConst>());
}

static void finishSniff(bool stopped) {
  esp_wifi_set_promiscuous(false);
  state = State::Idle;
  JsonDocument d;
  d["mgmt"] = cntMgmt;
  d["data"] = cntData;
  d["beacons"] = cntBeacon;
  d["probes"] = cntProbe;
  d["unique"] = cntUnique;
  d["deauth"] = cntDeauth;
  d["stopped"] = stopped;
  proto::done("wifi_sniff", activeId, d.as<JsonVariantConst>());
}

void begin() {
  probeQueue = xQueueCreate(32, sizeof(ProbeEvt));
  attackQueue = xQueueCreate(16, sizeof(AttackEvt));
  WiFi.mode(WIFI_STA);
  WiFi.disconnect();
}

bool busy() { return state != State::Idle; }

void stop() {
  if (state == State::Sniffing) {
    finishSniff(true);
  } else if (state == State::Scanning) {
    state = State::Idle;
    JsonDocument d;
    d["stopped"] = true;
    proto::done("wifi_scan", activeId, d.as<JsonVariantConst>());
  }
}

void cmdScan(int32_t id, JsonObjectConst args) {
  if (busy()) return proto::error(id, "busy");
  bool hidden = args["hidden"] | true;
  if (WiFi.scanNetworks(true, hidden) == WIFI_SCAN_FAILED) return proto::error(id, "scan_failed");
  state = State::Scanning;
  activeId = id;
  proto::ok(id);
}

void cmdSniff(int32_t id, JsonObjectConst args) {
  if (busy()) return proto::error(id, "busy");
  int ch = args["ch"] | 0;
  int secs = args["secs"] | 30;
  if (ch < 0 || ch > GL_SNIFF_MAX_CH) return proto::error(id, "bad_channel");
  secs = constrain(secs, 1, 600);

  cntMgmt = cntData = cntBeacon = cntProbe = cntDeauth = 0;
  cntUnique = 0;
  seenCount = seenNext = 0;
  xQueueReset(probeQueue);
  xQueueReset(attackQueue);

  wifi_promiscuous_filter_t filter = {.filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT | WIFI_PROMIS_FILTER_MASK_DATA};
  esp_wifi_set_promiscuous_filter(&filter);
  esp_wifi_set_promiscuous_rx_cb(&onPacket);
  if (esp_wifi_set_promiscuous(true) != ESP_OK) return proto::error(id, "sniff_failed");

  fixedCh = ch;
  setChannel(ch ? ch : 1);
  state = State::Sniffing;
  activeId = id;
  sniffEndAt = millis() + secs * 1000UL;
  lastHopAt = lastStatsAt = millis();

  JsonDocument d;
  d["ch"] = ch;
  d["secs"] = secs;
  proto::ok(id, d.as<JsonVariantConst>());
}

static void loopScan() {
  int16_t n = WiFi.scanComplete();
  if (n == WIFI_SCAN_RUNNING) return;
  state = State::Idle;
  if (n < 0) return proto::error(activeId, "scan_failed");

  for (int i = 0; i < n; i++) {
    JsonDocument d;
    d["ssid"] = WiFi.SSID(i);
    d["bssid"] = WiFi.BSSIDstr(i);
    d["rssi"] = WiFi.RSSI(i);
    d["ch"] = WiFi.channel(i);
    d["enc"] = authName(WiFi.encryptionType(i));
    proto::event("wifi_ap", d.as<JsonVariantConst>());
  }
  WiFi.scanDelete();

  JsonDocument d;
  d["count"] = n;
  proto::done("wifi_scan", activeId, d.as<JsonVariantConst>());
}

static void loopSniff() {
  ProbeEvt e;
  for (int i = 0; i < 8 && xQueueReceive(probeQueue, &e, 0) == pdTRUE; i++) {
    if (!markSeen(e)) continue;
    cntUnique++;
    char mac[18];
    macToStr(e.mac, mac);
    JsonDocument d;
    d["mac"] = mac;
    d["rand"] = (e.mac[0] & 0x02) != 0;  // MAC aleatório (bit "locally administered")
    d["ssid"] = e.ssid;
    d["rssi"] = e.rssi;
    d["ch"] = e.ch;
    proto::event("wifi_probe", d.as<JsonVariantConst>());
  }

  AttackEvt a;
  for (int i = 0; i < 4 && xQueueReceive(attackQueue, &a, 0) == pdTRUE; i++) {
    char src[18], dst[18], bssid[18];
    macToStr(a.src, src);
    macToStr(a.dst, dst);
    macToStr(a.bssid, bssid);
    JsonDocument d;
    d["kind"] = a.disassoc ? "disassoc" : "deauth";
    d["src"] = src;
    d["dst"] = dst;
    d["bssid"] = bssid;
    d["reason"] = a.reason;
    d["rssi"] = a.rssi;
    d["ch"] = a.ch;
    proto::event("wifi_attack", d.as<JsonVariantConst>());
  }

  uint32_t now = millis();
  if (fixedCh == 0 && now - lastHopAt >= GL_SNIFF_HOP_MS) {
    lastHopAt = now;
    setChannel(curCh >= GL_SNIFF_MAX_CH ? 1 : curCh + 1);
  }
  if (now - lastStatsAt >= 2000) {
    lastStatsAt = now;
    emitStats();
  }
  if ((int32_t)(now - sniffEndAt) >= 0) finishSniff(false);
}

void loop() {
  if (state == State::Scanning) loopScan();
  else if (state == State::Sniffing) loopSniff();
}

}  // namespace wifimod

#endif  // ESP32
