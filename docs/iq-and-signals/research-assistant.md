# Research Assistant

Stop recording and open **Archive → Inspect recording** or **Player → Studio → Recording Doctor**. No radio is required. The doctor reads saved samples without changing the source.

## Scan a recording

**Quick scan** checks up to 32 windows of 4,096 complete I/Q pairs spread across the recording. It can miss brief defects. **Deep scan** reads all complete pairs in blocks up to 128 KiB. Both check alignment, finite values, variation and metadata consistency.

Progress counts selected bytes. Remaining time uses measured throughput after a short warm-up. **Cancel** stops the work. **Continue in background** lets you use other screens. Return to Archive to check progress or reopen the result. One inspection runs at a time. The latest result stays in memory until dismissed or replaced. If Android stops the process, run the scan again.

## Read the results

- Each bar shows the largest absolute I or Q component in one window on a fixed −80 to 0 dBFS scale. DC shows the signed mean of each normalized component.
- Full scale counts a pair once if either component reaches a numeric limit, or ±1 for CF32. Converted samples may hide the original ADC limits. A hit alone does not prove analog overload.
- A constant stream may indicate missing input. Clean samples cannot rule out dropped data or truncation at a complete pair boundary.
- The local JSON sidecar and filename supply tuning details. Unknown means missing information. New USB recordings store the receiver and, where available, initial HackRF gain. This cannot reconstruct later changes.

## Create and review a report

Export the inspection as PDF or choose **Create research package**. For a signal summary use **Signals → signal details → Create research report**. The signal report shows reception count, saved pulse timing and the recorded receiver mode and path. High and low percentages describe the time at each level of one waveform, not signal strength. Missing or non-positive durations are excluded. The estimated frequency uses the stored offset from the tuned frequency when available. The report excludes identifiers and raw pulses.

Describe the observed and expected behavior. Check the preview before saving. The local ZIP uses `kat-research-v1`. Extract it and open `report.pdf` first. The optional versions describe the reporting build. This is a report, not an app backup.

Original IQ, annotations and up to 12 latest linked Studio snapshots are opt-in. ZIPs are unencrypted. Names, free text, charts and raw IQ may contain sensitive information. Removing receiver details cannot remove information in a picture. No automatic upload takes place.

**Archive → Research packages** lists local ZIPs. Inspect the contents, export, share, rename or delete a package. Original recordings and external copies are unaffected. **About → Report a bug → Attach research checks** inserts selected diagnostic text into a draft. Review before posting.
