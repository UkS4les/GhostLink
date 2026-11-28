# GhostLink — app Android

Painel do kit GhostLink no celular. Boa parte funciona só com o hardware do Poco; o resto usa um
módulo **ESP32** ou **ESP8266** (firmware em [../firmware](../firmware)) ligado pelo cabo OTG.
A tabela completa das abas está no [README principal](../README.md#2-o-que-já-funciona-no-código).

## Instalar

**Pelo Android Studio:** abra a pasta `android/` e clique em Run com o Poco ligado (depuração USB ativa).

**Pelo terminal:**
```bash
cd android
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```
Precisa de JDK 17 e do Android SDK (o Android Studio já traz os dois).

## Usar com o módulo

1. Ligue a ESP32 ou o ESP8266 no Poco com um adaptador **USB-C OTG**.
2. O Android pergunta se quer abrir o GhostLink. Marque "sempre" e o app já conecta sozinho.
3. Placa sem firmware? **Módulo → Gravar firmware** grava direto pelo OTG, sem PC.

Se nada acontecer, ative o OTG nas configurações. Em alguns ROMs ele desliga sozinho depois de
alguns minutos.

## Estrutura

```
app/src/main/java/dev/ghostlink/
├── MainActivity.kt        NFC (reader mode) e abertura automática pelo USB
├── MainViewModel.kt       estado de todas as abas
├── module/                conversa com o módulo
│   ├── UsbLink.kt         USB-serial (usb-serial-for-android)
│   ├── ModuleClient.kt    protocolo JSON por linha (casando respostas por id)
│   ├── EspFlasher.kt      grava o firmware pelo bootloader ROM (ESP32 e ESP8266)
│   ├── FirmwareAssets.kt  firmware embutido em assets/firmware/<chip>/
│   └── Models.kt          redes, dispositivos BLE, códigos IR
├── phone/                 hardware e rede do próprio celular
│   ├── WifiScanner.kt     BleScanner.kt  GattInspector.kt
│   ├── NetScanner.kt      hosts, portas e banners, mDNS/SSDP
│   ├── HostProbe.kt       "tem alguém nesse IP?" (ping + TCP/RST)
│   ├── PacketTools.kt     ping, traceroute, TCP, UDP, DNS, HTTP, WoL, escutar
│   ├── NetWatch.kt        vigia da rede (varredura, aparelhos, eventos)
│   ├── NetWatchService.kt serviço em segundo plano + notificações
│   ├── PhoneIr.kt         emissor IR + códigos salvos
│   └── NfcTools.kt        leitura e gravação NFC
└── ui/                    telas em Jetpack Compose
```

Para atualizar o firmware embutido: `../firmware/tools/sync_assets.sh`.
