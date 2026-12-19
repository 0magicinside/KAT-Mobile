# Monitor AM and FM together, inspect a frame and compare both radios

KAT Mobile 1.40.1 brings simultaneous two-radio reception to the Flipper Bluetooth workspace. A short transmission leaves two level traces on the phone. If the AM receiver also captures a Princeton LED frame, you can see where its 50 pulse durations fit on the same timeline, name the event, then repeat the measurement with the radio assignments reversed.

**Base** · KAT Mobile 1.40.0. **Companion** · KAT Pocket Remote 0.11. The earlier Session Review compares separately collected radio windows. Dual RX adds simultaneous readings and a persistent event library.

## Start a Dual session

Attach an external CC1101 before opening the firmware-matched Remote on the Flipper. On Android, open **Flipper → Bluetooth**, connect to Remote and choose a supported frequency. With the companion and external radio available, **Receiver mode** offers three choices.

| Receiver mode | Internal CC1101 | External CC1101 |
| --- | --- | --- |
| Single RX | Uses the existing single-radio path | Selected according to availability |
| AM EXT · FM INT | FM / 2-FSK | AM / OOK |
| AM INT · FM EXT | AM / OOK | FM / 2-FSK |

Press **Start RX**. Both radios listen on the selected frequency and Android shows **Connected · Bluetooth · INT + EXT**. Remote shows which radio handles AM and which handles FM. Without a second radio or compatible companion, Android explains the Dual requirement and keeps Single RX available. Stop Dual RX before retuning. The event controls below handle monitoring and saving during a Dual session.

## Read two channels live

The two-row activity strip summarizes recent AM and FM levels across time. A bright column shows an interval with stronger reception. Each labeled plot has a current reading, a peak indicator and a resize handle. Both charts use the same −110 to −30 dBm scale and retain up to 64 paired intervals. Frequency stays fixed across this display.

Remote samples each CC1101 between Bluetooth polls and sends the maximum strength observed on each receiver during the interval. The two maxima share an interval but can occur at different instants within it. An FM peak alongside a recognized AM transmission means the FM receiver also measured energy on the tuned channel. This version identifies Princeton on AM; FM protocol decoding is outside this release.

## Hold a reading or recover a peak

- **Tap either trace** to freeze the displayed window and place one cursor across both channels. Read the AM and FM levels in dBm and each rise above its own recent background in dB. Phone time identifies when Android received the reading.
- **Last peak** retrieves the most recent excursion at least 10 dB above either channel’s recent median. The app uses up to 16 preceding readings for each baseline after at least six are available. It keeps up to 16 intervals before the trigger and eight after it. Quiet readings rearm detection.
- **Return to live** resumes scrolling. Holding a view or inspecting an event lets reception continue in the background of the Flipper screen.

## Open a Princeton frame on the shared radio clock

The selected AM receiver measures HIGH/LOW durations. Remote transfers a 50-pulse LED frame and Android checks the PWM timing, independently of a stored transmitter address. A match appears live under **Latest received signal** with its frequency, reception time, pulse count and available level information. The other receiver continues monitoring FM.

Select **Princeton frame** to open the aligned window. Remote timestamps both the frame end and the paired RSSI intervals relative to RX start. Android works back from the frame end using the measured pulse durations. The shaded band shows the frame span. Tap the combined chart to move the cursor and inspect both interval readings. The green trace represents AM and the cyan trace represents FM.

<p align="center"><img src="dual-event.png" width="410" alt="Held Princeton LED frame with green AM and cyan FM traces, a shared cursor and the shaded frame interval"></p>

*On the phone, the selected interval reads −49 dBm on AM and −63 dBm on FM. The frame spans approximately 63.3 ms. The level traces show interval maxima; the frame duration comes from the pulse timings.*

## Name a window and reopen it later

**Save event** opens a name field. With a view held, it saves that window and its selected cursor. From the live view the app prefers the latest aligned Princeton frame, then the last peak, then the current readings. A window can be useful even when no protocol was identified.

Each entry stores its name, tuned frequency, receiver assignments, paired levels, available background estimates and selected sample. An aligned Princeton event also retains its frame-end timestamp and measured pulse durations. Events are written to the app’s private storage on the phone. Open **Flipper → Bluetooth → Saved Dual events** to browse them by name and frequency, most recent first. Reopening and moving the cursor works while the Flipper is disconnected.

## Reverse the receivers and compare two trials

1. Save the first window with a recognizable name, such as **Princeton – AM EXT**.
2. Select **Swap radios**. Remote restarts the two receivers at the same frequency with opposite assignments, and Android starts a fresh trace. Keep the source and the Flipper in the same positions for a useful comparison.
3. Repeat the transmission and save the second window. In **Saved Dual events**, open the first entry and choose **Compare radios**. The picker enables entries with the same stored frequency and opposite radio assignments.
4. The comparison stacks the two saved charts on the same dBm scale. Inspect the cursor, change above background and frame timing separately in each trial. **All events** returns to the library.

<p align="center"><img src="dual-comparison.png" width="410" alt="Two saved Princeton receptions reopened together, with internal and external radio roles reversed"></p>

*Both trials used 433.920 MHz as displayed on Android. The separate charts each retain their own Flipper session clock.*

## Companion builds and connection behavior

| Flipper firmware | Remote | F7 SDK API | Verification |
| --- | --- | --- | --- |
| Doctor 006 | KAT Pocket Remote 0.11 | 90.13 | Built and tested on a physical Flipper with both CC1101 radios |
| Unleashed 095 | KAT Pocket Remote 0.11 | 88.26 | Built and checked against the matching SDK |

Each firmware directory under `companion/` includes a matching FAP and source. Install the FAP for the firmware running on the Flipper under `apps/Sub-GHz/` on its SD card. The companion README includes build instructions; SHA-256 checksums identify both binaries. Android and Remote negotiate Dual capabilities. Paired level reads use an acknowledged Bluetooth write and retry a missed read once. Stopping Dual RX releases both receivers. The Remote also stops reception after its idle watchdog expires.

## Verification

| On-device trial | AM level at marker | FM level at marker | AM frame |
| --- | --- | --- | --- |
| AM external · FM internal | −49 dBm (+23 dB) | −63 dBm (+31 dB) | Princeton · 50 pulses · 63.3 ms |
| AM internal · FM external | −57 dBm (+25 dB) | −54 dBm (+32 dB) | Princeton · 50 pulses · 63.3 ms |

Both events were captured with the same LED remote, named, reopened and compared on a Samsung phone over Bluetooth. These values describe the two saved intervals on that setup. The Android debug build and unit tests passed, including tests for peak retention, remote-clock alignment, pre/post-event context and session reset.

<details>
<summary><strong>Full changelog by component</strong></summary>

- **Flipper Bluetooth screen:** Single/Dual mode selector, hardware availability message, INT + EXT status, selectable receiver assignments, shared frequency, two-row activity history, two resizable level plots, common cursor, held/live states, automatic peak retention and live Princeton detection.
- **Event inspection and library:** aligned frame band, Remote time and phone time, paired RSSI and relative levels, Save event and name entry, offline reopening, Swap radios, same-frequency comparison and independent cursors for saved trials.
- **KAT Pocket Remote 0.11:** dual radio configuration and cleanup, interval peak sampling, AM pulse capture from either receiver, synchronized frame snapshot and timestamps, Bluetooth capability reporting and builds for both firmware families.
- **About and What’s new:** a Dual RX overview in About and a dedicated 1.40.1 entry covering setup, controls, storage and FM measurement scope. Earlier release notes remain available below.

</details>
