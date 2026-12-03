#!/bin/sh
# Builds the APK with the Android SDK command line tools (no Gradle).
# Needs: ANDROID_HOME, a JDK (17 or newer), zip, platform 34, build-tools 35.0.0.
# Signs the APK with your own key if KEYSTORE, KEYSTORE_PASSWORD and KEY_ALIAS
# are set, otherwise with the debug.keystore in this folder (debug signing).
set -eu
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK folder}"
TOOLS="$ANDROID_HOME/build-tools/35.0.0"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"

rm -rf build out
mkdir -p build/classes out

"$TOOLS/aapt2" compile --dir res -o build/res.zip
"$TOOLS/aapt2" link -I "$JAR" --manifest AndroidManifest.xml \
    --min-sdk-version 21 --target-sdk-version 34 \
    --version-code "${VERSION_CODE:-1}" --version-name "1.0.${VERSION_CODE:-1}" \
    -o build/unaligned.apk build/res.zip

javac -Xlint:-options -encoding UTF-8 -source 8 -target 8 -bootclasspath "$JAR" \
    -d build/classes src/local/uploadbrowser/*.java
find build/classes -name '*.class' -print0 |
    xargs -0 "$TOOLS/d8" --release --min-api 21 --lib "$JAR" --output build

(cd build && zip -q unaligned.apk classes.dex)
"$TOOLS/zipalign" -f -p 4 build/unaligned.apk build/aligned.apk

if [ -z "${KEYSTORE:-}" ]; then
    # No key supplied: debug-sign with the keystore kept in the repo, so every
    # build has the same signature and can be installed over the last one.
    KEYSTORE="$PWD/debug.keystore"
    KEYSTORE_PASSWORD=android
    KEY_ALIAS=androiddebugkey
    KEY_PASSWORD=android
    KIND="debug-signed"
else
    KIND="signed"
fi
: "${KEYSTORE_PASSWORD:?Set KEYSTORE_PASSWORD}"
: "${KEY_ALIAS:?Set KEY_ALIAS}"
# The key password defaults to the keystore password, as keytool does.
export KEYSTORE_PASSWORD KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"
"$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
    --v4-signing-enabled false --out out/UploadBrowser.apk build/aligned.apk
"$TOOLS/apksigner" verify --print-certs out/UploadBrowser.apk
echo "Built out/UploadBrowser.apk ($KIND)"
