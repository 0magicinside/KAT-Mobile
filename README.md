# KAT Mobile

The Android edition of [KAT](https://github.com/KaraZajac/KAT), the Keyfob Analysis Toolkit. A phone
with a **HackRF**, an **RTL-SDR** or a **Flipper Zero** on USB OTG receives, records and identifies car
key fob, gate, garage door and sensor signals with KAT's own code, without a computer — and transmits
with a HackRF or a Flipper Zero: Replay, and KAT's encoders for "Send next code" and the car and gate
buttons, a rolling code's counter advancing with every press. Key recovery runs KAT's own engines on
the phone — HiTag2 (Fiat, Renault), KeeLoq magic-serial, Ford V1 (JLR) and FAAC SLH, from several
presses of one remote — on the phone's GPU (OpenCL on a Snapdragon's Adreno, else Vulkan) or its CPU,
whichever is faster; PSA's key search runs in the background as desktop KAT's does.

KAT Mobile was written by **AcidCooKie** as an Android adaptation of KAT, and is maintained here as
KAT's official Android app.

<p align="center">
  <img src="docs/images/studio-receive.png" alt="Live receive — spectrum and waterfall" width="22%">
  &nbsp;
  <img src="docs/iq-and-signals/screenshots/03-signals-import-and-labels.png" alt="Signals grouped by protocol" width="22%">
  &nbsp;
  <img src="docs/iq-and-signals/screenshots/04-reception-history-and-export.png" alt="Signal detail — pulses and export" width="22%">
  &nbsp;
  <img src="docs/dual-rx/dual-event.png" alt="Flipper dual-channel RX" width="22%">
</p>

<p align="center"><sub>Live receive · Signals grouped by protocol · Signal detail &amp; export · Flipper dual-channel RX — on a phone, no computer</sub></p>

---

## Security and legal disclaimer

**Use KAT Mobile only on systems and vehicles you own or have explicit, written permission to
test.** Capturing, decoding, or transmitting keyfob and vehicle-access signals without authorization may be
illegal in your jurisdiction (e.g. computer misuse, unauthorized access, or radio regulations). You
are solely responsible for ensuring your use complies with all applicable laws. KAT Mobile is
intended for security research, authorized penetration testing, education, and legitimate testing
on your own equipment. The authors and contributors assume no liability for misuse or damage
arising from use of this software.

---

## Features

- **HackRF over USB OTG** — a HackRF One, Jawbreaker or rad1o through Android's USB host API: no
  root and no driver app. Frequency, sample rate (2–20 MS/s), LNA and VGA gains, the RF amplifier,
  the baseband filter and AM, FM or both (AUTO).

  **SDR demodulation** · Stop RX and tap the mode beside the frequency, or use
  Settings → Radio → Demodulation and save. AUTO accepts AM/OOK and FM/2-FSK
  from the same samples. Manual modes filter the other path. Saved AM and FM
  choices stay in place. New setups use AUTO. Session counters include accepted
  bursts before library grouping. HOP combines visits, while Dual and Triple
  show separate counts per channel. Flipper presets remain independent.
- **RTL-SDR over USB OTG (receive-only)** — direct support for RTL2832U dongles with R820T, R820T2,
  R828D or Elonics E4000 tuners (including RTL-SDR Blog V3/V4 and Nooelec NESDR) through Android's USB host API:
  no root and no external driver app. Sample rate (1.024–2.4 MS/s, 2.0 MS/s default), auto or manual
  tuner gain, PPM frequency correction, optional bias-tee, CU8 live spectrum/waterfall and `.cu8` IQ
  recording.
- **Flipper Zero over USB OTG** — the Flipper's command line, as desktop KAT uses it: `subghz rx_raw`
  streams its CC1101's pulses, KAT's decoders read them as they come, and each frame they find is cut
  out of the noise around it and listed like an SDR's burst. Transmitting writes the transmission as a
  RAW `.sub` on its SD card and plays it (`subghz tx_from_file`: OOK, or 2-FSK at the protocol's
  deviation; the firmware's region lock applies). No IQ, so no spectrum, signal level, recording or
  hopping. It receives with the firmware's own AM preset; doctor-firmware's `rx_raw` takes the
  receive preset chosen on the Flipper tab (F4 for Ford and Jaguar Land Rover keys, FM476, …), FM
  included. Official firmware, Momentum, RogueMaster,
  Unleashed and the others desktop KAT follows; close any app on the Flipper first. The command line
  is USB-only (the Flipper's Bluetooth link carries its app protocol, not the console); over
  Bluetooth the companion app below does the same job. AcidCooKie has received a remote this way
  with a real Flipper on a Samsung phone (#10).
- **Flipper Zero over Bluetooth** — with the **KAT Pocket Remote** companion running on the Flipper
  (`companion/`, builds for Unleashed 095 and Doctor 006 firmware). Remote 0.14 streams the CC1101's
  pulses, squelched on signal strength at the Flipper peak threshold (Settings), and KAT's decoders
  read them as they do a USB Flipper's: every protocol KAT reads, car keys included. It receives
  with the preset chosen on the Flipper tab: AM650 by default, F4 for Ford and Jaguar Land Rover
  keys, FM476 for Kia, F3 for PSA, and the others desktop KAT knows. With an external CC1101,
  **Dual RX** listens with both radios on one frequency, one with the AM preset and one with the FM
  preset (FM238 by default), and decodes both, with live signal levels for each. Without a HackRF or a USB Flipper, the
  Remote also **transmits**: Replay, the car buttons and Send next code, with the preset a USB
  Flipper's `.sub` would use; reception pauses and resumes. A Remote older than 0.13 receives only
  24-bit LED frames and sends only the bench LED remote; 0.13 receives with AM650 and FM238 only.
  The Flipper tab says so. Bluetooth
  reception and transmission have run in tests and in
  [FlipperZeroEmu](https://github.com/KaraZajac/FlipperZeroEmu), which runs the real Unleashed 095
  and Doctor 006 firmware and the Remote with an emulated CC1101 module (Dual RX either way round,
  transmissions through either radio). Reception has also run on a real Flipper (a Princeton
  remote, on AcidCooKie's Samsung phone, #10); transmission has not yet.
- **Setting up the companion over Bluetooth** — with the Flipper on its home screen, **Connect** shows
  which KAT Pocket Remote it has (Unleashed 0.95 and Doctor 006), installs or updates the official one,
  its SHA-256 checked before and after the way to the SD card, and opens it. GitHub is asked when you
  tap for it, or at each connection with *Check for Flipper updates automatically* (Settings, FLIPPER
  ZERO; off by default). With the companion already open on the Flipper, Connect goes straight to it.
- **Flipper Screen** — the Flipper's display and keys on the phone, over Bluetooth and without an app on
  the Flipper: swipes or a keypad with long presses and repeat, a full-screen view, screenshots. From
  receiving, **Screen** waits until you leave the companion with Back on the Flipper. On Doctor 006 the
  app can install a *local* copy of the companion that leaves by itself
  ([source](companion/screen-remote/)).
- **Reception with the phone locked** — a Flipper's reception, over USB or Bluetooth, goes on with
  the screen locked or another app open, and receptions keep arriving in Signals (Settings, FLIPPER
  ZERO, **Keep connected RX running in background**, on by default; by AcidCooKie, #10). Over
  Bluetooth it runs in a foreground service of its own, with an ongoing notification and **Stop RX**.
  **Notify on background reception** and **Detection vibration** alert while the app is out of sight.
  Turned off, Flipper reception stops when you leave the app (not for its own file pickers).
- **KAT's core** — [kat-core](https://github.com/KaraZajac/kat-core), the library KAT Mobile shares with desktop
  KAT and KAT-GUI: the receive pipeline (burst detection, channel filtering, the AM and FM slicers), the
  protocol decoders and encoders and the embedded keys, written in Rust and called over JNI. A signal is listed with its protocol, bit count, whether its
  checksum holds, and its serial, button and counter, as KAT lists them; frames that fail their
  checksum are dropped.
- **Transmit (HackRF or Flipper Zero)** — from a signal's details, as KAT's signal menu offers it: **Replay** sends the
  recorded pulses; a car remote gets **TX Lock, Unlock, Trunk and Panic**, a gate, garage, barrier
  or alarm remote **Send next code** and its own buttons, from KAT's encoders with the copies KAT
  sends. A rolling code's capture keeps the frame sent, so the next press sends the code after.
  The waveform is KAT's (OOK or 2-FSK at the protocol's deviation, 500 kHz above the HackRF's LO,
  so its LO leakage stays out of the receiver's channel), at the TX power set in Settings
  (desktop KAT's steps, 47 dB + amp by default). Receiving pauses for a transmission. A capture goes
  out where its remote was heard: the frequency the radio was tuned to plus the offset KAT's receiver
  measured. Without a HackRF, a Flipper Zero sends it (desktop KAT's order).
- **A few more formats** — Nexus/TFA and Rubicson/Solight weather sensors, and Princeton, CAME and
  Nice FLO fixed codes when the core reads nothing, from a small recognizer in Kotlin.
- **Live view** — spectrum, waterfall, signal level and data rate, the latest signal received, and
  the history grouped by protocol, with repeats of the same signal counted instead of listed.
- **Frequency hopping** — a fixed time on each frequency (Flipper's hopper list by default), which
  does not wait for a signal to end.
- **IQ recording and analysis** — record raw CS8 (HackRF) or CU8 (RTL-SDR) IQ at one frequency (with
  a storage quota), and analyze CS8/C8, CU8, signed little-endian C16/CS16, or little-endian CF32 files in Archive.
  For raw files without frequency or sample rate in the filename, set the receiver frequency and sample
  rate to the recording settings before analysis.
- **IQ annotations** — in the Archive player, tap **+ Annotation** at the playhead, or set A and B
  first to mark an interval. Choose Note, Review or Event. Tap a title to jump there, or Edit to
  change or delete it. Saved clips inherit just the overlapping parts, with times relative to the clip.
  For SigMF ZIP export or sharing, select **Include annotations and comments** to send them.
  KAT reads up to 128 time annotations (80 characters per title, 512 per comment). Frequency bounds
  and third-party extension fields are not retained. Plain bookmarks stay local.
- **Spectrum persistence** — in the IQ player, choose Persistence and play or scrub forward.
  Brighter colors show levels seen more often in the last 1, 4 or 10 seconds. Peak hold draws the
  highest sampled level in each bin in white. Freeze keeps the plot while the playhead moves.
  Reset starts a new window. Save PNG exports the chart with frequency labels and the sampled time range.
  The display samples up to 64 FFTs per window and can miss short events.
- **[IQ Studio](docs/iq-studio/README.md)** — open **Archive → Player → Studio**. Use these tools on saved recordings.
  - **Quick help** explains the plots, controls and export choices in the player.
  - **Player settings** remembers playback speed, timeline zoom, the persistence window and
    Peak hold across recordings and restarts. Turn remembering off for session-only changes.
    Reset asks for confirmation and keeps recordings, bookmarks, annotations, snapshots and
    playhead positions. Playback, Freeze and loops do not restart automatically.
  - **A/B range** accepts start and end times in seconds. Loop a range or an interval annotation,
    count repeats, slow playback to 0.1× or speed it up to 4×. The FFT buttons step by 1,024
    sample pairs. Reopening a recording restores the playhead.
  - **Fullscreen** opens automatically in landscape. Pinch to zoom the frequency axis, drag to
    scrub through time and double tap to reset zoom. Tap to reveal controls. Lock disables gestures.
  - **Snapshot** saves a spectrum, waterfall or persistence image in the app's local gallery.
    Use **Gallery** from Studio or **Snapshot gallery** from Archive to search, favorite, rename,
    zoom, share, export or delete images. Select **Open original recording** to return to the
    saved sample if the source is available. Deleting gallery entries leaves recordings and external
    exports alone. Imported PNG copies are scaled to at most 2,048 px per side and have no IQ link.
  - **Compare** accepts two spectrum snapshots with identical sample rates and center frequencies.
    Overlay the traces, change opacity, split the view or plot A minus B in dB. Swap A/B to reverse
    the subtraction. Compare recordings made with the same receiver and gain. Levels are relative,
    not calibrated power measurements. Export or share the result as PNG.
  - **Create report** builds a PDF with recording details and all three plots at the playhead.
    Optionally include annotations, report notes and up to 12 gallery images. Review every page
    before exporting or sharing. The PDF includes filenames and timestamps but no raw IQ samples.
- **[Research Assistant](docs/iq-and-signals/research-assistant.md)** — inspect a saved IQ file in Archive, check the report and prepare a local ZIP with optional attachments.
- **[Signal group export](docs/iq-and-signals/signal-group-export.md)** — PDF summaries or a `kat-signal-group-v1` ZIP with the stored modulation and available receiver mode. **Signals → hold a group → Export group**.
- **Import and export** — KAT `.fob` files (every saved pulse, readable by desktop KAT), Flipper RAW
  `.sub` files, JSON, whole sessions, and KAT's `config.ini` (its radio, hopping and history
  settings).
- **Private by default** — the app goes online only for what you start or turn on: the check for updates, the Flipper's KAT
  Pocket Remote, and Long Range Remote RX over your own MQTT broker. The session is stored encrypted (AES-GCM, with
  a key in the Android Keystore), Android backups are off, and files leave the app only when you
  export or share them.

## Installing

Download `KAT-Mobile-<version>.apk` from the [releases page](https://github.com/KaraZajac/KAT-Mobile/releases)
(each has a `.sha256` checksum), allow your browser or file manager to install apps, and open it.
It needs a phone with an ARM processor, Android 8.0 or later and USB OTG. The one APK is for 64-bit phones and for 32-bit
ones, as many small phones with Android Go are.

Connect a HackRF, RTL-SDR or Flipper Zero with an OTG adapter or cable and press **Start RX**; Android
asks for USB access the first time. A HackRF draws up to 500 mA and an RTL-SDR ~250–300 mA: if the
phone cannot power it, use a powered USB hub. A Flipper runs on its own battery.

Releases are debug-signed for now. When KAT Mobile moves to a release key, the new build will not
install over the old one: export your session first (Signals, Export session), uninstall, install
the new build and import the session.

## Building

You need JDK 17, the Android SDK with platform 36 and NDK 27.2.12479018, and Rust:

```sh
sdkmanager "platforms;android-36" "ndk;27.2.12479018"
rustup target add aarch64-linux-android thumbv7neon-linux-androideabi x86_64-linux-android
```

Then, on Linux, macOS or Windows:

```sh
./gradlew assembleDebug                                     # the QA app (io.karazajac.katmobile.qa), arm64, 32-bit ARM and x86_64
./gradlew -PkatAbis=arm64-v8a,armeabi-v7a assembleRelease   # app/build/outputs/apk/release/app-release.apk
```

Gradle builds the Rust part in `native/` with cargo, which fetches kat-core, for each ABI (`-PkatAbis` picks them) and
links it with the NDK's clang. It finds cargo through `$CARGO`, rustup's `~/.cargo/bin` or the
`PATH`, and the NDK in the SDK or `$ANDROID_NDK_HOME`.

On Windows, `Build.ps1` (or `BUILD-APK.cmd`) also runs the tests and checks the APK; `-Install
-Serial <device>` installs it and `-DeviceTests -Serial <device>` runs the instrumentation tests.

### Tests

```sh
./gradlew testDebugUnitTest            # first: it writes the .fob that fob_interop reads
(cd native && cargo test --locked)     # the core, on the computer: receiving, KAT's encoders, the IQ received back
```

The instrumentation tests reset the saved session, so they run only in the QA app. With a phone or
emulator connected:

```sh
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant io.karazajac.katmobile.qa android.permission.POST_NOTIFICATIONS
adb shell am instrument -w -e class app.katmobile.AppTest,app.katmobile.FlipperDeviceTest io.karazajac.katmobile.qa.test/androidx.test.runner.AndroidJUnitRunner
```

CI runs all of them on every push, the instrumentation tests on an Android 14 emulator and on a 32-bit Android 11 one. The
transmit tests send nothing on air: the encoders' frames are decoded back, the IQ goes through
KAT's receiver, and the USB sequence runs against a simulated HackRF; the Flipper Zero session runs
against a simulated Flipper command line (`native/tests/flipper_session.rs`, and over JNI on the
device). Test a transmission on air with a receiver you own (KAT with an RTL-SDR, for instance).

## How it is built

- `app/` — the Kotlin and Jetpack Compose app: the USB SDR abstraction (`SdrUsb.kt`), HackRF over
  USB (`HackRfUsb.kt`, and `Transmit.kt` for desktop KAT's transmit sequence), RTL-SDR over USB
  (`RtlSdrUsb.kt`), the Flipper Zero's console over USB CDC (`FlipperUsb.kt`), the radio service,
  storage, import and export, and the tests.
- `native/src/` — the bridge between the app and [kat-core](https://github.com/KaraZajac/kat-core), which holds
  KAT's receive pipeline, decoders, encoders, transmit waveform and key recovery. `lib.rs`, `mobile_rx.rs`,
  `mobile_tx.rs`, `mobile_recover.rs`, `mobile_rtlsdr.rs`, `mobile_flipper.rs` and `mobile_ble.rs` are the JNI
  layer (`mobile_tx.rs` does what desktop KAT's app does around its encoders; `mobile_ble.rs` reads the KAT
  Pocket Remote's pulse stream and packs its transmissions), and `rtlsdr/` is the embedded RTL2832U +
  R820T/R820T2/R828D control driver adapted from desktop KAT's `rtl-sdr-rs` (MPL-2.0), with an E4000 tuner
  driver ported from librtlsdr (GPL-2.0-or-later).
- `native/Cargo.toml` names the version of kat-core. A decoder is added or fixed in kat-core, whose README says
  how; then this line names the new version.

## Credits

- **AcidCooKie** ([@viruskrew](https://github.com/viruskrew)) — the Android app and its adaptation of KAT's core.
- **KAT** — [github.com/KaraZajac/KAT](https://github.com/KaraZajac/KAT), whose decoders follow
  ProtoPirate, Flipper-ARF, doctor-firmware, Momentum, RogueMaster, FoxFW and rtl_433 (see KAT's
  credits).

## License

KAT Mobile's own code is released under the [BSD 3-Clause License](LICENSE), like KAT.

The embedded RTL-SDR control driver in `native/src/rtlsdr/` is adapted from `rtl-sdr-rs` under the
[Mozilla Public License 2.0](native/src/rtlsdr/LICENSE). Its Elonics E4000 tuner driver
(`native/src/rtlsdr/tuners/e4k.rs`) is ported from librtlsdr and licensed under the GNU General
Public License, version 2 or later ([text](native/src/rtlsdr/COPYING)). KAT Mobile as built, and so
its release APKs, contains that driver and is therefore distributed under the [GNU General Public
License, version 3 or later](COPYING) — version 3 because libraries its GPU key recovery uses are
under the Apache License 2.0, which version 2 does not admit. The APK carries these texts too
(`app/src/main/assets/`: `RTL-SDR-RS-LICENSE.txt` and `COPYING`).
