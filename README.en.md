# HomePod Bridge

[日本語](README.md) · English

An Android app and Vector (Xposed) module that streams Android audio to a HomePod / HomePod mini over **AirPlay 2**. Requires **Android 15 (API 35) or later**.

Works on Galaxy (One UI) as well as AOSP-based Android devices from other manufacturers (such as arrows). Playback apps like Apple Music are never modified or hooked: HomePod Bridge registers HomePods as Android media routes and captures audio through System UI. Normal streaming does not use the microphone (only an explicit development acoustic latency test accesses it briefly, and microphone audio is never sent to HomePod).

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
  - On rooted devices, forces system Wi-Fi low-latency mode during active streaming to prevent off-channel scans and Wi-Fi power-save drops even with the screen off or in the background.
  - **Automatically pauses forced Wi-Fi low-latency after 15 seconds of continuous silence while the screen is off**, and **instantly resumes without reconnecting or resetting volume** as soon as the screen turns on or any audio plays (music, games, video, browser, notifications).
- **Hardware Volume Keys & System Volume Panel**
  - In whole-device mode, phone volume controls steer HomePod volume through System UI APIs without an accessibility service.
- **Now Playing Metadata**
  - Sends track title, artist, album, artwork, and playback position to HomePod (also visible when inspecting HomePod from an iPhone).
- **Automatic Device Adaptation**
  - Uses the dedicated low-latency HAL capture path and short mixer period (~1.09 ms) on compatible rooted AIDL Audio HAL devices.
  - Automatically falls back to the System UI capture path with real-time 48 kHz → 44.1 kHz resampling on HIDL Audio HAL devices or 48 kHz-only `r_submix` configurations.

---

## Requirements

- **OS / ABI**: Android 15–17 (API 35–37), `arm64-v8a` or `x86_64`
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

### System Integration Mode (Recommended, Android 15–17)

1. Install the signed release APK.
2. Enable **HomePod Bridge** in Vector and select **System UI (`com.android.systemui`)** as its scope.
3. Reload System UI (using GalaxyReload on Galaxy, or by restarting System UI / rebooting on other devices).
4. If you want root features (Wi-Fi forced low-latency, VPN bypass, dedicated HAL capture), grant root permission to HomePod Bridge in KernelSU / Magisk.
5. Open HomePod Bridge (on Android 17, grant local-network access when prompted).
6. Tap **Start audio sharing** and tap **Connect** next to a HomePod (or pick it directly from the system Media Output picker or Apple Music's cast list).
7. Connections always start **muted (0%)**. Adjust volume in the app or with the system volume controls.

### Standard Sharing Mode (Without Module)

When the System UI module is unavailable, explicitly choose **Use standard sharing** from the guidance dialog, approve Android's sharing confirmation, and select a HomePod inside the app. Depending on Android's routing rules, audio may also play from the phone speaker.

---

## Audio Profiles & Latency

The app is organized into four Material tabs: **Connection**, **Audio**, **Adjustments**, and **Diagnostics**.

| Profile | Description |
| --- | --- |
| **Standard** | `150 ms` pre-send buffer, `10 ms` standard capture, `1500 ms` receiver target for maximum stability. |
| **Low latency** | `0 ms` pre-send buffer, comfortable `100 ms` receiver target, `88-frame` packets, automatic WMM priority & Wi-Fi low-latency. Uses dedicated HAL capture and ~`1.09 ms` mixer period on compatible rooted devices. |
| **Ultra-low latency** | `0 ms` pre-send buffer, `88-frame (2.00 ms)` packets, native low-latency PCM, Ambient LLVAD session, automatic Wi-Fi low-latency. Adjust target delay directly under **Audio** via the numeric input (`10–2000 ms`) or slider (`40–200 ms`, default `80 ms`). |
| **High quality / lossless** | Preserves `44.1 kHz / 16-bit` stereo with generous `150 / 10 / 1500 ms` stability margins. |
| **Fully manual** | Disables preset overrides; configure each parameter under **Adjustments → Manual settings** and tap **Apply** to reconnect once. Saved manual values persist across profile switches. |

### Manual Parameters

| Setting | Supported range |
| --- | --- |
| Pre-send buffer | `0–300 ms` |
| Standard capture block | `2–40 ms` |
| Dedicated-path mixer period | `1.09–21.04 ms` (rounded to nearest of 21 supported steps) |
| Dedicated capture wait target | `1.45–18.14 ms` (`64–800` frames) |
| Standard-path phone buffer target | `0` (disabled), `928`, or `1856` frames |
| Frames per packet | `44`, `88`, or `352` (standard/fallback paths use `88` for low latency or `352`) |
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
- **After OS / System UI updates**: When the installed System UI contains the One UI volume library, open HomePod Bridge once after an update to refresh its cached compatibility verification; any feature whose target cannot be uniquely verified disables itself safely. Other System UI builds automatically use standard AOSP interfaces based on class/interface detection (no manufacturer lock).

---

## Development & Build

Uses JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370`, and CMake `4.1.2`.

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

Licensed under **Apache-2.0**. AirPlay 2 transport uses [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) pinned in `third_party/airplay2-sender-cpp/UPSTREAM.txt`, along with pinned Mbed TLS and Apple ALAC codec sources. Full notices are available under **Open-source licenses** in the app.

No AirMusic source or APK was reused. Not affiliated with Apple, Samsung, FCNT, AirMusic, or Vector.
