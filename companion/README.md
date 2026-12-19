# KAT Pocket Remote 0.14 for Flipper Zero

Use the companion when connecting KAT Mobile to a Flipper over Bluetooth. USB OTG reception uses the firmware console directly.

**0.13 streams every receiver's pulses to KAT's decoders, so car keys, gates and every other remote KAT reads arrive over Bluetooth. It also transmits anything KAT builds: Replay, the car buttons and Send next code.** Earlier versions sent only 24-bit LED-style frames and signal levels, so a car key never showed up, and could transmit only the bench LED remote. KAT Mobile tells you on the Flipper tab when the connected Remote is an older one.

**0.14 receives with the preset you choose in KAT Mobile** (the Flipper tab, or Settings → FLIPPER ZERO): AM650, AM270 or AM101 for AM, and FM238, FM476, F4, F3, F2, Honda1, FM12K or FM20K for FM. A remote is read only with a preset near its own modulation. 0.13 received with AM650, and in Dual RX with FM238 (±2.4 kHz) on the FM radio, so a Jaguar Land Rover or Ford key (F4, ±14.3 kHz) was missed.

| Installed Flipper firmware | Companion file | F7 SDK API | Matching source |
| --- | --- | --- | --- |
| Unleashed 095 | [Download FAP](unleashed-095/kat_pocket_remote.fap) | 88.26 | [Unleashed source](unleashed-095/source/kat_pocket_remote/) |
| Doctor 006 | [Download FAP](doctor-006/kat_pocket_remote.fap) | 90.13 | [Doctor source](doctor-006/source/kat_pocket_remote/) |

Both files have the same installed name. Pick the row for the firmware already running on your Flipper. Copy that one file to the SD card under **apps/Sub-GHz/**. Open **Apps → Sub-GHz → KAT Pocket Remote**, enable Bluetooth, then open **Flipper → Bluetooth → Find Flipper** in KAT Mobile. For a cable session, exit the companion before starting USB RX.

For simultaneous monitoring, connect an external CC1101 before opening Remote. Connect over Bluetooth, choose which receiver uses AM/OOK or FM/2-FSK and the preset of each, then start RX. Both radios listen on the selected frequency, and KAT's decoders read both: an AM/OOK remote is read from the AM receiver and a 2-FSK remote from the FM receiver. The paired traces and two-row history show peak RSSI for each interval. Swap radios restarts both receivers on the same frequency and begins a fresh trace. Save an event before switching to keep it for comparison.

### How the stream works

The Remote squelches on each radio's signal strength. While the RSSI is at or above KAT Mobile's **Flipper peak threshold** (Settings, −65 dBm by default), it sends that radio's pulses, starting 512 pulses before the signal so the preamble is kept. After 80 ms below the threshold it sends a break, and KAT Mobile reports the frames its decoders hold. Lower the threshold to hear weaker remotes. If it is too close to the noise floor, the squelch stays open and noise fills the Bluetooth link.

KAT Mobile asks for the stream (`T`) before it starts reception and drains it (`G`) between signal-level polls. Each reply carries up to 115 pulses. A pulse is a 16-bit word: bit 15 is the level, and bits 0–13 are the duration in µs, or in 32 µs steps when bit 14 is set (for gaps up to 524 ms). The word 0 is a break. KAT Mobile's side is `native/src/mobile_ble.rs`, the Remote's is `kat_stream.h`, and `tests/kat_stream_test.c` checks it on a computer. An older KAT Mobile never asks for the stream, and gets the 0.12 behaviour.

### Receive presets

KAT Mobile sends each receiver's preset before it starts reception (`C`). The request names the receiver: 0 is the only one, or Dual RX's AM one; 1 is Dual RX's FM one. AM650, FM238, FM476 and AM270 go by name, so the firmware's own tables are used. Any other preset goes as a CC1101 register image of up to 91 bytes, with its name for the Flipper's screen. The screen shows the preset in use: `EXT | 433.920 MHz | F4`, or `INT F4 | EXT AM650` in Dual RX, and while transmitting the transmission's own. A register image may not set register 0: the firmware ends the image at the first address 0, so such a request is refused. A Remote that takes presets says so in its hello (byte 16, bit 1). Every Bluetooth session starts again with AM650 and FM238 until KAT Mobile sends `C`, so an older KAT Mobile, which never sends it, receives as on 0.13.

### Transmitting

When no HackRF or USB Flipper is attached, KAT Mobile sends a transmission through the Remote. KAT's core builds it, as it does for those radios. The phone uploads it in 100-byte chunks (`Y`, up to 47 pulses each, 8192 pulses at most) and then asks the Remote to play it (`Z`).

The play request carries the frequency and the preset a USB Flipper's `.sub` would name: AM650 for OOK, FM238 or FM476 for 2-FSK, or a CC1101 register image for any other deviation. The Remote checks the radio and the firmware's region rules, pauses reception, transmits, and resumes reception in the same mode. In Dual RX the external CC1101 transmits.

A long remote takes a few seconds to upload: CAME TWEE, at 3912 pulses, is about 85 chunks. The bench LED lamp's button keeps its own path (`L`).

### Status

Earlier builds were used in Princeton LED bench tests. 0.13 has been checked on a computer. Its stream and transmit code runs in host tests, its replies decode in KAT's core, KAT's transmissions play back exactly as packed, and both builds pass the SDK's API check.

Both builds have also run in [FlipperZeroEmu](https://github.com/KaraZajac/FlipperZeroEmu), on the real Unleashed 095 and Doctor 006 firmware, with an emulated CC1101 module on the header. A script stood in for the phone, speaking this protocol over the emulated Bluetooth, and KAT Mobile's own code decoded and packed. Recordings played to the emulated radios decoded as desktop KAT reads them, from one radio and in Dual RX either way round. Transmissions through either radio matched what KAT built, to 16 µs. AcidCooKie has since received with 0.13 on a real Flipper (KAT Mobile #10).

0.14's presets ran the same way on both firmwares. The module's register writes showed F4 on Dual RX's FM receiver and F3 on a single receiver, F3 again after a transmission. The bench LED replay went out with AM650 while F4 was the receive preset, and F4 was loaded again after it. A session after one that asked for F4, sending no preset of its own, received with AM650, and so did one that began again with `T`. The Jaguar XJ recordings decoded as Ford V1 from the FM receiver. The emulator does not model FM deviation, so whether F4 gets a real Jaguar Land Rover key where FM238 lost it is still for a real Flipper to show.

## Long Range Remote RX

Open **Remote** on Android. Enter the TLS broker hostname, port and phone credentials, then tap **Test server**. After the subscription succeeds, **Set up Flipper** becomes available. Open KAT Pocket Remote on the paired Flipper and select it on the phone. **Scan Wi-Fi** lists networks seen by the ESP-AT module. Choose a network, enter its password, and set the internal AM receiver frequency in MHz. Enter the Flipper publisher credentials for first-time setup. Leave both account fields empty to keep an existing device account.

**Save & connect** sends the settings over the paired Bluetooth link. The Flipper joins Wi-Fi and publishes a one-time confirmation through the broker. The phone closes Bluetooth after receiving that confirmation. Subsequent receiver settings changes require being within Bluetooth range again. Right on the Flipper starts a new session with its saved settings. Back stops it.

**Flipper online** is updated by live telemetry. The trace is received signal strength over time on the tuned frequency. A stale status shows the age of the last update. The Princeton LED journal on the SD card stores the Flipper clock time and receive frequency, with one entry per press (a 220 ms quiet interval separates presses). A returning phone requests missing entries from the device, in batches of eight. The phone keeps the entries in a local database and shows the latest 100. **Read SD history over Bluetooth** is also available in setup. Keep the Flipper running for network recovery. A stopped session resumes from the same SD journal on its next start.

Use a TLS broker trusted by the module. Give the phone subscribe access to `kat/home/rx/princeton` and publish access to `kat/home/rx/sync`. Give the device the reverse permissions. These fixed topics are intended for a private broker namespace and a single Flipper. The module remembers the Wi-Fi credentials. The device broker credential is stored on the Flipper SD card in `apps_data/kat_pocket_remote/mqtt.txt`; exclude this file from shared backups. The event log is `apps_data/kat_pocket_remote/presses.bin`.

The phone shows the Wi-Fi network reported by the modem. **Remember this Wi-Fi on my phone** saves a verified network and its encrypted password for reuse. Use **Saved networks** to choose or forget a profile. Forgetting a profile affects this phone only.

**Read SD history** opens a nearby Bluetooth connection even when the broker is disconnected. It checks the SD journal and imports missing records. Tap a Princeton row to inspect the time, frequency and record number; when the same Flipper is online, the phone requests the record from its card over MQTT. New entries also store up to 1.2 seconds of received signal strength ending at detection. Each 50 ms bin holds the strongest RSSI sample measured on the tuned channel. Missing bins remain gaps. The graph and measured minimum and peak travel with the event over MQTT or Bluetooth and stay available on the phone. Older journal entries keep their original details. The detail view distinguishes a local copy from a verified SD response. You can sort the list, remove entries with confirmation and restore them on the phone.

## Building from source

The Android application and Rust core are in the project above this folder. Each companion source folder contains a separate uFBT app. Install uFBT and obtain the F7 SDK archive from the matching [Unleashed firmware release](https://github.com/DarkFlippers/unleashed-firmware/releases/tag/unlshd-095) or [Doctor firmware release](https://github.com/thedoctorz/doctor-firmware/releases/tag/doctor-006). From the selected source folder run the following with the matching archive path:

```shell
ufbt update --hw-target f7 --local "/path/to/firmware-sdk.zip"
ufbt
```

The firmware-specific Bluetooth profile is in remote.c. The source files identify the companion licence as GPL-3.0-or-later. The licence text and SHA-256 checksums for the two supplied binaries are included alongside this file.
