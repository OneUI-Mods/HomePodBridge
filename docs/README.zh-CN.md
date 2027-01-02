# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | **简体中文** | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (BR)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

这是一款将 Android 设备音频通过 **AirPlay 2** 发送到 HomePod / HomePod mini 的 Android 应用兼 Vector（Xposed）模块。安装需要 **Android 15（API 35）或更高版本**。

除了 Galaxy（One UI）之外，也适用于其他厂商的 AOSP 架构 Android 设备（如 arrows 等）。本应用不会修改或 Hook Apple Music 等播放应用本身，而是将 HomePod 注册为 Android 媒体路由，经由 System UI 采集音频并通过 AirPlay 2 传输。常规共享不会使用麦克风（仅在显式执行开发用延迟测量时短暂调用，绝不会将麦克风录音发送到 HomePod）。

---

## 主要功能

- **深度集成系统“媒体输出”与投屏列表**
  - 将 HomePod 发布为 Android 音频输出目标，可直接从系统的媒体输出面板或 Apple Music 的投屏列表中连接，并随时切回手机播放。
- **两种音频采集范围**
  - **所选应用**：仅传输所选定应用的媒体音频。
  - **整个设备**：传输音乐、视频、游戏、浏览器、通知音效等全机播放音频（排除麦克风与通话语音）。
- **低延迟至超低延迟串流**
  - 支持原生低延迟 PCM（`ct=1`）与 ALAC（`ct=2`）。
  - 支持面向 HomePod 的低延迟环境会话（Ambient LLVAD），可大幅降低延迟。
  - **超低延迟模式**提供目标延迟数值输入框（`10–2000 ms`）与滑块（`40–200 ms`，步进 1 ms，默认 `80 ms`），可根据 Wi-Fi 环境快速微调。
- **Wi-Fi 低延迟优化与息屏自动省电**
  - 在低延迟和超低延迟方案下自动启用 WMM 语音优先队列（DSCP EF / AC_VO）与 Wi-Fi 低延迟模式。
  - 在 Root 环境下，仅在串流期间强制开启系统级 Wi-Fi 低延迟模式，减少后台播放和息屏时的断音。
  - **息屏期间连续静音达 15 秒时，会自动暂时退出强制 Wi-Fi 低延迟模式以节省电量**；一旦点亮屏幕或有音乐、游戏、视频、浏览器、通知等声音恢复播放，**无需重新连接或重置音量即可瞬间恢复**。
- **实体音量键与系统音量面板联动**
  - 在“整个设备”模式下连接期间，可直接通过手机音量控制调节 HomePod 音量（无需无障碍服务）。
- **播放信息（Now Playing）同步与省电轮询**
  - 将当前曲名、艺人、专辑名、封面与播放进度发送至 HomePod（在 iPhone 上查看 HomePod 播放状态时也会同步显示）。
  - 曲目信息轮询经过省电优化：会话已建立时每 15 秒更新一次，未建立时采用阶梯退避策略，减少不必要的唤醒与开销。
- **广泛机型的自动适配**
  - 在兼容的 Root 权限 AIDL Audio HAL 设备上，可使用专用低延迟采集通路与更短的混音周期（约 1.09 ms）。
  - 在 HIDL Audio HAL 设备或固定 48 kHz 的 `r_submix` 设备上，会自动回退至 System UI 采集通路并进行实时 48 kHz → 44.1 kHz 重采样。
- **完整的 10 国语言本地化**
  - 支持日语、英语、韩语、简体中文、繁体中文、俄语、葡萄牙语（巴西）、印度尼西亚语、土耳其语和西班牙语共 10 种语言，并支持 Android 应用级语言设置（`locales_config.xml`）。

---

## 系统要求

- **操作系统 / ABI**：Android 15–17（API 35–37），仅支持 `arm64-v8a`
- **系统集成模式（推荐）**：在 Vector（或兼容的 Xposed 框架）中仅勾选 **System UI（`com.android.systemui`）** 作为作用域
- **Root 权限（可选，推荐）**：
  - 系统级强制 Wi-Fi 低延迟模式与息屏自动省电
  - 开启 VPN 时的本地网络直连路由
  - 兼容 AIDL Audio HAL 设备上的专用 HAL 采集通路与短混音周期
- **标准共享模式（无需模块）**：通过 Android 原生屏幕/音频共享授权弹窗在应用内连接（不支持播放信息同步与音量键联动）
- **接收端**：位于同一局域网且允许同网络 AirPlay 连接的 HomePod / HomePod mini
- **不支持**：HomePod 立体声组合、需要密码验证的接收端、纯 IPv6 网络

---

## 安装与配置

无论使用哪种模式，请先从 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest) 安装最新稳定版（`v0.2.39`）的已签名发布版 APK。

### 系统集成模式（推荐，Android 15–17）

1. 在 Vector 中启用 **HomePod Bridge**，并将作用域仅勾选为 **System UI（`com.android.systemui`）**。
2. 重新加载 System UI（Galaxy 设备使用 GalaxyReload，其他设备重启 System UI 或重启手机）。
3. 如需使用 Root 功能（强制 Wi-Fi 低延迟、VPN 绕行、专用 HAL 采集），请在 KernelSU / Magisk 等管理器中授予 HomePod Bridge 超级用户权限。
4. 打开 HomePod Bridge（在 Android 17 上按提示授予本地网络访问权限）。
5. 点按 **开始共享音频**，然后点按目标 HomePod 旁的 **连接**（也可直接从系统媒体输出或 Apple Music 投屏列表中选择）。
6. 每次建立连接后默认从**静音（0%）**开始，请通过应用内或系统音量滑块调节音量。

### 标准共享模式（不使用模块）

点按 **开始共享音频**，当系统集成不可用时，在弹出的提示框中选择 **使用标准共享**。批准 Android 系统的共享授权界面后，在应用内选择 HomePod 即可。受 Android 音频路由策略限制，手机扬声器可能会同时发声。

---

## 应用界面与设置

应用整体采用 Material 3 设计，包含 **连接**、**音频**、**调节**、**诊断** 四个标签页。

- **Material You** 可在 **调节** 标签页中开关，默认开启。在支持的设备上会通过 Dynamic Color 跟随壁纸自动适配主题色；关闭或在不支持的设备上则使用标准蓝色主题。
- 打开 **调节 → 开源许可证** 可在全屏列表中统一浏览和搜索本应用及第三方开源库的许可证。点选条目即可查看完整文本，点按 **复制** 可将其复制到剪贴板。

---

## 音频方案与延迟设置

| 方案 | 说明 |
| --- | --- |
| **标准** | 发送前缓冲 `150 ms`、标准采集 `10 ms`、接收目标 `1500 ms`，注重稳定性。 |
| **低延迟模式** | 发送前缓冲 `0 ms`、留有余量的 `100 ms` 接收目标、`88 帧` 数据包、自动开启 WMM 优先级与 Wi-Fi 低延迟。在兼容的 Root 设备上使用专用 HAL 采集与约 `1.09 ms` 混音周期。 |
| **超低延迟模式** | 发送前缓冲 `0 ms`、`88 帧（2.00 ms）` 数据包、原生低延迟 PCM、低延迟环境会话（Ambient LLVAD）、自动开启 Wi-Fi 低延迟。可在 **音频** 标签页通过单个数值输入框（`10–2000 ms`）或滑块（`40–200 ms`，默认 `80 ms`）直接调节目标延迟。 |
| **高音质 · 无损** | 以充裕的 `150 / 10 / 1500 ms` 稳定余量无损传输 `44.1 kHz / 16 位` 立体声。 |
| **全手动** | 禁用预设覆盖。在 **调节 → 手动设置** 中逐项配置后点按 **应用** 重新连接一次。切换到其他方案后，已保存的手动参数仍会保留。 |

### 手动设置项

| 设置项 | 支持范围 |
| --- | --- |
| 发送前缓冲 | `0–300 ms` |
| 标准通路采集块 | `2–40 ms` |
| 专用通路混音周期 | `1.09–21.04 ms`（自动取整至支持的 21 个档位之一） |
| 专用通路采集等待目标 | `1.45–18.14 ms`（`64–800` 帧） |
| 标准通路手机缓冲目标 | `0`（关闭）、`928` 或 `1856` 帧 |
| 单包帧数 | `44`、`88` 或 `352`（标准与回退通路在低延迟下为 `88`，常规下为 `352`） |
| 音频格式 | 未压缩（原生低延迟 PCM `ct=1` 或 ALAC `ct=2`）/ 无损 ALAC 压缩 |
| AirPlay 会话类型 | 标准媒体 / 低延迟环境（Ambient LLVAD，不支持的接收端会自动回退） |
| 接收等待最小/最大值与播放时刻偏移 | 均为 `0–2000 ms`（最大值 ≥ 最小值） |

> [!NOTE]
> 实际可用的最低延迟下限取决于 Wi-Fi 网络环境与接收端（通常低于约 `55 ms` 容易出现无声，数值越小越容易受网络抖动影响而断音）。配置的目标值并不等同于扬声器发声的端到端实测总延迟。

---

## 诊断与监测

**诊断** 标签页展示连接准备各阶段状态、UDP 发送错误、重传次数、延迟交付计数、采集以来的预估管线耗时，以及 Wi-Fi 低延迟状态（如已激活 / 息屏静音自动省电待机中）。Wi-Fi 单程传输耗时与 HomePod 内部处理耗时等无法直接测量的环节会明确标示为未测量，不会把缓冲目标值当作实测延迟相加。

---

## 启动后行为与更新兼容性

- **开机后等待首次解锁**：设备重启后的 Hook 初始化采用事件驱动机制，等待用户首次解锁后再执行；常规锁屏不会重复初始化，从而兼顾省电与安全性。
- **System UI 崩溃保护**（`SystemUiCrashGuard`）在 10 分钟内检测到 3 次 System UI 异常退出时，会自动暂停 HomePod Bridge 的 System UI Hook。
  - 保护触发后，可在 **连接** 标签页横幅或 **调节 → System UI 崩溃保护** 中查看状态。
  - 若要恢复，在任一页面点按 **重置保护** 后重新加载 System UI 即可。若更新了模块、操作系统或 System UI，无需手动重置，重新加载 System UI 后保护会自动解除。Galaxy 设备请使用 GalaxyReload。
- **在系统或 System UI 更新后**，请打开一次 HomePod Bridge。在带有 One UI 音量库的设备上，DexKit 会动态解析音量控制所需的符号。兼容性检查结果按模块、系统与 System UI 版本进行分代管理，并在复用前校验缓存完整性。
  - 若无法唯一确定目标，仅会自动停用受影响的单项功能。在不含 One UI 音量库的设备上，会自动检测并切换至标准 AOSP 接口。

---

## 开发与构建

构建环境使用 JDK 27、Android SDK / Build Tools 37、NDK `30.0.16248370` 与 CMake `4.1.2`。

为减小发布版 APK 体积，构建启用了 R8 代码压缩、资源缩减和原生二进制体积优化（`-Os`），仅打包 `arm64-v8a` 原生库，并仅保留支持的 10 种语言资源（`en`、`ja`、`ko`、`zh-CN`、`zh-TW`、`ru`、`pt-BR`、`id`、`tr`、`es`）。

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

详情请参阅：
- [构建环境](build-environment.md)
- [开发记录（日语）](development.md)
- [发布指南](releasing.md)

---

## 许可证

本项目基于 **Apache-2.0** 协议开源。AirPlay 2 传输部分基于 [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp)，上游提交记录保存在 [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt) 中。Mbed TLS、Apple ALAC 编解码器及其他组件的许可证与版权声明可在应用内 **调节 → 开源许可证** 中查看。

本项目未复用任何 AirMusic 源码或 APK，与 Apple、Samsung、FCNT、AirMusic 或 Vector 均无官方关联。

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
