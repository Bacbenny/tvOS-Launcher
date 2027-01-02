#!/bin/bash
# Đóng gói launcher (tên gói com.ts.launcher) vào app cài đặt cho điện thoại.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"

APP_ID=com.ts.launcher bash ../build.sh
rm -rf build && mkdir -p build/assets build/classes build/dex
cp ../build/tvos-home.apk build/assets/launcher.apk
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml -A build/assets -0 apk \
    --min-sdk-version 26 --target-sdk-version 34 --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-1.0}"
javac -encoding UTF-8 --release 11 -classpath "$JAR" -d build/classes src/*.java
"$BT/d8" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
    "$BT/apksigner" sign --ks "$RELEASE_KEYSTORE" --ks-pass env:RELEASE_KEYSTORE_PASS \
        --ks-key-alias "${RELEASE_KEY_ALIAS:-tvos-release}" --out build/tv-installer.apk build/aligned.apk
else
    "$BT/apksigner" sign --ks ../debug.keystore --ks-pass pass:android --key-pass pass:android \
        --out build/tv-installer.apk build/aligned.apk
fi
echo "Built installer/build/tv-installer.apk"
