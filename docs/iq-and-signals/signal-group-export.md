# Signal group export — `kat-signal-group-v1`

**Signals → hold a protocol group → Export group** writes one ZIP with every saved entry of that
protocol, for offline timing and gain analysis. It contains two JSON files, both UTF-8. The same
dialog can write a PDF table of the same selection instead (see the end of this page).

Both keep to an explicit list of fields: **no IQ samples, GPS position, decoded data
(serial, button, counter), keys or capture metadata** are written, and the PDF has no waveforms
either. Waveforms and times may still be sensitive.

## `captures.json`

```json
{
  "format": "kat-signal-group-v1",
  "protocol": "Ford V0",
  "captures": [
    {
      "id": "3f2c…",
      "protocol": "Ford V0",
      "time": 1766140800000,
      "lastHeard": 1766141400000,
      "frequency": 433920000,
      "tunedFrequency": 433900000,
      "source": "HackRF",
      "modulation": "AM",
      "rxMode": "AUTO",
      "repeats": 3,
      "offsetHz": 20412.5,
      "rxGain": { "lnaDb": 24, "vgaDb": 20, "amp": false },
      "pulses": [412, -388, 820, -404]
    }
  ]
}
```

One record per saved entry, **newest last-heard first**.

| Field | Meaning |
|---|---|
| `id` | The entry's id in the app (random; links records to the app, nothing else). |
| `time`, `lastHeard` | First and last reception of the entry, Unix milliseconds. |
| `frequency` | The **heard** frequency in Hz: the receiver's tuned frequency plus the measured offset, to the kHz — the frequency `.sub` and `.fob` exports use. |
| `tunedFrequency` | The frequency the receiver was tuned to, Hz. |
| `source` | The receiver: `HackRF`, `RTL-SDR`, a Flipper, an import, or a Dual / Triple RX lane (`HackRF · channel A`). |
| `modulation` | Stored demodulation path, usually `AM` or `FM`. This is not a confidence score or a protocol identification. |
| `rxMode` | Optional SDR receiver or offline analysis setting (`AUTO`, `AM`, `FM`). Absent when unavailable. |
| `repeats` | Receptions merged into the entry. Repeats may share one waveform. |
| `offsetHz` | The measured offset from `tunedFrequency`, Hz. Absent when not measured. |
| `rxGain` | HackRF receive gain of the saved waveform: LNA and VGA in dB, AMP on or off. **Absent when unknown** — older entries and other receivers — which is not the same as zero or AMP off. |
| `pulses` | The waveform as **signed microseconds**, as in `.sub` `RAW_Data`: positive while the signal is high, negative while low. Empty when the entry has no stored waveform. |

## `manifest.json`

```json
{
  "format": "kat-signal-group-v1",
  "protocol": "Ford V0",
  "exported": "2026-12-19T10:20:57.123Z",
  "app": "KAT Mobile 1.61.0",
  "selection": { "mode": "dates", "from": "2026-12-01", "through": "2026-12-19", "by": "last heard", "timeZone": "Europe/Warsaw" },
  "order": "last heard, newest first",
  "entries": 42, "receptions": 117, "withoutPulses": 0,
  "withRxGain": 40, "withoutRxGain": 2,
  "entriesByModulation": { "AM": 40, "FM": 2 },
  "entriesByRxMode": { "AUTO": 38, "unspecified": 4 },
  "units": "Hz, microseconds, Unix milliseconds"
}
```

| Field | Meaning |
|---|---|
| `exported` | When the export was written, ISO-8601 UTC. |
| `app` | The app and version that wrote it. |
| `selection.mode` | `all` — every entry; `selected` — the entries picked by hand; `dates` — entries **last heard** from `from` through `through` inclusive, local days in `timeZone`. |
| `entries`, `receptions` | Records written, and the receptions they stand for (the sum of `repeats`). |
| `withoutPulses` | Records with an empty `pulses` array. |
| `withRxGain`, `withoutRxGain` | How many records carry `rxGain`. |
| `entriesByModulation` | Records per stored path: `AM`, `FM`, and `other` for any other value of `modulation`. |
| `entriesByRxMode` | Records per `rxMode`: `AUTO`, `AM`, `FM`, and `unspecified` for records without one. |

The manifest also repeats, in words, how `frequency` and `pulses` are encoded.

## Reading mixed groups

For example, `rxMode=AUTO` and `modulation=FM` mean the receiver accepted both
paths and this entry came from FM. Switching to manual FM does not relabel the
earlier entry. In Signals, **Legacy** marks older entries without an indexed
path. Open an entry to see its saved modulation.

Dual and Triple share the same HackRF gain across lanes. HOP records the
gain for the tuned frequency, including any per-frequency override. Earlier
entries are not backfilled from current settings.

The manifest maps `entriesByModulation` and `entriesByRxMode` count saved
entries once each, regardless of repeats. Exports written before they were
added (KAT Mobile 1.61.0) have neither map, nor `rxMode`: readers should treat
all three as optional.

Choose **PDF** for a human-readable table with last heard time, frequency,
mode, path, repeat count and available gain. All, selected and local date
filters apply to both formats; a date-filtered PDF names its dates in the
header. A dash means the value was unavailable.
Use ZIP when you need pulses. The separate IQ report reads the original
recording setting from the sidecar when available. Raw samples may contain
multiple modulations.
