# PalmOS-Android (formerly PalmOS-Dell)

An experimental native Android host for **rePalm paravirtualized PalmOS 5**. The original reference device is the Dell Venue 7 3730 (2013, Intel Atom Z2560, 32-bit x86, Android 4.4.2); version 0.4 adds build targets for ARM and 64-bit Android devices. No root, bootloader unlock, system partition changes or firmware flashing required.

The project uses a pinned CloudpilotEmu OS5/uARM core in a JNI shared library, not a web browser or a mock Palm interface. The guest runs actual ARM PalmOS code under emulation; Android still owns the physical display, touch and power management. The app renders a 480×720 or 320×480 guest framebuffer, maps touch and Palm hardware keys, imports PRC/PDB files, and saves a private session. Version 0.2 adds immersive fullscreen, a small controls menu, an optional Android HOME launcher, 44.1 kHz stereo PCM audio, and a private virtual SD card. Version 0.3 adds microSD-backed image storage, host battery integration, Android Wi-Fi/download controls and lower-overhead rendering. Version 0.5 adds opt-in 68K Palm NetLib networking over Wi-Fi. Only the rePalm **paravirtualized** ROM format is supported, not arbitrary Palm device ROMs.

## Building

Use Linux or WSL with Python 3, JDK 17, Gradle 8.9, Git and Android SDK command-line tools. The NDK is intentionally **r25c** (25.2.9519653), the last NDK supporting KitKat API 19. Do not upgrade it to r26+.

```bash
bash tools/fetch-upstream.sh
sdkmanager 'platforms;android-35' 'build-tools;35.0.0' 'ndk;25.2.9519653' 'cmake;3.22.1'
gradle :app:assembleDebug
```

Alternatively, `tools/build-apk.sh` builds without Gradle using CMake, JDK 17, Android 35 build-tools and platform, and NDK r25c. Set `ANDROID_PLATFORM_JAR`, `ANDROID_BUILD_TOOLS`, and `ANDROID_NDK_HOME` to the relevant absolute paths first. The GitHub Actions workflow uses this script, runs the host JNI smoke tests, signs the APK and checks its minSdk and native ABI. Download the matching APK from [Releases](https://github.com/ARMoir/PalmOS-Dell/releases) or the complete artifact from a successful [Actions run](https://github.com/ARMoir/PalmOS-Dell/actions). The debug build is intended for sideloading, not Play Store distribution.

Choose an Android host architecture (not the emulated ARM guest architecture):

| Host ABI | Native API | Example target | Build command |
|---|---:|---|---|
| x86 | 19 | Original Dell Venue 7 and other 32-bit Intel devices | `bash tools/build-apk.sh` |
| armeabi-v7a | 19 | Older ARM tablets and phones | `PALMOS_ABIS=armeabi-v7a bash tools/build-apk.sh` |
| arm64-v8a | 21 | Modern ARM phones and tablets | `PALMOS_ABIS=arm64-v8a bash tools/build-apk.sh` |
| x86_64 | 21 | 64-bit Intel Android or Android emulator | `PALMOS_ABIS=x86_64 bash tools/build-apk.sh` |
| All four | 19 (32-bit) / 21 (64-bit native core) | Universal APK | `PALMOS_ABIS=all bash tools/build-apk.sh` |

The CLI checks the native ELF machine type, APK library list and 16 KiB load-segment alignment for 64-bit libraries. Each ABI uses an independent CMake build directory. Gradle builds all four ABIs. CI runs the host regression suite and builds both the universal APK and separate APKs for every ABI. The same guest ARM PV instructions are interpreted on all hosts; individual device compatibility must still be tested.

To select an APK, use `adb shell getprop ro.product.cpu.abi`; on recent Android versions `adb shell getprop ro.product.cpu.abilist` lists all supported ABIs. Use the x86 build or universal build on the Dell. Locally signed builds must use the same persistent signing key as the installed copy.

## GitHub Actions releases

Successful builds on `main` publish the full APK set and SHA-256 checksums to the [latest release](https://github.com/ARMoir/PalmOS-Dell/releases/latest). After a versioned release (e.g. `v0.9.1`) is published and all six assets are verified, the workflow deletes every older published release, including the legacy rolling release. Git tags and unpublished drafts are retained. Published versions are not overwritten; increment `versionName` and `versionCode` in `app/build.gradle` to publish a new build. The workflow can also be run manually on `main`.

**Signing and upgrades:** GitHub Actions requires the original PalmOS development certificate for all five APKs. Set the repository's encrypted Actions secret `PALMOS_SIGNING_KEYSTORE_B64` to the base64 encoding of the existing development PKCS#12 signing key (alias `androiddebugkey`, password `android`). For example, on an authenticated local machine:

```bash
base64 -w0 /path/to/existing-development-signing.p12 | gh secret set PALMOS_SIGNING_KEYSTORE_B64 --repo ARMoir/PalmOS-Dell
```

Never commit the key or expose it in workflow logs. CI checks the keystore certificate and every APK against the original SHA-256 fingerprint (`2fa0b1624c07cee5e849b58250f12c691f5c92ff15b8db29b2944f4b9221310e`). A missing secret produces only an aligned unsigned x86 artifact for offline signing. An incorrect secret fails verification. Neither can publish a release or prune previous releases. The pre-existing v0.9.1 release had a different signing certificate; v0.9.2 is the first version reserved for the corrected Actions release. For an existing Dell installation, use an APK signed with its original key; uninstalling to install a different key deletes its private PalmOS data.

## Version 0.9.1 • Guest execution and reset diagnostics

**Palm system → Guest execution diagnostics** reports completed native steps, guest scheduler time, ARM PC/CPSR, active PACE PC, last observed 68K trap/event call, UI initialization and reset status. It polls the emulator worker independently of guest memory API injection. No guest memory is modified by this diagnostic.

Soft/warm reset now reanchors the adaptive host loop and explicitly requeues guest execution and rendering when the activity is active. Reset messages distinguish session saving from a reset request returning; neither promises that the guest has booted. No ROM, heap or session format changes. This addresses possible loop scheduling failures, but the reported intermittent guest freeze needs device verification.

## Version 0.9.0 • Guest performance profiles

Open **Preferences → Performance** to choose Economy (50 MHz, 65% CPU load budget), Balanced (100 MHz, 93%), Fast (180 MHz, 97%), Turbo (300 MHz, 97%) or Unlimited (adaptive host limit, 97%). These limit the emulated guest clock, not the Android hardware clock. Unlimited retains the upstream adaptive scheduler and its maximum representable cycle rate; it is not a fixed speed or a guarantee of faster execution. Turbo/Unlimited may increase CPU use, heat and battery drain. Return to Balanced if responsiveness suffers.

**Live performance diagnostics** updates once per second with effective guest cycles per wall-clock second, the adaptive target, the selected limit and load budget. The measurement uses actual emulated time reported by MainLoop and includes time between emulator ticks; it is not a physical CPU frequency or a benchmark of application throughput. Existing Balanced/Fast preferences migrate automatically. ROM, memory layouts and saved sessions are unchanged.

## Version 0.8.2 • NetLib with expanded guest memory

The native NetLib bridge now validates pointers against the configured 32, 64 or 128 MiB guest RAM range instead of assuming 32 MiB. This addresses the networking regression reported for the 128 MiB Expanded heap ([#1](https://github.com/ARMoir/PalmOS-Dell/issues/1)). Existing ROM, heap layouts, private session files and networking opt-in preferences are unchanged. Palm network diagnostics now include successful Net.lib discoveries and rejected guest memory accesses.

The host NetLib isolation test exercises low and high guest-memory addresses, including addresses above the old limit, with bounds and ROM write protection checks. The optional real-ROM suite runs the loopback Net Check test after session restore and soft reset for all six RAM/heap configurations. Physical-device verification is still required.

## Version 0.8.1 • Controls menu

Tap **⋮** or press Android Back while the guest is running. Install PRC / PDB, Save session and Palm keys are at the top. Use **Back** to return one level or **Close** to return to the guest. Before boot, use **Open ROM**.

| Menu | Controls |
| --- | --- |
| SD card | Insert, eject, import, export, copy databases and choose internal or microSD storage |
| Wi-Fi and downloads | Palm networking, Net Check, diagnostics, Wi-Fi settings, PalmDB and downloads |
| Palm system | ROM library, display profile, guest RAM, dynamic heap, memory diagnostics and both resets |
| Preferences | Audio, volume buttons, refresh rate, performance and battery overlay. Tap a value to change it without leaving the page |
| Android | Apps and launchers, settings and default Home, wallpaper and battery diagnostics |

## Version 0.8.0 • Expanded dynamic heap

**Dynamic heap** lets the verified September 28, 2026 rePalm PV ROM use a larger heap without installing UDMH. Standard stays the default. Expanded gives the 32, 64 and 128 MiB profiles approximately 15.29, 31.29 and 63.29 MiB of dynamic heap respectively. Half of guest RAM remains available for the Palm storage region. Large individual allocations still depend on the Palm API and fragmentation.

Switching saves your session and closes the app. Reopen it to use the selected layout. The choice applies to this ROM. Each layout keeps separate apps, preferences, session and SD image. Return to Standard with the original display and RAM settings to resume that session. The emulator adjusts a private in-memory copy and leaves the imported ROM file alone. Unknown ROMs keep their original layout.

## Version 0.7.0 • Guest memory and warm reset

- **Guest RAM** selects 32, 64 or 128 MiB, the supported rePalm PV sizes offered by this app. Every ROM/display/RAM combination has its own session, preferences and SD image, with the original 32 MiB paths unchanged. Switching saves the previous profile, then closes the app; reopen it to boot the selected profile. New profiles reuse the ROM, not the previous RAM image. To transfer applications/data, export or copy databases using Palm tools (e.g. FileZ); an exported SD image can be imported in the other profile. 128 MiB requires more Android native memory, especially when restoring saved state; 64 MiB is a sensible first step on KitKat tablets. 256 MiB is not offered because the pinned upstream engine does not expose it and its session decoder's 256 MiB limit includes ROM and other data as well as RAM.
- **Memory diagnostics** queries the guest's Palm OS memory APIs at a safe 68K event-loop point, showing card RAM/free storage, dynamic heap total/free, largest free dynamic and storage blocks, and Android available RAM. If the guest is busy or a value cannot be queried it is marked unavailable. Return to Palm Home before requesting diagnostics. Larger RAM profiles increase available storage, not necessarily the dynamic heap. In host tests of the September 28, 2026 ROM, both 64 and 128 MiB profiles reported a dynamic heap of about 3.3 MiB.
- **Warm reset (skip startup extensions)** uses the upstream UARM recovery path, holding the virtual Up button during boot. It does not factory-reset or delete databases. On a guest that honors the startup key, this can bypass crashing extensions such as UDMH. After recovery, disable or remove the problematic extension before a normal reset. This does not guarantee recovery from corrupted databases or compatibility with UDMH.

## Version 0.6.0 • Installer and soft reset

- **Install PRC / PDB (single or batch):** choose up to 32 databases in the Android document picker, or browse a local folder and tap **Select multiple**. Imports run sequentially. The worker waits for the guest to resume and retries only the temporary `-7` (“not currently possible”) result, up to four attempts per file. Return to Palm Home if a guest app is busy. Other errors are described rather than blindly retried; the result dialog reports each file and whether a reset is requested. The same mechanism is used by HTTPS downloads and the Net Check installer.
- **SD card / microSD → Copy PRC / PDB to SD card:** eject the virtual card first, select files, then reinsert the saved card. Files go to `/PALM/Launcher` on the FAT image, not directly into Palm RAM. Existing files are not overwritten; a failed batch leaves the original image intact. Supports FAT12/16/32 images supported by the pinned FatFs library, up to the existing 128 MiB limit. Filenames must be portable ASCII (up to 120 characters); rename unsupported names first. Long names work.
- **Soft reset Palm OS:** saves the current session and mounted card before restarting the guest, without restarting Android or factory-resetting Palm data. Closes guest network connections; unsaved work in the open app can be lost. If the pre-reset save fails, the reset is cancelled.

## Version 0.5.0 • Guest Wi-Fi networking

1. Connect Android to Wi-Fi. In **⋮ → Wi-Fi and downloads**, choose **Enable Palm networking**. This setting starts off for each ROM and display profile. Reopen any Palm app that was already running.
2. Choose **Install Net Check in Palm OS** from the same menu. Return to Palm Home and look in **Unfiled** or **All**. Open **Net Check** to run a DNS lookup and HTTP HEAD request to example.com on port 80. A response confirms HTTP connectivity. A captive portal can also answer this request.
3. **Palm network diagnostics** shows lookup and connect calls, byte counts, live sockets and the last error since process start. Disabling networking or losing the active Wi-Fi connection closes the bridge sockets. Reopen the Palm app after reconnecting. Live connections cannot be restored from session files.

The bridge handles 68K applications that find `Net.lib` through SysLibFind. It supports IPv4 name lookup, common service names, outbound TCP and UDP, select, nonblocking I/O, basic socket options and scatter/gather transfers. The virtual interface uses a binary connected indicator for signal coverage. Android routes the traffic using the default network while reporting active Wi-Fi. This is not a binding to a particular radio. Only enable it for trusted Palm software. Apps can reach LAN services, and old protocols can transmit private information without encryption. Individual blocking calls can pause the guest for up to three seconds. Android menus run separately.

**Web Pro** on the September 28 rePalm image uses the Novarra proxy at webpro.palm.com:8827. The guest exchanged HTTP data with a local test server but did not render ordinary HTML. A compatible proxy is still needed for this browser. The bridge does not add modern TLS to legacy software, implement native ARM NetLib, support inbound listening or implement HotSync. The Android HTTPS installer is independent.

The APK includes a generated Palm diagnostic, with no ROM or session. Run `python3 tools/net-check.py NetCheck.prc --host localhost --port 8080` for a custom HTTP endpoint. The normal host suite covers NetLib in isolation. With `PALMOS_TEST_ROM` set to the September image the suite also installs and launches Net Check, verifies the request and reply on a loopback server, and checks socket cleanup. No external network or personal session is used by that test.

## Version 0.4.1 launcher battery display

The September 28, 2026 rePalm PV launcher's battery drawing routine checks dock status before requesting battery percentage. Its original always-powered result masks the level. For this verified image, only that launcher's dock query now follows the Android power connection. Unplug the USB cable to see the gauge, or connect external power to see the lightning bolt. The Android battery menu shows the numeric percentage in either state. The launcher polls periodically, including after session restore. Other ROMs and other dock callers keep their original behavior.

To exercise the actual guest UI, run `PALMOS_TEST_ROM=/path/to/repalm-paravirtualized-09282026.bin bash tools/host-check.sh`. The optional test uses a disposable full-size profile, calibrates the digitizer, checks the guest framebuffer through power changes and reloads the saved session in a second process. No ROM or session is included.

## Version 0.4.0 platform generalization

- Public app name is **PalmOS Android**; no model or manufacturer is required. The physical Dell remains the reference device, with 32-bit x86, API 19, the same screen profiles and the same key handling.
- **In-place upgrade:** the application ID `com.palmosdell.launcher`, Java activity identifier, Android preferences, ROM and session file names and card layout remain unchanged. The old internal identifier is deliberate. Install with the existing signing key, not an unrelated CI debug certificate. No ROM reimport or reset is intended.
- New build targets: ARMv7, ARM64, x86-64 plus the original x86. 64-bit libraries target API 21 and use 16 KiB-compatible load segments; native libraries are extracted at install. The app still uses target SDK 28 for legacy compatibility.
- Android 6+ lists the system document picker first because local Downloads browsing may be restricted. The original KitKat file-picker order and direct browsing stay the same.
- All architectures retain the rePalm ROM-specific battery integration from v0.3.4. A build or host test does not certify actual operation on every Android device.

## Version 0.2 launcher

- Press the small **⋮** control (or Android Back/Menu) to open emulator actions; the normal guest view hides Android system bars and the old button strip.
- On your Android device, press Android Home (swipe from an edge to reveal navigation) and choose **PalmOS Android**. Use **Always** only after confirming the new guest works. Open **Android → Apps and launchers** or **Android → Settings and default Home** to switch back.
- Volume Up/Down send Palm up/down by default. The menu can restore normal Android volume behavior. The real Android power button remains system-owned: screen off/background pauses the guest and saves its session/card, screen on/foreground resumes it. A separate Palm power key is available in the controls menu.
- Audio is enabled by default, with a mute toggle. It uses the guest stereo PCM queue and a dedicated Android AudioTrack thread.
- Virtual SD card: create a 64 MiB partitioned FAT16 image, import a raw 512-byte-sector card image up to 128 MiB, insert/eject it, or export it via the document picker. Data stays in the app-owned image; v0.3 can optionally place it on removable microSD. Save/eject before copying the image. A power loss between checkpoints may lose unsaved changes.
- The local file browser can read Downloads and parent folders directly (KitKat grant at install). The system picker remains available.

**Migration:** the launcher uses the new application ID `com.palmosdell.launcher` to install alongside the original `com.palmosdell` v0.1 APK rather than risk deleting its private state when the debug signing certificate changes. Load your ROM again in v0.2; v0.1 guest data remains in v0.1. No automatic cross-app data migration is attempted. Keep the original installed until you are satisfied with the new version.

## Version 0.3 hardware integration

- **Physical microSD:** in SD card / microSD, eject the Palm card, choose backing storage and select the writable removable Android app directory. The current card image is copied (the source is retained), and PalmOS continues to see a 64 MiB FAT16 card or an imported raw image up to 128 MiB. This is not USB-style raw access to the whole physical card; Android owns its actual filesystem. A marker identifies the backing image to guard against accidental writes after changing physical cards. Eject the Palm card before physically removing microSD. If removed while mounted, use Rescue image to internal storage; a failed save is not reported as successful. The local picker can also browse the removable volume for ROMs, PRC/PDB files and images. Device-specific external-storage access must be tested on the Dell.
- **Battery:** Android's sticky battery broadcast supplies percentage, voltage and plugged-in state. The menu displays actual host status, and ARM SysBatteryInfo/SysBatteryInfoV20 return patches expose it to PalmOS callers (read operations only). The synthetic ARM syscall test verifies the output fields; actual guest status-bar refresh and any ROM-specific HAL calls remain to be verified.
- **Wi-Fi:** the menu shows Android connectivity, opens the system Wi-Fi settings or PalmDB in the Android browser, and can download a direct HTTPS PRC/PDB URL and install it without exiting the launcher. The download runs on a separate worker, validates normal Android TLS, limits redirects and size, and does not bypass certificate validation. Old KitKat TLS/certificate support may limit sites. Guest NetLib support was added in 0.5.0.
- **Performance:** a reusable JNI framebuffer transfers only dirty rows, and the Android bitmap copies those rows instead of copying a new full-screen array at every refresh. Pending pen move events are coalesced. Balanced mode targets a 93% load budget with a 100 MHz guest cycle limit; optional fast mode allows up to 97% and 180 MHz. These are limits, not guaranteed throughput. Fast mode can consume more battery and heat. Revert to balanced if audio or UI responsiveness suffers.
- **Upgrade:** v0.3 retains the v0.2 application ID and session/image format. Use the same development signing certificate for an in-place update; no reset or ROM reimport should be required. Save the guest first.

## Version 0.3.1 fullscreen performance and key handling

- **Display profiles:** select **Palm system → Display profile**. The original 480×720 mode remains the default and retains the existing guest ROM, session, card and preferences. Choose 320×480 for a compact screen with 56% fewer guest pixels, especially useful for apps that collapse the Graffiti input area. The compact profile uses its own ROM copy, session, SD image (including separate removable-media filenames) and settings; installed apps are not copied across profiles. The launcher saves the current guest before switching, closes, and must be reopened. Switch back at any time. No existing session is resized in place.
- **Display refresh:** 30 fps presentation by default, selectable 60 fps under **Preferences → Refresh rate**. Guest CPU emulation and touch polling cadence are unchanged; skipped frames retain dirty rows for the next draw. Pending touch moves are coalesced.
- **Physical buttons:** one short Palm up/down pulse per completed Android volume press, regardless of hold duration. Repeated down events and duplicate releases are ignored; same-direction bounce within 150 ms is suppressed. Android volume mode remains available.
- **Upgrade:** same signing key and application ID as v0.3. Device responsiveness is not yet measured. Fullscreen applications still execute in the emulated CPU; a lower guest resolution reduces the workload rather than guaranteeing a specific speedup.

## Version 0.3.2 Palm branding

- A black startup screen with a blue Palm-inspired medallion remains visible until the first guest framebuffer is rendered. The same original tribute artwork is used for the launcher icon.
- Open **⋮ → Android → Palm lock-screen wallpaper**, review the preview and select **Apply**. Android 4.4 (API 19) exposes a shared system wallpaper, so this also changes the Android Home wallpaper. Some OEM keyguards may use a separate background. Android 7+ uses the separate lock-wallpaper API. No PIN, pattern, keyguard, power button or unlock behavior is changed. The wallpaper is never applied automatically. Restore your previous wallpaper through Android Settings if desired.
- The artwork is an independently drawn tribute, not official Palm artwork or an indication of endorsement. The source generator is `tools/BrandArt.java`.
- This version changes Java and resources only; session data, native emulator and signing identity are unchanged. For a local Java/resource-only build, `PALMOS_PREBUILT_NATIVE_LIB` can select a previously compiled matching x86 core; CI still builds the native library from source. Lock-screen appearance needs verification on the physical Dell.

## Version 0.3.3 battery diagnostics and ROM library (battery hooks superseded in 0.3.4)

- **Palm system → ROM library** lets you import another compatible `.bin` or `.rom` while a guest is running. The selected file is checked before switching, stored as a new guest, and the current session/card is saved before restarting. Each guest has its own full/compact profile, private session and card image, preferences and unique removable microSD filename. The original installation retains its existing filenames and data. Return to it using the ROM library. Imported files are retained if a guest cannot boot. Keep backups; multiple sessions consume storage.
- ROM file extension alone does not establish compatibility. The current ARM PV core still requires a rePalm paravirtualized image; recognized Tungsten E2/FrankenE2 NOR ROMs require additional matching NAND support, and classic 68K Palm ROMs require a separate emulator integration. Unsupported files are rejected without replacing the running guest.
- **Battery:** the public ARM battery API now returns a compatibility voltage proportional to actual charge (3.70–4.20 V); read-only PACE calls that request only percentage/plug status/voltage are handled directly as well. Android's instantaneous voltage remains separate in diagnostics. The method follows the [rePalm author's discussion of Palm OS 5 battery compatibility](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm). The undocumented HAL/V40 entry points are counted, not modified, until their ABI can be established for the ROM in use. Tap the Android battery menu entry for call counts and applied updates, and enable **Show Android battery overlay** for an accurate, clearly labelled host indicator if the guest launcher uses an unhandled battery path.
- Hardware guest icon behavior and actual alternate-ROM boot/switching still require on-device testing.

## Version 0.3.4 native battery driver

- Verified September 28, 2026 rePalm PV ROM (MD5 `da381712ae4187bdb0a59f1baf470200`): replace the driver's two constant readings (88% and unplugged) in the emulator's execution shadow with the Android host's current charge percentage and plug state. Native thresholds, state and compatibility voltage calculations remain in the ROM.
- Invalidate the decoded instructions on host battery changes. The original ROM and saved-session identity are unchanged. Other ROMs are not modified by unverified battery API intercepts; use the optional Android overlay on those images.
- Diagnostics distinguish recognized ROMs, driver updates and API call counts. The guest launcher may cache its battery display; leave and reopen the launcher to request a fresh reading. The physical tablet still needs verification. Optional headless verification of the real driver: after `bash tools/host-check.sh`, run `javac -cp host-build/classes -d host-build/classes tools/RealRomBatteryCheck.java` and `java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.RealRomBatteryCheck /path/to/repalm-paravirtualized-09282026.bin`. The probe operates on a disposable guest and does not save it.

## Install on Android (including the Dell)

1. Back up any important data. Enable Developer options and USB debugging; connect the tablet.
2. Verify model and ABI with `adb shell getprop ro.product.model`, `adb shell getprop ro.product.cpu.abi` and `adb shell getprop ro.build.version.sdk`. For the original Dell, expect Venue 7, `x86`, `19`; use the appropriate ABI on other models.
3. Install the APK: `adb install -r PalmOS-Android-0.4.1-x86-debug.apk`.
4. Obtain a compatible rePalm paravirtualized ROM you are authorized to use. No ROM is bundled. See the [rePalm project](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm) and [CloudpilotEmu documentation](https://github.com/cloudpilot-emu/cloudpilot-emu#paravirtualization) for format/project information.
5. Copy your ROM to Downloads (`adb push my-repalm.rom /sdcard/Download/`), open PalmOS Android, tap **⋮**, select **Open ROM**, then **Import ROM (.bin / .rom)**. The first boot may take time. Grant no root access.
6. Use the touchscreen and controls menu; select **Install PRC / PDB** to import a Palm application/database once the guest UI is initialized. Save before leaving. The app attempts to save when backgrounded and restores its private session on restart.
7. For diagnostic logs: `adb logcat -s AndroidRuntime libc DEBUG` and `adb shell dumpsys package com.palmosdell.launcher`.

The app stores guest ROMs and sessions in its sandbox. To start with another ROM, import it through the ROM library rather than clearing app data. Uninstalling removes the launcher, but an applied system wallpaper remains until changed in Android Settings.

## Testing status

Version 0.1 booted genuine rePalm on a physical Dell Venue 7 3730. Version 0.2 has been demonstrated by the owner on the physical Dell. The owner reported fullscreen performance and excessive volume-button navigation in v0.3. Version 0.3.1 has not yet been tested there. Host JNI smoke tests passed for invalid-ROM rejection and an original minimal ARM guest (an infinite branch with a synthetic PV header), including save and restore in a new process. A separate local build with NDK r25c and API 19 successfully compiled the x86 native library and packaged a signed debug APK; `aapt` reported API 19 and x86, and `apksigner` verified v1 signing for KitKat. The current synthetic ARM fixture checks unknown battery APIs remain unmodified, RGB565 conversion and dirty-row transfer, including skipped rendering. Card image creation, mount, save/restore, eject/remount, rescue snapshot and backing-file copy are checked independently. Actual guest battery UI, removable media and host downloads still require hardware testing. The firmware and proprietary guest software are deliberately not distributed here.

Locally built debug packages can have different signing keys; GitHub Actions releases require the original certificate. Android requires uninstalling a package before switching keys (this erases its private guest session). Keep and reuse the development signing keystore for future updates. `PALMOS_SIGNING_KEYSTORE` selects a persistent local development keystore for `tools/build-apk.sh` (default password `android`, alias `androiddebugkey`; never commit the key).

## Sources and licensing

- [Dmitry Grinberg's rePalm](https://dmitry.gr/?r=05.Projects&proj=27.%20rePalm)
- [CloudpilotEmu](https://github.com/cloudpilot-emu/cloudpilot-emu), pinned to `cfb42062b61ce769b85d0ea459e4aaa5dfcd8036` by `tools/fetch-upstream.sh`. This repository contains the Android bridge and build instructions; the fetch script retrieves the corresponding upstream core source. The upstream license is GPL-3.0-or-later. Project code is distributed under GPL-3.0-or-later; no rights in a proprietary PalmOS ROM are granted.

## Guest audio timing and ROM halt diagnostics (0.9.2)

Android audio muting and playback lifecycle no longer switch the guest PCM clock between sample rates. The virtual PCM device runs at a consistent rate while muted samples are discarded. For the verified September 2026 PV ROM, the guest execution diagnostics also recognize the self-branch at ARM PC 0x10004E58 (Thumb PC 0x10004E59), mute abandoned audio, and show LR and SP for follow-up debugging. This is a targeted stability change; the underlying device-specific ROM halt has not yet been reproduced on the host. An active session is reset only on request. Reopening a snapshot at the verified audio halt automatically restarts Palm OS with restored RAM. Ordinary menu waits never trigger this recovery. The app releases held inputs on pause, restore and reset, retains a previous checkpoint, and preserves damaged sessions as .failed-* files. If the mounted microSD is unavailable during reset, the app saves a private .recovery image and keeps the live card mounted for later synchronization.
