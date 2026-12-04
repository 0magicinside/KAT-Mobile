# Changelog

All notable changes to KAT Mobile are documented here.

## [1.38.1] - 2026-12-04

KAT 1.38.1's receive core: VAG's next code as each remote counts, and no more phantom Audi A3 remotes.

### Fixed

- **VAG "Send next code" steps as the remote counts.** Only the Audi A3-family fobs (Type 3) move the
  counter 3 per press; Types 1, 2 and 4 (a 2018 Audi Q3, Passats, Golf 4, Skoda/Seat) move it 1, as
  KAT measured on every VAG recording. Since 1.37.0 every VAG type was advanced by 3.
- **VAG decodes no longer invent remotes.** About one Audi A3 press in five was shown as a frame of a
  remote with a random serial (a wrong cipher key passed the references' loose check); a key is now
  accepted only when the decrypted button is exactly the button the frame sends in clear. Same fix
  as KAT's.

## [1.38.0] - 2026-12-04

Live burst frequencies, a signal library that keeps every capture, waveform comparison and saved IQ
analyses, contributed by CooKie (@viruskrew, #3), who wrote KAT Mobile.

### Added

- **The frequency each press was heard on.** Receive and a signal's details show the carrier the
  receiver measured (AM) or the burst's centre (FM); the details also say where the receiver was
  tuned.
- **A live feed.** While RX runs, a new burst or a repeat moves to the top with its last-heard time
  and its reception count, and LAST RECOGNIZED keeps the last named protocol in view when an unknown
  signal comes in.
- **Spectrum and waterfall.** Between two screen refreshes the display keeps the strongest IQ window,
  so a short burst shows up. Peak hold; tap the trace for a marker (frequency, dBFS, level above the
  noise floor) and tune to it; the axis shows the real frequencies; both plots can be resized; three
  waterfall palettes.
- **Tuning.** Tap the frequency to type one in MHz, step by 1, 10 or 100 kHz, or recall a named
  favourite. The receiver retunes while running, except while hopping, recording IQ or on a Flipper.
- **Signal library.** Every capture stays on the phone after it leaves the recent session: search it
  by protocol, group it, filter known and unknown signals, and reopen a capture to export it as SUB or
  JSON again. Protocol, frequency and time are stored as they are, for searching; the waveform is
  encrypted with the session's Android Keystore key. The saved session is copied in on the first start.
- **Compare two captures** on one time axis, with their pulse counts and lengths.
- **IQ archive.** The recording time left and the time recorded; an analysis is saved and can be
  reopened (detections by protocol, an approximate timeline); deleting a recording asks first and
  removes its analysis; an activity log that can be cleared.
- **Appearance and alerts.** Original, Nightveil and Custom themes; colours for recognised and unknown
  signals; the Barlow Semi Condensed and IBM Plex Mono fonts (SIL Open Font License, both licences in
  the app); three shortcuts; an optional sound and vibration for every detection or new signals only
  (the app now holds the VIBRATE permission); separate layouts for Receive and Signals, and the live
  list beside the receiver on a wide screen.
- **Settings** can be searched, radio settings can save themselves, and Restore defaults asks first.
  **About** is a tab of its own, with the release notes and links to the site and the repository.

### Changed

- The USB attach/detach watcher is registered as not exported: those broadcasts come from the system
  only, and no other app needs to reach it.

## [1.37.4] - 2026-12-03

FM remotes are read, written and sent FSK (KAT 1.37.4's core, and the app's own file handling).

### Fixed

- **A `.sub` recorded with a custom FSK preset is read as FM.** The app told FM from AM by the preset's
  name, so every `FuriHalSubGhzPresetCustom` file — Honda1, F4 (Ford, Jaguar Land Rover), F3, the
  Audi A4's — was taken for AM: its FM protocols were not decoded and it was sent and saved OOK. The
  preset's registers decide now, as on the desktop, and the file's own preset stays with the capture.
- **RAW `.sub` export writes the capture's real preset.** It wrote OOK650 for every capture, and was
  greyed out for FM ones; it now writes the preset KAT sends the capture with (an FM remote's FSK
  preset, an imported file's own), and FM captures can be exported.
- **`.fob` export carries the preset for FM captures too**, and an imported desktop `.fob` is read by
  its preset (its `modulation` field is the line coding, which the app took for the receive path).
- **An FM-only remote received with a Flipper is sent FSK** (KAT 1.37.4's core fix), and an imported
  file's own preset (its deviation) is used for transmitting, as on the desktop.
- Audi V3, Ford V3 and Mazda V0/V1/V2 put their FSK preset first, and SantaFe 13-16 is AM/FM with
  FM476 first (KAT 1.37.4's core).

## [1.37.3] - 2026-12-02

The VAG transmission fix (KAT 1.37.3's core): "Send next code" now sends the long preamble a real
car needs to wake up. 1.37.1 and 1.37.2 were desktop-only releases with nothing for Mobile.

### Fixed

- **"Send next code" for a VAG remote (VW / Audi / SEAT / Škoda) now transmits the long preamble a
  car's receiver needs.** The Type 3/4 waveform copied ProtoPirate's 45-pair (~45 ms) preamble and
  10 ms repeat gap; a Flipper re-reads that, but a car stays asleep and never hears the (correct)
  frame, so it did nothing. Every real Type 3/4 fob sends a 126-pair (~126 ms) preamble and repeats
  ~1 ms apart — Mobile now does the same. This is the missing half of 1.37.0's +3-counter fix: the
  counter made the value right, the preamble makes the car listen.

## [1.37.0] - 2026-12-01

The VAG rolling-counter fix (KAT 1.37.0's core). The version jumps to match KAT; 1.35 and 1.36 were
desktop-only releases (the recording library and firmware pages) with nothing for Mobile.

### Fixed

- **"Send next code" for a VAG remote (VW / Audi / SEAT / Škoda) advanced the counter by 1, but these
  fobs step by 3 per press.** A next code built with +1 is a counter the fob never sends, so the car
  ignores it even though the capture decoded and the cipher is right. Mobile now re-encrypts at
  counter + 3, in step with KAT 1.37.0's core, so the next code is the one the fob would send next.

## [1.34.4] - 2026-11-29

Tracks KAT 1.34.4's receive core.

### Changed

- **KAT 1.34.4's core**: KAT 1.34.4 transmits at the captured remote's clock and holds the Fiat V1 key the same across a counter wrap. Both are in KAT's desktop paths (a Mobile capture carries no raw pulses to measure a clock from, and Mobile keeps no saved keys), so this release keeps Mobile's receive core, decoders and encoders in step with KAT 1.34.4 without changing what Mobile does.

## [1.34.3] - 2026-11-29

A faster start with a big saved session (KAT 1.34.3's core).

### Fixed

- **A slow start with a big saved session**: the session was decrypted and read on the main thread before the first
  screen, for seconds on a full one, long enough for Android to report the app as not responding. It is read in the
  background while the app shows "Opening the saved session…"; nothing is saved over it until it is in, and
  reception waits for it.

## [1.34.2] - 2026-11-28

"Send next code" from LATEST RECEIVED SIGNAL after a repeated press (KAT 1.34.2's core).

### Fixed

- **"Send next code" from LATEST RECEIVED SIGNAL sent the same code again** after a repeat of the press had come
  in: the panel showed the repeat's own copy, which is in no list, so the frame sent was dropped and the next press
  sent a code the car had seen. The panel shows the entry the repeat joined, and follows it after a send.

## [1.34.1] - 2026-11-28

Fixes from a hunt for bugs (KAT 1.34.1's core).

### Changed

- **No transmission outside 300–928 MHz**, desktop KAT's band: a capture goes out on the frequency its file names,
  and a typo there keyed the radio far from it. The app says why nothing was sent.

### Fixed

- **Crashes**: Stop and Record asked Android for a foreground service that never came up, and Android ended the app;
  a transmission that ran out of memory; a save that failed at the end of reception (storage full, a Keystore
  failure), which is now a notice.
- **Wake locks** stayed held after each transmission that resumed reception, and reception could start again while
  the service was closing.
- **An export left an empty file** when the screen was rebuilt while the file picker was open (dark mode, language,
  split screen): the file is written from the capture or session that was chosen.
- **Sessions**: the app could not import its own session exports over 4 MB (it saves up to 32 MB); an import while
  receiving is refused, and a failed one says why. A saved session the app cannot decrypt is kept aside
  (`session-unreadable-<time>.enc`) and saving goes on: every later save was dropped while the app said "Settings
  saved". A Flipper capture that ended on a pulse longer than 60 s no longer makes the saved session unreadable at
  the next start.
- **A desktop `config.ini`** imports as KAT writes it (hop lists in MHz, a 100 ms dwell).
- **The IQ analyzer** refuses 16-bit IQ files (`.c16`, `.cs16`, a PortaPack's `.C16`): it read them as 8-bit and
  reported noise as a complete analysis.
- KAT 1.34.1's core fixes: key files with a non-ASCII value, overflows in two decoders, NaN samples.

## [1.34.0] - 2026-11-28

A Flipper Zero's external CC1101 module, and a probe of what a Flipper offers (KAT 1.34.0's core).

### Added

- **An external CC1101 on a Flipper Zero** (Settings, FLIPPER ZERO): ask the Flipper for a CC1101
  module on its GPIO header, falling back to its built-in radio. Every firmware sends on the module;
  only doctor-firmware's `rx_raw` also receives on it. Before asking for the module, the app checks
  that its driver is on the Flipper's SD card (without it, the official firmware, Momentum, FoxFW and
  Flipper-ARF restart when a command asks for the module) and that a module answers. A desktop
  `config.ini`'s `flipper_radio = external` imports too.
- **Probe the Flipper**: what its firmware and radios offer (the firmware, without the Flipper's
  name or hardware ID; the external driver and module; which commands can use the module), without
  receiving or sending.

## [1.33.0] - 2026-11-28

KAT 1.33.0's core: Fiat remotes are read more often, three more fixed-code remotes transmit, and the
decoders follow FoxFW 2.1.1's changes.

### Added

- **AstroStart 2000, Audiovox PRO and Compustar remotes transmit** (fixed codes), as FoxFW 2.1.1's
  replay sends them, from a capture or an imported key: three copies.

### Changed

- **Fiat V1 reads more presses**: a frame's 250 / 500 µs pulses may be 150 µs off (was 100, as in the
  Flipper firmwares). The remote sends one full frame per press, so one stray pulse lost it; on a
  tester's recordings of 300 presses, 185 frames instead of 132.
- **Honda V9** follows FoxFW 2.1.1's rewritten frame (136 bits with a CRC-8), and the Fiat V1 key
  FoxFW 2.1.1 added signs fresh presses of the remotes it fits.
- Core: KAT 1.33.0's 223 shared files (a new `protocols/foxfw_recon.rs`, FoxFW 2.1.1's `Data`
  key-file line for 15 protocols, Honda V6 / Opel V1 / Continental key files from FoxFW).

## [1.32.0] - 2026-11-27

### Added

- **BelKorn decoder and encoder**, from KAT's core: gate and barrier remotes sold as Korn, BelGate,
  Furniteh and other rebrands (a 118-bit rolling code with no encryption, from RogueMaster and FoxFW).
  Send next code makes the remote's next press, with any of its buttons.

### Fixed

- Subaru V2 was described as the remote of several models (Liberty/Legacy, Impreza/WRX/STI): it was
  worked out from one key, and the model list was a guess. What's new now says so.

## [1.31.0] - 2026-11-27

### Added

- **Subaru V2 decoder** (decode-only), from KAT's core: the 433.92 MHz Australian/European Subaru
  remote-head key of the 2010s (Liberty/Legacy, Impreza/WRX/STI and relatives), differential
  Manchester, 128-bit frames. The rolling payload is encrypted, so the app identifies the remote and
  its 32-bit key ID and can replay a press, but does not synthesise new codes.

## [1.30.1] - 2026-11-27

A Flipper Zero as the phone's radio, receiving and transmitting as with desktop KAT; captures sent
where their remote was heard; one entry per press; and KAT 1.30.1's core.

### Added

- **Flipper Zero over USB OTG**, receive and transmit, the way desktop KAT uses one (#2 asked for a
  CC1101 on a serial line; this is the Flipper's): its command line streams `subghz rx_raw`, KAT's
  decoders read the stream and each frame they find is cut out of the noise around it and listed
  like an SDR's burst; a transmission goes out as a RAW `.sub` written to its SD card and played with
  `subghz tx_from_file`, receiving paused for it. The console session and the stream are desktop
  KAT's code, unchanged (`radio/flipper_console.rs`); the USB serial connection (CDC: 115200 8N1,
  DTR raised) is the app's (`FlipperUsb.kt`). No IQ, so no spectrum, recording or hopping; OOK
  reception. Without a HackRF, the Flipper transmits. Tested against a simulated Flipper console, not
  yet with a real Flipper on a phone.
- **RTL-SDR over USB OTG** (receive only), contributed by @0magicinside (#1): RTL2832U dongles
  with an R820T, R820T2 or R828D tuner (RTL-SDR Blog V3 and V4 among them), through Android's USB
  host API with no root and no driver app. The dongle is set up by desktop KAT's RTL-SDR driver
  (its `rtl-sdr-rs`, MPL-2.0, in `native/src/rtlsdr/`), which talks to it through the app's USB
  connection, and its samples (CU8) go through the same receive pipeline as the HackRF's. Sample
  rate (1.024, 2.0, 2.048 or 2.4 MS/s), auto or manual tuner gain, PPM correction and the bias-tee
  are in Settings; hopping and IQ recording (`.cu8`) work as with the HackRF. With two radios
  attached, Start RX asks which one. Transmitting still needs a HackRF. The driver's PPM correction
  now reaches the tuner too, as librtlsdr's does. Not yet tested with a real dongle.

### Fixed

From a tester's session with a Ford ute, whose car ignored the codes the app sent it.

- **Every press of a remote is its own signal.** Two receptions counted as one signal (one entry,
  its repeat count raised) when their first 256 pulses matched. A Ford V1 burst's first 256 pulses
  are all preamble, so every press and every button of the ute's remote became one entry (×34),
  showing the first press's pulses and decode but the last one's SNR and offset. Now, as in desktop
  KAT, a decoded signal is the same one only with the same protocol, frame, serial, button and
  counter, and an undecoded one only with the same whole pulse train; a repeat keeps the first
  reception's measurement, which its pulses are.
- **A capture is sent where its remote was heard**, as desktop KAT now does: on the frequency the
  radio was tuned to plus the offset the receiver measured, to the nearest kHz. The ute's remote was
  heard 330 kHz below and 480 kHz above 433.92 MHz and sent back on 433.92 MHz. The signal's details
  say where it will go when that differs, and the `.sub`, `.fob` and file names of an export use it.
  Captures from earlier versions have no measurement and are sent as before.
- From KAT's core (KAT's Unreleased changes): Ford V1 sends the remote's whole press, three sends
  with the flags bytes 00, 08 and 10, where it sent the first of ProtoPirate's bursts three times;
  and noise is no longer read as a Siemens-5WY72XX, Microchip HCS361 or HCS362 remote (eleven such
  decodes in the session).

## [1.30.0] - 2026-11-26

KAT Mobile transmits, as KAT does, and its version now follows KAT's: its core is KAT 1.30.0's.

### Added

- **Transmit** through the HackRF, from a signal's details, as desktop KAT's signal menu offers it:
  Replay (the recorded pulses); TX Lock, Unlock, Trunk and Panic for a car remote; Send next code
  and the remote's own buttons for a gate, garage, barrier or alarm remote. The frames come from
  KAT's encoders with the copies KAT sends, and a rolling code's capture keeps the frame sent, so
  the next press sends the code after (desktop KAT's `app/tx.rs`). The HackRF sends KAT's waveform
  (OOK or 2-FSK at the protocol's deviation, 2 MS/s, 500 kHz above the LO) the way desktop KAT's
  `transmit_signal_hackrf` does, and receiving pauses for it. TX power (desktop KAT's steps, 47 dB
  + amp by default) is in Settings; `tx_vga_gain` and `tx_amp` import from KAT's `config.ini`. A
  transmission is refused during an IQ recording and above 10 s on air.
- Captures show their serial, button and counter, as KAT lists them, and `.fob` files carry the
  decode both ways, so a remote's codes continue from desktop KAT to the phone and back.

### Changed

- The core is KAT 1.30.0's. 219 of its files are KAT's unchanged, with `radio/tx.rs` and "Add
  manually" (`add_manually.rs`, which the tests use) among them; before, it was KAT 1.29.0's with
  the encoders and Flipper key files cut out. The other four leave out key recovery, the user's key
  files and the vulnerability database.
- The core loads KAT's embedded keys at start, as desktop KAT does: the Kia V3/V4, V5 and V6, VAG,
  PSA, Ford V1, BMW V3, Audi V3 and AUT64 decoders decrypt with them. Before, the phone had none.
- The version is KAT's, 1.30.0 (version code 13000, from major × 10000 + minor × 100 + patch). The
  About screen and What's new show the core's KAT version from `native/Cargo.toml`.
- `tools/sync-kat-core.sh` merges a KAT release into the core, keeping KAT Mobile's edits.

## [0.8.0] - 2026-11-26

The first release from this repository: CooKie's KAT Mobile RX 0.8.0-en, with KAT 1.29.0's
receive core, now built and tested in CI.

### Changed

- The application ID is `io.karazajac.katmobile` (CooKie's builds were `app.katmobile`), so it
  installs beside those builds instead of conflicting with them. The QA build is
  `io.karazajac.katmobile.qa`.
- The APK is built on Linux, macOS or Windows: Gradle finds cargo on its own and links the receive
  core with the Android SDK's NDK 27.2.12479018, instead of fixed Windows paths.
- The emulator build of the receive core is x86_64 (it was 32-bit x86). The release APK is
  arm64-v8a, as before.
- Releases are debug-signed with one fixed key, so later releases can update this one.

### Fixed

- The Stop button in the reception notification was not translated.
