<p align="center"><img src="docs/icon.png" width="128" alt="Emberglass icon"></p>

# Emberglass

**Created by [MadeinTaly](https://github.com/MadeinTaly)** · Copyright © 2026 MadeinTaly · [AGPL-3.0](LICENSE)

[![CI](https://github.com/MadeinTaly/emberglass/actions/workflows/ci.yml/badge.svg)](https://github.com/MadeinTaly/emberglass/actions/workflows/ci.yml) [![Release](https://img.shields.io/github/v/release/MadeinTaly/emberglass)](https://github.com/MadeinTaly/emberglass/releases/latest) [![License: AGPL-3.0](https://img.shields.io/github/license/MadeinTaly/emberglass)](LICENSE) [![Downloads](https://img.shields.io/github/downloads/MadeinTaly/emberglass/total)](https://github.com/MadeinTaly/emberglass/releases)

*Memento ardere.*

An Android app for USB-C thermal cameras built on the InfiRay Tiny1-C module (256×192, 25 fps). It reads the camera's full radiometric data, draws it on the GPU, and streams it to any browser on your network, with tools for building diagnostics, electrical inspection and long-term monitoring.

The APK is about 360 KB. It is plain Java and OpenGL ES, plus a few hundred lines of C that read the camera directly through Linux usbfs. There is no vendor SDK, and Google services are not required.

<p align="center">
  <img src="docs/phone-portrait.png" width="34%" alt="Relief view in Building: the corner of a room with its cold edges flooded in pink up to the mold limit">
  <img src="docs/web.png" width="62%" alt="The web page: live radiometric view with the risks in color, readings and controls">
</p>
<p align="center"><img src="docs/phone-landscape.png" width="90%" alt="Landscape: the image with readings and modes on the left, color scale and camera buttons on the right"></p>

*Screenshots: the app on an Android emulator, playing simulated scenes.*

## Supported cameras

| USB ID | Examples | Status |
|---|---|---|
| `0bda:5840` | Tiny1-C modules | Tested: video, temperatures and camera commands |
| `0bda:5830` | InfiRay P2 Pro, Topdon TC001 | Video and temperatures confirmed by a user report ([#1](../../issues/1)); camera commands untested |

Other Tiny1-C based cameras with a `256x384` YUYV stream will probably work too. Reports are welcome (see [CONTRIBUTING.md](CONTRIBUTING.md)). The app needs Android 8.0 or newer and a phone with USB host (OTG) support.

## Features

**Relief**
- One tap turns the flat image into a relief: the warmer, the higher. Drag to turn it, pinch to come closer, tap to measure.
- A sheet of glass marks the threshold: the alarm temperature in Measure, the mold limit in Building, the reference in Electrical. Drag the threshold on the color scale and the glass moves.
- The cut sides of the relief show the color scale. Drawn with the same OpenGL ES as the flat image, no 3D library.

**Image**
- GPU rendering: the 16-bit temperature field goes to the GPU every frame. Bicubic upscaling, palettes, contrast curve and isotherms all run in a shader.
- Detail-enhanced contrast (plateau histogram equalization, as in professional cameras) or linear.
- Eight palettes: iron, rainbow, white hot, black hot, lava, arctic, medical, red hot spots.
- Isotherm alarm: everything above a threshold is painted in the alarm color, and the phone vibrates; with the app in the background it also sends a notification with sound. The color scale is automatic or locked to a fixed range.
- All four phone orientations. Each orientation remembers its own image rotation, set with Rotate 90° under Image. Mirror for a camera that faces you.
- Portrait shows the color scale as a ruler under the image, then the readings. Landscape works like a camera: readings and modes on the left, color scale and buttons on the right. Tap the open mode again to close its panel.

**Measuring**
- Max, min, center and a tap-to-measure spot.
- Hold: freeze the image, then measure, draw areas, change palette or save it in peace. With an alarm set, leaving the app releases it, so the alarm keeps watching.
- Pinch to zoom up to 6x, drag to move; markers and labels keep their size, and taps still measure the right pixel.
- Up to six measurement areas (boxes or points), each with min, max and average.
- Corrections sent to the camera: emissivity (with a materials table), reflected temperature, ambient air (the one set for the building diagnostics) and distance.
- Two ranges: −15…150 °C at high gain, or 50…550 °C at low gain for hot objects. Switching recalibrates the camera for a few seconds.
- Shutter FFC, software flat-field (32 frames of a uniform wall) and temporal denoise (levels 0–3).
- The camera's own start-up calibration is detected and shown as warming up, never as wrong temperatures.

**Building diagnostics**
- The image turns grey, so the only colors on it are the risks. Pixels at or below the dew point are shown in blue (condensation). Pixels where the surface humidity would exceed 80% are shown in pink (mold risk, EN ISO 13788), and over 70% in green (worth watching). The share of the image at risk is shown on screen.
- One ambient air temperature drives the dew point, the electrical reference and the camera correction. Air, humidity and load are set with a ring you drag, or typed: tap the chosen value again.
- Surface humidity at the coldest point, the spot and each area, and the margin over the dew point, also when nothing is at risk.
- Temperature factor fRsi for the coldest point and each area, compared with the minimum the air conditions require.
- A warning when inside and outside differ by less than 10 °C, too little for a reliable survey (EN 13187).

**Electrical inspection**
- ΔT of each area over a reference area or over ambient air.
- Severity in words, after NETA MTS Table 100.18: possible, probable, monitor, major.
- Partial load: enter the load in percent to get the estimated ΔT at full load, which then sets the severity (an estimate, unreliable under 40% load).
- Rate alarm: warns when the maximum rises faster than a set number of degrees per minute.

**Capture**
- The volume keys take a photo too, handy with gloves. After a photo, *Share photo* sends it to another app (Android 10 and newer).
- Photo: a JPEG in the gallery plus a radiometric TIFF in `Documents/Emberglass`. The TIFF holds 32-bit float °C for every pixel, with the settings and measurements as JSON in the file. It opens in ImageJ, MATLAB, Python, QGIS and GDAL.
- Video: MP4 in `Movies/Emberglass`, H.265 when the phone has an encoder for it, otherwise H.264. Optionally saves the radiometric frames too (256×192 uint16 per frame, in the app's `files/radiometric` folder; switch in Settings › Phone). A recording goes on with the screen off.

**Monitoring for hours**
- A CSV sample every N seconds (1 s to 1 h): ISO 8601 local time with UTC offset, max, min, center, spot, every area, the alarm state, the rate of rise, the lowest fRsi, the dew point and events. Logs go to `Android/data/app.emberglass/files/monitor/`.
- Optional time-lapse photos and a trend graph on the phone and the web page.
- A camera whose stream stops or stalls is reopened by itself, and the log says so.
- While monitoring, or with *Keep streaming with the screen off* on, a foreground service keeps the camera, the web server and Wi-Fi running with the screen off and the app closed. Otherwise, leaving the app stops everything. The app asks once to be exempted from battery optimisation (see [Troubleshooting](#troubleshooting)).

## Web interface

Settings › Web on the phone shows its address, for example `http://192.168.1.20:8080` (the next free port up to 8084 when another app holds 8080). The page is in English or Italian, after the browser's language. The page receives the radiometric data over a WebSocket and draws it with WebGL, so hovering over the image shows the temperature of any pixel. The whole interface fits the window, with the viewer always visible.

| Path | What |
|---|---|
| `/` | Live page |
| `/ws` | Radiometric WebSocket: per frame, the status JSON, the palette, the contrast curve and the deflated temperatures |
| `/stream` | MJPEG stream for VLC, Home Assistant or OBS |
| `/snapshot.jpg` | Current frame |
| `/temps` | Status JSON |
| `/raw` | Current frame as 256×192 uint16 little-endian; °C = v / 64 − 273.15 |
| `/history?since=…` | Monitoring samples as JSON, for the trend graph |
| `/log.csv` | The current monitoring log |
| `/cmd?name=…&v=…` | Commands, see below |

Commands and their values:

| `name` | `v` |
|---|---|
| `palette` | `iron`, `rainbow`, `white`, `black`, `lava`, `arctic`, `medical`, `redhot`; none = next palette |
| `denoise` | `0`…`3` |
| `rotate`, `mirror` | none: rotate 90° more for the current orientation, toggle the mirror |
| `spot` | `x,y` on the displayed image |
| `region` | `x,y,w,h` adds an area (a seventh replaces the oldest), `del:<n>` removes area n, `clear` |
| `freeze` | `1`, `0`; none toggles. Holds the image; refused while monitoring |
| `flatfield` | none starts it, `clear` removes it |
| `ffc` | none |
| `gain` | `1` high (−15…150 °C), `0` low (50…550 °C); none toggles |
| `emissivity` | `0.01`…`1` |
| `photo` | none; answers with the saved file names |
| `record` | `start`, `stop`; none toggles |
| `monitor` | `start`, `stop` |
| `set` | `key:value`, any setting, for example `set&v=material:brick` or `set&v=logInterval:30`. Pro: `airC` (ambient air; `ambientC` is the same value), `rh`, `outC`, `buildingOn`, `elecOn`, `elecRef` (`area1`, `ambient`), `load` (`10`…`100`) |

Commands answer `{"ok":true}`, or `{"ok":false,"error":…}` with status 500 when they fail and 403 when they are refused. The server answers GET only. To stop other websites from driving the camera through your browser, `/cmd` is refused when it comes from another origin, or when the page was opened by a public host name without the PIN; scripts such as `curl` work as long as they send no `Origin` header. Temperatures are always in °C, also when the display is in °F.

The server only accepts connections from the local network (private and link-local addresses, and 100.64.0.0/10 as used by Tailscale). A page opened by a public host name, such as a dynamic-DNS or MagicDNS name, needs the PIN.

There is no authentication by default. Set a PIN of up to 8 digits in the settings, or turn off *Allow control from the browser*, on networks you do not fully trust. With a PIN, every URL needs `?pin=…` (for example `http://<phone>:8080/?pin=1234` or `/stream?pin=1234`). The PIN and browser control can only be changed on the phone. After 5 wrong PINs, an address has to wait, doubling up to a minute. The PIN travels in plain HTTP: it keeps casual visitors out, but does not protect against someone who can read your network traffic.

## Install

Download `emberglass.apk` from the [releases](../../releases), or [add it to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/MadeinTaly/emberglass). Then:

1. Open the app and allow the camera permission. Android requires it for any USB camera.
2. Plug in the thermal camera and allow USB access.
3. Wait a few seconds while the module calibrates.

Android offers to open Emberglass whenever a supported camera is plugged in.

## Build

You need the Android SDK (build-tools, platform 35, NDK) and a JDK 17 or newer. Gradle is not used. `build.sh` runs on Linux, macOS and Windows (Git Bash). It finds the SDK through `SDK`, `ANDROID_HOME` or `ANDROID_SDK_ROOT`, then the Android Studio default location, and writes `emberglass.apk`.

```sh
./build.sh          # release build, signed with .signing.env or a local debug key
./build.sh --check  # compile the Java sources only (no NDK needed)
DEV=1 ./build.sh    # development build with the /debug channel (state, log, screenshots); never publish it
test/run.sh         # checks the math, TIFF writer, web protocol, CSV log, native USB reader and translations (plain JDK; Pillow and cc optional)
```

[CI](.github/workflows/ci.yml) runs the tests and builds a debug-signed APK on every push and pull request; the APK is kept as a workflow artifact for 7 days. It is not a release.

With no camera attached, the app plays `Android/data/app.emberglass/files/replay.raw` (raw 256×384 YUYV frames) in a loop, for demos and emulators.

## Troubleshooting

**"Plug in the thermal camera" with the camera plugged in.** The app looks for a USB video device. Check that the phone supports USB host (OTG); some need it switched on in the settings. Unplug and replug the camera, and allow both the camera permission and the USB access prompt: without the camera permission Android refuses to open any USB camera, and the status says so. A message such as `camera has no 256x384 mode` means the camera is not a Tiny1-C type.

**"Warming up..." for a while.** Normal for the first seconds: the module first sends constant frames, then a few seconds of uncorrected data, and the app hides both rather than showing wrong temperatures. Switching the range recalibrates the camera and shows it again, for up to 30 s. If it never ends, replug the camera. `command channel not answering (video still works)` means temperatures display but corrections, range and FFC cannot be sent.

**Monitoring or streaming stops in the background.** Only monitoring and *Keep streaming with the screen off* keep the app running; leaving the app otherwise stops the camera and the web server. Allow the battery optimisation exemption when asked; the app asks again when you turn either on, and *Settings → Battery saver* opens the prompt at any time. On vivo, Xiaomi, Huawei, OPPO and similar phones, also allow background activity or high background power use for Emberglass in the app's system settings, and lock it in the recent apps list if the phone offers it.

**The web page is not reachable.** The phone and the computer must be on the same network, and the address in Settings › Web must be the phone's Wi-Fi address (with mobile data only, or on guest Wi-Fi with client isolation, it will not work). Use `http://`, not `https://`, and the port shown there. Beyond 32 connections at once, or 8 from one computer (streams and tabs), the server answers "too many connections": close unused tabs. Connections from outside the local network are dropped, and a public host name needs the PIN. With a PIN set, add `?pin=…` to the URL; a PIN page answers otherwise. If the page loads but buttons do nothing, *Allow control from the browser* is off on the phone, or the page was opened through a public host name without the PIN: open it by the phone's IP address.

### Home Assistant

The image: add the *MJPEG IP Camera* integration with `http://192.168.1.20:8080/stream` as MJPEG URL and `http://192.168.1.20:8080/snapshot.jpg` as still image URL. The readings, in `configuration.yaml`:

```yaml
rest:
  - resource: http://192.168.1.20:8080/temps
    scan_interval: 10
    sensor:
      - name: Emberglass max
        value_template: "{{ value_json.max }}"
        availability: "{{ value_json.phase == 'live' }}"
        unit_of_measurement: °C
        device_class: temperature
    binary_sensor:
      - name: Emberglass alarm
        value_template: "{{ value_json.alarm }}"
        device_class: heat
```

## Safety

- The app sends only documented, non-persistent setting commands to the camera.
- It never sends flash-write, firmware-update or reset commands.
- Changed settings are lost when the camera is unplugged.

Still, this is unofficial software: use it at your own risk. See the license for the absence of any warranty. Temperatures from an uncalibrated consumer camera are indicative; for decisions that matter, check against a contact thermometer.

InfiRay, P2 Pro and Topdon are trademarks of their respective owners. This project is not affiliated with them.

## Credits

- Interface theme: Arcade, from the Hallmark design system.
- Font: [Archivo](https://github.com/Omnibus-Type/Archivo).
- Camera protocol notes: the community work collected in [HARDWARE.md](HARDWARE.md), in particular P2Pro-Viewer by LeoDJ, and p2-viewer by lbatalha and stanelie.

## License and credit

Copyright © 2026 **MadeinTaly**. Free software under the
[GNU Affero General Public License, version 3](LICENSE).

- You may use, change and sell it.
- If you distribute it, or let people use a modified version over a network, you must give them the
  complete source code under the same license.
- As an additional term (section 7(b)), you must keep the author credit in the app and in this
  repository:

> emberglass by [MadeinTaly](https://github.com/MadeinTaly) · https://github.com/MadeinTaly/emberglass

If you changed something, say so. The full terms and the third-party notices are in [NOTICE](NOTICE).
