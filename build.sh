#!/usr/bin/env bash
# Build the UsagePlus LSPosed module APK without Gradle.
set -euo pipefail
cd "$(dirname "$0")"

BT=/opt/android-sdk/build-tools-35
SDK=/opt/android-sdk/platforms/android-36/android.jar
# The SDK binaries are x86_64; this container is arm64 and the default binfmt qemu
# crashes on some instructions, so invoke them explicitly with a modern CPU model.
export QEMU_CPU=max
AAPT2="qemu-x86_64-static $BT/aapt2"
ZIPALIGN="qemu-x86_64-static $BT/zipalign"
OUT=build
DIST=dist
APP=app/src/main
VERSION_NAME=1.2.0
VERSION_CODE=3

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/stub" "$OUT/classes" "$OUT/dex" "$DIST"

echo "[1/6] aapt2 compile"
$AAPT2 compile --dir "$APP/res" -o "$OUT/res.zip"

echo "[2/6] aapt2 link"
$AAPT2 link -o "$OUT/base.apk" -I "$SDK" \
  --manifest "$APP/AndroidManifest.xml" -R "$OUT/res.zip" \
  --java "$OUT/gen" --min-sdk-version 29 --target-sdk-version 36 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -A "$APP/assets" --auto-add-overlay

echo "[3/6] javac (stubs + app)"
javac -encoding UTF-8 -source 11 -target 11 -nowarn -cp "$SDK" -d "$OUT/stub" $(find stubs -name '*.java')
find "$APP/java" "$OUT/gen" -name '*.java' > "$OUT/srcs.txt"
javac -encoding UTF-8 -source 11 -target 11 -nowarn -cp "$SDK:$OUT/stub" \
  -d "$OUT/classes" @"$OUT/srcs.txt"

echo "[4/6] d8"
"$BT/d8" --min-api 29 --lib "$SDK" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q -u ../base.apk classes.dex)

echo "[5/6] zipalign"
$ZIPALIGN -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[6/6] sign"
if [ ! -f keystore.jks ]; then
  keytool -genkeypair -keystore keystore.jks -storepass android -keypass android \
    -alias usageplus -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=UsagePlus, OU=DSH, O=DSH, L=Beijing, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks keystore.jks --ks-pass pass:android --key-pass pass:android \
  --min-sdk-version 29 --out "$DIST/UsagePlus-$VERSION_NAME.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$DIST/UsagePlus-$VERSION_NAME.apk" | head -5

ls -lh "$DIST/UsagePlus-$VERSION_NAME.apk"
echo "OK"
