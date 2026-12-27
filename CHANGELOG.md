# Changelog

All notable changes to KAT Mobile are documented here.

## [2.5.1] - 2026-12-26

KAT Mobile runs on 32-bit phones too, such as the Motorola Moto E15. Decoders: kat-core 2.5.1, as in 2.5.0.

### Added

- **KAT Mobile runs on 32-bit phones.** Many small phones with Android Go run a 32-bit Android, even on a 64-bit processor; the
  Motorola Moto E15 is one. They refused the APK, which held 64-bit code only: "App not installed as app isn't compatible with
  your phone". The one APK is for both kinds of phone now, and 5 MB larger. It is tested on a 32-bit Android in the emulator, not
  yet on a real 32-bit phone: please report how it goes.

### Changed

- A bug report says when the phone's Android is 32-bit.

## [2.5.0] - 2026-12-26

Check for updates works on mobile networks too, and the key of a 2019 Hyundai Ioniq is read (kat-core 2.5.0).

### Added

- **The key of a 2019 Hyundai Ioniq is read** (Europe, 433.92 MHz, 2-FSK), by Kia Mobis: the counter, the button and whether the
  check holds; decode only. The presses came from sdebby, through the
  [FOB Research Library](https://github.com/KaraZajac/FOB_Research_Library).

### Fixed

- **Check for updates works where GitHub's API refuses** (#30), as it does once 60 questions an hour have come from one address,
  which a mobile network shares among many phones. The app then asks GitHub's website. The same goes for the Flipper's KAT Pocket
  Remote.
- When GitHub cannot be asked, the app says why: no connection, no answer in time, a wrong clock, or too many questions from your
  network. It offers the releases page, and a bug report names the reason.
- Kia Mobis finds presses it missed: a Kia Niro's and a Kia Sportage's recording give all ten.

## [2.4.0] - 2026-12-26

The Flipper's screen on the phone, and KAT Pocket Remote installed over Bluetooth.

### Added

- **Flipper Screen** (#29): see and control the Flipper from the phone over Bluetooth, with swipes or a keypad (long presses
  and repeat too), a full-screen view and screenshots. It needs no app on the Flipper.
- **KAT Pocket Remote over Bluetooth** (#29): with the Flipper on its home screen, Connect shows which version it has,
  installs or updates the official one and opens it, all from the phone. GitHub is asked for it when you tap, or at each
  connection with *Check for Flipper updates automatically* (Settings, FLIPPER ZERO; off by default).
- **Local Remote** (#29), for Doctor 006: a copy of Pocket Remote 0.14 that comes with the app and closes by itself on the way
  from receiving to Screen. The official one stays as it is.

### Changed

- **Connect** works with the Flipper on its home screen or with Pocket Remote open, and finds out which it is.

### Fixed

- **Unleashed 0.95 gets its Pocket Remote.** It calls itself unlshd-095, and the app looked for another name: Check Update
  always said that there was no official file for this firmware.
- Decoders: kat-core 2.4.0, as in 2.3.1.

## [2.3.1] - 2026-12-26

A key search can be started the moment another ends.

### Fixed

- **Recover key right after a search ended or was cancelled no longer loses the new search or closes the app.** The service
  that follows a search stopped itself without looking for a new one: the new search was given up without a word, or Android
  closed the app. The services for USB and Bluetooth reception and for sending look for one now too.
- Decoders: kat-core 2.3.1.

## [2.3.0] - 2026-12-25

The app is as in 2.2.0, and so are its decoders (kat-core 2.3.0): KAT, KAT-GUI, KAT Mobile and kat-core keep one version
number, and KAT-GUI 2.3.0 is out.

## [2.2.0] - 2026-12-24

A Kia V0 press is no longer read as a Peugeot remote's as well. Everything else is as in 2.1.0.

### Fixed

- **PSA: other remotes' presses are no longer read as Peugeot ones.** doctor-firmware's machine completes a frame at the 80th
  bit, whatever follows, and 6 of 400 made-up Kia V0 presses were read so: they passed the four-bit XOR checksum, with a
  serial, a button and a counter of their own. A frame whose Manchester goes on past its 80th bit is no PSA frame now
  (kat-core 2.2.0).

## [2.1.0] - 2026-12-24

A Subaru key recorded with an FSK preset is read, and so is the button that was pressed. Everything else is as in 2.0.1.

### Added

- **Subaru V2: the button is read.** The app shows Lock, Unlock or Trunk for these keys: that byte of the frame is sent in
  clear. The counter is not read, it is in the encrypted part.

### Fixed

- **Subaru V2: a recording of a 2-FSK key is read.** A 2016 Subaru BRZ's Denso smart key (FCC ID HYQ14AHC, North America)
  sends Subaru V2 at 314.35 MHz with 2-FSK. The protocol was listed for on-off keying only, so a `.sub` recorded with an FSK
  preset read nothing. Parts catalogues give the key for Subarus of 2014 to 2018.

## [2.0.1] - 2026-12-24

Recover key no longer takes the GPU on phones whose CPU is several times faster. Everything else is as in 2.0.0.

### Changed

- **Recover key uses the faster of GPU and CPU** (#15). The app took the GPU whenever the phone had one it could use, but a
  phone's CPU can be much faster: on a Snapdragon 8 Gen 3 a HiTag2 search needs up to 2 h 54 min on the GPU and up to 51 min
  on the CPU. With **GPU backend: Auto** a HiTag2 or KeeLoq search now times both for a few seconds, trying keys all the
  while, and goes on with the faster one. The progress says which, and how much each of them tries in a second. With OpenCL
  or Vulkan chosen in Settings, the search stays on the GPU as before.

## [2.0.0] - 2026-12-24

KAT is a family of programs on one library now, and they carry one version number: KAT Mobile, desktop
[KAT](https://github.com/KaraZajac/KAT), its new desktop interface
[KAT-GUI](https://github.com/KaraZajac/KAT-GUI), and [kat-core](https://github.com/KaraZajac/kat-core), which holds
the decoders of all three. In KAT Mobile, reception takes on-off keyed and 2-FSK remotes at once (AUTO), saved
recordings can be inspected and reported on, the checksums of eight more protocols are checked, and a long bug hunt
went through the vault, sending, key recovery and receiving.

### Added

- **AUTO demodulation** (#27): SDR reception can take both the AM/OOK and the FM/2-FSK path from
  the same IQ stream, so an OOK remote and a 2-FSK sensor on one frequency are both heard without
  switching modes; AM or FM still keeps to one path. New setups start in AUTO, and a saved AM or FM
  choice is kept. Choose the mode beside the frequency on the radio card (with RX stopped) or in
  Settings → Radio → Demodulation. While receiving, the card counts accepted bursts per path, and
  Dual / Triple RX counts them per channel. A burst that both paths read alike counts once.
- **The receive mode with every new SDR capture** (#27): an entry keeps the selected mode beside
  the path that produced it, shown as, for example, **AUTO → FM** in Signals, reception history,
  Compare, HOP review, Dual / Triple RX and IQ analysis. Entries from manual AM and from AUTO stay
  separate, even for the same signal. The Signals database keeps the path beside each entry
  (schema 4); older entries show as Legacy. The IQ player and IQ reports show a recording's
  receive mode.
- **Group PDF** (#27): Export group also writes a PDF table of last heard, frequency, mode, path,
  receptions and HackRF gain, without waveforms or location. The `kat-signal-group-v1` ZIP gains an
  optional `rxMode` per record and per-path and per-mode entry counts in its manifest.
- **Recording Doctor** (#28): Archive → Inspect recording, or Player → Studio → Recording Doctor,
  checks a saved IQ recording without changing it: a quick scan of up to 32 windows or a deep scan of
  every sample pair, for trailing bytes, non-finite or constant samples, full-scale values, DC offset
  and metadata that disagrees with the file name. A scan can continue in the background, and Archive
  shows its progress.
- **Research reports** (#28): Signals → Signal details → Create research report summarizes one
  saved signal's timing and receiver settings, without its pulses, identifiers or location. A report
  or an inspection exports as a PDF, or as a local `kat-research-v1` ZIP with your notes, where the
  original IQ, annotations and up to 12 Studio snapshots are opt-in. Archive → Research packages
  lists, exports, shares, renames and deletes them, and About → Report a bug can add their checks
  to the draft as text. Nothing is uploaded.

- **Mazda V1 and V2: the frame's checksum is checked.** The references say these frames have none; sixteen of their bits
  are a CRC-16, which holds in all 5,730 frames of KAT's 28 Mazda recordings. A Mazda frame that was damaged on the way
  is no longer listed as a signal of its own.
- **BMW FZV, BMW/Mini V3, Kia Mobis, Kia Forte and iDo 117/111 are checked too.** Their signals said "Format match; no
  checksum". They have one, and say "CRC/check OK" now; damaged ones are not listed. When the first copy of a press was
  cut short, the next whole one counts.
- **Chevrolet V0 (Chevrolet, Buick, GMC and Holden keys) and BMW are checked** by the sum and the CRC-8 in their frames,
  which the references do not know. A damaged signal of either is no longer listed.
- **Fiat V1: a press whose first bits were damaged is read**, by the rest of its frame and its check: 231 instead of 185 of
  the 300 presses in three recordings. And the frame many Audi, VW, Fiat, Ford and Opel keys send when the button is let go,
  until now an unknown signal, is a Fiat V1 one with button 0x00. It cannot be sent.
- **BMW FZV: almost half of all presses were not read**, those whose last bit is a 0. Of the 160 presses in KAT's five
  recordings 85 were read before, and all are now.

### Changed

- **The decoders come from [kat-core](https://github.com/KaraZajac/kat-core)**, a library KAT Mobile, desktop KAT and
  KAT-GUI share, in place of a copy of KAT's code in this repository. They read and send what they did. About and
  bug reports name its version.
- The HackRF gain saved with a capture follows HOP's gain for the tuned frequency (#27), and new IQ
  recordings note their receiver and starting HackRF gain in their sidecar (#28).
- Signals puts its filters beside the list in landscape, and Compare scrolls on small screens (#27).
- Export group resolves the selection only once the library has loaded, also when Android recreated
  the app behind the file picker (#27).
- Recovering a KeeLoq key asks for three presses instead of two: two fit a wrong key about as often as
  the right one.

### Fixed

- **BMW/Mini V3 buttons have their own names**: a Lock was shown as "Panic", an Unlock as "Trunk" and a Trunk as
  "Unlock". The names now are what was pressed in the recordings of two Mini keys and a BMW E60.
- **Fewer remotes that are not there**: a damaged frame of a Fiat V1, Renault V1 or old VW remote could be listed as a
  Renault/xHorse V4, Hitag2 or Nissan V0 remote, and hid the remote's own frames behind it. Ford V0 no longer takes a
  frame of zeros for a remote.

A bug hunt through KAT Mobile and KAT.

**KAT Vault and your data**

- **The vault opens again after a late write.** A preference written just after the vault sealed (an export
  that finished late, a Flipper connected while locking) made every later unlock fail. It no longer happens,
  and a vault already stuck this way opens.
- **Importing a .fob with raw IQ no longer empties the session.** A file with more than 4 MB of it dropped every
  other signal from the recent session. The IQ stays in the signal library, and exports still carry it.
- **The vault stays open behind the app's own file picker.** Set to lock **Now**, it locked as the picker opened, and
  the result was lost: every import did nothing, and every export left an empty file without a word. It now stays
  open for five minutes, or for the chosen delay if that is longer. "Lock on screen off" still locks it, and then
  the app says that nothing was imported or exported and leaves no empty file.
- With "Lock on screen off" turned off, KAT Mobile no longer locks in the middle of use: Android 14 and later can
  report the screen going off only when the app is opened again, and the delay started anew from there.
- A private notification no longer shows the result of a key recovery, the remote's serial with it, in its expanded
  text. Tune's settings are sealed with the rest.
- Desktop KAT's `session.json` is refused with a hint instead of replacing the phone's session with empty entries,
  and Undo no longer puts signals of the session before into an imported one.
- Importing and restoring large files no longer freezes the app. "Restore defaults" keeps the favorite frequencies.

**Sending**

- **Exports continue from the last code sent.** A .fob (or JSON) exported after a send held the old frame beside
  the new counter, so desktop KAT sent a code the car had seen. The app's own JSON keeps its decode and the
  measured frequency when imported again.
- **A recording of several presses goes on from its last press**, not its first, whose next code the remote had
  already sent itself.
- **HackRF transmissions end cleanly**: up to 4 ms of older samples could follow a signal, and very short ones never
  started. Sending works on Android 8, where it always failed, and a transfer the HackRF only half took is an error
  instead of "Sent".
- A car command the remote has no button for is refused instead of sending the captured button under its name, and
  the button sent is named as the remote numbers it (TX Lock on a Honda V2 was reported as Unlock).
- **A Peugeot / Citroën (PSA) command keeps the key's own bit clock.** TX Lock, Unlock, Trunk and Panic went through
  the native-button path, which does not build PSA's fast remotes at their own half bit, so the command went out at
  twice the bit period a receiver expects. Car commands now take the same path as desktop KAT and KAT-GUI
  (`transmission`, which honours the fast clock); "Send next code" was already right.
- A send whose samples cannot be prepared no longer ends the reception that was running.
- From the shared core: a KeeLoq remote's counter no longer goes astray after a send whose frame also fits another
  maker's key, Ford V1 counters such as `0x20` and `0x1000` are read right, Honda V2's TX Lock is a Lock, and 61-bit
  Mitsubishi V0 remotes send a new code every time ([KAT's changelog](https://github.com/KaraZajac/KAT/blob/main/CHANGELOG.md)).

**Key recovery**

- **"Recover key" is offered for KeeLoq, Jaguar Land Rover and FAAC remotes the phone heard.** It appeared only
  for imported desktop files.
- HiTag2 recovery starts from the signal shown and its newest partner. It started from the oldest capture, and was
  refused or searched for a key two presses days apart do not share. A signal's protocol is updated in Signals too
  once its key is known, and two KeeLoq keys that both fit are no longer treated as a result.
- The recovered key of a Fiat V2 fob with the hardened HiTag2 frame is recognised afterwards; the recovery was
  offered again.
- "Recover key" is no longer offered for the newer FCA fobs' Fiat V2 frames (Jeep Renegade and Wrangler, Alfa Romeo
  Giulia and Stelvio, Chrysler Pacifica, and others): they are Hitag AES fobs, whose key cannot be recovered from
  recordings, and the search ran for nothing.

**Receiving**

- **Starting Bluetooth RX on a frequency the Flipper cannot receive** could close the app; it says which bands work.
  Disconnect works while connecting, a delayed reply no longer ends the session, and a signal heard just before a
  retune keeps the frequency it was heard on.
- An RTL-SDR with an E4000 tuner could stay deaf while the app said it was receiving, when one of its settings
  failed to arrive.
- An unplugged radio is noticed at once instead of after five seconds, Stop no longer waits up to a second with a
  HackRF, and tuning an RTL-SDR past its range no longer ends reception.
- Plugging in a Flipper no longer ends Dual / Triple RX, and a dark-mode switch or unfolding no longer ends
  Bluetooth RX with background RX off.
- With "Ignore duplicates" off, a held button is one entry instead of a new one every half second. Presses recorded
  over Bluetooth with Remote 0.13 or later are counted once. The reception notification shows the radio and
  frequency in use.
- A pre-roll at 8 MS/s and more is written alongside the recording, which had a gap right after its trigger.
- Location tagging crashed on Android 8 to 10 when a provider was switched on or off. It tags a capture only with a
  fix from the last two minutes, and never an analysed IQ file.

**The app**

- Signal details, a report draft and a picker opened from them survive Android recreating the app.
- "Auto-save radio settings" keeps an edit made just before leaving the page, and says why when a value does not fit.
- The IQ export dialog can be closed while the export runs. A link opened on a phone without a browser no longer
  crashes the app. The IQ budget uses an idle RTL-SDR's own sample rate.

## [1.61.0] - 2026-12-19

IQ Studio tools for saved recordings, an RF Lab that compares antennas and finds the best HackRF gains
for a remote or sensor, Dual / Triple RX on one HackRF, signal-group export for decoder work, and
RTL-SDR dongles with an Elonics E4000 tuner. KAT Mobile and KAT stay in lockstep at 1.61.0; the
receive core is unchanged from [KAT 1.60.1](https://github.com/KaraZajac/KAT/releases/tag/v1.60.1).

### Added

- **IQ Studio** (#22): Archive → Player reviews, annotates and compares saved IQ recordings offline.
  Playback from 0.1× to 4× with precise A/B loops and a resume position per recording; point and range
  annotations (title, comment, category) that clips keep; a persistence view over 1, 4 or 10 s with
  peak hold, freeze and PNG export; landscape fullscreen with pinch to zoom. Spectrum snapshots go to a
  gallery, where two can be overlaid, split or subtracted (A − B in dB). PDF reports carry the
  recording's details, plots, notes and up to 12 snapshots (filenames and timestamps, no IQ samples);
  SigMF exports can carry the annotations (opt-in).
- **RF Lab** (#23), on the HackRF's radio card. **Antenna test** compares two antennas, A → B → A, on
  up to six frequencies with A's gains locked, and a recheck of A that shows whether conditions
  changed; the report (margin, spread, confidence) exports as PNG and CSV, and history keeps 30
  sessions. **RF Fine Tune** finds stable receive gains for one remote or sensor, scoring decodes of
  its protocol across LNA/VGA pairs, and applies the winner to RX when you confirm. It never starts
  with the RF amplifier on: each pair is measured without AMP first, and AMP is tried only where there
  is headroom. RF Lab's history and settings are sealed in KAT Vault with the rest of your data.
- **Dual / Triple RX** (#24): two or three nearby frequencies (at least 400 kHz apart, within
  2.8 MHz) received at once from one HackRF stream. A native filter bank splits the 8 MS/s stream into
  one channel per frequency, each with its own decoder, so a packet on one channel is not missed while
  another is busy; each channel shows its level, trend, packet count and latest protocol, with a
  review of what it heard. Frequencies that do not fit one window move to HOP in one step, and HOP now
  keeps a receive gain for each frequency (settings profiles save them too). Captures heard in Dual /
  Triple RX skip the automatic PSA key search, which runs on every core for seconds and would starve
  the channels' decoders.
- **Export signal groups** (#25): in Signals, hold a protocol group (Unknown included) → Export group
  → all entries, picked ones or a date range → a `kat-signal-group-v1` ZIP of each entry's pulse
  timings, heard and tuned frequency, receiver, modulation and times — and, for new HackRF captures,
  the RX gain that recorded the waveform — for offline decoder work. No GPS, decoded fields or IQ
  samples. The format is documented in
  [docs/iq-and-signals/signal-group-export.md](docs/iq-and-signals/signal-group-export.md).
- **RTL-SDR: Elonics E4000 tuners**, contributed by @0magicinside (#26): original and V1-style RTL-SDR
  dongles with an E4000 tuner now receive, with the E4000's own gain steps in Settings (a manual gain
  saved with another dongle is moved to the nearest step). The driver is a port of librtlsdr's, checked
  byte for byte against the C driver's I2C transactions.

### Changed

- **License: release APKs are GPL-3.0-or-later.** The E4000 driver is ported from librtlsdr, under the
  GNU GPL version 2 or later, so the app as built — like desktop KAT's binaries — is distributed under
  the GNU GPL, version 3 or later (version 3 because libraries its GPU key recovery uses are under the
  Apache License 2.0). KAT Mobile's own code stays BSD-3-Clause and the RTL-SDR control driver MPL-2.0;
  the texts are in the APK and the repository (`COPYING`).

Thanks to @0magicinside for the contribution.

## [1.60.1] - 2026-12-17

Newer (2016+) Jaguar Land Rover fobs now read and send correctly: KAT Mobile recognises the generation
flag these fobs set on every button press, labels their buttons properly, and keeps the flag when you
send a different button so the car accepts the code. The receive core moves to
[KAT 1.60.1](https://github.com/KaraZajac/KAT/releases/tag/v1.60.1); KAT Mobile and KAT are both 1.60.1.

### Fixed

- **Ford V1 (JLR): 2016+ fobs' buttons.** A 2016-and-newer full-entropy JLR fob sets bit 7 of its
  button byte as a generation flag on every press (Lock `0x81`, Unlock `0x82`, and so on). KAT Mobile
  now masks it when naming the button — "Lock"/"Unlock" instead of "Other" — and, with the car key
  loaded, keeps the flag when you send a changed button (Unlock stays `0x82`, not `0x02`), so the frame
  the fob's own car expects goes out. 2015-2018 fobs are unaffected; the cipher and car key are unchanged.

## [1.60.0] - 2026-12-17

A Fiat V1 remote whose counter has rolled over well past the key you recovered now re-fits that key to the new
count by itself, the moment the remote is heard again — no "Recover key" needed — so it keeps sending fresh codes.
The receive core moves to [KAT 1.60.0](https://github.com/KaraZajac/KAT/releases/tag/v1.60.0); KAT Mobile and KAT
are both 1.60.0.

### Changed

- **A recovered Fiat V1 key re-fits to the counter's epoch on its own.** When a capture arrives whose counter has
  wrapped two or more times past the epoch its saved key was stored at — too far for the passive one-wrap retry —
  KAT Mobile now sweeps the saved key's epochs in the background (~0.2 s, no search and no second press), saves it
  at the new epoch, and re-decodes the remote's captures so they send fresh codes, with nothing to tap. A remote
  with no saved key costs nothing. "Recover key" still runs the same sweep as its first step if you reach for it.

## [1.59.0] - 2026-12-17

Key recovery now makes clear that a Fiat V1 / Renault V1 remote's key is fixed — only the rolling code
changes, and starting the car does not touch it — matching the desktop. The receive core moves to
[KAT 1.59.0](https://github.com/KaraZajac/KAT/releases/tag/v1.59.0); KAT Mobile and KAT are both 1.59.0.

### Changed

- **A recovered Fiat V1 / Renault V1 key is fixed.** When "Recover key" finds one of these keys, the result
  now explains that the key itself never changes — only the rolling code does, once per button press, and
  starting the car does not touch it. These remotes carry a hidden high counter (the "epoch"); KAT re-fits
  the saved key as that counter advances, so one remote captured at two different times is recognised as one
  even though its saved key bytes can look different.

## [1.58.0] - 2026-12-16

Hardened HiTag2 key recovery: KAT Mobile recovers the key of Stellantis/FCA keyless remotes (Chrysler,
Dodge, Ram, and the Maserati keys) whose rolling code is scrambled by a random mask the vehicle
re-randomises. The receive core moves to [KAT 1.58.0](https://github.com/KaraZajac/KAT/releases/tag/v1.58.0);
KAT Mobile and KAT are both 1.58.0.

### Added

- **Hardened HiTag2 key recovery (Chrysler / Dodge / Ram / Maserati).** "Recover key" now reads the longer,
  XOR-checked HiTag2 frame and recovers a **per-session equivalent key** from two presses of the same button
  that share the vehicle's random mask — captured in one burst, before the vehicle is next used. The key is
  valid until the vehicle re-randomises the mask. Runs on the phone's GPU where available. KAT's new report
  explains the scheme.

## [1.57.0] - 2026-12-16

JLR V2 recognises a locked Jaguar Land Rover key's encrypted button messages. The receive core moves to
[KAT 1.57.0](https://github.com/KaraZajac/KAT/releases/tag/v1.57.0); KAT Mobile and KAT are both 1.57.0.

### Added

- **JLR V2 (encrypted)**: newer Jaguar Land Rover keys send their button messages in two forms. An open key (an
  unlocked or aftermarket one) sends them in the clear (type 27), read in full and re-encoded as before. A locked
  key, such as a 2021 Range Rover Velar's ultra-wideband key, encrypts them (type 24); the core now recognises that
  form and lists it as "JLR V2 (encrypted)", decode-only: the key's folded ID, no button or counter, nothing to send.

### Fixed

- **What's new** now has the 1.56.0 entry that release went out without (the themes and dashboard, the IQ player,
  the connection panel and RX health).

## [1.56.0] - 2026-12-16

A workspace you can personalize, an IQ player, a clearer USB connection panel, and a live view of
reception health — all in the Android app. KAT Mobile and KAT stay in lockstep at 1.56.0; the receive
core is unchanged from [KAT 1.55.0](https://github.com/KaraZajac/KAT/releases/tag/v1.55.0).

### Added

- **Workspace — twelve themes and a live dashboard** (#18): twelve colour themes, and a home dashboard
  whose cards (receiver, battery and display saver, spectrum, waterfall, shortcuts, latest signal,
  session, recent signals) you can show, hide, reorder and resize live. "Restore defaults" returns the
  theme and the layout to their defaults.
- **IQ Player** (#20): open an archived IQ recording, scrub its waterfall, bookmark positions, and
  export a precise clip to a new file (the source recording is untouched). Deleting a recording now
  also clears its bookmarks.
- **USB connection panel and history** (#19): the header now distinguishes a USB radio that Android has
  merely detected from one it has granted access to, and a connection panel — opened from the header —
  lists recent connect and disconnect events, with a button to clear them.
- **RX Health** (#21): the connection panel shows the last sixty seconds of reception as a live chart —
  throughput, link condition and interruptions — and keeps the trace even after the USB cable drops, so
  a momentary disconnect no longer loses the picture. Receiver throughput now reads in aligned units: a
  continuous SDR in MB/s, and a Flipper's serial console auto-scaled (B/s to MB/s).

## [1.55.0] - 2026-12-15

The HiTag2 key search on Qualcomm Adreno phones (OpenCL) holds the GPU at full clock and runs leaner.
The receive core moves to [KAT 1.55.0](https://github.com/KaraZajac/KAT/releases/tag/v1.55.0); KAT
Mobile and KAT are both 1.55.0.

### Changed

- **Adreno OpenCL HiTag2 search** (#15): on a Qualcomm Adreno the OpenCL key search ran well below the
  phone's own CPU. The GPU's governor clocks down in the gaps between dispatches, so KAT now opens the
  OpenCL context with Qualcomm's `cl_qcom_perf_hint` (high) to hold the clocks up for the compute, and
  asks for an explicit work-group size (the device's preferred 64, clamped to what the kernel's register
  use allows) instead of leaving it to the driver. The kernel's 32-word keystream-mask array, which
  spills to slow private memory on an Adreno's small register file, is gone — each mask is computed
  inline from the hop — and the host reads back only the survivor count when a batch has no hit. The
  search and the key it finds are bit-for-bit unchanged (verified on the OpenCL and Vulkan backends); a
  driver without the perf-hint extension opens the context as before, and the Vulkan path is untouched.

## [1.54.0] - 2026-12-14

Old Chamberlain remotes whose clock runs off now read. The receive core moves to
[KAT 1.54.0](https://github.com/KaraZajac/KAT/releases/tag/v1.54.0); KAT Mobile and KAT are both 1.54.0.

### Fixed

- **Chamberlain / LiftMaster DIP remotes with an off clock** (`Cham_Code`, `Cham_Tristate`): the decoder
  took the time unit as exactly 1 ms (± 200 µs per pulse or gap, as the Flipper original does), so a remote
  whose oscillator runs fast or slow read as nothing — a 1983 Chamberlain G-3494 runs 7 % fast and had
  never decoded. The receive core now measures each frame's own unit and reads every pulse in it, as
  strictly as before.

## [1.53.0] - 2026-12-14

A clearer answer when a Jaguar / Land Rover car key cannot be recovered. The receive core moves to
[KAT 1.53.0](https://github.com/KaraZajac/KAT/releases/tag/v1.53.0); KAT Mobile and KAT are both 1.53.0.

### Changed

- **Key recovery explains a full-entropy car**: when a key search finds nothing for a Ford V1 (JLR)
  fob whose presses were confirmed to be one remote, the result now says why — the car most likely
  uses a **full-entropy key** (2016 and newer, Hitag-Pro), which cannot be recovered from captured
  presses and lives only in the car module's memory. Before, the app said "Capture another press and
  try again", which can never help for such a car.

## [1.52.0] - 2026-12-14

Key recovery on Snapdragon phones: the HiTag2 search runs on OpenCL, and a GPU that stops answering
says why. The receive core moves to [KAT 1.52.0](https://github.com/KaraZajac/KAT/releases/tag/v1.52.0);
KAT Mobile and KAT are both 1.52.0 again.

### Added

- **HiTag2 key recovery on OpenCL** ([#15](https://github.com/KaraZajac/KAT-Mobile/issues/15)): on a
  phone with a Qualcomm Adreno GPU, the HiTag2 key search now runs on Qualcomm's OpenCL, a separate
  driver from Vulkan, which stopped answering partway through a search on an Adreno 750. Other phones
  keep Vulkan, and an Adreno whose OpenCL cannot build the search's kernel goes to Vulkan too.
  **Settings → KEY RECOVERY → GPU backend** chooses Auto (the default), OpenCL or Vulkan. The app
  declares the vendor library it may load (`uses-native-library` `libOpenCL.so`, optional).
- **Why the GPU stopped**: when a search's GPU stalls or fails and the CPU takes over, the progress
  view now says what the GPU was doing: the step it never finished (compiling its kernel, or which
  dispatch), the dispatches before it, and any driver error — for a bug report, since a phone has no
  log to read.

## [1.51.0] - 2026-12-14

A new look with selectable interface styles, and a phone-battery meter on the Receive screen. The receive core is unchanged ([KAT 1.50.0](https://github.com/KaraZajac/KAT/releases/tag/v1.50.0)).

### Added

- **A redesigned interface** (by AcidCooKie): four styles — **Cyber** (the new default), **AMOLED** (true black for OLED screens), **Minimal**, and **Classic** (the previous look) — chosen in Settings → Appearance → Interface style, plus a **Reduce motion** option. Classic reproduces the previous appearance exactly, so the old look is one tap away.
- **Phone-battery meter** (by AcidCooKie): the Receive screen shows the phone's battery level, charge/drain current, power and temperature, with a **Display Power Saver** toggle that hides the spectrum/waterfall to save power during long captures. The current/power reading auto-detects the phone's sensor units (microamps vs milliamps) rather than assuming one model.

## [1.50.1] - 2026-12-13

A crash fix for key recovery. The receive core is unchanged ([KAT 1.50.0](https://github.com/KaraZajac/KAT/releases/tag/v1.50.0)).

### Fixed

- **Key recovery could crash the app** when a search was cancelled quickly, or started with a large saved session: the recovery foreground service could miss Android's `startForeground()` deadline (`ForegroundServiceDidNotStartInTimeException`). It now enters the foreground immediately, before loading the session. (This also fixes the instrumentation CI, which the crash had been failing on every run.)

## [1.50.0] - 2026-12-13

Richer save files with location, plus KAT Vault, signal management and bug reports. The receive core moves to [KAT 1.50.0](https://github.com/KaraZajac/KAT/releases/tag/v1.50.0).

### Added

- **Save files carry more** ([KAT 1.50.0](https://github.com/KaraZajac/KAT/releases/tag/v1.50.0)): a capture's `.fob` now records the capture time, the raw SubGHz pulses, and — for an imported desktop recording — the burst's raw IQ, plus **where it was heard**. A new Settings toggle, **Tag captures with location (GPS)** (off by default, asks for the location permission when turned on), stamps each live reception with the phone's location and saves it in the `.fob`. The location stays on the phone — it is never sent anywhere. The signal detail shows the location and the raw-IQ summary.
- **See the changelog on update**: the "Update available" dialog now shows the new release's notes.
- **KAT Vault** (thanks @viruskrew, #17): an optional, local PIN lock with encrypted private files and recovery after an interrupted write. Off by default; Settings → Security & Privacy.
- **Signal management** (thanks @viruskrew, #14): delete a protocol group or a single reception from Signals, with confirmation and Undo; alerts fire once per protocol, and HackRF / Flipper alerts can be silenced.
- **Report a bug** (thanks @viruskrew, #16): About → Report a bug gathers the device, Android and KAT versions and recent event categories next to your description.

## [1.49.0] - 2026-12-13

The 2023 Land Rover Defender key fob: read it and build its codes. The receive core moves to [KAT 1.49.0](https://github.com/KaraZajac/KAT/releases/tag/v1.49.0).

### Added

- **JLR V2 — the 2023 Land Rover Defender fob** ([KAT 1.49.0](https://github.com/KaraZajac/KAT/releases/tag/v1.49.0)): a new decoder and encoder for the Defender (L663) keyless fob's RKE button messages. The app reads the button, counter and the key's identity, and transmits — Send next code, the Lock/Unlock/Trunk commands, and Replay for a saved capture. The fob's rolling code carries **no cryptographic authentication**: the button and counter are only XOR-masked with the key's own identity, which is sent in the clear in the same message, under an unkeyed CRC — so one captured press determines every future code. Written up as a KAT research report, credited with Tomasz Drewczynski.

## [1.48.0] - 2026-12-12

Fiat V1 remotes transmit every button, Close included. The receive core moves to [KAT 1.48.0](https://github.com/KaraZajac/KAT/releases/tag/v1.48.0).

### Added

- **Fiat V1's Transmit buttons are its own** ([KAT 1.48.0](https://github.com/KaraZajac/KAT/releases/tag/v1.48.0)): a Fiat V1 remote now lists Close, Trunk, Lock and Unlock — the buttons the remote actually has — instead of KAT's generic Lock / Unlock / Trunk / Panic. Close (native `0x1`), which no generic command could reach, now transmits: the encoder signs the chosen native button straight rather than mapping a generic command code. A remote whose key KAT does not know stays replay-only.

## [1.47.1] - 2026-12-12

Key recovery on the phone's GPU no longer crawls. The receive core moves to [KAT 1.47.1](https://github.com/KaraZajac/KAT/releases/tag/v1.47.1).

### Fixed

- **Key recovery on the phone's GPU was pathologically slow** ([KAT 1.47.1](https://github.com/KaraZajac/KAT/releases/tag/v1.47.1)): a HiTag2 (Fiat / Renault) or KeeLoq search the desktop finishes in minutes could estimate tens of hours on the phone. The GPU search sized its work by wall-clock time, but on a phone the fixed CPU↔GPU round-trip per dispatch dwarfs the small amount of work it was sending, so it shrank the batch to one candidate per round-trip and the GPU sat almost idle between round-trips. It now sizes the work by GPU compute time and sends much larger batches, keeping the GPU busy.

## [1.47.0] - 2026-12-12

Nice FloR-S and Nice One gate and garage remotes transmit. The receive core moves to [KAT 1.47.0](https://github.com/KaraZajac/KAT/releases/tag/v1.47.0).

### Added

- **Nice FloR-S / Nice One transmit** ([KAT 1.47.0](https://github.com/KaraZajac/KAT/releases/tag/v1.47.0)): these rolling-code gate and garage remotes now decode their serial, button and counter and transmit — **Send next code**, the remote's own buttons, and **Replay** of a saved capture (the captured press re-sent unchanged, all 16 parcels at its own counter) — where before the app could only read them, with the fields blank and no transmit. They roll their code with a 32-byte "rainbow table" a Flipper decrypts in its secure enclave; KAT now ships the decrypted table (the public one published in rtl_433, verified against the Flipper firmware's own worked example), so KAT Mobile emulates these remotes the way doctor-firmware does on a Flipper.

## [1.46.2] - 2026-12-11

Key recovery, after a report that it closes the app: a search that ends now says how, a search the app did not finish is reported with Android's reason, and one that took the app down on the GPU moves the searches to the CPU. The receive core moves to [KAT 1.45.0](https://github.com/KaraZajac/KAT/releases/tag/v1.45.0), which adds the PPA gate protocol and a set of reference-sweep fixes.

### Added

- **PPA** ([KAT 1.45.0](https://github.com/KaraZajac/KAT/releases/tag/v1.45.0)): the remotes of PPA gate and garage-door operators, decode and transmit. A static 28-bit code or a rolling 56-bit one whose counter rides under a per-remote mask; KAT reads it and sends the next press. Verified against Unleashed's firmware C.
- **Decode and transmit fixes from the core sweep**: Feron frames are checked (a false decode dropped), a Holtek HT12X frame no longer reports a false repeat after reception stops, Security+ 1.0 reads a stretched start pulse and sends the right next code (it steps by two), and a Nice O-Code remote's counter is descrambled.

### Fixed

- **How a key recovery ended is shown.** A found key, no key, or an error went only to the activity log: the progress bar disappeared without a word. It is now a notice in the app, and a notification for a search that ended while the app was in the background, as desktop KAT shows it on its status line.
- **A key recovery the app did not finish is reported**, the next time the app starts, with the reason Android gives (a native crash and its signal, not responding, closed for memory or CPU use; Android 11 and later). A phone's GPU driver can close the app where desktop GPUs do not: when the search was on the GPU, key searches move to the CPU — the result is the same, only slower — and **Settings, KEY RECOVERY, Use the GPU** turns it back on. The report names the GPU and the phone, for an issue.
- **A search no longer runs on with nothing to follow it.** When Android refused the search's foreground service, or the service stopped, the search went on in the background, out of sight and impossible to cancel, and no other could start; it is now cancelled and the app says why. A search that fails inside KAT's core ends with an error instead of showing "running" for good, as desktop KAT reports a failed search.
- **KeeLoq recovery is offered as desktop KAT offers it**: for a 64-bit `KeeLoq (Unknown)` frame, and now for Microchip HCS361 / HCS362 frames no key decrypts (`Microchip-HCS36x [KeeLoq (Unknown)]`), whose code word the search takes as an HCS200's.
- **A Fiat V1 remote whose saved key fits at a later epoch** — its counter wrapped two or more times since — gets its key back in a fraction of a second, as on desktop, instead of a full search.

### Added

- **The time left** on the progress line and its notification ("at most 12 min left"), measured per engine as desktop KAT does, and the GPU searching once it is up. A HiTag2 search that finds no key says so with desktop's caveat for Fiat V2 and Hitag2 RKE, whose frame layouts no real key has confirmed yet, and a FAAC SLH seed found from three frames says that a fourth press makes it certain.

### Tests

- On the device: a key recovery the last process did not finish is reported once, and moves the searches off the GPU when it was on it; a cancelled search ends without a notice and leaves the core free for the next one. Native: the progress reports the seeds searched of the whole range.

## [1.46.1] - 2026-12-11

Recover key for Fiat V1, Fiat V2 and Renault V1 remotes, which 1.45.0 and 1.46.0 never offered, and Replay alone for a HiTag2 remote whose key KAT does not know. The receive core is KAT 1.44.2's.

### Fixed

- **Recover key is offered for Fiat V1, Fiat V2 and Renault V1 remotes.** These decoders mark every frame encoder-capable, because KAT's encoder can always replay it, and the offer was hidden for any encoder-capable capture, so the HiTag2 search could only start for a plain Hitag2 remote. KAT's core now says whether the remote's key is known (a known, saved or serial-derived key that verifies its hop), as desktop KAT's Recover menu asks. A remote whose key a recovery saved is no longer offered again after the app restarts.
- **A HiTag2 remote whose key KAT does not know gets Replay, not the car commands** ([KAT 1.44.2](https://github.com/KaraZajac/KAT/releases/tag/v1.44.2)). Its encoder sends the captured frame byte for byte whatever button is asked, so TX Lock could send a captured Unlock press, and the app reported Lock sent. Its details now offer Replay and Recover key, and say "KAT cannot build this remote's codes (its key is not known): Replay only."; once its key is known, the car commands send fresh codes. Renault V1 (ARF) frames, and Fiat V2 frames in the FCA fobs' or the Maserati keys' layout, which KAT only replays, get Replay alone too. An imported `.fob` of such a remote saved without its pulses replays its encoder's rebuild of the captured frame.

### Tests

- Native: a Fiat V1 remote without its key gets no car commands, its Replay without pulses reads back as the captured frame, and with an embedded key the car commands send a fresh code. On the device: two presses of such a remote are offered Recover key (HiTag2), and a remote whose key is known is not.

## [1.46.0] - 2026-12-11

Flipper companion updates and settings profiles, both by AcidCooKie (@viruskrew). The receive core stays KAT 1.44.1's.

### Added

- **Flipper companion updates** ([#12](https://github.com/KaraZajac/KAT-Mobile/pull/12)), by AcidCooKie. The Flipper tab's **Check Update** reads the KAT Pocket Remote app installed on the Flipper and the Flipper's firmware, downloads the firmware-matched official FAP from this repository (pinned to the release's commit, over HTTPS) and verifies it against `companion/SHA256SUMS` before touching the Flipper. It then installs or updates it in `/ext/apps/Sub-GHz` over Bluetooth or USB OTG — no computer needed. The transfer is staged to a separate file and read back to confirm it matches the verified FAP before it replaces the running app, the previous copy is kept as a backup, and a failed install rolls back. **Check for Flipper updates automatically**, in Settings, FLIPPER ZERO, is off until you turn it on, and then stays silent unless an update is available.
- **Backup & Restore Settings** ([#13](https://github.com/KaraZajac/KAT-Mobile/pull/13)), by AcidCooKie. Settings gains named profiles of the receiver, Auto IQ, recording and Flipper export names, and alert preferences. Save several and switch between them, **Export** one to a versioned `.kat-settings.json` file, **Import** one, or **Share** it through Android so another phone can read the same bench setup. TX power, the PSA key search and the RTL bias-tee are left out of a portable profile — a shared profile cannot switch on bias-tee voltage — and Wi-Fi and MQTT credentials, captures and folder grants never leave the phone.

### Tests

- The companion verifier parses the two FAPs committed under `companion/`, confirms each matches its `SHA256SUMS` line and is a KAT Pocket Remote for the Flipper Zero, and rejects a wrong checksum or a file that is not a FAP.

## [1.45.0] - 2026-12-10

Key recovery on the phone, matching desktop KAT: HiTag2, KeeLoq, Ford V1 (JLR) and FAAC SLH, on the phone's GPU or CPU. The receive core stays KAT 1.44.1's.

### Added

- **Key recovery on the phone**, matching desktop KAT. From a signal's details, **Recover key** runs KAT's own engines to find an unknown remote's key from several captured presses of it:
  - **HiTag2** (Fiat V1, Fiat V2, Renault V1, and other HITAG2 remotes) — the "Hitag2 Hell" attack, two presses;
  - **KeeLoq** magic-serial remotes — two presses (a 2^32 search; type 8 opt-in);
  - **Ford V1 (JLR)** keyless fobs — two presses (the car key is a vehicle secret and is never shown);
  - **FAAC SLH** gate remotes — three or more presses (the 2^32 seed search).
  - The search runs on the phone's GPU when it has one (Vulkan, through wgpu), else on every CPU core; the result is the same. It runs in a foreground service with a progress notification and a Cancel action, so a long search survives the app going to the background. When a key is found it is saved to the app's key folder and the remote's captures decode with it (a KeeLoq (Unknown) becomes KeeLoq (BF_…); a HiTag2, JLR or FAAC remote becomes sendable). Recovered keys are loaded again at startup.

## [1.44.1] - 2026-12-10

Released with KAT 1.44.1, whose receive core it carries: Hyundai remotes' trunk buttons, as users read them from their own remotes.

### Fixed

- **Signal details of a remote that sends no serial.** The details showed serial, button and counter only when the frame had a serial, so an Audi key of the BCM2 system (Audi V3: the car's key number, a MAC and a counter, no serial) showed none of them. Its button and counter show now, with "Serial: none in this frame".

### Fixed (KAT's core)

- **Hyundai remotes' trunk button**, from desktop KAT ([#11](https://github.com/KaraZajac/KAT/issues/11), [#12](https://github.com/KaraZajac/KAT/issues/12) on KAT): a Hyundai i40's Kia V5 remote sends 0x5 for its boot button, and Hyundai i30 Kia V2 remotes send 0x9. Both showed as "Other"; they are named Trunk now, and **TX Trunk** sends them, where it sent codes no remote was seen sending (Kia V5 0x4, Kia V2 3). A capture of a trunk press keeps its own code.

### Tests

- Native: TX Trunk from a Lock press of each protocol sends the remote's code with the counter moved on, and "Send next code" of that press says Trunk.

## [1.44.0] - 2026-12-09

Released with KAT 1.44.0, whose receive core it carries. Official app updates from GitHub, and a Flipper's receptions saved as files as they arrive, by AcidCooKie (@viruskrew, #11). This is the first version that can update itself: from 1.43.0 or older, install it once by hand.

### Added

- **App updates.** About, **Update**, or Settings, APP UPDATES, **Check for updates**, asks GitHub for KAT Mobile's newest release and compares it with the installed version. **Check for updates on startup** is off until you turn it on; then the app checks at most once every six hours, and says nothing when the check fails. When a newer release is out, **Get update** downloads its APK from the release and installs nothing until it has checked it: its SHA-256 against the one GitHub gives for the file, its package name, its version, and its signing certificate against KAT Mobile's own. Only then does Android's installer open, and Android asks, as it does for any app, whether KAT Mobile may install apps and whether to install this one. Your data stays, as with any update of an app signed with the same key. A release without the APK or without GitHub's SHA-256 opens on GitHub instead.
- **Auto-export of a Flipper's receptions** (Settings, FLIPPER ZERO): every reception of a known protocol over USB or Bluetooth is saved as a small JSON report (time, transport, protocol, frequency, modulation, pulses, duration, peak) to a folder you choose, or to Download/KAT-Flipper. Off until you turn it on. A file name prefix, the date and time in the name or not, **Test export** for the next reception only, the last 24 files, and **Compare two receptions**: their numbers side by side and, when the Signals library has their pulses, the two waveforms on one time scale. A reception of the Pocket Remote's LED test frame (Princeton, 433.92 MHz) is saved as a .sub of that frame.
- About has buttons for Changes, Update, the website and GitHub, and the AcidCooKie credit links to their GitHub profile.

### Changed

- With **Keep connected RX running in background** on, closing the app while a Flipper receives leaves reception to its notification (**Stop RX** there ends it), the app opens on the Flipper tab when it comes back, and turning the phone no longer drops a Bluetooth link that waits for reception to start.

### Fixed (KAT's core)

- **Renault V1 reads both long frames of a press**, from desktop KAT 1.44.0. A frame is reported one pulse after it ends; when it ends in a 1 bit, that pulse is the next frame's header, and the reset after the report threw the header away, so the second frame was lost. KAT-Recordings' 2010 Renault Symbol recording reads 18 frames instead of 15.

### Tests

- On a Pixel 6 emulator (API 34): the instrumentation tests (44 with the new **FlipperReportDeviceTest**, a test export through MediaStore to Download/KAT-Flipper: a known protocol's JSON report, and the LED frame cut out of a noisy USB burst as a RAW .sub). And the updater end to end: a build labelled 1.42.0 found 1.43.0 on GitHub, downloaded and checked it, and Android's installer updated an installed official 1.42.3 in place; its first-install date and its data files were unchanged, and it opened on its saved session. AcidCooKie tested the export with a real Flipper on a Samsung phone, over USB and Bluetooth.
- Native 58, JVM 101, lint without errors.

## [1.43.0] - 2026-12-09

Released with KAT 1.43.0, whose receive core it carries. A Flipper receives with the preset you choose. A remote is read only with a preset near its own modulation, and a tester's Jaguar Land Rover key, a 2-FSK remote at ±14 kHz, was not read in Dual RX: its FM radio always used FM238 (±2.4 kHz).

### Added

- **Receive preset** for a Flipper, on the Flipper tab under the tuned frequency, and in Settings, FLIPPER ZERO (**Receive (one radio)** AM or FM, **AM preset**, **FM preset**). AM: AM650 (the default), AM270, AM101. FM: FM238 (the default), FM476 (Kia, Hyundai, Suzuki), F4 (Ford, Jaguar Land Rover, Honda V2), F3 (PSA, Hörmann BiSecur), F2 (Mazda), Honda1 (Honda), FM12K (Cardin S508), FM20K (Mercedes). These are desktop KAT's presets, and each is labelled with the remotes it reads. Dual RX uses the AM preset on one radio and the FM preset on the other. The tuned-frequency button and the Flipper panel show the preset in use.
- **KAT Pocket Remote 0.14** (`companion/`, Unleashed 095 and Doctor 006) receives with any of them, on either firmware. KAT Mobile sends each receiver's preset before reception starts. AM650, FM238, FM476 and AM270 are sent by name, so the firmware's own tables are used; any other preset goes as a CC1101 register image. The Flipper's screen shows the preset in use, e.g. `INT F4 | EXT AM650`, and while transmitting the transmission's own. Every Bluetooth session starts again with AM650 and FM238, so an older KAT Mobile, which never sends a preset, receives as before. A Remote 0.13 receives with AM650 on one radio and AM650 + FM238 in Dual RX, and the Flipper tab says to install 0.14 for the others.
- Over USB, doctor-firmware's `rx_raw` gets the preset, as desktop KAT's `flipper_preset` does, and an FM preset decodes 2-FSK. Its console knows F3, F2 and Honda1 only from `subghz/assets/setting_user` on its SD card: the preset lists mark them, and when the Flipper refuses one the message says so. The other firmwares' `rx_raw` takes no preset: they receive with their own AM, and a notice says why. An imported desktop config.ini's `flipper_preset` sets the AM or FM preset.

### Fixed

- **A fast PSA remote (BF2, TEA) received through a Flipper reached nothing.** Over USB and over Bluetooth, the stream cut out only the frames a decoder confirms on its own, and such a frame is confirmed only by PSA's key search: the 2016 Peugeot 208 and the tester's Citroën key were never read through a Flipper. They now reach the key search, as from an SDR.
- **KAT Pocket Remote:** a transmission's register image that sets register 0 is refused. The firmware ends an image at the first address 0, so the rest of it, the PA table included, was lost.
- **"Send next code" names the button the frame carries** as the remote numbers it: the 208's held Trunk (`0x30`) showed as "Other". From a held press's frame it now sends the button as a new press does (`0x10`).

### Fixed (KAT's core)

- **PSA, from desktop KAT:** a BF2 remote's button byte is named as the remote numbers it: `0x00` Lock, `0x08` Unlock, `0x10` Trunk, held `+0x20`/`+0x60`. **TX Lock, Unlock and Trunk** on a BF2 remote sent BF1's 0, 1 and 2, codes the remote never sends; they now send its own `0x00`, `0x08` and `0x10`.

### Tests

- Remote 0.14 ran in [FlipperZeroEmu](https://github.com/KaraZajac/FlipperZeroEmu) on both firmwares, with an emulated CC1101 module, a script standing in for the phone. The module's recorded SPI writes showed F4's deviation register (DEVIATN 0x31) on Dual RX's FM receiver and F3's (0x42) on a single receiver, F3 again after a transmission. The Jaguar XJ recordings, played to the emulated Flipper, decoded as Ford V1 from the FM receiver. The emulator does not model FM deviation: how much better a real Flipper hears a Jaguar Land Rover key with F4 is still for a real Flipper to show.
- Native: every preset's `C` request; a USB session on a doctor-firmware console that prints the firmware's real refusal (F4 kept after a transmission, F3 refused in words, another firmware's AM with a notice); the 208's frame through the USB and the Bluetooth streams; "Send next code" of its held Trunk. JVM: settings saved by earlier versions keep AM650 and FM238, an unknown saved preset, and config.ini import. Host test of the Remote's request checks, plain and under the address and undefined-behaviour sanitizers.

## [1.42.3] - 2026-12-09

A Flipper's reception goes on with the phone locked, over USB or Bluetooth, by AcidCooKie (@viruskrew, #10). The receive core is still KAT 1.42.2's.

### Added

- **Keep connected RX running in background** (Settings, FLIPPER ZERO; on by default). Start RX with a Flipper on USB or Bluetooth, then lock the phone or switch apps: receptions keep arriving in Signals. Over Bluetooth, reception now runs in a foreground service of its own, with a wake lock and an ongoing notification whose **Stop RX** ends it. Before, Bluetooth reception had no service, so Android could stop it once the app was out of sight. Turned off, Flipper reception stops when you leave KAT Mobile.
  - **Notify on background reception** (off by default) posts "Flipper received a signal" for a detection while the app is out of sight. **Detection vibration** is now in the same section. Both follow the mute and new-signals-only settings. The vibration is now a notification vibration, which Android allows for an app in the background and silences in silent mode.
  - When Flipper reception stops while the app is in the background, a notification says so. Closing KAT Mobile from Recents stops Flipper reception.
  - AcidCooKie tested it with a real Flipper on a Samsung phone, over USB OTG and over Bluetooth (Remote 0.13). Here it ran in emulation: KAT Mobile in an Android emulator, connected over the emulator's virtual Bluetooth to [FlipperZeroEmu](https://github.com/KaraZajac/FlipperZeroEmu) running KAT Pocket Remote 0.13 on Unleashed 095. With the phone locked for over two minutes, a Ford recording played to the emulated Flipper arrived in Signals and was notified, and the notification's Stop RX ended the session. With the setting off, locking the phone or pressing Home ended the session within two seconds, and **Open from phone** did not.

### Changed from the pull request

- The setting is on by default; the pull request had it off. USB Flipper reception already went on with the screen locked, and off would have stopped it for everyone who updates.
- KAT Mobile's own screens (file pickers, permission and Bluetooth requests) no longer count as leaving the app. With the setting off, Import, Export or **Open from phone** stopped Flipper reception, and a Bluetooth Flipper had to be connected again. Locking the phone with one of them open still stops it, and pressing Home after one of the requests stops it as before.
- After the bench LED lamp's press in Pocket mode, reception resumes under the background service, which the press's reconnect had stopped.
- The background service's wake lock has a 24-hour timeout, as the USB service's does.
- `BackgroundRxTest` checks that settings saved by an earlier version load with the setting on, and that turned off it stays off.

## [1.42.2] - 2026-12-08

PSA (Peugeot, Citroën) as KAT 1.42.1 and 1.42.2 have it, and PSA's key search: a 2016 Peugeot 208 and the other TEA-mode PSA remotes now read and send from the phone. The receive core is KAT 1.42.2's, and the version follows it (there is no KAT Mobile 1.42.1).

### Added

- **PSA's key search** (Settings, SIGNAL / DETECTION; on by default), as desktop KAT's `autobf` runs it. An undecrypted PSA (TEA) frame gets ProtoPirate's BF1/BF2 search, 2^24 keys each on every core, in the background and one frame at a time, never on the receiver's thread. The signal appears when its search ends. With its key, it lists the remote's serial, button and counter and can be sent; without, a frame of PSA's AM path that only the search could confirm is dropped as noise. A new remote costs a few seconds, and copies of a frame wait for its one search.
  - The 2016 Peugeot 208 (BF2) and the Peugeot 307 (BF1) read for the first time in KAT Mobile. Run through KAT Mobile's decoder and key search, the 208's recordings give the frames desktop KAT reads, serial AE74FA.
  - This is the one key search in KAT Mobile. The rest of key recovery stays on the desktop.

### Fixed

- **PSA BF2 remotes** (KAT 1.42.1): their frames are read with BF2's own layout and CRC, so a 2016 Peugeot 208's button and counter are right and its next code is one the car knows.
- **Fast PSA remotes go out at their own half bit** (KAT 1.42.2). A 208 (110 µs) was sent at PSA's 250 µs; it is now sent at the half bit measured from its recording, framed as the remote sends it: 54 preamble pairs and the frame, then 14 pairs and the frame again.
- **Send next code keeps a PSA remote's button** (KAT 1.42.2). A captured Unlock was sent as Lock, because PSA's codes overlap KAT's generic commands; the frame kept as sent is now the one sent.
- **Send next code and the car buttons keep the remote's clock**, as desktop KAT has since 1.34.4. The app now passes the capture's pulses with them: PSA's fast remotes are built at their own half bit, and another encoder's upload is re-timed to the remote's clock when it is within a few percent. KAT Mobile used to send at the encoder's nominal timing.

### Receive core

- From KAT 1.42.2: `psa.rs` (now KAT's own, the key search included), the protocol trait's transmit hooks (`tx_clock`, `encode_at_clock`, `sent_signal_next`), `tx_copies.rs` and `capture.rs`. KAT 1.42.0's FAAC SLH seed recovery is desktop key recovery and stays out; without a user's recovered seeds, which KAT Mobile cannot hold, the FAAC SLH decoder reads as before.
- Tested: `native/tests/psa_key_search.rs` reads a 208 frame, finds its key, and plans Send next code at the remote's 108 µs half bit with its button kept, a frame that reads back as the next one. `KeySearchTest` checks the queue: one search per frame, copies take its result, at most 32 frames waiting.

## [1.42.0] - 2026-12-08

Every remote KAT reads now arrives over Bluetooth, car keys included, and everything KAT sends can go out over Bluetooth. This needs KAT Pocket Remote 0.13 on the Flipper. The receive core is still KAT 1.41.0's.

### Added

- **Transmit through a Flipper on Bluetooth.** Without a HackRF or a USB Flipper, Replay, the car buttons and Send next code go out through KAT Pocket Remote 0.13. Before, it could send only the bench LED remote.
  - KAT's core builds the transmission as it does for a USB Flipper and packs it for the Remote (`native/src/mobile_ble.rs`). The phone uploads it in chunks and the Remote plays it with the preset a `.sub` would name: AM650, FM238, FM476, or a register image for any other FSK deviation.
  - The Remote checks the firmware's region rules, pauses reception and resumes it afterwards, in Dual RX too.
  - A rolling code's capture keeps the frame sent, as with the other radios.
  - Every remote type KAT can create plays back exactly as packed and still reads as the same remote (`native/tests/ble_stream.rs`). The Remote's own transmit code passes host tests (`companion/tests/kat_stream_test.c`).

### Fixed

- **Nothing but LED remotes ever arrived over Bluetooth.** KAT Pocket Remote passed on only 24-bit Princeton-style frames, and in Dual RX the FM receiver only measured signal strength. A car key, a gate remote or any 2-FSK remote never reached KAT's decoders. Remote 0.13 streams each receiver's pulses, squelched on its signal strength at the **Flipper peak threshold** (Settings), into the same stream decoders a USB Flipper uses. Dual RX now demodulates both radios, so an AM/OOK remote reads from the AM receiver and a 2-FSK one from the FM receiver.
  - Long gaps are kept in 32 µs steps, so the remotes read by a 50–70 ms gap (CAME Atomo, CAME TWEE, Security+) still decode.
  - Every remote type KAT can create reads through the Bluetooth stream as it reads from its own pulses (`native/tests/ble_stream.rs`, 88 types, AM and FM).
- **The Flipper tab says when the connected Remote is older than 0.13** and reads only LED remotes.
- **A Bluetooth write refused while Android finished a link-strength read ended the session.** It is retried for up to half a second.
- **After a Bluetooth Flipper had been connected, nothing could be transmitted, not even with a HackRF or a USB Flipper**, until the app restarted ("Pocket Bluetooth supports the paired Princeton LED test button"). The chosen Bluetooth Flipper is kept after disconnecting, and every transmission was routed to it. Transmissions now go to a HackRF first, then a USB Flipper, then a Flipper on Bluetooth, and that includes signals received over Bluetooth.

### Companion

- **KAT Pocket Remote 0.13** for Unleashed 095 and Doctor 006, with sources and checksums in `companion/`. New commands: `T` and `G` (the pulse stream) and `Y` and `Z` (upload and play a transmission). `kat_stream.h` holds both; `companion/tests/kat_stream_test.c` checks it on a computer. With an older KAT Mobile it behaves as 0.12.
- Checked in host tests, by decoding its replies in KAT's core, and by the SDK's API check for both firmwares. Both builds also ran in [FlipperZeroEmu](https://github.com/KaraZajac/FlipperZeroEmu) on the real Unleashed 095 and Doctor 006 firmware, with an emulated CC1101 module: reception decoded as desktop KAT reads the same recordings, in Dual RX either way round, and transmissions through either radio matched what KAT built. Not yet run on a real Flipper.

## [1.41.0] - 2026-12-07

Released together with KAT 1.41.0, whose receive core it carries: KAT Mobile reads every protocol desktop KAT reads. It also brings HackRF capture, Auto IQ and signal analysis, and a departure check for Long Range Remote RX, by AcidCooKie (#8, #9). Versions 1.40.3 and 1.40.4 were not released on their own; their changes are here.

### Receive core: KAT 1.41.0

- **Receive core updated from KAT 1.39.0 to KAT 1.41.0.** KAT Mobile reads every protocol desktop KAT reads: all 170 decoders. New since the 1.39.0 core: **HT680** (Holtek HT680 tri-state gate and garage remotes) and Chamberlain / LiftMaster remotes with a **3-position (tri-state) DIP switch** (read by Cham_Code).
- **BMW FZV receptions are now shown.** The decoder never checks its encrypted frame, but it was missing from KAT's no-checksum list, so every BMW FZV reception was treated as a failed check and hidden. Fixed in KAT itself.

### HackRF capture, Auto IQ and signal analysis (by AcidCooKie, #9)

- **IQ recording settings** keep the receiver’s native format (.cs8 on HackRF, .cu8 on RTL-SDR) or record C16 or CF32. Set the pre-roll (up to 5 s, from a rolling buffer capped at 16 MiB), the storage quota and the filename prefix. SigMF metadata and ZIP packaging for export or sharing are optional.
- **Auto IQ** starts a recording when a block reaches the peak threshold (−60 to 0 dBFS) and prepends the buffered pre-roll; the quiet time closes it, and RX stays armed for the next burst. Each recording gets a UTC timestamp.
- **Archive clips and sharing:** open a detection on the IQ timeline, choose the padding around it and save that part as a clip. Analyze the clip on its own, export it in the original format, C16, CF32 or a SigMF ZIP, or share it through Android. A received SigMF ZIP opens directly in KAT Mobile after you confirm the import.
- **Import signal or IQ** in Signals opens a RAW SUB or KAT FOB as pulses, and an IQ recording or SigMF ZIP in the same analysis as Archive.
- **Individual receptions:** Show receptions lists new arrivals separately, with timestamps, spacing, pulse counts, duration and peak strength when available. Export one reception as JSON; a stored Princeton waveform can also be saved as RAW SUB or KAT FOB.
- **Remember label** gives an identified command a local name, shown in Latest received signal, in its details and beside the protocol in Signals.

### Long RX departure check (by AcidCooKie, #8)

- **Leave site** disconnects the setup Bluetooth link, waits for a fresh Flipper status and verifies a new event read from SD over MQTT. The confirmation includes the event number and the phone’s network at the time of receipt.
- **While you were away** tracks events since the last successful departure check, including those received during the connection, recovered from history, or still missing. Counts persist across restarts and duplicate deliveries count once.

## [1.40.2] - 2026-12-07

- Long Range Remote RX relays live reception to the phone over your own MQTT broker. Test the broker, then pair over Bluetooth to set the receiver frequency and the Wi-Fi network for the ESP-AT module. Once the uplink is verified, follow the receiver from the Long RX tab over cellular or Wi-Fi.
- Watch receiver status and signal strength live, with an offline SD journal the Flipper keeps while the phone is away. Open a saved event to inspect its reception trace and, when available, the measured HIGH and LOW pulse durations.
- This build adds the INTERNET permission. Enabling Long Range Remote RX connects the phone to your MQTT broker over TLS (server certificate verified) for receiver status and reception history; the broker is yours and KAT Mobile contacts no other network. Every other feature stays offline, Wi-Fi credentials are sealed with the Android Keystore, and Long RX is isolated from the Bluetooth and USB Flipper modes.
- Matching Doctor 006 and Unleashed 095 companion binaries (KAT Pocket Remote 0.12), sources and checksums are included, along with the ESP-AT module firmware and setup documentation.

## [1.40.1] - 2026-12-06

- Dual Bluetooth RX with KAT Pocket Remote 0.11 uses internal and external CC1101 receivers on one frequency. Select either AM/OOK assignment and monitor the other receiver in FM/2-FSK.
- A two-row activity strip and resizable RSSI plots keep 64 paired intervals. Inspect both levels with one cursor, hold the last peak above background, and return to live reception.
- Princeton LED frames from either AM receiver appear in Latest received signal. The event view places the measured frame on the shared Flipper time axis.
- Name and save an event with receiver roles, frequency, samples, cursor and available AM frame timings. Reopen it offline, swap radios for another run, and compare matching events.
- Added Dual RX guidance to About and What's new. Matching Doctor 006 and Unleashed 095 companion binaries, sources and checksums are included.

## [1.40.0] - 2026-12-05

- Inspect the last 30 seconds of Bluetooth receiver readings while RX continues. Select a reading to recall its tuned channel or open an associated capture. Resize the plot using its corner handle.
- Compare ten-second INT and EXT windows on a common dBm scale. Receiver gaps stay visible. The Bluetooth connection reports its own signal strength separately.
- Preview RAW SUB files from the Android document picker or the Flipper SD card. Review timing matches, pulse widths, duration and a paged waveform for both recognized and unknown recordings.
- Find connection controls, detection alerts and a confirmed display reset on the Flipper tab. The tuning dialog shows the current channel, step size, presets and favorites.

## [1.39.0] - 2026-12-04

A Flipper tab for live reception: USB pulse plots and Bluetooth monitoring (by AcidCooKie).

### Added

- **A dedicated Flipper tab.** Attaching a Flipper Zero over USB-OTG from an idle HackRF screen opens the Flipper
  view; Start RX streams pulses from the firmware console. **USB Pulse Activity** sweeps pulses-per-update over the
  last ten seconds with a busy-interval marker; **Live Pulse Spectrum** plots the pulse envelope (0–15.6 kHz) per
  burst and holds the last capture; **Latest Received Signal** shows the protocol, channel, modulation, time, pulse
  count and reception count, with Details openable while RX continues.
- **Bluetooth monitoring over a KAT Pocket Remote companion.** With the companion FAP running on the Flipper,
  connect over Bluetooth (Find Flipper → Connect Remote) and watch live RSSI in dBm, a recent peak and elapsed RX
  time; the status names the transport and the active internal/external CC1101. Companion FAPs for Unleashed 095
  and Doctor 006 ship under `companion/` with source and checksums (GPLv3; they run on the Flipper, not in the app).
- **Record and export.** Record collects complete captures over an interval; save one as a RAW SUB, pick a frame,
  or export the session as CSV. New receiver settings for the activity scale and spectrum range.

By AcidCooKie (@viruskrew, #4).

## [1.38.3] - 2026-12-04

KAT 1.38.3's receive core: a European Ford key's Trunk press reads as Trunk.

### Fixed

- **Ford V3 (EU): a Trunk press read as Lock** (KAT's core). The EU button byte is Ford's code inverted; a 2017
  Ford C-Max's Trunk (`0xF8`) now reads as Trunk.

## [1.38.2] - 2026-12-04

KAT 1.38.2's receive core: "Send next code" sends what the remotes send.

### Changed

- **"Send next code" sends what the remotes send** (KAT's core, checked against every remote in KAT's recording
  library): a Fiat V2 press (Alfa Romeo, Maserati, Jeep, Chrysler) is a wake-up burst and five frames 125 ms
  apart, not six frames 2 ms apart; VAG Type 4 fobs (Golf 4 era) get their own 46-pair preamble; a Kia V3/V4
  press opens with the remote's 60 ms carrier; a PSA 2-Button press repeats every 240 ms.

### Fixed

- **Kia V5**: the copies of a press ran into each other and a receiver read one frame of six; each frame now
  ends with the remote's 4 ms of carrier. **Ford V0**: copies of a press met 48 ms apart; frames are now 100 ms
  apart throughout, as the remotes send them.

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
analyses, contributed by AcidCooKie (@viruskrew, #3), who wrote KAT Mobile.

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

The first release from this repository: AcidCooKie's KAT Mobile RX 0.8.0-en, with KAT 1.29.0's
receive core, now built and tested in CI.

### Changed

- The application ID is `io.karazajac.katmobile` (AcidCooKie's builds were `app.katmobile`), so it
  installs beside those builds instead of conflicting with them. The QA build is
  `io.karazajac.katmobile.qa`.
- The APK is built on Linux, macOS or Windows: Gradle finds cargo on its own and links the receive
  core with the Android SDK's NDK 27.2.12479018, instead of fixed Windows paths.
- The emulator build of the receive core is x86_64 (it was 32-bit x86). The release APK is
  arm64-v8a, as before.
- Releases are debug-signed with one fixed key, so later releases can update this one.

### Fixed

- The Stop button in the reception notification was not translated.
