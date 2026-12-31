#!/bin/sh
# Builds gt6-eau-radio.apk with Debian/Ubuntu packages only:
#   apt install aapt apksigner zipalign dalvik-exchange libandroid-23-java default-jdk-headless
set -e
cd "$(dirname "$0")"
JAR=/usr/lib/android-sdk/platforms/android-23/android.jar
rm -rf build && mkdir -p build/gen build/classes
aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -A assets -I "$JAR" \
  --min-sdk-version 26 --target-sdk-version 29 -F build/raw.apk
javac -nowarn -source 8 -target 8 -bootclasspath "$JAR" -encoding UTF-8 -d build/classes \
  $(find src build/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=26 --output=build/classes.dex build/classes
(cd build && aapt add raw.apk classes.dex >/dev/null)
zipalign -f 4 build/raw.apk build/aligned.apk

# A release needs the real key: KEYSTORE (path) and KEYSTORE_PASSWORD, plus KEY_ALIAS if it isn't "h6radio".
# Without them the APK gets a throwaway test key, and Android won't install it over a release.
if [ -n "$KEYSTORE" ]; then
  : "${KEYSTORE_PASSWORD:?KEYSTORE is set but KEYSTORE_PASSWORD is not}"
else
  echo "No KEYSTORE set: signing with a throwaway test key." >&2
  KEYSTORE=test-key.p12
  KEYSTORE_PASSWORD=testing
  KEY_ALIAS=h6radio
  [ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -storepass "$KEYSTORE_PASSWORD" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=GT6-EAU Radio test"
fi
export KEYSTORE_PASSWORD
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASSWORD --ks-key-alias "${KEY_ALIAS:-h6radio}" \
  --out gt6-eau-radio.apk build/aligned.apk
apksigner verify --min-sdk-version 26 gt6-eau-radio.apk
echo "Built gt6-eau-radio.apk"
