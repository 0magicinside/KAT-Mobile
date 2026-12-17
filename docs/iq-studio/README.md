# IQ Studio

Open **Archive → Player** on a saved recording. Tap **Studio** for tools and **Quick help**. You can unplug the receiver once the recording has finished.

## Follow a change over time

Suppose a short peak appears during a bench test. Drag the timeline to that point, then step with **−FFT** and **+FFT** (1,024 sample pairs). Pick **A** and **B** or type times in seconds under **Studio → A/B range**. Choose **Loop** and slow playback to 0.1×. The counter shows completed passes.

Add an annotation to the playhead or selection. Use **Note**, **Review** or **Event** to distinguish markers. Tap the title to return, **Loop** to repeat an interval or **Edit** to change or delete it. Saving a clip copies the overlap and shifts its time origin. For example, a marker at 12.4 s appears at 2.4 s in a clip starting at 10 s.

<p align="center">
  <img src="loop.png" alt="A/B loop and time markers" width="248">
  <img src="annotations.png" alt="Point and range annotations" width="248">
  <img src="persistence.png" alt="Persistence and Peak hold" width="248">
</p>

**Persistence** shows how often each level appeared in each frequency bin. Brighter colors indicate more hits. Try 1, 4 or 10 seconds. **Peak hold** draws the highest sampled levels in white. **Freeze** holds the plot while you seek. **Reset** starts a new window. Up to 64 FFTs contribute per window, so short events can fall between samples.

## Compare two observations

Save a **Spectrum** snapshot before and after changing a bench setup. In **Gallery**, tick both images and choose **Compare**. Use **Overlay** and adjust opacity, choose **Split**, or choose **Difference** to subtract B from A in dB. **Swap A/B** reverses the subtraction. Center frequency and sample rate must match. Keep receiver, gain and bandwidth consistent. The plots show relative levels rather than calibrated power.

<p align="center">
  <img src="gallery.png" alt="Snapshot gallery" width="248">
  <img src="overlay.png" alt="Two spectrum traces overlaid" width="248">
  <img src="difference.png" alt="Signed difference between two spectra" width="248">
</p>

Waterfall and persistence snapshots are also available. Search, favorite, rename or zoom an image, return to its original sample, export, share or delete selected copies. External PNG imports are images only and are scaled to at most 2,048 pixels per side. Deleting gallery copies leaves the source recording and exported files intact.

## Review on a larger canvas

<p align="center">
  <img src="landscape.png" alt="Fullscreen in landscape" width="100%">
</p>

Rotate to landscape or choose **Fullscreen**. Pinch to zoom the frequency axis, drag to seek and double tap to reset zoom. Tap to reveal hidden controls. **Lock** blocks gestures until you unlock.

## Share only what you choose

<p align="center">
  <img src="report.png" alt="PDF preview with waterfall, persistence and notes" width="248">
  <img src="help.png" alt="In-player quick help" width="248">
  <img src="settings.png" alt="Playback settings restored after restart" width="248">
</p>

- **Create report** includes the filename, timestamps, recording details and three plots. Add notes, annotations and up to 12 snapshots. Preview each PDF page before saving or sharing. The report contains no raw IQ samples.
- **SigMF ZIP** includes raw IQ. Annotations and comments are opt-in. The importer reads up to 128 time annotations with 80 characters per title and 512 per comment. Frequency bounds and third-party annotation extensions are not retained. Bookmarks stay local.
- **Player settings** remembers speed, timeline zoom, persistence duration and Peak hold by default. Turn remembering off for session-only changes. Confirm **Reset player settings** to restore 1× speed, 1× zoom, 4 seconds, Peak hold off and remembering on. Positions are saved separately for each recording. Playback, loops and Freeze stay stopped when reopening.
