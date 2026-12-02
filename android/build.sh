#!/bin/sh
# Builds build/DigiPi.apk with the Android SDK command-line tools; no Gradle, no libraries.
#   needs: JDK 17, an SDK with platforms;android-35 and build-tools
set -eu
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
BT=${BUILD_TOOLS:-$SDK/build-tools/35.0.0}
JAR=$SDK/platforms/android-35/android.jar
[ -d /opt/homebrew/opt/openjdk@17 ] && export JAVA_HOME=/opt/homebrew/opt/openjdk@17
[ -n "${JAVA_HOME:-}" ] && PATH="$JAVA_HOME/bin:$PATH"
KEY=${KEYSTORE:-$HOME/.android/debug.keystore}

rm -rf build && mkdir -p build/gen build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/app.apk -I "$JAR" --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 30 --target-sdk-version 35 --version-code 1 --version-name 1.0 build/res.zip
javac -nowarn --release 17 -classpath "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --release --min-api 30 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../app.apk classes.dex)
"$BT/zipalign" -f 4 build/app.apk build/aligned.apk
if [ ! -f "$KEY" ]; then
  mkdir -p "$(dirname "$KEY")"
  keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android --out build/DigiPi.apk build/aligned.apk
"$BT/apksigner" verify build/DigiPi.apk
echo "built $(pwd)/build/DigiPi.apk"
