#!/usr/bin/env bash
# Build without Gradle. Default to legacy x86; select other ABIs or "all".
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_PLATFORM_JAR:?Point to Android 35 android.jar}"
: "${ANDROID_BUILD_TOOLS:?Point to build-tools 35.0.0 directory}"
build="$PWD/android-build"; bt="$ANDROID_BUILD_TOOLS"; jarfile="$ANDROID_PLATFORM_JAR"
read -r version version_code < <(python3 - <<'META'
import re
from pathlib import Path
s=Path('app/build.gradle').read_text()
version=re.search(r"^\s*versionName '([0-9]+\.[0-9]+\.[0-9]+)'\s*$",s,re.M)
code=re.search(r"^\s*versionCode ([0-9]+)\s*$",s,re.M)
if not version or not code or int(code[1]) < 1: raise SystemExit("Missing valid Android version metadata")
print(version[1],code[1])
META
)
requested="${PALMOS_ABIS:-x86}"
if [[ "$requested" == all ]]; then requested="x86 armeabi-v7a arm64-v8a x86_64"; fi
read -r -a abis <<< "$requested"
if (( ${#abis[@]} == 0 )); then echo "No ABI selected" >&2; exit 2; fi
declare -A seen
for abi in "${abis[@]}"; do
  case "$abi" in x86|armeabi-v7a|arm64-v8a|x86_64) ;; *) echo "Unsupported ABI: $abi" >&2; exit 2;; esac
  if [[ -n "${seen[$abi]:-}" ]]; then echo "Duplicate ABI: $abi" >&2; exit 2; fi
  seen[$abi]=1
done
if [[ -n "${PALMOS_PREBUILT_NATIVE_LIB:-}" && ${#abis[@]} != 1 ]]; then
  echo "A prebuilt library requires exactly one selected ABI" >&2; exit 2
fi
# When assembling more than one ABI, use a universal name only for all four.
label=$(IFS=+; echo "${abis[*]}")
if (( ${#abis[@]} == 4 )); then label=universal; fi
# Maintain KitKat compatibility for 32-bit hosts. 64-bit Android starts at API 21.
min_sdk=21
if [[ -n "${seen[x86]:-}${seen[armeabi-v7a]:-}" ]]; then min_sdk=19; fi
rm -rf "$build/java" "$build/dex" "$build/package"
mkdir -p "$build/java" "$build/dex" "$build/package/assets" "$build/output"

for abi in "${abis[@]}"; do
  native="$build/native/$abi"
  api=19
  [[ "$abi" != arm64-v8a && "$abi" != x86_64 ]] || api=21
  mkdir -p "$build/package/lib/$abi"
  if [[ -n "${PALMOS_PREBUILT_NATIVE_LIB:-}" ]]; then
    cp "$PALMOS_PREBUILT_NATIVE_LIB" "$build/package/lib/$abi/libpalmcore.so"
  else
    : "${ANDROID_NDK_HOME:?Point to NDK r25c directory}"
    cmake -S app/src/main/cpp -B "$native" -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$api" -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
    cmake --build "$native" --parallel "${BUILD_JOBS:-4}"
    cp "$native/libpalmcore.so" "$build/package/lib/$abi/"
    "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$build/package/lib/$abi/libpalmcore.so"
  fi
  python3 tools/check-native.py "$build/package/lib/$abi/libpalmcore.so" "$abi"
done

javac -source 8 -target 8 -classpath "$jarfile" -d "$build/java" app/src/main/java/com/palmosdell/*.java
jar cf "$build/classes.jar" -C "$build/java" .
"$bt/d8" --min-api "$min_sdk" --lib "$jarfile" --output "$build/dex" "$build/classes.jar"
python3 - "$min_sdk" "$version" "$version_code" <<'PY'
from pathlib import Path
import sys
s=Path('app/src/main/AndroidManifest.xml').read_text().replace('<manifest xmlns:android="http://schemas.android.com/apk/res/android">',f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.palmosdell.launcher" android:versionCode="{sys.argv[3]}" android:versionName="{sys.argv[2]}">\n    <uses-sdk android:minSdkVersion="{sys.argv[1]}" android:targetSdkVersion="28" />')
Path('android-build/package/AndroidManifest.xml').write_text(s)
PY
cp "$build/dex/classes.dex" "$build/package/"
python3 tools/net-check.py "$build/package/assets/NetCheck.prc"
cp LICENSE "$build/package/assets/LICENSE.txt"
cp README.md "$build/package/assets/SOURCE.txt"
"$bt/aapt" package -f -M "$build/package/AndroidManifest.xml" -I "$jarfile" -S app/src/main/res -F "$build/unsigned.apk"
python3 - "${abis[@]}" <<'PY'
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED
from pathlib import Path
import sys
p=Path('android-build/package')
with ZipFile('android-build/unsigned.apk','a') as z:
    for f in ['classes.dex','assets/LICENSE.txt','assets/SOURCE.txt','assets/NetCheck.prc']+[f'lib/{abi}/libpalmcore.so' for abi in sys.argv[1:]]:
        z.write(p/f,f,compress_type=ZIP_STORED if f.endswith('.so') else ZIP_DEFLATED)
PY
"$bt/zipalign" -f -p 4 "$build/unsigned.apk" "$build/aligned.apk"
if [[ "${PALMOS_UNSIGNED:-false}" == true ]]; then
  apk="$build/output/PalmOS-Android-$version-$label-unsigned.apk"
  cp "$build/aligned.apk" "$apk"
else
  keystore="${PALMOS_SIGNING_KEYSTORE:-$build/debug.p12}"
  if [ ! -f "$keystore" ]; then
    if [[ -n "${PALMOS_SIGNING_KEYSTORE:-}" ]]; then echo "Specified signing key does not exist" >&2; exit 2; fi
    keytool -genkeypair -keystore "$keystore" -storepass android -keypass android -alias androiddebugkey -dname 'CN=PalmOS Android development build' -keyalg RSA -keysize 2048 -validity 10000 -storetype PKCS12
  fi
  apk="$build/output/PalmOS-Android-$version-$label-debug.apk"
  "$bt/apksigner" sign --ks "$keystore" --ks-pass pass:android --key-pass pass:android --min-sdk-version "$min_sdk" --out "$apk" "$build/aligned.apk"
  "$bt/apksigner" verify --min-sdk-version "$min_sdk" --verbose "$apk"
fi
"$bt/aapt" dump badging "$apk" | tee "$build/badging.txt"
grep -F "sdkVersion:'$min_sdk'" "$build/badging.txt"
python3 tools/check-native.py "$apk" "${abis[@]}"
sha256sum "$apk"
