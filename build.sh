#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
: "${sdk:?Set ANDROID_HOME to the Android SDK path}"
tools="${BUILD_TOOLS_DIR:-$sdk/build-tools/35.0.0}"
platform="$sdk/platforms/android-35/android.jar"
java_bin=""
if [[ -n "${JAVA_HOME:-}" ]]; then java_bin="$JAVA_HOME/bin/"; fi

./deps.sh
mkdir -p build
work="$(mktemp -d "$PWD/build/apk.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/gen" "$work/classes" "$work/dex"
"$tools/aapt2" compile --dir app/res -o "$work/res.zip"
"$tools/aapt2" link -I "$platform" --manifest app/AndroidManifest.xml --java "$work/gen" \
  -A app/assets -o "$work/resources.apk" "$work/res.zip"
mapfile -d '' sources < <(find app/src "$work/gen" -name '*.java' -print0)
"${java_bin}javac" -encoding UTF-8 -source 8 -target 8 -classpath "$platform:.dependencies/xray.jar" \
  -d "$work/classes" "${sources[@]}"
"${java_bin}jar" --create --file "$work/app.jar" -C "$work/classes" .
"$tools/d8" --min-api 26 --lib "$platform" --output "$work/dex" "$work/app.jar" .dependencies/xray.jar

python3 - "$work" <<'PY'
from pathlib import Path
import shutil
import sys
import zipfile

work = Path(sys.argv[1])
shutil.copyfile(work / 'resources.apk', work / 'unsigned.apk')
with zipfile.ZipFile(work / 'unsigned.apk', 'a', compression=zipfile.ZIP_DEFLATED) as apk:
    for dex in sorted((work / 'dex').glob('classes*.dex')):
        apk.write(dex, dex.name)
    for library in sorted(Path('.dependencies/arm64-v8a').glob('*.so')):
        apk.write(library, f'lib/arm64-v8a/{library.name}')
PY
"$tools/zipalign" -P 16 -f 4 "$work/unsigned.apk" "$work/aligned.apk"
key=build/kurdvpn-debug.keystore
if [[ ! -f "$key" ]]; then
  "${java_bin}keytool" -genkeypair -keystore "$key" -storepass android -keypass android \
    -alias kurdvpn -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=KurdVPN Development'
fi
"$tools/apksigner" sign --ks "$key" --ks-key-alias kurdvpn --ks-pass pass:android --key-pass pass:android \
  --out "$work/KurdVPN-Android-arm64.apk" "$work/aligned.apk"
"$tools/apksigner" verify --verbose "$work/KurdVPN-Android-arm64.apk"
mv "$work/KurdVPN-Android-arm64.apk" build/KurdVPN-Android-arm64.apk
printf 'APK: %s\n' "$PWD/build/KurdVPN-Android-arm64.apk"
