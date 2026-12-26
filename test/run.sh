#!/usr/bin/env bash
# Plain-JDK checks of the code without Android dependencies, the native reader and the translations.
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
javac -d "$out" app/src/app/emberglass/Pro.java app/src/app/emberglass/Tiff.java app/src/app/emberglass/Fmt.java test/ProCheck.java test/TiffCheck.java
java -cp "$out" app.emberglass.ProCheck "$out/check.tif"
# independent reader: Pillow must see a 6x4 float image with the same values and the JSON description
if python -c "import PIL" 2>/dev/null; then
  python - "$out/check.tif" <<'PY'
import sys
from PIL import Image
im = Image.open(sys.argv[1])
assert im.mode == "F" and im.size == (6, 4), (im.mode, im.size)
assert abs(im.getpixel((0, 0)) - 20.5) < 1e-6 and abs(im.getpixel((5, 3)) - (20.5 + 23 * 0.25)) < 1e-6
assert im.tag_v2[270] == '{"unit":"C"}', im.tag_v2[270]
print("TIFF read back ok")
PY
fi
# web server protocol helpers (Http.java): request parsing, query decoding, WebSocket framing, origin checks
javac -d "$out" app/src/app/emberglass/Http.java test/HttpCheck.java
java -cp "$out" app.emberglass.HttpCheck
if command -v python3 >/dev/null 2>&1; then python3 tools/egtiff.py info "$out/check.tif" > "$out/info.txt"; grep -q '^size: *6 x 4$' "$out/info.txt"; grep -q '"unit": "C"' "$out/info.txt"; python3 tools/egtiff.py spot "$out/check.tif" 5 3 | grep -qx '26.25 C'; echo "egtiff ok"; else echo "egtiff skipped (no python3)"; fi
# monitoring log helpers (MonitorCsv.java): CSV quoting, header/row column match, ISO 8601 times with offset
javac -d "$out" app/src/app/emberglass/MonitorCsv.java test/MonitorCsvCheck.java
java -cp "$out" app.emberglass.MonitorCsvCheck
# updater release order (Semver.java): 1.10 after 1.9, a release after its betas
javac -d "$out" app/src/app/emberglass/Semver.java test/SemverCheck.java
java -cp "$out" app.emberglass.SemverCheck
# relief view geometry (Relief.java): flat it is the letterboxed image, tilted it stays in view
javac -d "$out" app/src/app/emberglass/Relief.java test/ReliefCheck.java
java -cp "$out" app.emberglass.ReliefCheck
# native USB reader (uvcraw.c) against a fake usbfs: whole frames, stop() while streaming, unplugging
jni=$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p')/include
if command -v cc >/dev/null 2>&1 && [ -f "$jni/linux/jni_md.h" ]; then
  cc -g -O1 -Wall -I"$jni" -I"$jni/linux" -o "$out/uvcraw" test/uvcraw_check.c -lpthread
  timeout 60 "$out/uvcraw"
else echo "uvcraw skipped (needs Linux, cc and a JDK)"; fi
if command -v python3 >/dev/null 2>&1; then python3 test/translations.py; else echo "translations skipped (no python3)"; fi
