#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$PWD/../android-toolchain/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$PWD/../android-toolchain/sdk}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
export PATH="$JAVA_HOME/bin:$PATH"
export _JAVA_OPTIONS="${_JAVA_OPTIONS:--Xmx1024m}"
VERSION_CODE="${VERSION_CODE:-1}"
sed -i "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$VERSION_CODE\"/" AndroidManifest.xml
# sherpa-onnx AAR (arm64 only, Dimensity 9500) - download if missing
if [ ! -f libs/x/classes.jar ]; then
  mkdir -p libs/x
  if [ ! -f libs/sherpa.aar ]; then
    curl -sL -o libs/sherpa.aar https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar
  fi
  (cd libs/x && unzip -o -q ../sherpa.aar)
fi
if [ ! -f libs/commons-compress.jar ]; then
  curl -sL -o libs/commons-compress.jar https://repo1.maven.org/maven2/org/apache/commons/commons-compress/1.21/commons-compress-1.21.jar
fi
if [ ! -f libs/kotlin-stdlib.jar ]; then
  curl -sL -o libs/kotlin-stdlib.jar https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar
fi
rm -rf build && mkdir -p build/compiled build/gen build/classes build/dex
"$BT/aapt2" compile --dir res -o build/compiled/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml -A assets --java build/gen build/compiled/res.zip
find src build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 8 -target 8 -nowarn -cp "$ANDROID_JAR:libs/x/classes.jar:libs/kotlin-stdlib.jar:libs/commons-compress.jar" -d build/classes @build/sources.txt
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output build/dex $(find build/classes -name '*.class') libs/x/classes.jar libs/kotlin-stdlib.jar libs/commons-compress.jar
cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q ../with-dex.apk classes*.dex)
mkdir -p build/lib/arm64-v8a
cp libs/x/jni/arm64-v8a/libsherpa-onnx-jni.so build/lib/arm64-v8a/
(cd build && zip -q with-dex.apk lib/arm64-v8a/libsherpa-onnx-jni.so)
"$BT/zipalign" -f 4 build/with-dex.apk build/aligned.apk
if [ ! -f debug.keystore ]; then
  cp ../metronome/debug.keystore debug.keystore 2>/dev/null || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Transcript Debug,O=Kang,C=TW"
fi
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out build/Transcript-next.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/Transcript-next.apk
ls -lh build/Transcript-next.apk; sha256sum build/Transcript-next.apk
