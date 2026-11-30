<p align="center"><img src="docs/logo.png" width="160" alt="GhostLink"></p>

# GhostLink

Multiferramenta de bolso, open-source e de custo zero, no estilo "Flipper". O **Poco X3 NFC**
(LineageOS) faz o papel de tela e cérebro. Placas **ESP32** e **ESP8266** que estavam na gaveta
viram módulos de rádio ligados a ele pelo cabo OTG.

> **Situação (28/11/2026):** o firmware (ESP32 e ESP8266) e o app **compilam sem erros**, mas
> **ainda não foram testados em hardware real**. O [roteiro de teste](#4-roteiro-de-teste) serve
> para esse primeiro teste.

```
GhostLink/
├── android/    app do Poco (Kotlin + Jetpack Compose)            → android/README.md
├── firmware/   módulos ESP32 / ESP8266 (PlatformIO + Arduino)    → firmware/README.md
│   ├── PROTOCOL.md          protocolo JSON por linha (serial ou BLE)
│   └── tools/               glcli.py (cliente de teste no PC), sync_assets.sh
└── docs/
```

## 1. Hardware e papel de cada peça

| Peça | Papel |
|---|---|
| **Poco X3 NFC** | App central: NFC, **emissor IR**, Wi-Fi e BLE próprios, recon e pacotes na LAN, vigia da rede |
| **ESP32** (4×, sem tela) | Módulo completo: Wi-Fi (scan e sniffer), **BLE**, IR. Também fala por BLE, sem fio |
| **ESP8266** (ESP-12F com OLED, e uma comum) | Módulo sem BLE: Wi-Fi (scan e sniffer) e IR. Com a tela, também funciona sozinho no **modo bolso** |
| **M5StickC Plus** | Firmware **Bruce** (referência e ferramenta de bolso) |
| **Digispark** | BadUSB (scripts para os seus próprios PCs) |
| **Orange Pi** | Base Linux: logs e análise |
| **2 modems velhos** | Laboratório de hardware hacking (UART, dump de firmware, talvez OpenWrt) |

Peças baratas para o futuro: CC1101 (sub-GHz), PN532 (NFC), RDM6300 (RFID 125 kHz). O receptor
IR (TSOP) sai de graça de uma TV ou DVD velho.

## 2. O que já funciona (no código)

### App Android
| Aba | Precisa de módulo? | Função |
|---|---|---|
| **Device** | não | Hardware do celular e relatório exportável |
| **Wi-Fi → Redes** | não | Redes pelo rádio do celular ou do módulo |
| **Wi-Fi → Sniffer** | sim | Probe requests + **detector de deauth/disassoc** (IDS passivo) |
| **Wi-Fi → LAN** | não | Hosts, portas com banner, serviços mDNS/SSDP |
| **Wi-Fi → Pacotes** | não | Ping, traceroute, TCP (com TLS), UDP, DNS, HTTP, Wake-on-LAN, **escutar porta**; camadas e hex |
| **Wi-Fi → Vigia** | não | Em segundo plano: avisa quando entra aparelho desconhecido ou cai um aparelho ★ |
| **Wi-Fi → Wardriving** | não | Scan + GPS → mapa das redes e exporta **CSV WiGLE** |
| **BLE → Dispositivos** | em parte | Rastreadores (AirTag/SmartTag/Tile), **Flipper Zero**, **spam de pareamento**, GATT |
| **BLE → Rastreadores** | não | Histórico e **alarme de rastreador te seguindo** |
| **IR** | em parte | Aprende no módulo e reproduz **pelo IR do Poco** ou pelo módulo |
| **NFC** | não | Lê tags e cartões (UID, NDEF, memória NTAG) e grava URL ou texto |
| **Módulo** | sim | Conexão, info, console e **gravação do firmware pelo OTG** (detecta ESP32 ou ESP8266) |

### Firmware dos módulos
| | ESP32 | ESP8266 |
|---|---|---|
| `wifi_scan`, `wifi_sniff` (+ detecção de deauth) | ✔ | ✔ |
| `ble_scan` (+ Flipper) e transporte BLE | ✔ | — (não tem Bluetooth) |
| `ir_listen`, `ir_send` | ✔ (RX 14, TX 4) | ✔ (RX 13, TX 15) |
| Tela OLED e modo bolso | — | ✔ (pinos detectados sozinhos) |
| Flash / RAM usados | 36% / 17% | 37% / 41% |

## 3. Compilar

```bash
# app (JDK 17 + Android SDK)
cd android && ./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk

# firmware: compila os dois chips e embute no app (o app grava o módulo pelo OTG)
firmware/tools/sync_assets.sh

# ou gravar pelo PC
cd firmware && pio run -e esp32 -t upload      # ou -e esp8266
```

Troque `GL_BLE_PASSKEY` em [firmware/include/config.h](firmware/include/config.h) antes de usar o BLE.

## 4. Roteiro de teste

Marque cada etapa conforme for testando. Se alguma falhar, anote a mensagem de erro exata.

### A — Só o Poco
- [ ] Instalar o APK e ativar o NFC
- [ ] **NFC**: aproximar um cartão. Devem aparecer o tipo, o UID, ATQA/SAK e as tecnologias
- [ ] **IR**: deve aparecer "Emissor IR do celular: disponível"

### B — Firmware pelo PC
- [ ] Ver o texto na blindagem do chip (ESP32-WROOM-32? ESP-12F?)
- [ ] `pio run -e esp32 -t upload` (ou `-e esp8266`). Se travar em "Connecting…", segure **BOOT/FLASH**
- [ ] `python3 firmware/tools/glcli.py /dev/ttyUSB0` e digitar `info`, `wifi_scan`, `ble_scan secs=15`

### C — Módulo no Poco
- [ ] Ligar pelo **USB-C OTG**, aceitar "abrir com GhostLink" e marcar **sempre**
- [ ] **Módulo**: mostra o chip e as informações. Testar **Gravar firmware** (o log mostra `Chip: ESP32` ou `Chip: ESP8266`)
- [ ] **Wi-Fi → Redes** (fonte Módulo) e **Sniffer**; **BLE** (só ESP32)

### C2 — Pacotes (Wi-Fi de casa)
- [ ] **Ping** no gateway: deve mostrar latência e TTL
- [ ] **Traceroute** para `8.8.8.8`: deve listar os saltos
- [ ] **DNS** `exemplo.com` tipo A, e **HTTP** `http://<ip do roteador>/`
- [ ] **Escutar** TCP 4444 e, no PC, `nc <ip do Poco> 4444`: o texto digitado aparece no app
- [ ] **Wake-on-LAN** com o MAC do seu PC (precisa estar ativado na BIOS)

### C3 — Vigia da rede
- [ ] **Varrer agora**: a 1ª varredura "aprende" a rede
- [ ] Marcar com ★ um aparelho e renomear. Ligar o vigia (aceitar notificações) com intervalo de **2 min**
- [ ] Ligar um aparelho novo na rede: deve chegar "Novo aparelho na rede"
- [ ] Desligar o aparelho com ★: após ~2 varreduras deve chegar "Aparelho fora do ar"

### D — IR completo (TSOP reciclado)
- [ ] TSOP: OUT → GPIO 14 (ESP32) ou 13 (ESP8266), VCC → **3V3**, GND → GND
- [ ] **IR → Escutar**, apertar um botão do controle da TV, salvar e tocar **Poco** apontando para a TV

### C4 — Wardriving e detecções (só o Poco)
- [ ] **Wi-Fi → Wardriving → Iniciar** (aceitar localização, GPS ligado); andar um pouco: o mapa enche de pontos
- [ ] **Parar → Exportar**: salva um `.csv` WiGLE (abre no wigle.net ou num leitor de mapa)
- [ ] **BLE → Dispositivos → Escanear**: um Flipper Zero perto aparece marcado; se houver, o spam de pareamento dispara o aviso
- [ ] **BLE → Rastreadores**: escanear algumas vezes ao longo do tempo com um AirTag/Tile por perto → vira "te seguindo" após 3 varreduras / 8 min

### D2 — Detector de deauth (precisa de módulo + uma fonte de deauth sua)
- [ ] **Wi-Fi → Sniffer** com o módulo: rodar uma ferramenta de deauth **na sua própria rede/laboratório** → aparecem os quadros em vermelho e o contador `deauth`

### E — ESP8266 com tela (modo bolso)
- [ ] Ligar só na energia (sem o app): ~8 s depois a tela lista as redes
- [ ] Botão **FLASH** troca de tela: Redes → Sniffer → Info
- [ ] Ligar no Poco e abrir o app: a tela muda para "[conectado]" e mostra o comando atual

### Problemas comuns
| Sintoma | Solução |
|---|---|
| `Permission denied: /dev/ttyUSB0` | `sudo usermod -aG dialout $USER` e fazer logout |
| Gravação trava em "Connecting…" / SYNC | Segurar **BOOT** (ESP32) ou **FLASH** (ESP8266) |
| App: "Nenhum módulo no USB" | Cabo só de energia, adaptador OTG ruim ou OTG desligado no ROM |
| Erro `busy` | Algo já está rodando: tocar em **Parar** |
| Módulo reinicia em loop | Fonte fraca: use outra porta ou cabo |
| Tela do ESP8266 apagada | Placa com outra pinagem ou controlador SH1106: anote o modelo e tire uma foto da placa |

## 5. Limites (não negociáveis)
- Use **só nos seus próprios dispositivos e redes**. Invadir dispositivo alheio é crime (Lei 12.737/2012).
- **Sem jammer, deauth, flood ou injeção de quadros.** Interferir em radiofrequência é proibido pela Anatel.
  Onde ferramentas ofensivas (Marauder, Bruce) **atacam**, o GhostLink **detecta**: o sniffer aponta a
  rajada de deauth, e o BLE aponta o spam de pareamento. Para o lado ofensivo em laboratório, o
  M5StickC Plus já roda o Bruce.
- Probe requests, endereços BLE e a lista do Vigia identificam pessoas: não guarde nem publique esses dados (LGPD).

## 6. Próximos passos
1. Conexão app ↔ módulo por **BLE** (o firmware da ESP32 já suporta)
2. Importar controles prontos da **Flipper-IRDB** para o emissor IR do Poco
3. Vigia: religar sozinho após reiniciar o celular
4. Exportar dumps NFC e logs para o Orange Pi
5. Módulo **sub-GHz** com CC1101; mesh **LoRa** quando houver um módulo

Faltam ainda o modelo exato das ESP32 (se forem S2 ou S3, dá para fazer BadUSB pelo celular) e a
etiqueta e a foto dos pinos dos modems.

## 7. Licença
[MIT](LICENSE). Use só nos seus próprios dispositivos e redes, ou em engajamento autorizado
(ver os limites na seção 5).
