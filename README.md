# PalmOS-Dell

An experimental native Android host for **rePalm paravirtualized PalmOS 5** on the Dell Venue 7 3730 (2013, Intel Atom Z2560, 32-bit x86, Android 4.4.2). No root, bootloader unlock, system partition changes or firmware flashing required.

The first milestone uses a pinned CloudpilotEmu OS5/uARM core in a JNI shared library, not a web browser or a mock Palm interface. The guest runs actual ARM PalmOS code under emulation; Android still owns the physical display, touch and power management. The app renders a 480×720 guest framebuffer, maps touch and Palm hardware keys, imports PRC/PDB files, and saves a private session. Audio is disabled in this milestone. Network, HotSync, SD emulation and HOME replacement are not implemented. Only the rePalm **paravirtualized** ROM format is supported, not arbitrary Palm device ROMs.

## Building

Use Linux or WSL with JDK 17, Gradle 8.9, Git and Android SDK command-line tools. The NDK is intentionally **r25c** (25.2.9519653), the last NDK supporting KitKat API 19. Do not upgrade it to r26+.

```bash
bash tools/fetch-upstream.sh
sdkmanager 'platforms;android-35' 'build-tools;35.0.0' 'ndk;25.2.9519653' 'cmake;3.22.1'
gradle :app:assembleDebug
```

Alternatively, `tools/build-apk.sh` builds without Gradle using CMake, JDK 17, Android 35 build-tools and platform, and NDK r25c. Set `ANDROID_PLATFORM_JAR`, `ANDROID_BUILD_TOOLS`, and `ANDROID_NDK_HOME` to the relevant absolute paths first. The GitHub Actions workflow uses this script, runs the host JNI smoke tests, signs the APK and checks its minSdk and x86 ABI. Download `PalmOS-Dell-x86-debug` from a successful [Actions run](https://github.com/ARMoir/PalmOS-Dell/actions). The debug build is intended for sideloading, not Play Store distribution.

## Try it on the Dell

1. Back up any important data. Enable Developer options and USB debugging; connect the tablet.
2. Verify model and ABI with `adb shell getprop ro.product.model`, `adb shell getprop ro.product.cpu.abi` and `adb shell getprop ro.build.version.sdk`. Expected: Venue 7, `x86`, `19`.
3. Install the APK: `adb install -r app-debug.apk`.
4. Obtain a compatible rePalm paravirtualized ROM you are authorized to use. No ROM is bundled. See the [rePalm project](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm) and [CloudpilotEmu documentation](https://github.com/cloudpilot-emu/cloudpilot-emu#paravirtualization) for format/project information.
5. Copy your ROM to Downloads (`adb push my-repalm.rom /sdcard/Download/`), open PalmOS Dell, select **Open ROM**, then select the file. The first boot may take time. Grant no root access.
6. Use the touchscreen and key bar; select **Install PRC** to import a Palm application/database once the guest UI is initialized. Save before leaving. The app attempts to save when backgrounded and restores its private session on restart.
7. For diagnostic logs: `adb logcat -s AndroidRuntime libc DEBUG` and `adb shell dumpsys package com.palmosdell`.

The app stores one guest ROM and session in its sandbox. To start with another ROM, back up any data and clear the app's storage (`adb shell pm clear com.palmosdell`, destructive to guest data only) before reimporting. Uninstalling returns the tablet to its prior state.

## Testing status

Initial implementation; **not yet tested on physical Dell hardware or with a real rePalm ROM**. Host JNI smoke tests passed for invalid-ROM rejection and an original minimal ARM guest (an infinite branch with a synthetic PV header), including save and restore in a new process. A separate local build with NDK r25c and API 19 successfully compiled the x86 native library and packaged a signed debug APK; `aapt` reported API 19 and x86, and `apksigner` verified v1 signing for KitKat. These checks do not prove PalmOS boot or tablet performance. The firmware and proprietary guest software are deliberately not distributed here.

Local and GitHub Actions debug packages may have different signing keys; Android requires uninstalling the prior debug package before switching keys (this erases its private guest session).

## Sources and licensing

- [Dmitry Grinberg's rePalm](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm)
- [CloudpilotEmu](https://github.com/cloudpilot-emu/cloudpilot-emu), pinned to `cfb42062b61ce769b85d0ea459e4aaa5dfcd8036` by `tools/fetch-upstream.sh`. This repository contains the Android bridge and build instructions; the fetch script retrieves the corresponding upstream core source. The upstream license is GPL-3.0-or-later. Project code is distributed under GPL-3.0-or-later; no rights in a proprietary PalmOS ROM are granted.
