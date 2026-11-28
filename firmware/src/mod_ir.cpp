// Módulo IR: aprende códigos (TSOP reciclado) e reproduz (LED IR).
// O evento ir_rx traz os tempos "raw" em microssegundos — o mesmo
// formato do ConsumerIrManager do Android, então o Poco pode reproduzir.
#include <IRrecv.h>
#include <IRremoteESP8266.h>
#include <IRsend.h>
#include <IRutils.h>

#include "config.h"
#include "modules.h"
#include "protocol.h"

namespace irmod {

static constexpr uint16_t kCaptureSize = 1024;
static constexpr uint8_t kTimeoutMs = 50;
static constexpr uint16_t kMaxRaw = 1024;

static IRrecv irrecv(GL_PIN_IR_RX, kCaptureSize, kTimeoutMs, true);
static IRsend irsend(GL_PIN_IR_TX);
static decode_results results;

static bool listening;
static int32_t listenId;
static uint32_t listenEndAt, listenCount;

static void emitCapture() {
  JsonDocument d;
  decode_type_t type = results.decode_type;
  d["proto"] = typeToString(type);
  d["bits"] = results.bits;
  d["repeat"] = results.repeat;
  if (hasACState(type)) {
    String hex;
    for (uint16_t i = 0; i < results.bits / 8; i++) {
      char b[3];
      sprintf(b, "%02X", results.state[i]);
      hex += b;
    }
    d["state"] = hex;
  } else {
    d["value"] = uint64ToString(results.value, 16);
  }
  d["khz"] = 38;

  uint16_t* raw = resultToRawArray(&results);
  uint16_t len = getCorrectedRawLength(&results);
  JsonArray arr = d["raw"].to<JsonArray>();
  for (uint16_t i = 0; i < len; i++) arr.add(raw[i]);
  delete[] raw;
  if (results.overflow) d["overflow"] = true;

  proto::event("ir_rx", d.as<JsonVariantConst>());
}

static void finishListen(bool stopped) {
  irrecv.disableIRIn();
  listening = false;
  JsonDocument d;
  d["count"] = listenCount;
  d["stopped"] = stopped;
  proto::done("ir_listen", listenId, d.as<JsonVariantConst>());
}

void begin() {
  irsend.begin();
  irrecv.setUnknownThreshold(12);  // ignora ruído curto
}

bool busy() { return listening; }

void stop() {
  if (listening) finishListen(true);
}

void cmdListen(int32_t id, JsonObjectConst args) {
  if (listening) return proto::error(id, "busy");
  int secs = constrain(args["secs"] | 20, 1, 300);
  irrecv.enableIRIn();
  listening = true;
  listenId = id;
  listenCount = 0;
  listenEndAt = millis() + secs * 1000UL;

  JsonDocument d;
  d["secs"] = secs;
  d["pin"] = GL_PIN_IR_RX;
  proto::ok(id, d.as<JsonVariantConst>());
}

static bool hexToBytes(const char* hex, uint8_t* out, size_t maxLen, size_t& outLen) {
  size_t n = strlen(hex);
  if (n == 0 || n % 2 || n / 2 > maxLen) return false;
  for (size_t i = 0; i < n / 2; i++) {
    char b[3] = {hex[i * 2], hex[i * 2 + 1], 0};
    char* end;
    out[i] = strtoul(b, &end, 16);
    if (*end) return false;
  }
  outLen = n / 2;
  return true;
}

void cmdSend(int32_t id, JsonObjectConst args) {
  bool sent = false;

  // Evita que o próprio receptor capture o que estamos enviando.
  if (listening) irrecv.disableIRIn();

  JsonArrayConst raw = args["raw"];
  if (!raw.isNull()) {
    size_t n = raw.size();
    if (n == 0 || n > kMaxRaw) {
      if (listening) irrecv.enableIRIn();
      return proto::error(id, "bad_raw");
    }
    uint16_t khz = args["khz"] | 38;
    uint16_t* buf = new uint16_t[n];
    for (size_t i = 0; i < n; i++) buf[i] = raw[i].as<uint16_t>();
    irsend.sendRaw(buf, n, khz);
    delete[] buf;
    sent = true;
  } else {
    const char* protoName = args["proto"];
    decode_type_t type = protoName ? strToDecodeType(protoName) : decode_type_t::UNKNOWN;
    if (type == decode_type_t::UNKNOWN) {
      if (listening) irrecv.enableIRIn();
      return proto::error(id, protoName ? "unknown_proto" : "missing_proto_or_raw");
    }
    if (hasACState(type)) {
      uint8_t state[kStateSizeMax];
      size_t len;
      const char* hex = args["state"] | "";
      if (hexToBytes(hex, state, sizeof(state), len)) sent = irsend.send(type, state, len);
    } else {
      uint64_t value = strtoull(args["value"] | "0", nullptr, 16);
      uint16_t bits = args["bits"] | 0;
      if (bits == 0) bits = IRsend::defaultBits(type);
      uint16_t repeat = args["repeat"] | 0;
      sent = irsend.send(type, value, bits, repeat);
    }
  }

  if (listening) irrecv.enableIRIn();
  if (sent) proto::ok(id);
  else proto::error(id, "send_failed");
}

void loop() {
  if (!listening) return;
  if (irrecv.decode(&results)) {
    listenCount++;
    emitCapture();
    irrecv.resume();
  }
  if ((int32_t)(millis() - listenEndAt) >= 0) finishListen(false);
}

}  // namespace irmod
