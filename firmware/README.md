# GhostLink — firmware dos módulos (ESP32 e ESP8266)

Transforma uma ESP32 ou um ESP8266 comum num módulo de rádio controlado pelo celular.
O Poco é a tela e o cérebro; o módulo faz o trabalho de hardware. Os dois chips falam o mesmo
protocolo; o ESP8266 só não tem BLE.

| Módulo | O que faz |
|---|---|
| **Wi-Fi** | Lista redes; sniffer **passivo** de probe requests (quais redes os aparelhos ao redor procuram) |
| **BLE** (só ESP32) | Lista dispositivos Bluetooth e marca rastreadores (AirTag, SmartTag, Tile) |
| **OLED** (só ESP8266) | Mostra o que o celular está fazendo; sem celular, vira scanner de bolso |
| **IR** | Aprende códigos de controle remoto e reproduz |
| **Transporte** | USB-serial (cabo OTG no Poco) ou BLE (sem fio, com senha) |

O protocolo está em [PROTOCOL.md](PROTOCOL.md).

## Compilar e gravar

```bash
pip install platformio          # ou use a extensão PlatformIO do VS Code
cd firmware
pio run -e esp32 -t upload      # ESP32
pio run -e esp8266 -t upload    # ESP8266 (ESP-12F / NodeMCU / placas com OLED)
pio device monitor              # vê a saída
```

Se a placa não entrar em modo de gravação, segure o botão **BOOT** enquanto o upload começa.

Sem PC: o app grava o firmware pelo OTG (**Módulo → Gravar firmware**) e detecta o chip sozinho.
Depois de mudar o código, rode `tools/sync_assets.sh` para atualizar o firmware embutido no app.

Pinos e senha BLE ficam em [include/config.h](include/config.h). **Troque `GL_BLE_PASSKEY`.**

## Testar pelo PC

```bash
pip install pyserial
python3 tools/glcli.py /dev/ttyUSB0
```
Depois digite `info`, `wifi_scan`, `ble_scan secs=15`, `ir_listen`…

No Linux, se der "permissão negada" na porta: `sudo usermod -aG dialout $USER` e faça logout.

## ESP8266

| | Pino |
|---|---|
| Receptor IR (TSOP) | GPIO 13 (D7) |
| Emissor IR | GPIO 15 (D8) |
| LED | GPIO 2 (aceso em nível baixo) |
| Botão do modo bolso | GPIO 0 (FLASH) |
| Tela OLED SSD1306 128×64 | detectada sozinha: SDA/SCL em 12/14, 14/12, 4/5 ou 5/4 |

**Modo bolso:** com a tela e sem nenhum comando do celular por 8 s depois de ligar, o ESP8266
passa a funcionar sozinho. O botão FLASH troca de tela: **Redes** (atualiza a cada 10 s) →
**Sniffer** (contagem de probe requests) → **Info**. Basta o celular mandar um comando para ele
voltar ao modo normal, sem vazar nada do modo bolso para a serial.

## Ligações (opcionais — só para IR)

Pinos abaixo para a ESP32. No ESP8266, use os da tabela acima.

**Receptor IR** — TSOP reciclado de TV/DVD/som velho (componente preto de 3 pernas atrás da
janelinha do painel). A ordem das pernas varia; procure o código impresso nele (ex.: TSOP1838,
VS1838B) para achar a pinagem.

```
TSOP  OUT ──── GPIO 14
      VCC ──── 3V3      ← use 3,3 V, não 5 V (a saída sobe até o VCC)
      GND ──── GND
```

**Emissor IR** — LED IR reciclado de um controle remoto + transistor NPN qualquer (2N2222,
BC547, BC337… também saem de sucata).

```
GPIO 4 ──[1 kΩ]── base
                  coletor ── catodo LED IR ; anodo LED IR ──[33–100 Ω]── 5V (VIN)
                  emissor ── GND
```
Sem transistor, dá para ligar o LED direto no GPIO 4 com um resistor de 100 Ω, mas o alcance cai
para ~1 m. Lembre que o próprio Poco tem emissor IR: o fluxo ideal é **aprender na ESP32 e
reproduzir no Poco**.

## Ligar no Poco

Cabo **USB-C OTG** → cabo USB da ESP32. Para testar antes do app GhostLink existir, use o app
*Serial USB Terminal* (F-Droid/Play), 115200 baud, e digite os comandos em JSON:
```json
{"id":1,"cmd":"info"}
```

## Limites (leia)

- Use **apenas nos seus dispositivos e na sua rede**. Acesso a dispositivo alheio é crime
  (Lei 12.737/2012).
- O firmware é **somente recepção** no Wi-Fi e no BLE. Não há e não haverá deauth, jammer ou
  injeção de pacotes: interferência em radiofrequência é proibida pela Anatel.
- Probe requests e endereços BLE identificam aparelhos de pessoas próximas. Não guarde nem publique
  esses dados (LGPD).
