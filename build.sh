#!/usr/bin/env bash
# Build Wear HID Enabler (LSPosed module APK) without Gradle.
# Requirements: JDK 17+, Android SDK build-tools + platform (API 35/36), keytool.
set -e
PROJ="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJ"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
if [ -d "$SDK/build-tools/36.0.0" ]; then
  BT="$SDK/build-tools/36.0.0"
else
  BT="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)"
fi
AJ="$(ls -d "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
if [ -z "$BT" ] || [ ! -f "$BT/aapt2" ] && [ ! -f "$BT/aapt2.exe" ]; then
  echo "build-tools not found under $SDK"; exit 1
fi
[ -n "$AJ" ] || { echo "android.jar not found under $SDK/platforms"; exit 1; }

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) AAPT2="$BT/aapt2.exe"; D8="$BT/d8.bat"; ZIPALIGN="$BT/zipalign.exe"; APKSIGNER="$BT/apksigner.bat" ;;
  *) AAPT2="$BT/aapt2"; D8="$BT/d8"; ZIPALIGN="$BT/zipalign"; APKSIGNER="$BT/apksigner" ;;
esac

rm -rf build
mkdir -p build/classes build/dex

echo "[1/5] aapt2 link"
"$AAPT2" link -o build/base.apk -I "$AJ" --manifest AndroidManifest.xml -A assets \
  --min-sdk-version 26 --target-sdk-version 35

echo "[2/5] javac"
find src stubs -name "*.java" > build/sources.txt
javac -source 8 -target 8 -encoding UTF-8 -classpath "$AJ" -d build/classes @build/sources.txt
# de.robv.android.xposed.* comes from the Xposed framework at runtime; never package the stubs.
rm -rf build/classes/de

echo "[3/5] d8"
find build/classes -name "*.class" > build/classes.txt
"$D8" --lib "$AJ" --min-api 26 --output build/dex @build/classes.txt

echo "[4/5] package"
python3 - "$PROJ/build/base.apk" "$PROJ/build/dex/classes.dex" "$PROJ/build/unsigned.apk" <<'PY'
import sys, zipfile
base, dex, out = sys.argv[1:4]
with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, 'w') as zout:
    for info in zin.infolist():
        data = zin.read(info.filename)
        ct = zipfile.ZIP_STORED if info.filename == 'resources.arsc' else zipfile.ZIP_DEFLATED
        zout.writestr(info.filename, data, compress_type=ct)
    zout.write(dex, 'classes.dex')
print('packaged', out)
PY

echo "[5/5] zipalign + sign"
"$ZIPALIGN" -f -p 4 build/unsigned.apk build/aligned.apk
mkdir -p keys
if [ ! -f keys/wearhid.jks ]; then
  keytool -genkeypair -keystore keys/wearhid.jks -storepass android -keypass android \
    -alias wearhid -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=WearHID, O=TENG, C=CN"
fi
"$APKSIGNER" sign --ks keys/wearhid.jks --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias wearhid --out build/WearHID-Enabler.apk build/aligned.apk
"$APKSIGNER" verify --verbose build/WearHID-Enabler.apk | head -4
ls -la build/WearHID-Enabler.apk
