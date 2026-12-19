# Add live USB pulse plots and Bluetooth monitoring for Flipper Zero

KAT Mobile already receives pulses from a Flipper Zero over USB. This change adds a dedicated **Flipper** tab where you can see when a burst arrived, inspect its pulse spectrum and open the capture while reception continues. With **KAT Pocket Remote** running on the Flipper, you can also leave the radio in your pocket and monitor it from Android over Bluetooth.

## Plug in over USB

Connect the Flipper with an OTG cable. From an idle HackRF screen, attaching it opens the Flipper USB view. If another receiver is running, the app asks before switching. Grant Android USB access when prompted and tap **Start RX**. The existing firmware console supplies the pulse stream. KAT Pocket Remote is only required for the new Bluetooth Remote connection.

### What the new USB graphs show

- **USB Pulse Activity** starts sweeping as soon as RX starts. The timer shows how long the receiver has been running. The line tracks pulses per update over the last ten seconds, and a marker holds the busiest interval. You can see a brief press even if you look down a moment later.
- **Live Pulse Spectrum** updates with each captured burst. It plots the digital pulse envelope from 0 to 15.6 kHz, labels the strongest band and holds the last capture between presses. Drag the corner to resize the plot. Its vertical scale is relative to the strongest band. The tuned radio frequency is shown separately in MHz.
- **Latest Received Signal** puts the protocol, channel, modulation, time, pulse count, source and reception count below the plots. Tap **Details** to inspect the capture while RX continues. USB supplies pulse timing data, so the activity graph uses pulses per update. Bluetooth can also report RF strength in dBm.

**On the phone during a Princeton LED press.** The first screenshot shows the USB receiver running on INT with a peak in the ten-second activity plot. The next view identifies the received burst as Princeton and shows the strongest pulse-envelope band at 1.95–2.08 kHz. The radio was tuned to 433.920 MHz.

![Active USB receiver and peak in pulse activity](images/usb-receiver.png)

![Pulse spectrum and latest Princeton capture over USB](images/usb-princeton-spectrum.png)

Opening **Details** from that card shows a 24-bit Princeton format match, 104 pulses and 36.532 ms. The ×4 counter is the number of grouped receptions. The waveform and duration counts below are from the same details view.

![Princeton identification and pulse count in Details](images/usb-princeton-details.png)

![Princeton waveform and pulse durations in microseconds](images/usb-princeton-timing.png)

## Monitor over Bluetooth

Open **KAT Pocket Remote** on the Flipper, enable Bluetooth, then choose **Flipper → Bluetooth → Find Flipper** on Android. Pick the device and choose **Connect Remote**. A saved device can be reconnected or forgotten. Start RX once the connection is ready. The status identifies the transport and the active internal or external CC1101. The companion build must match the Flipper firmware.

The live plot shows RSSI in dBm, a recent peak and elapsed RX time. You can resize the plot on the phone. The selected frequency is shown alongside the reception controls. A supported LED snapshot carries measured HIGH/LOW durations, which can be inspected in Details. An unidentified RF peak can carry less information than a complete frame. Bluetooth currently does not stream a continuous copy of the USB RAW pulse feed.

![Bluetooth connection controls](images/bluetooth-connect.png)

![Live RF level on the internal radio during Bluetooth RX](images/bluetooth-live.png)

### Why install KAT Pocket Remote on the Flipper?

Over USB, KAT Mobile already reads the Flipper firmware’s console through the cable. For the Bluetooth Remote mode, the phone needs a companion on the Flipper to take its receiver commands, operate the CC1101 and return the active radio, RSSI readings and supported capture data. Pairing the devices establishes the Bluetooth connection. Opening KAT Pocket Remote starts the service that answers those commands.

Install the companion FAP built for the firmware already on your Flipper. We tested separate builds for Unleashed 095 and Doctor 006 because their app interfaces differ. For USB-only reception, the firmware console provides the connection.

See the [companion downloads and matching source](../../companion/README.md) for the two F7 builds, firmware selection, installation and checksums.

## Keep a press and inspect it

**Start RX** is for monitoring. **Record** collects complete Princeton captures during a recording interval. Stop recording to see the elapsed time, capture count and latest waveform. Save an individual capture as a RAW SUB file, choose a frame when there are several, or export the session as CSV with frame number, elapsed time, tuned frequency, pulse level and duration. An empty recording gets its own result message.

The latest Flipper capture can be deleted while reception continues. The live card then waits for the next burst. The Signals view retains the capture source where supplied, and the Flipper activity log can be cleared separately.

## Receiver settings

- Set the USB activity scale to Auto, 100, 300 or 1,000 pulses per update. Choose 30, 60 or 90 dB of relative range for the pulse spectrum. These controls change how the data is drawn.
- Set the Bluetooth peak threshold in dBm and choose whether unidentified activity appears in Latest and Signals. A measured LED snapshot can still be kept for inspection if identification fails.
- Choose whether USB should prefer an external CC1101 and use the firmware probe to inspect support. The connected radio depends on the firmware and module. Bluetooth reports the radio selected by the companion.
- About and What’s New explain the two connections, plots and recording results inside the app. The Flipper controls follow the app theme.

## Verification

| Setup | Observed result |
| --- | --- |
| Samsung + Flipper over USB OTG, two Princeton LED remotes | Live reception at 433.920 MHz. The illustrated capture shows a 24-bit format match, 104 pulses and a 36.532 ms duration. |
| Unleashed 095 + KAT Pocket Remote over Bluetooth | Princeton LED reception worked. In a separate replay check, the lamp responded to the tested button. |
| Doctor 006 over USB | Verified internal reception and external CC1101 selection with the module attached. |
| Doctor 006 + KAT Pocket Remote over Bluetooth | Android reported EXT with the module installed and INT after removal and companion restart. The RX timer and live RSSI trace updated on INT. |

Hardware protocol coverage was limited to Princeton LED remotes. All 67 local Android debug unit tests passed. The new device test for deleting the latest burst during reception still needs an instrumentation run.

**Version baseline.** The port now uses [upstream v1.38.3](https://github.com/KaraZajac/KAT-Mobile/tree/v1.38.3), including its Ford V3 Trunk correction. The hardware results and screenshots above come from the v1.38.2-based development build. Hardware testing of the integrated v1.38.3 build is pending.
