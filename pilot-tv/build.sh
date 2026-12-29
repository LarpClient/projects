#!/bin/sh
# Buduje build/pilot-tv.apk. Ubuntu: apt install aapt apksigner zipalign dalvik-exchange android-sdk-platform-23 openjdk-21-jdk
set -eu
cd "$(dirname "$0")"
JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
KEYSTORE=${KEYSTORE:-$HOME/.pilot-tv.keystore}
rm -rf build && mkdir -p build/gen build/classes
aapt package -f -m -M AndroidManifest.xml -S res -I "$JAR" -J build/gen -F build/unaligned.apk
mkdir -p build/stubs
javac -nowarn -source 8 -target 8 -bootclasspath "$JAR" -d build/stubs stubs/android/service/quicksettings/*.java
javac -nowarn -source 8 -target 8 -bootclasspath "$JAR" -encoding utf-8 -classpath build/stubs -d build/classes \
    build/gen/pl/larp/pilottv/R.java src/pl/larp/pilottv/*.java
dalvik-exchange --dex --min-sdk-version=26 --output=build/classes.dex build/classes
(cd build && aapt add unaligned.apk classes.dex >/dev/null)
zipalign -f 4 build/unaligned.apk build/aligned.apk
[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias pilot -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Pilot TV"
apksigner sign --ks "$KEYSTORE" --ks-pass pass:android --out build/pilot-tv.apk build/aligned.apk
apksigner verify build/pilot-tv.apk
echo "OK: build/pilot-tv.apk"
