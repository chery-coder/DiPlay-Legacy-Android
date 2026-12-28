<div align="center">
  <img src="site/assets/icon.png" width="72" height="72" alt="DiPlay icon" />
  <h1>DiPlay Legacy Android</h1>
  <p>
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases/latest"><img src="https://img.shields.io/github/v/release/chery-coder/DiPlay-Legacy-Android?label=release" alt="Latest release" /></a>
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases"><img src="https://img.shields.io/github/downloads/chery-coder/DiPlay-Legacy-Android/total" alt="Downloads" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License: GPL-3.0" /></a>
  </p>
  <p>
    <!-- readme-languages-start -->
    <strong>English</strong> · <a href="README.zh-CN.md">简体中文</a>
    <!-- readme-languages-end -->
  </p>
  <p>
    <a href="https://chery-coder.github.io/DiPlay-Legacy-Android/">Download &amp; Website</a> ·
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/releases">GitHub Releases</a> ·
    <a href="https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases">Gitee Releases</a> ·
    <a href="https://github.com/chery-coder/DiPlay-Legacy-Android/issues/new/choose">Report a Problem</a> ·
    <a href="https://t.me/+FQCcR9w17mJkM2Q0">Telegram Group</a>
  </p>
</div>

> This project is deeply refactored from [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay) for legacy and aftermarket Android automotive head units.
>
> **Positioning difference from upstream**:
> - Upstream DiPlay requires **Android 7.0+ (API 24)** in recent releases and primarily targets modern 64-bit BYD platforms.
> - This project lowers the installation floor to **Android 4.2+ (API 17)** with dedicated engineering for **Android 4.4 KitKat (API 19) through Android 6.0**, legacy 32-bit automotive SoCs (`armeabi-v7a`, `x86`, Allwinner T3, MediaTek MT3561 / AC8227L, Rockchip, Spreadtrum), Linux `usbfs` driver conflict recovery, external USB Bluetooth HCI dongles, and proprietary OEM Bluetooth stacks (such as Hangsheng HSAE on Dongfeng Nissan).
>
> Upstream project: https://github.com/shihabal3amri/DiPlay

**Wired and wireless CarPlay plus multi-protocol Android phone integration (Android Auto, ICCOA CarLink, Huawei HiCar, and Baidu CarLife+) for legacy Android head units and compatible BYD vehicles.** Independent app package: `com.shihab.diplay`.

**Verification boundary — minimum installable SDK is not a universal hardware guarantee:** Legacy adaptations (such as Allwinner T3 / Android 4.4) combine API-level compatibility guards, unit/emulator verification, and community field fixes across specific firmware builds. A locally signed challenge from the bundled experimental accessory identity does not guarantee acceptance on every iPhone or future iOS release. See [T3 Android 4.4 validation notes](docs/T3-ANDROID44-VALIDATION.md) and [validation records](docs/VALIDATION.md).

![DiPlay home](site/assets/home.png)

---

<!-- release-version-start -->
## Current release — v0.4.25

- **Package**: `DiPlay-v0.4.25-legacy-release.apk` (universal 4-ABI signed APK + `.sha256` checksum)
- **Downloads & Notes**: [GitHub Release v0.4.25](https://github.com/chery-coder/DiPlay-Legacy-Android/releases/tag/v0.4.25) · [Gitee Release v0.4.25](https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases/tag/v0.4.25) · [v0.4.25 Release Notes](docs/RELEASE-NOTES-0.4.25.md) · [Full Changelog](CHANGELOG.md)
<!-- release-version-end -->

Install on the **car head unit**, not on the phone. No jailbreak, external CarPlay dongle, Mac, user account, or remote authentication server is required. Core CarPlay and Android projection work without ADB; optional BYD dashboard, battery, wheel-speed, and parked-video integrations use ADB where supported.

- **Broad Android & CPU coverage**: Installs on Android 4.2+ (API 17), actively targeting Android 4.4–6.0 legacy head units as well as Android 7.0–16 systems across `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86`.
- **Flexible wireless & wired transports**: Supports USB wired CarPlay, built-in Car Hotspot (with no-ADB auto-start across Android 4.2–16 where permitted), Wi-Fi Direct (including [Android 9 legacy Wi-Fi Direct](docs/ANDROID9_WIFI_DIRECT.md)), [Existing Wi-Fi / Same LAN](docs/EXISTING_WIFI.md), and an experimental root `hostapd` mode.
- **Audio, display & clock hardening**: Independent 4-channel volume sliders (media, navigation, call/Siri, ducking attenuation ratio), `100 ms` low-latency wireless audio buffering, Android 4.2 LPCM / software-decode fallbacks, scheduled or Amap Auto / CarPlay-linked day-night themes with iAP2 `DeviceTimeUpdate` (`0x4E0B`) and GPS/NTP offline clock calibration, and legacy reverse-camera cold-start decoder recovery.
- **Local privacy-first diagnostics**: Save diagnostic reports locally (automatically mirrored to `/mnt/sdcard/DiPlay/` and attached USB/SD storage); logs are never uploaded automatically.

This is **not an Apple-, Google-, or Huawei-certified product**. Release APKs bundle local runtime authentication assets (including an experimental CarPlay accessory identity recovered from public firmware) that are excluded from the public git tree; acceptance across future OS updates and all head-unit firmwares is not guaranteed. Android Auto support is built from the open-source DiAuto / Open Headunit receiver merged into this app.

---

## Core Legacy Enhancements & Features

Compared with upstream builds focused on Android 7.0+ and modern 64-bit platforms, this project adds deep system-level compatibility for older head units:

### 1. Deep Legacy Android Adaptation (Android 4.2 – Android 7.0)
- **System floor lowered to Android 4.2 (API 17) / Android 4.4 (API 19)**:
  - Fixes pre-Android 7.0 startup crashes (`NoSuchFieldError` on `Configuration.locales`).
  - Fixes pre-Android 6.0 `NoSuchMethodError` crashes on `Context.getSystemService(Class)`.
  - Fixes pre-Android 5.0 `Theme.Material` inflation failures with clean Holo theme fallbacks and readable light/dark dialogs across API 17–37.
  - Supports legacy Bluetooth discovery without `BluetoothLeScanner`, plus manual Bluetooth MAC pairing.
  - Automatically falls back from BYD custom audio streams (stream 14) to standard `STREAM_MUSIC` on AOSP head units, with `AudioTrack.getAudioAttributes()` guards and API 17 LPCM / software AAC fallbacks.

### 2. Dual APK Signing (v1 JAR + v2 APK Signature)
- Modern v2-only APKs fail on Android 4.4–6.0 with *"There was a problem parsing the package"*.
- Every official release is signed with both **v1 (JAR)** and **v2 (APK Signature Scheme v2)** using a pinned release certificate (`v0.2.21+`), enabling direct in-place upgrades across releases.

### 3. Universal Multi-Architecture Native Libraries (Including 32-Bit SoCs)
- Ships native binaries for all 4 Android ABIs in one APK: `armeabi-v7a` (32-bit ARM), `x86` (32-bit Intel), `arm64-v8a`, and `x86_64`, aligned for both 4 KiB legacy pages and 16 KiB modern kernels.

### 4. Built-in Offline Authentication & Media Pipeline
- Official release builds bundle offline authentication assets so no external authentication server or hardware dongle is required.
- Includes 4-stream independent volume & navigation-ducking sliders, `100 ms` low-latency wireless audio synchronization, and legacy reverse-camera SurfaceView/decoder cold-start recovery.

### 5. Low-Level USB Conflict Recovery (`usbfs`)
- **Automatic kernel driver detach (`EBUSY` / errno 16)**: Detects busy USB interfaces when switching iPhone to Configuration 6, issues `USBDEVFS_DISCONNECT` to unbind competing kernel drivers, and retries cleanly.
- **Single file-descriptor sharing for Allwinner T3**: Shares one authorized USB device descriptor across USBMUX and NCM channels to avoid `ENOENT` / `EBUSY` failures on second `openDevice` calls.

### 6. External USB Bluetooth HCI Driver & OEM Proprietary Bluetooth Stacks
- **Userspace USB Bluetooth HCI stack**: Supports plug-and-play external USB Bluetooth adapters (CSR8510, Realtek, Actions ATS2851 / UGREEN CM591, etc.) on head units whose built-in IVT/BlueSoleil Bluetooth cannot establish standard CarPlay RFCOMM/IAP2 profiles.
- **Dongfeng Nissan Hangsheng (HSAE P170/P660) hybrid adapter**: Dynamically binds Hangsheng AIDL services (`com.hsae.bluetoothservice` / `com.anwsdk.service`) on Nissan Qashqai, Sylphy, X-Trail, and Teana head units while falling back transparently to standard Android Bluetooth on all other devices, plus Linux 4.9 hotspot IPv6 blackhole routing fixes.

### 7. Multi-Protocol Phone Integration & Vehicle Features
- Choose **iPhone (CarPlay)** or **Android** during first-run setup or anytime in **Settings → Connection**:
  - **Apple CarPlay**: Wired USB and wireless (Car Hotspot, Wi-Fi Direct, Existing Wi-Fi / Same LAN).
  - **Android Interconnect**: Merged **Android Auto** receiver (`:autoreceiver`), **ICCOA CarLink**, **Huawei HiCar** (OpenHC stack), wireless **Baidu CarLife+**, and zero-install browser screen mirroring.
- **Vehicle integration**: BYD HUD turn-by-turn arrows, distance, and street names on verified DiLink firmware ([BYD navigation notes](docs/BYD_NAVIGATION.md)), steering-wheel key mapping, and CarPlay / Amap Auto synchronized day-night themes even on offline head units whose RTC resets on boot.

---

## Important Installation & Upgrade Notes

> [!IMPORTANT]
> **Uninstall conflicting builds from other sources first!**
>
> Android requires identical signing certificates for in-place APK upgrades:
> 1. Upstream DiPlay, third-party forks, debug builds, and this project use **different signing keys**.
> 2. If another DiPlay build is already installed, Android will report **"App not installed / Package conflicts with an existing package"**.
> 3. **Solution**: Uninstall the old DiPlay build once in your head unit's **App Manager**, then install the latest release APK from this repository. All subsequent releases from this repository share the same signing certificate and upgrade directly in place.

> [!TIP]
> **Check your head unit's real Android OS version (if package parsing fails)**:
> Many aftermarket head units display spoofed system versions in Settings (for example showing "Android 10 / 11 / 12" on top of real Android 4.4, 5.1, or 6.0).
> If installation fails, inspect the genuine Android version and API level using [@493330227-wq](https://github.com/493330227-wq)'s tool:
> 👉 **[headunit-version-inspector](https://github.com/493330227-wq/headunit-version-inspector)**

### Universal Single-APK Package
Every release ships **one universal APK** bundling `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86` native libraries. Android automatically selects the matching ABI at install time — Allwinner T3, AC8227L, Spreadtrum, MediaTek 32-bit units, and Intel x86 units all use the same APK without guessing chip variants. Per-ABI split packages are intentionally omitted unless a future device constraint requires them.

---

## Connection & Troubleshooting Guide

### Wired (USB) Connection
1. **Stop pre-installed projection daemons first**:
   - Many legacy head units ship with background daemons such as **EasyConn (亿连)**, **CarLife**, or **Zlink** that immediately claim the iPhone's USB interface on boot.
   - Open your head unit's **Settings → Apps**, **Force Stop** (or disable auto-start for) those built-in projection apps before using USB CarPlay.
2. **Connection steps**:
   - Unplug the phone cable first.
   - Open DiPlay so it enters the waiting screen.
   - Plug the phone into the head unit's **USB data/OTG port** (not a charge-only port).
   - Tap **Trust** when prompted on the iPhone, and approve any USB permission dialog on the head unit.

### Wireless Connection
- Supports **Car Hotspot**, **Wi-Fi Direct**, and **Existing Wi-Fi / Same LAN** (plus experimental Root `hostapd` in **Settings → Advanced**).
- On legacy head units without BLE scanning support, enter the head unit's Bluetooth MAC address manually in Settings, or plug in a supported external USB Bluetooth dongle.

---

## Documentation & Supported Languages

- [Install and connect](docs/INSTALL.md)
- [Compatibility and troubleshooting](docs/COMPATIBILITY.md)
- [Existing Wi-Fi / Same LAN setup](docs/EXISTING_WIFI.md)
- [Smooth wireless CarPlay](docs/SMOOTH_WIRELESS.md)
- [Android 9 Wi-Fi Direct notes](docs/ANDROID9_WIFI_DIRECT.md)
- [BYD HUD & cluster navigation](docs/BYD_NAVIGATION.md)
- [Allwinner T3 / Android 4.4 validation](docs/T3-ANDROID44-VALIDATION.md)
- [Android mode design](docs/ANDROID_MODE.md) · [DiAuto merge notes](docs/AA_MERGE_M0.md) · [Phone link protocols](docs/PHONE_LINK_PROTOCOLS.md)
- [Hardware & emulator validation](docs/VALIDATION.md)
- [Privacy and diagnostic reports](docs/PRIVACY.md)
- [Build from source](docs/BUILD.md) — select `mobile` for the main DiPlay app (`maphost` and `home` are sample targets)
- [Release changelog](CHANGELOG.md)
- [Credits and third-party licenses](docs/THIRD_PARTY_NOTICES.md)

### Supported Languages
- **Repository README editions**: [English](README.md) · [简体中文](README.zh-CN.md)
- **App UI & Release Website editions (7 languages)**:
  [English](https://chery-coder.github.io/DiPlay-Legacy-Android/) ·
  [简体中文](https://chery-coder.github.io/DiPlay-Legacy-Android/zh-Hans/) ·
  [繁體中文（台灣）](https://chery-coder.github.io/DiPlay-Legacy-Android/zh-Hant/) ·
  [العربية](https://chery-coder.github.io/DiPlay-Legacy-Android/ar/) ·
  [Русский](https://chery-coder.github.io/DiPlay-Legacy-Android/ru/) ·
  [Українська](https://chery-coder.github.io/DiPlay-Legacy-Android/uk/) ·
  [Español](https://chery-coder.github.io/DiPlay-Legacy-Android/es/)

Traditional Chinese uses Taiwan phrasing while recognizing Hong Kong, Macao, and explicit `Hant` selections. Choose the display language in DiPlay Settings; on Android 13+, it stays synchronized with Android's per-app language preference.

---

## Community & Feedback

- **Telegram Community**: Join our [Telegram group](https://t.me/+FQCcR9w17mJkM2Q0) for troubleshooting and discussion.
- **Issues & Bug Reports**: Open or comment on issues via [GitHub Issues](https://github.com/chery-coder/DiPlay-Legacy-Android/issues) or [Gitee Issues](https://gitee.com/JingRuirui/DiPlay-Legacy-Android/issues).
- **Attach Diagnostic Reports**: Reproduce the issue on the **current release**, then export logs via **Settings → Diagnostics → Save diagnostic report** (automatically copied to `/mnt/sdcard/DiPlay/` and attached USB/SD drives; Android 10+ also writes to `Downloads/DiPlay`). Review the `.txt` file, redact any hotspot password, and include your vehicle/head-unit SoC, real Android version, phone model, OS version, connection mode, and failure timestamp.
- **Contributions Welcome**: Pull Requests improving compatibility across legacy automotive SoCs and custom ROMs are warmly welcomed!
- ⭐ **Support**: If DiPlay breathes new life into your car head unit, please give the repository a **Star**!

---

## Source, Credits & License

- Based on [xcertplay](https://github.com/shilapi/xcertplay) and [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay), licensed under [GNU GPL v3.0](LICENSE).
- The home/settings UI and the merged `:autoreceiver` Android Auto module adapt [DiAuto](https://github.com/shihabal3amri/DiAuto) / Open Headunit under [GNU AGPL v3.0](docs/licenses/DiAuto-AGPL-3.0.txt); full attributions and dependency notices are maintained in [docs/THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md). Preserve these notices when redistributing modifications.
- The public repository provides the complete source code corresponding to every release, with one explicit exception: local runtime authentication assets provisioned at release build time are excluded from the public git tree, so a clean source-only build does not reproduce offline accessory authentication without user-supplied material (see [docs/BUILD.md](docs/BUILD.md) and [docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md)).
- CarPlay is a trademark of Apple Inc., Android Auto is a trademark of Google LLC, HiCar is a trademark of Huawei Technologies Co., Ltd., and CarLife is a trademark of Baidu, Inc. This is an independent research and compatibility project with no affiliation with or endorsement by Apple, Google, Huawei, Baidu, or BYD.
