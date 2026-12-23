#!/usr/bin/env bash
# Builds emberglass.apk without Gradle: NDK clang for the native USB reader, javac + d8, aapt, zipalign, apksigner.
#   SDK=<android sdk> ./build.sh      (default: $ANDROID_HOME, else the Android Studio default for this OS)
#   ./build.sh --check  (or CHECK=1)  only compiles the Java sources (needs a platform + build-tools, no NDK)
#   FDROID=1 ./build.sh               leaves the GitHub updater out of the manifest (F-Droid updates those installs)
set -euo pipefail
cd "$(dirname "$0")"

die() { echo "build.sh: error: $*" >&2; exit 1; }

CHECK=${CHECK:-0}
for arg in "$@"; do
    case $arg in
        --check) CHECK=1 ;;
        -h|--help) sed -n '2,5p' "$0"; exit 0 ;;
        *) die "unknown argument: $arg (try --help)" ;;
    esac
done

case "$(uname -s)" in
    Linux*)               OS=linux;   DEFAULT_SDK=$HOME/Android/Sdk ;;
    Darwin*)              OS=darwin;  DEFAULT_SDK=$HOME/Library/Android/sdk ;;
    MINGW*|MSYS*|CYGWIN*) OS=windows; DEFAULT_SDK=${LOCALAPPDATA:-}/Android/Sdk ;;
    *)                    OS=unknown; DEFAULT_SDK=$HOME/Android/Sdk ;;
esac
SDK=${SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$DEFAULT_SDK}}}
[ -d "$SDK" ] || die "Android SDK not found at '$SDK'. Set SDK=<path> or ANDROID_HOME (needs platforms;android-35, build-tools, ndk)."
SDK=$(cd "$SDK" && pwd)

# newest entry (by version sort) of a glob, or empty
newest() { local d; for d in "$@"; do if [ -e "$d" ]; then printf '%s\n' "$d"; fi; done | sort -V | tail -1; }

BT=$(newest "$SDK"/build-tools/*)
[ -n "$BT" ] || die "no build-tools in '$SDK/build-tools'. Install with: sdkmanager \"build-tools;35.0.0\""
ANDROID_JAR=${ANDROID_JAR:-$SDK/platforms/android-35/android.jar}
[ -f "$ANDROID_JAR" ] || ANDROID_JAR=$(newest "$SDK"/platforms/android-*/android.jar)
[ -n "$ANDROID_JAR" ] || die "no android.jar in '$SDK/platforms'. Install with: sdkmanager \"platforms;android-35\""

# Windows JDK/tools need native paths
win() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
exe() {
    if [ -x "$BT/$1" ]; then echo "$BT/$1"
    elif [ -f "$BT/$1.exe" ]; then echo "$BT/$1.exe"
    else die "'$1' not found in '$BT'"; fi
}
AAPT=$(exe aapt)
OUT=build

if [ "$CHECK" != 1 ]; then
    NDK=$(newest "$SDK"/ndk/*)
    [ -n "$NDK" ] || die "no NDK in '$SDK/ndk'. Install with: sdkmanager \"ndk;27.2.12479018\" (or use --check to compile Java only)"
    PREBUILT="$NDK/toolchains/llvm/prebuilt"
    case $OS in
        linux|darwin|windows) HOST=$OS-x86_64 ;;  # macOS NDKs ship universal binaries under darwin-x86_64
        *) HOST= ;;
    esac
    [ -n "$HOST" ] && [ -d "$PREBUILT/$HOST" ] || HOST=$(newest "$PREBUILT"/*)
    [ -n "$HOST" ] || die "no LLVM toolchain under '$PREBUILT' (broken NDK install?)"
    HOST=${HOST##*/}
    CLANG="$PREBUILT/$HOST/bin/clang"
    [ -x "$CLANG" ] || CLANG="$CLANG.exe"
    [ -f "$CLANG" ] || die "clang not found in '$PREBUILT/$HOST/bin'"
    command -v java >/dev/null || die "java not found on PATH (JDK 17+ needed)"
fi
command -v javac >/dev/null || die "javac not found on PATH (JDK 17+ needed)"

rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/gen"

MANIFEST=app/AndroidManifest.xml
if [ "${FDROID:-0}" = 1 ]; then
    MANIFEST="$OUT/AndroidManifest.xml"
    sed -e '/Update from the GitHub releases/d' -e '/REQUEST_INSTALL_PACKAGES/d' -e '/Updater\$Done/d' app/AndroidManifest.xml > "$MANIFEST"
    echo "F-Droid build: updater excluded"
fi

# R.java for the app's own resources (icons)
"$AAPT" package -f -m -J "$OUT/gen" -M "$MANIFEST" -S app/res -I "$(win "$ANDROID_JAR")"

# collect sources without word splitting (bash 3.2 on macOS has no mapfile)
SOURCES=()
while IFS= read -r -d '' f; do SOURCES+=("$f"); done < <(find app/src "$OUT/gen" -name '*.java' -print0)
# --release 8 is deprecated on newer JDKs (still supported through JDK 21+); -Xlint:-options hides that warning
javac --release 8 -nowarn -Xlint:-options -encoding UTF-8 -classpath "$(win "$ANDROID_JAR")" \
    -d "$OUT/classes" "${SOURCES[@]}"
if [ "$CHECK" = 1 ]; then
    echo "check ok: ${#SOURCES[@]} Java sources compiled against ${ANDROID_JAR#"$SDK"/}"
    exit 0
fi

# native USB/UVC reader (16 KB page alignment for Android 15+)
LIBS=()
for abi in "arm64-v8a aarch64-linux-android26" "armeabi-v7a armv7a-linux-androideabi26" "x86_64 x86_64-linux-android26" "x86 i686-linux-android26"; do
    read -r dir target <<<"$abi"
    mkdir -p "$OUT/apk/lib/$dir"
    LIBS+=("lib/$dir/libuvcraw.so")
    "$CLANG" --target="$target" -O2 -fPIC -shared -Wall -Wl,-z,max-page-size=16384 \
        -o "$OUT/apk/lib/$dir/libuvcraw.so" app/jni/uvcraw.c
done

CLASSES=()
while IFS= read -r -d '' f; do CLASSES+=("$f"); done < <(find "$OUT/classes" -name '*.class' -print0)
java -cp "$(win "$BT/lib/d8.jar")" com.android.tools.r8.D8 --min-api 26 --lib "$(win "$ANDROID_JAR")" \
    --output "$OUT/apk" "${CLASSES[@]}"

"$AAPT" package -f -M "$MANIFEST" -S app/res -A app/assets -I "$(win "$ANDROID_JAR")" -F "$OUT/unsigned.apk"
(cd "$OUT/apk" && "$AAPT" add ../unsigned.apk classes.dex "${LIBS[@]}" >/dev/null)
# DEV=1: development build with the /debug channel (never publish it)
if [ "${DEV:-0}" = 1 ]; then
    mkdir -p "$OUT/apk/assets" && echo 1 > "$OUT/apk/assets/debug.on"
    (cd "$OUT/apk" && "$AAPT" add ../unsigned.apk assets/debug.on >/dev/null)
    echo "DEV build: /debug channel enabled"
fi
"$(exe zipalign)" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

# Signing: the shared release keystore (private homelab repo, ANDROID_KEYSTORE_B64 in .env), described by
# .signing.env (KEYSTORE, KEYSTORE_PASS, KEY_ALIAS; git-ignored). Without it, a local debug key is created.
# shellcheck source=/dev/null
if [ -f .signing.env ]; then . ./.signing.env; fi
KEYSTORE=${KEYSTORE:-debug.keystore}
KEYSTORE_PASS=${KEYSTORE_PASS:-android}
KEY_ALIAS=${KEY_ALIAS:-debug}
[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Debug" >/dev/null 2>&1 \
    || die "keytool could not create '$KEYSTORE'"
java -jar "$(win "$BT/lib/apksigner.jar")" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEYSTORE_PASS" --key-pass "pass:$KEYSTORE_PASS" --out emberglass.apk "$OUT/aligned.apk"
echo "built emberglass.apk"
