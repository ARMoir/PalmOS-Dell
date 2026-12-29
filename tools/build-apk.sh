#!/usr/bin/env bash
# Build without Gradle using the same Android SDK/NDK tools as the local prototype.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_PLATFORM_JAR:?Point to Android 35 android.jar}"
: "${ANDROID_BUILD_TOOLS:?Point to build-tools 35.0.0 directory}"
: "${ANDROID_NDK_HOME:?Point to NDK r25c directory}"
build="$PWD/android-build"; bt="$ANDROID_BUILD_TOOLS"; jarfile="$ANDROID_PLATFORM_JAR"
cmake -S app/src/main/cpp -B "$build" -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" -DANDROID_ABI=x86 -DANDROID_PLATFORM=android-19 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
cmake --build "$build" --parallel "${BUILD_JOBS:-4}"
mkdir -p "$build/java" "$build/dex" "$build/package/lib/x86" "$build/package/assets" "$build/output"
javac -source 8 -target 8 -classpath "$jarfile" -d "$build/java" app/src/main/java/com/palmosdell/*.java
jar cf "$build/classes.jar" -C "$build/java" .
"$bt/d8" --min-api 19 --lib "$jarfile" --output "$build/dex" "$build/classes.jar"
python3 - <<'PY'
from pathlib import Path
s=Path('app/src/main/AndroidManifest.xml').read_text().replace('<manifest xmlns:android="http://schemas.android.com/apk/res/android">','<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.palmosdell.launcher" android:versionCode="4" android:versionName="0.3.1">\n    <uses-sdk android:minSdkVersion="19" android:targetSdkVersion="28" />')
Path('android-build/package/AndroidManifest.xml').write_text(s)
PY
cp "$build/libpalmcore.so" "$build/package/lib/x86/"
"$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$build/package/lib/x86/libpalmcore.so"
cp "$build/dex/classes.dex" "$build/package/"
cp LICENSE "$build/package/assets/LICENSE.txt"
cp README.md "$build/package/assets/SOURCE.txt"
"$bt/aapt" package -f -M "$build/package/AndroidManifest.xml" -I "$jarfile" -F "$build/unsigned.apk"
python3 - <<'PY'
from zipfile import ZipFile,ZIP_DEFLATED,ZIP_STORED
from pathlib import Path
p=Path('android-build/package')
with ZipFile('android-build/unsigned.apk','a') as z:
 for f in ['classes.dex','lib/x86/libpalmcore.so','assets/LICENSE.txt','assets/SOURCE.txt']:
  z.write(p/f,f,compress_type=ZIP_STORED if f.endswith('.so') else ZIP_DEFLATED)
PY
"$bt/zipalign" -f -p 4 "$build/unsigned.apk" "$build/aligned.apk"
keystore="${PALMOS_SIGNING_KEYSTORE:-$build/debug.p12}"
if [ ! -f "$keystore" ]; then
  keytool -genkeypair -keystore "$keystore" -storepass android -keypass android -alias androiddebugkey -dname 'CN=PalmOS Dell development build' -keyalg RSA -keysize 2048 -validity 10000 -storetype PKCS12
fi
apk="$build/output/PalmOS-Dell-0.3.1-x86-debug.apk"
"$bt/apksigner" sign --ks "$keystore" --ks-pass pass:android --key-pass pass:android --min-sdk-version 19 --out "$apk" "$build/aligned.apk"
"$bt/apksigner" verify --min-sdk-version 19 --verbose "$apk"
"$bt/aapt" dump badging "$apk" | tee "$build/badging.txt"
grep -F "sdkVersion:'19'" "$build/badging.txt"
grep -F "native-code: 'x86'" "$build/badging.txt"
unzip -l "$apk" | grep 'lib/x86/libpalmcore.so'
sha256sum "$apk"
