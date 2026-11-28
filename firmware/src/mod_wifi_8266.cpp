// Módulo Wi-Fi para ESP8266: varredura de redes e sniffer passivo de probe requests.
// Mesmo protocolo/eventos da versão ESP32 (mod_wifi.cpp). Somente recepção.
#if defined(ESP8266)
#include <ESP8266WiFi.h>
extern "C" {
#include <user_interface.h>
}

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

// Quadro de deauth/disassoc (detecção de ataque — IDS passivo).
struct AttackEvt {
  uint8_t src[6];
  uint8_t dst[6];
  uint8_t bssid[6];
  uint16_t reason;
  int8_t rssi;
  uint8_t ch;
  bool disassoc;
};

// Fila simples: o callback do SDK roda entre iterações do loop (não preempta), então basta um anel.
static constexpr uint8_t kQueue = 16;
static ProbeEvt queue[kQueue];
static volatile uint8_t qHead, qTail;

static constexpr uint8_t kAtkQueue = 8;
static AttackEvt atkQueue[kAtkQueue];
static volatile uint8_t aHead, aTail;

static volatile uint32_t cntMgmt, cntData, cntBeacon, cntProbe, cntDeauth;
static uint32_t cntUnique;
static uint8_t fixedCh, curCh;
static uint32_t sniffEndAt, lastHopAt, lastStatsAt;

static constexpr int kSeenSize = 96;
static uint32_t seen[kSeenSize];
static int seenCount, seenNext;

// Layout do buffer entregue pelo SDK do ESP8266 no modo promíscuo.
struct RxControl {
  signed rssi : 8;
  unsigned rate : 4;
  unsigned is_group : 1;
  unsigned : 1;
  unsigned sig_mode : 2;
  unsigned legacy_length : 12;
  unsigned damatch0 : 1;
  unsigned damatch1 : 1;
  unsigned bssidmatch0 : 1;
  unsigned bssidmatch1 : 1;
  unsigned MCS : 7;
  unsigned CWB : 1;
  unsigned HT_length : 16;
  unsigned Smoothing : 1;
  unsigned Not_Sounding : 1;
  unsigned : 1;
  unsigned Aggregation : 1;
  unsigned STBC : 2;
  unsigned FEC_CODING : 1;
  unsigned SGI : 1;
  unsigned rxend_state : 8;
  unsigned ampdu_cnt : 8;
  unsigned channel : 4;
  unsigned : 12;
};

struct SnifferBuf2 {  // len == 128: quadro de gerência (até 112 bytes)
  RxControl rx_ctrl;
  uint8_t buf[112];
  uint16_t cnt;
  uint16_t len;
};

static void macToStr(const uint8_t* mac, char* out) {
  snprintf(out, 18, "%02x:%02x:%02x:%02x:%02x:%02x", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
}

static const char* authName(uint8_t enc) {
  switch (enc) {
    case ENC_TYPE_NONE: return "open";
    case ENC_TYPE_WEP: return "wep";
    case ENC_TYPE_TKIP: return "wpa";
    case ENC_TYPE_CCMP: return "wpa2";
    case ENC_TYPE_AUTO: return "wpa/wpa2";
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

static void onPacket(uint8_t* buf, uint16_t len) {
  if (len == 12) return;  // só cabeçalho de rádio, sem quadro
  if (len != 128) {       // quadros de dados vêm com outro tamanho
    cntData++;
    return;
  }
  cntMgmt++;
  auto* sb = (SnifferBuf2*)buf;
  const uint8_t* f = sb->buf;
  uint16_t flen = min<uint16_t>(sb->len, sizeof(sb->buf));
  uint8_t type = (f[0] >> 2) & 0x03;
  uint8_t subtype = (f[0] >> 4) & 0x0F;
  if (type != 0) return;
  if (subtype == 8) {
    cntBeacon++;
    return;
  }
  // 12 = deauth, 10 = disassoc: o ataque de deauth clássico. Só detectamos.
  if ((subtype == 12 || subtype == 10) && flen >= 24) {
    cntDeauth++;
    uint8_t an = (aHead + 1) % kAtkQueue;
    if (an != aTail) {
      AttackEvt& a = atkQueue[aHead];
      memset(&a, 0, sizeof(a));
      memcpy(a.dst, f + 4, 6);
      memcpy(a.src, f + 10, 6);
      memcpy(a.bssid, f + 16, 6);
      if (flen >= 26) a.reason = f[24] | (f[25] << 8);
      a.rssi = sb->rx_ctrl.rssi;
      a.ch = curCh;
      a.disassoc = (subtype == 10);
      aHead = an;
    }
    return;
  }
  if (subtype != 4 || flen < 26) return;  // 4 = probe request
  cntProbe++;

  uint8_t next = (qHead + 1) % kQueue;
  if (next == qTail) return;  // fila cheia: descarta
  ProbeEvt& e = queue[qHead];
  memset(&e, 0, sizeof(e));
  memcpy(e.mac, f + 10, 6);
  uint8_t tag = f[24], tagLen = f[25];
  if (tag == 0 && tagLen <= 32 && 26 + tagLen <= flen) {
    for (uint8_t i = 0; i < tagLen; i++) {
      uint8_t c = f[26 + i];
      e.ssid[i] = (c < 0x20 || c == 0x7F) ? '?' : (char)c;
    }
  }
  e.rssi = sb->rx_ctrl.rssi;
  e.ch = curCh;
  qHead = next;
}

static void setChannel(uint8_t ch) {
  curCh = ch;
  wifi_set_channel(ch);
}

static void fillCounters(JsonDocument& d) {
  d["mgmt"] = cntMgmt;
  d["data"] = cntData;
  d["beacons"] = cntBeacon;
  d["probes"] = cntProbe;
  d["unique"] = cntUnique;
  d["deauth"] = cntDeauth;
}

static void finishSniff(bool stopped) {
  wifi_promiscuous_enable(0);
  state = State::Idle;
  JsonDocument d;
  fillCounters(d);
  d["stopped"] = stopped;
  proto::done("wifi_sniff", activeId, d.as<JsonVariantConst>());
}

void begin() {
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  WiFi.disconnect();
}

bool busy() { return state != State::Idle; }

void stop() {
  if (state == State::Sniffing) {
    finishSniff(true);
  } else if (state == State::Scanning) {
    state = State::Idle;
    WiFi.scanDelete();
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
  qHead = qTail = 0;
  aHead = aTail = 0;

  WiFi.disconnect();
  wifi_set_opmode(STATION_MODE);
  wifi_promiscuous_enable(0);
  wifi_set_promiscuous_rx_cb(onPacket);
  wifi_promiscuous_enable(1);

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
  int n = WiFi.scanComplete();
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
    yield();
  }
  WiFi.scanDelete();

  JsonDocument d;
  d["count"] = n;
  proto::done("wifi_scan", activeId, d.as<JsonVariantConst>());
}

static void loopSniff() {
  for (int i = 0; i < 8 && qTail != qHead; i++) {
    ProbeEvt e = queue[qTail];
    qTail = (qTail + 1) % kQueue;
    if (!markSeen(e)) continue;
    cntUnique++;
    char mac[18];
    macToStr(e.mac, mac);
    JsonDocument d;
    d["mac"] = mac;
    d["rand"] = (e.mac[0] & 0x02) != 0;
    d["ssid"] = e.ssid;
    d["rssi"] = e.rssi;
    d["ch"] = e.ch;
    proto::event("wifi_probe", d.as<JsonVariantConst>());
  }

  for (int i = 0; i < 4 && aTail != aHead; i++) {
    AttackEvt a = atkQueue[aTail];
    aTail = (aTail + 1) % kAtkQueue;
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
    JsonDocument d;
    d["ch"] = curCh;
    fillCounters(d);
    proto::event("wifi_stats", d.as<JsonVariantConst>());
  }
  if ((int32_t)(now - sniffEndAt) >= 0) finishSniff(false);
}

void loop() {
  if (state == State::Scanning) loopScan();
  else if (state == State::Sniffing) loopSniff();
}

}  // namespace wifimod

#endif  // ESP8266
