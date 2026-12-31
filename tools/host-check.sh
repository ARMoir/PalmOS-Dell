#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}" 
cmake -S app/src/main/cpp -B host-build -DCMAKE_BUILD_TYPE=Release
cmake --build host-build --parallel "${BUILD_JOBS:-4}"
c++ -std=c++17 -pthread -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
  -Iapp/src/main/cpp -Iupstream/src/common -Iupstream/src/uarm -Iupstream/src/uarm/uarm \
  tools/netlib-test.cpp -o host-build/netlib-test
host-build/netlib-test
c++ -std=c++17 -Iapp/src/main/cpp tools/performance-test.cpp -o host-build/performance-test
host-build/performance-test
mkdir -p host-build/classes
javac -d host-build/classes app/src/main/java/com/palmosdell/Core.java app/src/main/java/com/palmosdell/VirtualCard.java tools/HostCheck.java tools/PvCheck.java tools/CardCheck.java app/src/main/java/com/palmosdell/CardStorage.java tools/HardwareCheck.java app/src/main/java/com/palmosdell/VolumeTap.java tools/VolumeTapCheck.java app/src/main/java/com/palmosdell/RomLibrary.java tools/RomLibraryCheck.java app/src/main/java/com/palmosdell/InstallResult.java tools/CardImportCheck.java app/src/main/java/com/palmosdell/Controls.java app/src/main/java/com/palmosdell/PerformanceProfile.java tools/ControlsCheck.java
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.HostCheck
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.CardImportCheck

fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
for mb in 32 64 128; do
  for mode in cold resume; do
    java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.PvCheck "$fixture" "$mb"
  done
done

java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.CardCheck "$fixture"
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.CardCheck "$fixture"

java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.HardwareCheck "$fixture"

java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.HardwareCheck "$fixture" compact
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.HardwareCheck "$fixture" compact
java -cp host-build/classes com.palmosdell.VolumeTapCheck
java -cp host-build/classes com.palmosdell.RomLibraryCheck
java -cp host-build/classes com.palmosdell.ControlsCheck

# Optional emulator UI coverage. Use a new, temporary session only.
if [[ -n "${PALMOS_TEST_ROM:-}" ]]; then
  javac -cp host-build/classes -d host-build/classes tools/LauncherBatteryCheck.java tools/RealRomBatteryCheck.java tools/GuestNetworkCheck.java tools/MemoryProfileCheck.java
  java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.RealRomBatteryCheck "$PALMOS_TEST_ROM"
  for mode in cold resume; do
    java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.LauncherBatteryCheck "$PALMOS_TEST_ROM" "$fixture/launcher.session" "$mode"
  done
  java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.GuestNetworkCheck "$PALMOS_TEST_ROM" "$fixture/launcher.session"
  for mb in 64 128; do
    for mode in cold resume; do
      java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.MemoryProfileCheck "$PALMOS_TEST_ROM" "$fixture/memory-$mb.session" "$mb" "$mode"
    done
    java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.GuestNetworkCheck "$PALMOS_TEST_ROM" "$fixture/memory-$mb.session" "$mb"
  done
  python3 tools/net-check.py "$fixture/NetCheck.prc"
  for mb in 32 64 128; do
    for mode in cold resume; do
      java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.MemoryProfileCheck "$PALMOS_TEST_ROM" "$fixture/expanded-$mb.session" "$mb" "$mode" expanded
    done
    java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.GuestNetworkCheck "$PALMOS_TEST_ROM" "$fixture/expanded-$mb.session" "$mb" expanded
    # GuestNetworkCheck generates a loopback-specific probe. Restore the
    # original fixture before the next memory-profile test installs it.
    python3 tools/net-check.py "$fixture/NetCheck.prc"
  done
fi
