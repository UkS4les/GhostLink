# Protocolo GhostLink v0.1

Uma mensagem **JSON por linha** (terminada em `\n`), nos dois sentidos.
Transportes: **serial USB** (115200 baud) ou **BLE** (Nordic UART Service).

## Mensagens

**Comando (app → módulo)**
```json
{"id": 7, "cmd": "wifi_scan", "args": {"hidden": true}}
```
`id` é escolhido pelo app e volta na resposta. `args` é opcional.

**Resposta**
```json
{"id": 7, "ok": true, "data": {...}}
{"id": 7, "ok": false, "error": "busy"}
```

**Evento** (dados chegando durante um comando de fluxo)
```json
{"evt": "wifi_ap", "data": {...}}
```

**Fim de fluxo**
```json
{"evt": "done", "cmd": "wifi_scan", "id": 7, "data": {"count": 12}}
```

Comandos de fluxo (`wifi_scan`, `wifi_sniff`, `ble_scan`, `ir_listen`) respondem `ok`
imediatamente, emitem eventos e terminam com `done`. Ao ligar, o módulo envia `{"evt":"hello"}`
com os mesmos dados de `info`.

## Comandos

| Comando | Args | Retorno / eventos |
|---|---|---|
| `ping` | — | `{pong, uptime}` |
| `info` | — | `{fw, ver, name, chip, rev, cores, mhz, flash, heap, mac, ble_client?, pins, modules}` — `modules` lista o que o chip tem (`wifi`, `ble`, `ir`, `oled`) |
| `help` | — | lista de comandos |
| `stop` | — | para todos os fluxos (cada um emite seu `done` com `stopped: true`) |
| `wifi_scan` | `hidden` (bool, padrão true) | eventos `wifi_ap`: `{ssid, bssid, rssi, ch, enc}` → `done {count}` |
| `wifi_sniff` | `ch` (0 = varrer 1–13, padrão 0), `secs` (1–600, padrão 30) | eventos `wifi_probe`: `{mac, rand, ssid, rssi, ch}`; `wifi_attack`: `{kind, src, dst, bssid, reason, rssi, ch}`; `wifi_stats` a cada 2 s: `{ch, mgmt, data, beacons, probes, unique, deauth}` → `done` |
| `ble_scan` (só ESP32) | `secs` (1–120, padrão 10), `active` (bool, padrão true) | eventos `ble_dev`: `{addr, random, rssi, name?, tx?, mfr?, mfr_data?, svc?, tag?}` → `done {count}` |
| `ir_listen` | `secs` (1–300, padrão 20) | eventos `ir_rx`: `{proto, bits, repeat, value \| state, khz, raw[]}` → `done {count}` |
| `ir_send` | `proto` + `value` (hex) [+ `bits`, `repeat`] **ou** `proto` + `state` (hex, ar-condicionado) **ou** `raw[]` + `khz` | `ok` |

### Detalhes

- `wifi_probe.rand = true`: MAC aleatório (celulares modernos fazem isso para privacidade).
- `wifi_attack.kind`: `deauth` ou `disassoc`. São quadros de gerência que derrubam clientes da
  rede; uma rajada deles é o ataque de deauth. O firmware **só detecta e avisa** — nunca transmite.
  `reason` é o código de motivo 802.11. `src`/`dst`/`bssid` são os MACs do quadro.
- `ble_dev.tag`: `apple_findmy` (AirTag/rede Buscar), `apple`, `samsung_smarttag`, `tile`, `flipper`.
- `ir_rx.raw`: durações em microssegundos alternando ligado/desligado, começando por ligado — o
  mesmo formato do `ConsumerIrManager.transmit(freq, pattern)` do Android. Para reproduzir no
  Poco: `transmit(khz * 1000, raw)`.
- `ir_rx.proto = "UNKNOWN"`: protocolo não reconhecido; use `raw` para reproduzir.

## Erros

`bad_json`, `missing_cmd`, `unknown_cmd`, `line_too_long`, `busy`, `bad_channel`,
`scan_failed`, `sniff_failed`, `bad_raw`, `unknown_proto`, `missing_proto_or_raw`, `send_failed`.

## BLE (Nordic UART Service)

| | UUID |
|---|---|
| Serviço | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` |
| RX (app escreve) | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` |
| TX (notificações) | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` |

Exige pareamento com senha (`GL_BLE_PASSKEY` em `include/config.h`). As linhas longas chegam
quebradas em várias notificações: junte até o `\n`. Peça MTU 247 ao conectar.
