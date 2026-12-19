# KAT Mobile 1.40.4 — HackRF capture, Auto IQ and signal analysis

Catch a short burst, isolate a detection and keep just its IQ samples. This update connects recording, offline analysis and individual receptions on Android.

**On Samsung:** a five-detection recording (one Princeton, four Unknown) yielded a 0.29-second clip with one Princeton detection. The reimported C16 clip produced the same result.

## Changes by screen

### Choose what Record IQ writes

**Settings → IQ RECORDING**

<details>
<summary>Usage and options</summary>

- **Choose a sample format.** Original writes native HackRF samples as .cs8 and RTL-SDR samples as .cu8. C16 writes signed 16-bit I/Q to .c16. CF32 writes floating-point I/Q to .cf32. These are pairs of in-phase and quadrature samples. A wider file can suit a desktop tool, but converting an 8-bit input adds no receiver resolution.
- **Budget storage.** At 2 MS/s, Original uses about 4 MB/s, C16 about 8 MB/s and CF32 about 16 MB/s before metadata. Set IQ quota (MB) for the archive. Recording stops if it reaches the quota or available storage approaches the app’s 100 MiB reserve. Exporting copies a file; delete the archive copy yourself if you want to reclaim that space.
- **Keep the beginning.** Pre-roll (seconds) accepts 0–5. While RX runs, the app keeps a rolling buffer of native USB samples, capped at 16 MiB. The settings show the duration available at the selected sample rates. A recording started just after RX begins can only include the samples already received.
- **Save your preferences.** Use Auto-save radio settings, or press Save settings after editing. Save SigMF metadata beside recordings adds a .sigmf-meta sidecar. Use SigMF ZIP for Export and Share sets the initial transfer choice. You can still pick a different format for an individual export.
- **Record manually.** On the receiver screen choose the frequency, disable hopping and press Start RX. Leave Auto IQ off, press Record IQ, then Stop IQ when finished. Open the result in Archive.

</details>

<img src="screenshots/01-iq-recording-settings.png" width="246" alt="Recording settings on Samsung, including native format, pre-roll and transfer preferences.">

*Recording settings on Samsung, including native format, pre-roll and transfer preferences.*

### Let the peak start the file

**Settings → IQ RECORDING → Auto IQ**

<details>
<summary>Usage and options</summary>

- **Set the trigger.** Enable Auto IQ · peak trigger. Choose a threshold from −60 to 0 dBFS in 3 dB steps. The trigger measures the strongest short RMS window in the incoming IQ block. A threshold closer to 0 requires a stronger input. Energy elsewhere in the sampled bandwidth can also trigger a file.
- **Arm the receiver.** Choose the target frequency on the main HackRF screen. Start RX, then tap Arm Auto IQ. The radio listens continuously. A block at or above the threshold opens a file and prepends the buffered samples. Recognition of a protocol is optional.
- **Decide when a burst ends.** Quiet time to close offers 100, 250, 500, 1000, 2000 or 3000 ms. Every above-threshold block restarts that timer. A second burst inside the quiet period stays in the same file. Once the full quiet period passes, the file closes and RX stays armed for the next burst. Disarm Auto IQ ends the automatic session.
- **Find it again.** Filename prefix accepts 1–24 letters, digits or hyphens. The app appends UTC date and time, IQ center frequency, sample rate and tuned frequency. For example, autoiq-20261208-014346-872Z_433670000Hz_2000000sps_rx433920000Hz.cs8 identifies a 2 MS/s recording tuned to 433.920 MHz. The earlier frequency in the name is the IQ center.
- **A starting point from the bench.** Our Samsung and HackRF run used 433.920 MHz, 2 MS/s, a −24 dBFS trigger and 2 s of pre-roll. Watch the local noise level when choosing your own threshold.

</details>

<img src="screenshots/02-auto-iq-trigger.png" width="246" alt="Trigger controls with a −24 dBFS threshold, 500 ms quiet time and a custom filename prefix.">

*Trigger controls with a −24 dBFS threshold, 500 ms quiet time and a custom filename prefix.*

### See which remote you heard

**Signals → protocol → capture**

<details>
<summary>Usage and options</summary>

- **Name a command once.** Open a capture with an identifiable command and tap Remember label. Enter a name such as My LED and save it. The name is local to the phone. Tap it in details to edit it; save an empty name to remove it.
- **Read the list at a glance.** The protocol group stays Princeton. Inside it, a named command reads Princeton · My LED. Other devices and buttons keep their own identities. The label also appears above the protocol in Latest received signal during RX.
- **One import button.** Import signal or IQ opens the file picker. A Flipper RAW .sub or KAT FOB opens pulse details. Standalone .cs8/.c8, .cu8, .c16/.cs16 and .cf32 files open the Archive IQ analyzer. A SigMF ZIP opens there too. For standalone IQ, keep the frequency and sample-rate fields in the filename so the app can interpret it correctly.
- **Two real remotes.** Both test remotes reported Princeton and button 0xF3. Only the first showed My LED on the live card. The second appeared as Princeton and offered Remember label.

</details>

<img src="screenshots/03-signals-import-and-labels.png" width="246" alt="Princeton and Princeton · My LED appear as separate rows. Import signal or IQ is visible above them.">

*Princeton and Princeton · My LED appear as separate rows. Import signal or IQ is visible above them.*

### Open one arrival behind the counter

**Signal details → Show receptions**

<details>
<summary>Usage and options</summary>

- **Expand the history.** A grouped entry may show ×6. Show receptions opens the new arrivals behind it, newest first, with millisecond timestamps and the gap from the preceding arrival. Older and Newer move between pages. Existing counters from older builds remain; individual history starts when this version receives new data.
- **Inspect one event.** Tap its time to see the protocol, source, frequency, pulse count, duration and peak strength when measured. A reception represents a burst delivered by the receiver; a physical button press may send several frames.
- **Save just that reception.** JSON saves the selected event and its available measurements. A stored Princeton pulse train also offers RAW SUB and KAT FOB. These contain the pulses for that reception. Use Archive when you want the underlying IQ samples.
- **Checked on the phone.** Two presses arrived 2.224 s apart. We exported and reopened the second event’s JSON and verified 201 pulses totaling 327,813 µs. A later press joined the same named command.

</details>

<img src="screenshots/04-reception-history-and-export.png" width="246" alt="A single reception expanded, with its measured waveform and JSON, RAW SUB and KAT FOB export actions.">

*A single reception expanded, with its measured waveform and JSON, RAW SUB and KAT FOB export actions.*

### Pull one detection out of a recording

**Archive → View analysis → detection**

<details>
<summary>Usage and options</summary>

- **Open the timeline.** Select Analyze on a recording, or View analysis for an existing report. The timeline and protocol counts let you locate a burst even when several unknown detections surround it. Tap the detection to inspect its pulse waveform and recording details.
- **Set the clip boundaries.** In the detection details choose Context on each side: 0, 25, 100 or 250 ms. The default is 25 ms. The app shows the resulting time interval, clips it to the available samples, and copies the selected range from the original. If a report predates stored sample boundaries, analyze the original again.
- **Save and check the result.** Tap Save IQ clip. The new archive recording keeps the source sample format, center frequency and rate; the original stays intact. Analyze the clip on its own timeline. Its timestamps now start at the beginning of the clip.
- **What the Samsung found.** The full SigMF ZIP contained five detections: one Princeton and four Unknown. The extracted clip lasted about 0.29 s and produced one Princeton, around 0.024 s into the clip. We also imported its C16 export through Signals and got the same single detection.

</details>

<img src="screenshots/05-iq-clip-analysis.png" width="246" alt="Reanalysis of the isolated clip shows one Princeton detection at about 0.024 s.">

*Reanalysis of the isolated clip shows one Princeton detection at about 0.024 s.*

### Take the whole recording or just the clip

**Archive → Export**

<details>
<summary>Usage and options</summary>

- **Choose the scope first.** Use Export on an Archive row for the whole file. For a single burst, save its IQ clip first and export from the clip’s own dialog. Check the filename, duration, sample format and byte count before choosing the destination.
- **Choose the representation.** Original preserves the current sample format. Choose C16 or CF32 for a tool that expects those sample types. The picker omits a redundant conversion if the source already uses that format. SigMF pair (.zip) packages the sample data with its matching metadata so the receiver of the file can recover the recording parameters.
- **Save on Android.** Tap Export, choose a folder in the Android file picker and confirm the filename. The archive entry remains available for further analysis. The 0.288 s example uses 1,153,344 bytes in CS8 and 2,306,688 bytes after C16 conversion.

</details>

<img src="screenshots/06-clip-export-formats.png" width="246" alt="The clip export menu offers Original, C16, CF32 and a SigMF pair in a ZIP.">

*The clip export menu offers Original, C16, CF32 and a SigMF pair in a ZIP.*

### Send a recording that opens on another phone

**Archive → Share → Choose app**

<details>
<summary>Usage and options</summary>

- **Send directly from Archive.** Tap Share on a recording or a saved clip. Choose Original for the sample file alone, or SigMF pair (.zip) to include metadata. Tap Choose app to hand the file to Android and select the destination yourself.
- **Open a received ZIP.** On the receiving phone, open the ZIP with KAT Mobile and confirm the import. You can also select it with Signals → Import signal or IQ. The ZIP should contain one matching .sigmf-data and .sigmf-meta pair. The app imports it into Archive and opens analysis without a separate unzip step.
- **Reproduced on Samsung.** The full SigMF ZIP opened through Signals and produced the five-detection report. The screenshot shows the app’s handoff dialog; the recipient and destination are chosen on the next Android screen.

</details>

<img src="screenshots/07-share-options.png" width="246" alt="Share IQ recording shows the file, duration, format and Choose app button.">

*Share IQ recording shows the file, duration, format and Choose app button.*

## Verification

- **Hardware run.** Samsung + HackRF One over USB · AM · 433.920 MHz · 2 MS/s
- **Verified live.** Two Princeton remotes, separate identities; label visible on the live card and in Signals.
- **Verified from files.** Whole ZIP → five detections. Isolated C16 clip → one Princeton. Single-reception JSON → 201 pulses.
- **Build checks.** Android debug build, unit tests and lint passed. The two-reception instrumentation check also passed on Samsung.
