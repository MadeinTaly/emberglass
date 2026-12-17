# Changelog

User-visible changes. Versions match the releases on GitHub.

## 0.7.0 (2026-12-17)

### Added
- **Updates from GitHub.** At start the app checks the GitHub releases (at most every 6 hours) and offers a newer version; Android still asks to confirm the install. "Don't ask again" with Update installs future versions without asking; with Not now it turns the check off. Both switches, and beta updates, are in Settings › Updates. Not on F-Droid installs, and left out of builds made with `FDROID=1`.
- **Pro tab.** Ambient air, humidity, outdoor air, load and the electrical reference are set directly in the tab, which also says what is missing (for example, no areas drawn). New figures: surface humidity at the coldest point, the spot and each area, and the margin over the dew point. Surfaces over 70% humidity are shown in green, before the mold limit at 80%.
- **Electrical load.** With the load in percent, the ΔT at full load is estimated and sets the severity.

### Changed
- **One ambient temperature.** The camera correction and the air used for the dew point were two separate settings, so changing the ambient temperature left the dew point where it was. They are now one value (`airC`, with `ambientC` as an alias).
- **Monitoring CSV format.** Timestamps are now ISO 8601 with the UTC offset (`2026-12-12T15:04:05+01:00`; before: `2026-12-12T15:04:05`, local time without offset). The header gains `rate_C_per_min`, `fRsi_min` and `dew_C`, which were already in the data rows: the header and the rows now line up. The event text is quoted per RFC 4180 and the file is UTF-8. Scripts that parse older logs need updating.
- **Photos, videos and snapshots fail with "no image yet"** when no fresh frame arrives (camera unplugged or stalled), instead of silently saving the last picture.
- **The app follows the system language**: Italian is available, English is the default.
- **The web server only accepts the local network**: private and link-local IPv4, link-local and unique-local IPv6, and 100.64.0.0/10 (Tailscale). Other peers, such as a global IPv6 address over mobile data, are disconnected.
- **A page opened by a public host name** (dynamic DNS, Tailscale MagicDNS and similar) needs the PIN; without a PIN set, open it by the phone's IP address.
- Starting a recording while one is running or still saving now reports an error instead of seeming to start. Time-lapse photos are skipped when no fresh frame is available.
- The rate alarm only looks at the last minute, so a pause (warm-up, camera unplugged) no longer skews the rate of rise.
- Video falls back to H.264 when the phone lists an H.265 encoder that then refuses the settings.

### Security
- **`/cmd` is refused from other websites.** Commands are accepted only from the Emberglass page itself, opened by the phone's address (Origin, Host and Sec-Fetch-Site checks against cross-site requests and DNS rebinding). Scripts such as `curl` still work when they send no `Origin` header. Cross-origin WebSockets are refused too.
- **Wrong PINs are throttled.** After 5 wrong PINs from one address (or 20 from all addresses together), the server answers 429 for a doubling wait, up to a minute. A browser that recently gave the right PIN keeps working.
- Browsers without Fetch Metadata: a `/cmd` link followed from another site is refused through its Referer.
- The web server answers GET only (405 otherwise), accepts at most 32 connections at once and 8 per address (503 beyond), drops clients that stall for 10 s, bounds request sizes with timeouts, and validates command names and values.

### Fixed
- A replugged camera no longer has its frames taken by the previous session's reader, and the old picture is never shown after a new camera connects.
- Measurement areas added or removed while frames are processed no longer cause errors.
- Photos taken while turning the phone no longer mix two orientations in the TIFF.
- fRsi is empty instead of infinite when inside and outside are equal; ΔT severity is 0 when no value is available.
- Radiometric TIFF: word-aligned offsets and resolution tags, so strict TIFF readers open it.
- Video: no broken file when recording stops before the first frame.
- Monitoring and background streaming: the foreground service starts and stops correctly in all cases, reconnects an already allowed camera when Android restarts it, finishes a running video and frees the camera when it ends on its own, and reports errors while logging.
- USB: more robust reading (interrupted calls retried, checked buffers, no busy wait while the camera starts).
- Android app: smoother display (the trend graph redraws only on new samples), no leaked dialogs or sound player when the app closes, rendering pauses while the app is hidden, keyboard and display-mode changes no longer restart the screen.
- Web page: clear messages for a missing or wrong PIN and for refused commands.

### Added
- Web page: full screen button, keyboard shortcuts (F full screen, P photo, D draw areas, Esc stops drawing, arrow keys between tabs), better screen-reader support.
- `tools/egtiff.py` (see `tools/README.md`): inspect the radiometric TIFFs from the command line (info, CSV, false-colour PNG, spot temperature), standard library only.
- `build.sh --check` (compiles the Java only, no NDK) and `--help`; the SDK is found automatically on Linux, macOS and Windows.
- CI: tests and an APK build on every push and pull request.
- Italian store listing.
- README: command reference for `/cmd`, Troubleshooting section.
