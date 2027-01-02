# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](README.md) | **English** | [한국어](docs/README.ko.md) | [简体中文](docs/README.zh-CN.md) | [繁體中文](docs/README.zh-TW.md) | [Русский](docs/README.ru.md) | [Português (BR)](docs/README.pt-BR.md) | [Bahasa Indonesia](docs/README.id.md) | [Türkçe](docs/README.tr.md) | [Español](docs/README.es.md)

An Android app and Vector (Xposed) module that streams Android audio to a HomePod / HomePod mini over **AirPlay 2**. Requires **Android 15 (API 35) or later**.

HomePod Bridge works on Galaxy (One UI) and AOSP-based Android devices from other manufacturers (such as arrows). It never modifies or hooks playback apps like Apple Music. It registers HomePods as Android media routes, captures audio through System UI, and streams it over AirPlay 2. Normal streaming does not use the microphone. Only an explicit development latency test accesses it briefly, and microphone audio is never sent to HomePod.

---

## Key Features

- **System Media Output & Cast Integration**
  - Publishes HomePods as Android media routes so you can connect and switch back to the phone from the system Media Output picker or Apple Music's cast list.
- **Two Capture Scopes**
  - **Selected app**: Forwards media audio from the chosen app only.
  - **Whole device**: Forwards playback across apps (music, video, games, browsers, notifications) while excluding microphone and call audio.
- **Low-Latency to Ultra-Low-Latency Streaming**
  - Supports native low-latency PCM (`ct=1`) and ALAC (`ct=2`).
  - Supports HomePod low-latency Ambient sessions (Ambient LLVAD) for substantially lower latency.
  - **Ultra-Low Latency mode** provides a single target-latency input (`10–2000 ms`) and slider (`40–200 ms`, 1 ms step, default `80 ms`) for quick tuning to your Wi-Fi environment.
- **Wi-Fi Latency Optimization & Automatic Sleep Power Saving**
  - Automatically enables WMM voice-priority QoS (DSCP EF / AC_VO) and Wi-Fi low-latency mode in Low-Latency and Ultra-Low-Latency profiles.
  - On rooted devices, forces system Wi-Fi low-latency mode only while streaming to reduce dropouts during background playback and when the screen is off.
  - **Automatically pauses forced Wi-Fi low-latency after 15 seconds of continuous silence while the screen is off**, and **instantly resumes without reconnecting or resetting volume** as soon as the screen turns on or any audio plays (music, games, video, browser, notifications).
- **Hardware Volume Keys & System Volume Panel**
  - In whole-device mode, phone volume controls steer HomePod volume through System UI APIs without an accessibility service.
- **Now Playing Metadata & Power-Efficient Polling**
  - Sends track title, artist, album, artwork, and playback position to HomePod (also visible when inspecting HomePod from an iPhone).
  - Metadata polling is power-optimized: 15-second cadence while a session is established and stepped backoff when no session is active to avoid unnecessary wakeups.
- **Automatic Device Adaptation**
  - Uses the dedicated low-latency HAL capture path and short mixer period (~1.09 ms) on compatible rooted AIDL Audio HAL devices.
  - On HIDL Audio HAL devices or 48 kHz-only `r_submix` configurations, automatically falls back to the System UI capture path with real-time 48 kHz → 44.1 kHz resampling.
- **Full 10-Language Localization**
  - Available in English, Japanese, Korean, Simplified Chinese, Traditional Chinese, Russian, Portuguese (Brazil), Indonesian, Turkish, and Spanish, with Android per-app language settings (`locales_config.xml`) support.

---

## Requirements

- **OS / ABI**: Android 15–17 (API 35–37), `arm64-v8a` only
- **System Integration (recommended)**: Vector (or compatible Xposed framework) scoped to **System UI (`com.android.systemui`)** only
- **Root Access (optional, recommended)**:
  - System-wide Wi-Fi forced low-latency mode and automatic sleep power saving
  - Direct local-network routing when a VPN is active
  - Dedicated HAL capture path and short mixer period on compatible AIDL Audio HAL devices
- **Standard Sharing (without module)**: Works via Android's consent-based audio-sharing prompt inside the app (without Now Playing metadata or hardware volume-key integration)
- **Receiver**: A HomePod / HomePod mini on the same local network configured to allow AirPlay connections on that network
- **Not supported**: HomePod stereo pairs, password-protected receivers, IPv6-only networks

---

## Setup

For either mode, first install the signed release APK for the latest stable version (`v0.2.39`) from [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest).

### System Integration Mode (Recommended, Android 15–17)

1. Enable **HomePod Bridge** in Vector and select only **System UI (`com.android.systemui`)** as its scope.
2. Reload System UI (using GalaxyReload on Galaxy, or by restarting System UI / rebooting on other devices).
3. If you want root features (Wi-Fi forced low-latency, VPN bypass, dedicated HAL capture), grant root permission to HomePod Bridge in KernelSU / Magisk.
4. Open HomePod Bridge (on Android 17, grant local-network access when prompted).
5. Tap **Start audio sharing** and tap **Connect** next to a HomePod (or pick it directly from the system Media Output picker or Apple Music's cast list).
6. Connections always start **muted (0%)**. Adjust volume in the app or with the system volume controls.

### Standard Sharing Mode (Without Module)

Tap **Start audio sharing**. If system integration is unavailable, choose **Use standard sharing** in the dialog that appears. Approve Android's sharing prompt and select a HomePod in the app. Depending on Android's routing rules, audio may also play from the phone speaker.

---

## App Layout & Settings

The app uses Material 3 throughout and has four tabs labeled **Connect** (Connection), **Audio**, **Tune** (Adjustments), and **Diagnostics**.

- **Material You** is on by default in the **Tune** tab. On supported devices, Dynamic Color matches the app's colors to your wallpaper. The app uses the standard blue theme when you turn this off or when your device doesn't support Dynamic Color.
- **Tune → Open-source licenses** opens a full-screen list where you can browse and search licenses for the app and its open-source libraries together. Select an entry to read the full text on the details screen. Tap **Copy** to copy it to the clipboard.

---

## Audio Profiles & Latency

| Profile | Description |
| --- | --- |
| **Standard** | `150 ms` pre-send buffer, `10 ms` standard capture, `1500 ms` receiver target for maximum stability. |
| **Low latency** | `0 ms` pre-send buffer, comfortable `100 ms` receiver target, `88-frame` packets, automatic WMM priority & Wi-Fi low-latency. Uses dedicated HAL capture and ~`1.09 ms` mixer period on compatible rooted devices. |
| **Ultra-low latency** | `0 ms` pre-send buffer, `88-frame (2.00 ms)` packets, native low-latency PCM, Ambient LLVAD session, automatic Wi-Fi low-latency. Adjust target delay directly under **Audio** via the numeric input (`10–2000 ms`) or slider (`40–200 ms`, default `80 ms`). |
| **High quality / lossless** | Preserves `44.1 kHz / 16-bit` stereo with generous `150 / 10 / 1500 ms` stability margins. |
| **Fully manual** | Disables preset overrides. Configure each parameter under **Tune → Manual settings** and tap **Apply** to reconnect once. Saved manual values persist across profile switches. |

### Manual Parameters

| Setting | Supported range |
| --- | --- |
| Pre-send buffer | `0–300 ms` |
| Standard capture block | `2–40 ms` |
| Dedicated-path mixer period | `1.09–21.04 ms` (rounded to nearest of 21 supported steps) |
| Dedicated capture wait target | `1.45–18.14 ms` (`64–800` frames) |
| Standard-path phone buffer target | `0` (disabled), `928`, or `1856` frames |
| Frames per packet | `44`, `88`, or `352` (standard and fallback paths use `88` for low latency and `352` otherwise) |
| Audio format | Uncompressed (native low-latency PCM `ct=1` or ALAC `ct=2`) / lossless ALAC compression |
| AirPlay session type | Standard media / low-latency Ambient (Ambient LLVAD; auto-falls back if unsupported) |
| Receive wait min/max & playback offset | `0–2000 ms` each (max ≥ min) |

> [!NOTE]
> The usable lower latency limit depends on your Wi-Fi network and receiver (values below ~`55 ms` commonly produce silence, and smaller values are more sensitive to jitter). Configured timing targets are not total end-to-end speaker latency measurements.

---

## Diagnostics

The **Diagnostics** tab displays connection preparation stages, UDP send errors, retransmissions, late handoffs, estimated pipeline transit time, and Wi-Fi low-latency state (including active vs. idle sleep power-saving). Unmeasured segments such as one-way Wi-Fi propagation and HomePod internal processing are clearly marked as unmeasured rather than summed from buffer targets.

---

## Startup & Update Compatibility

- **First unlock after boot**: Hook initialization waits event-driven for the first user unlock after boot and never repeats on ordinary screen locks, preserving sleep power-saving and security.
- **System UI crash protection** (`SystemUiCrashGuard`) automatically pauses HomePod Bridge's System UI hooks if it detects 3 unexpected System UI exits within 10 minutes.
  - When protection activates, check the banner on the **Connect** tab or go to **Tune → System UI crash protection** to see the status.
  - To resume, tap **Reset protection** in either location, then reload System UI. If you update the module, OS, or System UI, reloading System UI clears the pause automatically. Use GalaxyReload on Galaxy devices.
- **After an OS or System UI update**, open HomePod Bridge once. On devices with the One UI volume library, DexKit dynamically resolves the symbols needed for volume controls. The module, OS, and System UI versions determine which cache generation to use. The app checks the integrity of cached compatibility results before reusing them.
  - If the app cannot uniquely identify a target, it automatically disables only the affected feature. On devices without the One UI volume library, it automatically falls back to the standard AOSP interfaces it detects.

---

## Development & Build

Uses JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370`, and CMake `4.1.2`.

To keep the release APK small, the build uses R8 code shrinking, resource shrinking, and native binary size optimization (`-Os`), packages native libraries only for `arm64-v8a`, and includes only the 10 supported language locales (`en`, `ja`, `ko`, `zh-CN`, `zh-TW`, `ru`, `pt-BR`, `id`, `tr`, `es`).

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

See:
- [Build environment](docs/build-environment.md)
- [Development record (Japanese)](docs/development.md)
- [Release guide](docs/releasing.md)

---

## License

Licensed under **Apache-2.0**. AirPlay 2 transport uses [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) at the commit recorded in [UPSTREAM.txt](third_party/airplay2-sender-cpp/UPSTREAM.txt). Licenses and copyright notices for Mbed TLS, the Apple ALAC codec, and other components are available under **Tune → Open-source licenses**.

No AirMusic source or APK was reused. Not affiliated with Apple, Samsung, FCNT, AirMusic, or Vector.

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
