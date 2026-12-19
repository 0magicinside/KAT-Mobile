# Long RX · Leave the receiver on site. Take the signal history with you.

Leave a Flipper beside the equipment you want to monitor, connect its Wi-Fi module to the local network, and open KAT-Mobile on cellular. You could be **10 km away** and still see the next reception. The distance in that example is between **you and the receiver**. The LED remote still has to be within radio range of the Flipper. Our bench test verified the cellular path and battery-powered operation; we did not measure a 10 km trip.

**The path of one press**
Princeton LED → internal CC1101 → Flipper SD journal → ESP32-S2 over Wi-Fi → EMQX over TLS → KAT-Mobile

Bluetooth handles setup while you are standing next to the Flipper. Once the app verifies the uplink, Bluetooth disconnects. The Flipper keeps listening and maintains its own record even when you close the phone app. Both devices make outbound connections to the broker. A computer can be switched off.

## Set up your own free broker

1. Open [EMQX Cloud Serverless](https://www.emqx.com/en/cloud/serverless-mqtt), choose **Start free**, and sign in. In the console, create a project if prompted. Choose **New Deployment → Serverless**, give it a name, and keep the monthly **Spend Limit at 0** to use only the free quota. Create the deployment and wait for **Running**.
2. Open the deployment’s **Overview → Connection Information**. Copy **Address** and the MQTT-over-TLS port, normally **8883**. The phone needs the broker hostname on its own. A dashboard URL, IP address or WebSocket port goes to a different endpoint.
3. Under **Access Control → Authentication**, choose **Add**. Create two MQTT users with different passwords, for example `example-viewer` and `example-sender`. These are device credentials. Your EMQX website login stays in your browser.
4. Use a private deployment for this receiver pair. If you configure topic permissions under **Authorization**, give the two users the operations below and deny unmatched access. This demo uses fixed topic names, so a second pair sharing them would receive traffic from the first pair.

| MQTT user | May publish to | May subscribe to |
| --- | --- | --- |
| Phone | `kat/home/rx/sync` | `kat/home/rx/princeton` |
| Flipper | `kat/home/rx/princeton` | `kat/home/rx/sync` |

The monthly Serverless allowance includes **1 million session minutes and 1 GB of traffic**. With a zero spend limit the deployment stops if a free quota is exhausted. Check usage under Overview. [Creation and connection guide](https://docs.emqx.com/en/cloud/latest/create/serverless.html) · [Free quota and restart conditions](https://docs.emqx.com/en/cloud/latest/faq/deploy.html) · [Client authorization](https://docs.emqx.com/en/cloud/latest/deployments/authz_overview.html)

## Prepare the ESP32-S2 Wi-Fi board

**Bench profile:** ESP32-S2 · 4 MB flash · ESP-AT **v5.1.0.0-dev** · commit **6ced813**. This is the external board’s firmware. The Flipper keeps its own operating system. The module ran Marauder 1.12.1 before the test; the backup step below preserves the option to restore that installation.

### Ready-to-flash image for the tested board

[Download kat-s2-at.bin · 4 MiB](firmware/kat-s2-at.bin) · [SHA-256](firmware/SHA256SUMS) · [Espressif license](firmware/LICENSE-esp-at.txt)

Use this image for a **4 MB ESP32-S2** board that routes the AT UART on **ESP TX 43 / RX 44** and a broker whose certificate chain is trusted by **DigiCert Global Root G2**. For a different CA or pin assignment, use the custom build below.

Download the file into an empty folder and open PowerShell there. These commands prepare esptool and check the download. Then go directly to **Back up, flash and verify**. The board is written only in that section.

```powershell
py -3 -m venv .venv
$py = ".\.venv\Scripts\python.exe"
& $py -m pip install "esptool>=5,<6"
Get-FileHash .\kat-s2-at.bin -Algorithm SHA256
```

Expected SHA-256 is `e28241b7991566118834b7b104c10ae841517e3285fedfab262c0ae31eda5b60`.

The image was rebuilt from Espressif’s public artifact, the UART settings and a public CA certificate. It matches the tested image byte for byte. The factory package includes publicly distributed example keys. Each user supplies their own Wi-Fi and MQTT credentials during setup.

### If you prefer a custom build

**Get the exact build.** Sign in to GitHub and download [esp32s2-mini-at, the tested artifact](https://github.com/espressif/esp-at/actions/runs/47324699681/artifacts/15836362521) from the [Espressif build run](https://github.com/espressif/esp-at/actions/runs/47324699681). Extract it and open PowerShell in the directory containing `build`. Use [Espressif’s at.py from the same commit](https://raw.githubusercontent.com/espressif/esp-at/6ced8134ebbfd9ccac7cab7ffd50b817633d6773/tools/at.py) and save it as `at.py` beside that folder. Download the **public CA certificate** from your own EMQX deployment overview and save it there as `broker-ca.pem`. If the artifact expires, consult [Espressif’s ESP32-S2 firmware index](https://docs.espressif.com/projects/esp-at/en/latest/esp32s2/AT_Binary_Lists/esp_at_binaries.html) or build the [pinned source](https://github.com/espressif/esp-at/tree/6ced8134ebbfd9ccac7cab7ffd50b817633d6773). A newer build needs its own validation.

### Build the modem image on Windows

Install Python 3 with the Windows launcher. In the extracted package, create a local environment for Espressif’s image editor and esptool.

```powershell
py -3 -m venv .venv
$py = ".\.venv\Scripts\python.exe"
& $py -m pip install setuptools "esptool>=5,<6"
```

Check the factory image hash, then generate a combined image using the board’s **AT-command UART1 at 115200 baud, ESP TX GPIO43, ESP RX GPIO44**, with CTS/RTS disabled. These assignments describe the tested board. Check your board’s schematic before applying this recipe to another adapter. Its ESP TX must reach the Flipper RX and vice versa.

```powershell
Get-FileHash .\build\factory\factory_MINI.bin -Algorithm SHA256
& $py .\at.py modify_bin --input .\build\factory\factory_MINI.bin --output .\kat-s2-at.bin --uart_num 1 --baud 115200 --tx_pin 43 --rx_pin 44 --cts_pin -1 --rts_pin -1 --mqtt_ca .\broker-ca.pem
Get-FileHash .\kat-s2-at.bin -Algorithm SHA256
```

Factory input SHA-256: `7a885f873cd4ca9f24cf54e2234c104a12b1c04560e5334b1c8d967843f746ff`. With the same public CA as the bench, the 4 MiB output reproduced **byte for byte**: `e28241b7991566118834b7b104c10ae841517e3285fedfab262c0ae31eda5b60`. A different CA changes the output hash. Wi-Fi and MQTT passwords are entered later on the phone.

### Back up, flash and verify

1. Power down the Flipper and remove the Wi-Fi board. Connect a **data-capable USB cable directly to the board**. For a board with BOOT/RESET, hold **BOOT**, tap **RESET**, then release **BOOT**. Boards without RESET can enter download mode by holding BOOT while connecting USB. Check the port in Windows Device Manager. Close any serial monitor holding it.
2. Substitute your port for `COM7`. Confirm the ESP32-S2 target and **4 MB** detected flash before using the size below. Use a fresh backup filename for each board. The backup may contain saved credentials and belongs with its owner. If a command resets the board or Windows assigns another port, repeat the BOOT sequence and update `$port`. Stop if backup verification fails.

```powershell
$port = "COM7"
& $py -m esptool --chip esp32s2 --port $port flash-id
& $py -m esptool --chip esp32s2 --port $port read-flash 0x0 0x400000 .\before-long-rx.bin
& $py -m esptool --chip esp32s2 --port $port verify-flash 0x0 .\before-long-rx.bin
```

3. Write the **combined** image starting at **0x0** and verify the flash against that file. A standalone `esp-at.bin` is only one partition and has a different address in `build/download.config`. These instructions target ordinary unencrypted development boards. A secure-boot or flash-encrypted board needs its manufacturer's procedure.

```powershell
& $py -m esptool --chip esp32s2 --port $port write-flash 0x0 .\kat-s2-at.bin
& $py -m esptool --chip esp32s2 --port $port verify-flash 0x0 .\kat-s2-at.bin
```

4. Reset normally with BOOT released. Disconnect module USB, fit the board to the powered-down Flipper, then turn it on. To check the modem independently, use the Flipper USB–UART bridge on its main USART at **115200, 8N1**. Send `AT` with CRLF and look for **OK**. `AT+GMR` reports the build. Exit the bridge before opening the FAP so the app can acquire the UART. [Espressif flashing guide](https://docs.espressif.com/projects/esp-at/en/latest/esp32s2/Get_Started/Downloading_guide.html)

**To restore the previous modem firmware**, reconnect this same board in download mode and use its own verified full-flash backup.

```powershell
& $py -m esptool --chip esp32s2 --port $port write-flash 0x0 .\before-long-rx.bin
& $py -m esptool --chip esp32s2 --port $port verify-flash 0x0 .\before-long-rx.bin
```

## Install the matching companion

| Flipper firmware already installed | KAT Pocket Remote 0.12 | F7 API | Verification |
| --- | --- | --- | --- |
| Doctor 006 | [Download Doctor FAP](../../companion/doctor-006/kat_pocket_remote.fap) | 90.13 | Built and used in the live Long RX test |
| Unleashed 095 | [Download Unleashed FAP](../../companion/unleashed-095/kat_pocket_remote.fap) | 88.26 | Built for this firmware |

Both files have the same name. Copy **one** to `/ext/apps/Sub-GHz/kat_pocket_remote.fap` using qFlipper’s SD browser, then open **Apps → Sub-GHz → KAT Pocket Remote**. If the loader reports an API mismatch, check your installed firmware and pick its row above. [File checksums](../../companion/SHA256SUMS)

On the phone, install the Android build containing the **Long RX** tab. To reproduce the bench APK from the proposed KAT-Mobile source on Windows, follow its Android SDK/NDK and Rust prerequisites, then run `.\gradlew.bat :app:assembleDebug -PpocketPreview=true -PkatAbis=arm64-v8a`. Install `app/build/outputs/apk/debug/app-debug.apk` on the ARM64 phone. Use your own broker and logins for the following steps.


## Take the receiver online

**Tested hardware.** Flipper Zero running Doctor 006, KAT Pocket Remote FAP 0.12, the internal CC1101 in AM/OOK, a writable microSD card, an external Espressif ESP32-S2 Wi-Fi module and a Samsung Android phone. The module previously ran Marauder 1.12.1. We backed it up and used an **Espressif ESP-AT v5.1.0.0-dev test build** with UART and MQTT support for this setup. Its TLS trust configuration must cover the broker’s CA. Match the ESP-AT image and UART wiring to your board. The Unleashed 095 FAP was also built; the Long RX hardware results below are from Doctor 006.

1. With the Flipper powered down, fit the Wi-Fi board. Start the Flipper, open the matching **KAT Pocket Remote** FAP and select **Wi-Fi** with the right button. The Wi-Fi board handles the uplink; the internal CC1101 remains available for reception.
2. On Android, disconnect any active direct Flipper session, open **Long RX**, enter the hostname, TLS port and **phone** MQTT credentials, then tap **Test server**. **Server connected** confirms the phone can reach the broker.
3. Stay near the Flipper. Tap **Set up Flipper**, select the paired Bluetooth device and set the receiver frequency. Our LED test used **433.920 MHz**. Select **Scan Wi-Fi**, choose the network and enter its password. **Remember this Wi-Fi on my phone** saves the profile for a later visit. Saved profiles can be reused or removed.
4. On first setup enter the **Flipper** MQTT username and password. On a previously provisioned receiver, leaving both fields blank keeps its existing broker account. Tap **Save & connect**. Wait for **Uplink verified** and a fresh **Flipper online** reading. This checks a round trip through the broker before releasing Bluetooth.
5. Switch the phone to cellular. Leave KAT Pocket Remote running on the Flipper. For a later receiver frequency or Wi-Fi change, return to Bluetooth range and open setup again.

![Long RX setup on Android showing the broker fields, TLS port and Test server action. Private field values are covered.](images/01-server-setup.png)

## Watch a press arrive over cellular

The live view reports the receiver’s last contact, network, tuned frequency, radio, battery and recent RSSI. The Flipper samples live strength approximately every 200 ms and publishes batches roughly every 2.5 seconds. Read the graph as **received strength over time on one tuned channel**. The SD counter shows how many event records have reached the phone.

In the screenshot the phone has heard from the Flipper within a second. The short spike is the LED press. **9 / 9 synced** means all nine journal entries were present on the phone at that moment. Tapping a reception opens its details and, when the Flipper is online, lets the phone request that record from SD over the internet.

![Live Long RX on cellular with the Flipper online, the LED reception visible in the RSSI trace and nine of nine SD events synchronized.](images/02-live-reception.png)

## Close the app. Come back to the capture.

The SD card holds the event ledger on the receiver. Each entry carries its sequence, timestamp and tuned frequency. Companion files hold the available RSSI trace and, for the two supported bench LED remotes, the measured HIGH/LOW timings of one frame. The phone keeps a local copy of synchronized records.

- **Phone closed or offline.** The powered Flipper continues journaling while Long RX is running and the SD card is writable. When the phone reconnects, it compares its last synchronized position with the receiver and requests missing entries. The capture history survives a gap in the live graph.
- **Site Wi-Fi or broker unavailable.** Live updates pause. The receiver continues writing locally and retries its uplink. Near the receiver, open **Long RX → Read SD history**, select the paired Flipper and let the Bluetooth transfer finish. This path also works with the phone disconnected from the broker.
- **Inspect a saved event.** Open the Princeton entry to see the tuned frequency, 1.2 seconds of received strength in 50 ms bins, peak level and available sample count. For a record with pulse timings, scroll to **Pulse waveform → Show all HIGH / LOW timings**. Earlier RSSI-only entries remain readable.

Record **#7** was captured while KAT-Mobile was closed. On reopening it, the Samsung displayed **−48 dBm peak**, **24/24 RSSI bins** and **50 measured intervals totaling 63,297 µs**, including the final gap. The first HIGH lasted 481 µs. The following LOW lasted 1,492 µs. The long screenshot joins the actual scroll positions so all 50 intervals can be read.

![Saved Princeton record 7 with the RSSI trace, digital waveform and all 50 measured HIGH and LOW intervals.](images/03-princeton-analysis.png)

## What we checked

- Received a real Princeton LED press on the Samsung over mobile data. Repeated the test with the Flipper’s USB cable removed.
- Closed the Android app before a press, reopened it and recovered the event and its measured waveform. Reused the saved Wi-Fi profile without retyping its password.
- Verified that an active direct Flipper Bluetooth session blocks entry into Long RX and that an active Long RX server session prompts for disconnection before direct Flipper mode. Both transitions were checked on the Samsung.
- Built the Android APK and both companion FAP variants. Android unit tests passed. The on-device journal test also passed for waveform storage, duplicate delivery and reopening a record.

**Reproducing the review.** Use your own EMQX deployment and device logins. The screenshots and example usernames are sufficient to review the UI; a live end-to-end test needs your receiver, a compatible ESP-AT board and your own broker. The preview contains no provisioned device image, deployment configuration or passwords. The current waveform test covers the two bench LED remotes. A different Princeton may produce a journal entry without the detailed pulse trace.
