# KAT Vault • Android QA

The feature is off by default. Open Settings → Security & Privacy to choose a 4, 6 or 8 digit PIN. The optional recovery code is shown once. Store it offline. It cannot recover data after uninstalling, clearing app data or losing the Android Keystore key. Using it removes the PIN and invalidates the code. Set a new PIN after recovery.

## Behaviour

The toolbar lock and auto-lock dismiss the app UI, request a stop for active reception and recording, and wait for the recording to close before sealing files. Alerts can be redacted. Opening other apps may trigger auto-lock. The app's own file picker does not count as leaving: the vault stays open behind it for five minutes, or for the grace period if that is longer, also with **Now**. Screen off overrides both by default. If the vault did lock behind the picker, nothing is imported or exported, the empty file the picker made is removed, and the app says so after the unlock. A fresh process always requires authentication when enabled.

Wrong attempts delay further attempts for 30 seconds at 3, five minutes at 5 and 30 minutes at 10. The app does not wipe user files. Rate limits use elapsed time within a boot and persist a wall clock deadline across restarts. They are app-level controls and can be defeated on a compromised device.

## Data boundary

A random 256-bit key protects the closed SQLite database and sidecars, session file, app recordings and selected preferences (command labels, settings profiles, saved network profiles, Flipper connections, analysis results and report preferences). PBKDF2-HMAC-SHA256 with a random salt and 600,000 iterations derives the PIN wrapping key. The recovery credential has a separate wrap. Android Keystore adds a device-local outer wrap. No fingerprint or network check.

Each file uses AES-GCM in 256 KiB chunks with per-file random nonce material and authenticated file identity, offset and size. A round-trip digest is checked before removing the original. This is file sealing on lock, not always-on full-device encryption. File names, sizes, app appearance, logs outside the app, caches, native storage, exports and previously shared copies are outside this scope. Files are usable in their normal locations while unlocked. Large recordings can take time and need free space for a second copy of the largest file. The process can be killed before sealing completes. A failed or interrupted operation may leave unsealed files. Do not downgrade while a PIN is enabled. Unlock and disable the vault before switching builds. Keep separate backups of irreplaceable files.

## Testing

The instrumented vault tests require a disposable cookiePreview QA installation. Never run them against a personal or production install. Run fullCycle, then beforeRestart and afterRestart in separate instrumentation processes with restart=yes, stopping the QA package between the restart cases. The recording test uses synthetic bytes, simulates recorder shutdown and does not require radio hardware.
