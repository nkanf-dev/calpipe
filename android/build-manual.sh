#!/bin/bash
# Manual debug build without Gradle (daemon loopback unavailable in the
# build sandbox). Gradle files remain for normal environments.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME=$(echo ~/.local/lib/jdk-17*)
export PATH=$JAVA_HOME/bin:$PATH
SDK=~/.local/lib/android-sdk
BT=$SDK/build-tools/34.0.0
AJAR=$SDK/platforms/android-34/android.jar
OUT=app/build/manual
rm -rf $OUT && mkdir -p $OUT/classes $OUT/dex
# Resources (adaptive icon): compile res/ then link with the manifest.
$BT/aapt2 compile --dir app/src/main/res -o $OUT/res.zip
$BT/aapt2 link -o $OUT/base.apk -I $AJAR --manifest app/src/main/AndroidManifest.xml $OUT/res.zip \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 10 --version-name 2.3-daemon
# Shizuku API 13.1.5 classes.jar vendored in libs/ (official Maven Central
# aars: api/aidl/shared/provider, MIT). Manual chain has no dependency
# resolution, so jars go on both javac classpath and d8 input.
LIBS=$(ls libs/*.jar | tr '\n' ':' | sed 's/:$//')
javac -encoding UTF-8 -source 17 -target 17 -cp $AJAR:$LIBS -d $OUT/classes $(find app/src/main/java -name '*.java')
$BT/d8 --lib $AJAR --min-api 26 --output $OUT/dex $(find $OUT/classes -name '*.class') libs/*.jar
cd $OUT/dex && zip -q ../base.apk classes.dex && cd - >/dev/null
$BT/zipalign -f 4 $OUT/base.apk $OUT/aligned.apk
KS=~/.android/debug.keystore
if [ ! -f $KS ]; then
  mkdir -p ~/.android
  keytool -genkeypair -keystore $KS -storepass android -alias androiddebugkey \
    -keypass android -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
fi
mkdir -p app/build/outputs/apk/debug
$BT/apksigner sign --ks $KS --ks-pass pass:android --key-pass pass:android \
  --out app/build/outputs/apk/debug/app-debug.apk $OUT/aligned.apk
$BT/apksigner verify app/build/outputs/apk/debug/app-debug.apk && echo APK_OK
ls -lh app/build/outputs/apk/debug/app-debug.apk
