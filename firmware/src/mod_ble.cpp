#if defined(ESP32)
// Módulo BLE: scanner de dispositivos (com detecção de rastreadores)
// e transporte sem fio do protocolo via Nordic UART Service (NUS).
#include <NimBLEDevice.h>

#include "config.h"
#include "modules.h"
#include "protocol.h"

namespace blemod {

static const char* kNusService = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E";
static const char* kNusRx = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E";  // app -> módulo
static const char* kNusTx = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E";  // módulo -> app

static char deviceName[20];
static NimBLECharacteristic* txChar;
static volatile bool clientConnected;
static volatile uint16_t mtu = 23;

static std::string rxBuf;
static SemaphoreHandle_t rxMutex;

// ---------- scanner ----------

struct DevEvt {
  char addr[18];
  uint8_t addrType;
  int8_t rssi;
  bool hasTx;
  int8_t tx;
  char name[32];
  bool hasMfr;
  uint16_t mfr;
  uint8_t mfrData[24];
  uint8_t mfrLen;
  char svc[40];
  const char* tag;
};

static QueueHandle_t devQueue;
static volatile bool scanning, scanEnded;
static int32_t scanId;
static uint32_t scanCount;

// Identifica rastreadores e aparelhos conhecidos pelo anúncio BLE.
static const char* classify(NimBLEAdvertisedDevice* d, const std::string& mfr) {
  // Flipper Zero: anuncia o nome "Flipper <nome>".
  if (d->haveName() && strncmp(d->getName().c_str(), "Flipper", 7) == 0) return "flipper";
  if (mfr.size() >= 3 && (uint8_t)mfr[0] == 0x4C && (uint8_t)mfr[1] == 0x00) {
    return (uint8_t)mfr[2] == 0x12 ? "apple_findmy" : "apple";
  }
  for (int i = 0; i < d->getServiceDataCount(); i++) {
    if (d->getServiceDataUUID(i) == NimBLEUUID((uint16_t)0xFD5A)) return "samsung_smarttag";
  }
  for (int i = 0; i < d->getServiceUUIDCount(); i++) {
    NimBLEUUID u = d->getServiceUUID(i);
    if (u == NimBLEUUID((uint16_t)0xFEED) || u == NimBLEUUID((uint16_t)0xFEEC)) return "tile";
  }
  return nullptr;
}

class ScanCallbacks : public NimBLEAdvertisedDeviceCallbacks {
  void onResult(NimBLEAdvertisedDevice* d) override {
    DevEvt e = {};
    strlcpy(e.addr, d->getAddress().toString().c_str(), sizeof(e.addr));
    e.addrType = d->getAddressType();
    e.rssi = d->getRSSI();
    if (d->haveTXPower()) {
      e.hasTx = true;
      e.tx = d->getTXPower();
    }
    if (d->haveName()) strlcpy(e.name, d->getName().c_str(), sizeof(e.name));
    std::string mfr;
    if (d->haveManufacturerData()) {
      mfr = d->getManufacturerData();
      if (mfr.size() >= 2) {
        e.hasMfr = true;
        e.mfr = (uint8_t)mfr[0] | ((uint8_t)mfr[1] << 8);
        e.mfrLen = min(mfr.size() - 2, sizeof(e.mfrData));
        memcpy(e.mfrData, mfr.data() + 2, e.mfrLen);
      }
    }
    if (d->getServiceUUIDCount() > 0) strlcpy(e.svc, d->getServiceUUID(0).toString().c_str(), sizeof(e.svc));
    e.tag = classify(d, mfr);
    xQueueSend(devQueue, &e, 0);
  }
};

static void onScanEnd(NimBLEScanResults) { scanEnded = true; }

void cmdScan(int32_t id, JsonObjectConst args) {
  if (scanning) return proto::error(id, "busy");
  int secs = constrain(args["secs"] | 10, 1, 120);
  bool active = args["active"] | true;

  xQueueReset(devQueue);
  NimBLEScan* scan = NimBLEDevice::getScan();
  scan->setActiveScan(active);
  scan->setInterval(100);
  scan->setWindow(99);
  scan->setMaxResults(0);  // não guarda resultados; tudo vai pelo callback
  scan->setDuplicateFilter(true);

  scanning = true;
  scanEnded = false;
  scanId = id;
  scanCount = 0;
  if (!scan->start(secs, onScanEnd, false)) {
    scanning = false;
    return proto::error(id, "scan_failed");
  }

  JsonDocument d;
  d["secs"] = secs;
  proto::ok(id, d.as<JsonVariantConst>());
}

static void emitDevice(const DevEvt& e) {
  JsonDocument d;
  d["addr"] = e.addr;
  d["random"] = e.addrType != BLE_ADDR_PUBLIC;
  d["rssi"] = e.rssi;
  if (e.name[0]) d["name"] = e.name;
  if (e.hasTx) d["tx"] = e.tx;
  if (e.hasMfr) {
    d["mfr"] = e.mfr;
    char hex[sizeof(e.mfrData) * 2 + 1];
    for (int i = 0; i < e.mfrLen; i++) sprintf(hex + i * 2, "%02x", e.mfrData[i]);
    hex[e.mfrLen * 2] = 0;
    d["mfr_data"] = hex;
  }
  if (e.svc[0]) d["svc"] = e.svc;
  if (e.tag) d["tag"] = e.tag;
  proto::event("ble_dev", d.as<JsonVariantConst>());
}

static void finishScan(bool stopped) {
  scanning = false;
  JsonDocument d;
  d["count"] = scanCount;
  d["stopped"] = stopped;
  proto::done("ble_scan", scanId, d.as<JsonVariantConst>());
}

// ---------- transporte NUS ----------

class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer*) override { clientConnected = true; }
  void onDisconnect(NimBLEServer*) override {
    clientConnected = false;
    mtu = 23;
  }
  void onMTUChange(uint16_t value, ble_gap_conn_desc*) override { mtu = value; }
};

class RxCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c) override {
    auto value = c->getValue();
    xSemaphoreTake(rxMutex, portMAX_DELAY);
    if (rxBuf.size() + value.length() > GL_MAX_LINE * 2) rxBuf.clear();
    rxBuf.append((const char*)value.data(), value.length());
    xSemaphoreGive(rxMutex);
  }
};

static void bleSink(const char* data, size_t len) {
  if (!clientConnected || !txChar) return;
  size_t chunk = mtu > 23 ? mtu - 3 : 20;
  for (size_t off = 0; off < len; off += chunk) {
    size_t n = min(chunk, len - off);
    txChar->setValue((const uint8_t*)data + off, n);
    txChar->notify();
    delay(3);
  }
}

bool readLine(String& out) {
  bool found = false;
  xSemaphoreTake(rxMutex, portMAX_DELAY);
  size_t pos = rxBuf.find('\n');
  if (pos != std::string::npos) {
    out = String(rxBuf.substr(0, pos).c_str());
    rxBuf.erase(0, pos + 1);
    out.trim();
    found = out.length() > 0;
  }
  xSemaphoreGive(rxMutex);
  return found;
}

// ---------- ciclo de vida ----------

void begin() {
  devQueue = xQueueCreate(24, sizeof(DevEvt));
  rxMutex = xSemaphoreCreateMutex();

  uint64_t mac = ESP.getEfuseMac();
  snprintf(deviceName, sizeof(deviceName), "GhostLink-%02X%02X", (uint8_t)(mac >> 32), (uint8_t)(mac >> 40));

  NimBLEDevice::init(deviceName);
  NimBLEDevice::setPower(ESP_PWR_LVL_P9);
  NimBLEDevice::setMTU(247);

  // Pareamento com senha: sem ela ninguém por perto controla o módulo.
  NimBLEDevice::setSecurityAuth(true, true, true);
  NimBLEDevice::setSecurityPasskey(GL_BLE_PASSKEY);
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_DISPLAY_ONLY);

  NimBLEServer* server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  NimBLEService* svc = server->createService(kNusService);
  NimBLECharacteristic* rx =
      svc->createCharacteristic(kNusRx, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR | NIMBLE_PROPERTY::WRITE_AUTHEN);
  rx->setCallbacks(new RxCallbacks());
  txChar = svc->createCharacteristic(kNusTx, NIMBLE_PROPERTY::NOTIFY | NIMBLE_PROPERTY::READ_AUTHEN);
  svc->start();

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(kNusService);
  adv->setScanResponse(true);
  adv->start();

  NimBLEDevice::getScan()->setAdvertisedDeviceCallbacks(new ScanCallbacks(), false);
  proto::addSink(bleSink);
}

void loop() {
  if (!scanning) return;
  DevEvt e;
  for (int i = 0; i < 8 && xQueueReceive(devQueue, &e, 0) == pdTRUE; i++) {
    scanCount++;
    emitDevice(e);
  }
  if (scanEnded && uxQueueMessagesWaiting(devQueue) == 0) finishScan(false);
}

bool busy() { return scanning; }

void stop() {
  if (!scanning) return;
  NimBLEDevice::getScan()->stop();
  finishScan(true);
}

bool connected() { return clientConnected; }

const char* name() { return deviceName; }

}  // namespace blemod

#endif  // ESP32
