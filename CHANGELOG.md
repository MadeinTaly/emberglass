# Changelog

User-visible changes. Versions match the releases on GitHub.

## 1.0.0 (2026-12-30)

The new interface leaves beta. No changes since 0.9.0-beta.1: coming from 0.8.0, see the list below.

## 0.9.0-beta.1 (2026-12-26)

A new interface. Beta: tried on an emulator with simulated scenes, not yet with a real camera.

### Added
- **Relief view.** The image as a relief, the warmer the higher; drag to turn it, pinch to come closer, tap to measure. A sheet of glass marks the threshold: the alarm in Measure, the mold limit in Building, the reference in Electrical, with the rise drawn as a dimension.
- **The color scale is a ruler** under the image (beside it in landscape), with the readings marked on it. In relief, drag its handle to set the alarm threshold.
- **A ring to set values**: air, humidity and load turn like a lens ring, with a click at each step. Tap the chosen value again to type it.
- **Building and Electrical open with a verdict** in words, then the figures behind it.
- The palettes are shown on the image being framed.
- The trend shows the alarm threshold and the time of day; touch it to read a moment.
- A screen for connecting the camera, with help when it is not recognised.

### Changed
- New look in greys on the phone and the web page: color is left to temperatures and risks. New typeface, Archivo.
- The Pro tab is now two modes, Building and Electrical; one is on at a time from the phone. The Info tab moved to the settings.
- In Building the image is grey, also in photos, videos and on the web page, and the risk colors let the surface show through.
- Settings are pages by topic, each with its present value. Outdoor air, humidity and load are set in their modes.
- Rotate, Mirror, range, contrast and the shutter calibration are under Image, with noise reduction, before only on the web page.
- Markers are rings with an arrow up for the hottest point and down for the coldest.
- Readings use the decimal comma where the phone does.

## 0.8.0 (2026-12-23)

### Added
- **Hold.** Freezes the image on the phone and the web page (key H, command `freeze`): measure, draw areas, change palette or save it. Not while monitoring.
- **Zoom.** Pinch up to 6x on the phone, drag to move, tap the zoom chip to go back.
- **Alarm notification.** With the screen off or another app in front, the alarm sends a notification with sound, at most every 30 s. It works with the app closed too, while monitoring or streaming.
- **Volume keys take a photo**, and *Share photo* appears for a few seconds after it (Android 10 and newer).
- **The web page speaks Italian** when the browser does, and shows the color scale.
- The center temperature is among the large readings, in place of the fps (still in the Info tab).
- Setting to save the radiometric frames with each video; before, only through `/cmd`.
- Runs on x86 and x86_64 devices, and installs on tablets, TV boxes and Chromebooks without a built-in camera or touch screen.
- README: Home Assistant example.

### Changed
- Rotate 90° moved from the main buttons to the Measure tab, next to Mirror; Hold took its place.
- A video recording runs in a foreground service, so it survives the screen going off.
- When port 8080 is taken by another app, the web server uses the next free one up to 8084.
- The logging interval can be changed during a monitoring session.
- Overlay texts, notices and main status messages follow the system language.
- The alarm clears half a degree under the threshold, so noise no longer triggers it over and over.

### Fixed
- **Flat-field no longer shifts the temperatures.** Since 0.6.0, after a flat-field every reading was wrong by about 31 times the mean temperature of the wall (some 620 °C at 20 °C) until it was cleared or the app restarted. Logs and photo readings taken in that state are wrong; the raw temperatures in the TIFF are not.
- The camera reconnects by itself when its stream stops with an error, stalls for about 14 s, or fails to open at first. Before, the last picture stayed on screen as if live.
- Unplugging another USB device (mouse, hub, card reader) no longer closes the camera.
- `/snapshot.jpg` answers 503 instead of an old picture when the camera is stalled or gone.
- The trend in the browser no longer collects copies of the last sample and event at every refresh, which slowed the page down over days.
- MJPEG clients that leave while no camera is connected no longer keep their connection slot, which ended in "too many connections".
- The alarm no longer stays on after the camera is unplugged, and a rate alarm no longer reads "above" the threshold.
- The address shown is the Wi-Fi, hotspot or Ethernet one, not the mobile network's.
- A wrong PIN in the settings says so, and closing the settings with Back keeps a new valid one.
- A phone whose GPU refuses the shader falls back to the CPU view instead of crashing.
- Readings and buttons stay clear of the camera hole in landscape; button labels shrink instead of being cut on small screens or with large fonts.
- The web page has its colors and image size back on browsers older than 2023.
- Markers are in the right place in very small windows (split screen).
- The USB reader can no longer hang when the stream is stopped while a transfer is being resubmitted.

### Performance
- Opening the camera no longer blocks the screen, which could freeze for seconds with a camera that does not answer.
- The web page takes its status from the live stream instead of asking for it 2.5 times a second on new connections.
- MJPEG, photos and video: one image allocated per frame instead of three.
- Long trends (up to 20000 samples) are drawn per pixel column, on the phone and in the browser, keeping every peak; the history request formats its numbers much faster.
- Typing a correction sends it to the camera once, not at every digit.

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
