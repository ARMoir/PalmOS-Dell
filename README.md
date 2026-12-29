# PalmOS-Dell

An experimental native Android host for **rePalm paravirtualized PalmOS 5** on the Dell Venue 7 3730 (2013, Intel Atom Z2560, 32-bit x86, Android 4.4.2). No root, bootloader unlock, system partition changes or firmware flashing required.

The project uses a pinned CloudpilotEmu OS5/uARM core in a JNI shared library, not a web browser or a mock Palm interface. The guest runs actual ARM PalmOS code under emulation; Android still owns the physical display, touch and power management. The app renders a 480×720 guest framebuffer, maps touch and Palm hardware keys, imports PRC/PDB files, and saves a private session. Version 0.2 adds immersive fullscreen, a small controls menu, an optional Android HOME launcher, 44.1 kHz stereo PCM audio, and a private virtual SD card. Network and HotSync are not implemented. Only the rePalm **paravirtualized** ROM format is supported, not arbitrary Palm device ROMs.

## Building

Use Linux or WSL with JDK 17, Gradle 8.9, Git and Android SDK command-line tools. The NDK is intentionally **r25c** (25.2.9519653), the last NDK supporting KitKat API 19. Do not upgrade it to r26+.

```bash
bash tools/fetch-upstream.sh
sdkmanager 'platforms;android-35' 'build-tools;35.0.0' 'ndk;25.2.9519653' 'cmake;3.22.1'
gradle :app:assembleDebug
```

Alternatively, `tools/build-apk.sh` builds without Gradle using CMake, JDK 17, Android 35 build-tools and platform, and NDK r25c. Set `ANDROID_PLATFORM_JAR`, `ANDROID_BUILD_TOOLS`, and `ANDROID_NDK_HOME` to the relevant absolute paths first. The GitHub Actions workflow uses this script, runs the host JNI smoke tests, signs the APK and checks its minSdk and x86 ABI. Download `PalmOS-Dell-x86-debug` from a successful [Actions run](https://github.com/ARMoir/PalmOS-Dell/actions). The debug build is intended for sideloading, not Play Store distribution.

## Version 0.2 launcher

- Press the small **⋮** control (or Android Back/Menu) to open emulator actions; the normal guest view hides Android system bars and the old button strip.
- On the Dell, press Android Home (swipe from an edge to reveal navigation) and choose **PalmOS Dell Launcher**. Use **Always** only after confirming the new guest works. The menu includes **Android apps** and **Android settings / default Home** so you can switch back.
- Volume Up/Down send Palm up/down by default. The menu can restore normal Android volume behavior. The real Android power button remains system-owned: screen off/background pauses the guest and saves its session/card, screen on/foreground resumes it. A separate Palm power key is available in the controls menu.
- Audio is enabled by default, with a mute toggle. It uses the guest stereo PCM queue and a dedicated Android AudioTrack thread.
- Virtual SD card: create a 64 MiB partitioned FAT16 image, import a raw 512-byte-sector card image up to 128 MiB, insert/eject it, or export it via the document picker. Data is private to the application; the physical Android SD is never exposed. Save/eject before copying the image. A power loss between checkpoints may lose unsaved changes.
- The local file browser can read Downloads and parent folders directly (KitKat grant at install). The system picker remains available.

**Migration:** the launcher uses the new application ID `com.palmosdell.launcher` to install alongside the original `com.palmosdell` v0.1 APK rather than risk deleting its private state when the debug signing certificate changes. Load your ROM again in v0.2; v0.1 guest data remains in v0.1. No automatic cross-app data migration is attempted. Keep the original installed until you are satisfied with the new version.

## Try it on the Dell

1. Back up any important data. Enable Developer options and USB debugging; connect the tablet.
2. Verify model and ABI with `adb shell getprop ro.product.model`, `adb shell getprop ro.product.cpu.abi` and `adb shell getprop ro.build.version.sdk`. Expected: Venue 7, `x86`, `19`.
3. Install the APK: `adb install -r PalmOS-Dell-0.2.0-x86-debug.apk`.
4. Obtain a compatible rePalm paravirtualized ROM you are authorized to use. No ROM is bundled. See the [rePalm project](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm) and [CloudpilotEmu documentation](https://github.com/cloudpilot-emu/cloudpilot-emu#paravirtualization) for format/project information.
5. Copy your ROM to Downloads (`adb push my-repalm.rom /sdcard/Download/`), open PalmOS Dell Launcher, tap **⋮**, select **Open ROM**, then select the file. The first boot may take time. Grant no root access.
6. Use the touchscreen and controls menu; select **Install PRC / PDB** to import a Palm application/database once the guest UI is initialized. Save before leaving. The app attempts to save when backgrounded and restores its private session on restart.
7. For diagnostic logs: `adb logcat -s AndroidRuntime libc DEBUG` and `adb shell dumpsys package com.palmosdell.launcher`.

The app stores one guest ROM and session in its sandbox. To start with another ROM, back up any data and clear the app's storage (`adb shell pm clear com.palmosdell.launcher`, destructive to guest data only) before reimporting. Uninstalling returns the tablet to its prior state.

## Testing status

Version 0.1 booted genuine rePalm on a physical Dell Venue 7 3730. Version 0.2 is new and **has not yet been tested on that tablet**. Host JNI smoke tests passed for invalid-ROM rejection and an original minimal ARM guest (an infinite branch with a synthetic PV header), including save and restore in a new process. A separate local build with NDK r25c and API 19 successfully compiled the x86 native library and packaged a signed debug APK; `aapt` reported API 19 and x86, and `apksigner` verified v1 signing for KitKat. These checks do not prove the new launcher, SD filesystem, or audible output works on the physical tablet. The firmware and proprietary guest software are deliberately not distributed here.

Local and GitHub Actions debug packages may have different signing keys; Android requires uninstalling a package before switching keys (this erases its private guest session). Keep and reuse the development signing keystore for future updates. `PALMOS_SIGNING_KEYSTORE` selects a persistent local development keystore for `tools/build-apk.sh` (default password `android`, alias `androiddebugkey`; never commit the key).

## Sources and licensing

- [Dmitry Grinberg's rePalm](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm)
- [CloudpilotEmu](https://github.com/cloudpilot-emu/cloudpilot-emu), pinned to `cfb42062b61ce769b85d0ea459e4aaa5dfcd8036` by `tools/fetch-upstream.sh`. This repository contains the Android bridge and build instructions; the fetch script retrieves the corresponding upstream core source. The upstream license is GPL-3.0-or-later. Project code is distributed under GPL-3.0-or-later; no rights in a proprietary PalmOS ROM are granted.
