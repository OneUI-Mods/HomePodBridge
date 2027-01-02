# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | **繁體中文** | [Русский](README.ru.md) | [Português (BR)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

這是一款將 Android 裝置的音訊透過 **AirPlay 2** 串流至 HomePod / HomePod mini 的 Android 應用程式兼 Vector（Xposed）模組。安裝需要 **Android 15（API 35）以上版本**。

除了 Galaxy（One UI）之外，也支援其他廠牌基於 AOSP 的 Android 裝置（例如 arrows 等）。本應用程式不會修改或 Hook Apple Music 等播放應用程式本身，而是將 HomePod 註冊為 Android 媒體路由，透過 System UI 擷取音訊並以 AirPlay 2 傳送。一般分享時不會使用麥克風（僅在明確執行開發用延遲測量時短暫存取，絕不會將麥克風收音傳送至 HomePod）。

---

## 主要功能

- **整合系統「媒體輸出」與投放清單**
  - 將 HomePod 公開為 Android 音訊輸出目標，可直接從系統媒體輸出選單或 Apple Music 的投放清單中連線，也能隨時切回手機播放。
- **兩種音訊擷取範圍**
  - **指定應用程式**：僅傳送所選應用程式的媒體音訊。
  - **整個裝置**：傳送音樂、影片、遊戲、瀏覽器、通知音效等全機播放音訊（排除麥克風與通話音訊）。
- **低延遲至超低延遲串流**
  - 支援原生低延遲 PCM（`ct=1`）與 ALAC（`ct=2`）。
  - 支援 HomePod 專用低延遲環境工作階段（Ambient LLVAD），可大幅縮短延遲。
  - **超低延遲模式**提供目標延遲數值輸入框（`10–2000 ms`）與滑桿（`40–200 ms`，每格 1 ms，預設 `80 ms`），可依 Wi-Fi 環境迅速微調。
- **Wi-Fi 低延遲最佳化與休眠自動省電**
  - 在低延遲與超低延遲設定檔中自動啟用 WMM 語音優先佇列（DSCP EF / AC_VO）及 Wi-Fi 低延遲模式。
  - 在具備 Root 權限的環境下，僅於串流期間強制啟用系統級 Wi-Fi 低延遲模式，減少背景播放與螢幕關閉時的斷音情形。
  - **螢幕關閉且連續靜音達 15 秒時，會自動暫時解除強制 Wi-Fi 低延遲模式以節省電力**；一旦點亮螢幕或音樂、遊戲、影片、瀏覽器、通知等任何音訊恢復播放，**無須重新連線或重設音量即可立即恢復**。
- **實體音量鍵與系統音量面板連動**
  - 以「整個裝置」模式連線時，可直接透過手機音量控制調整 HomePod 音量（無須啟用無障礙服務）。
- **播放中資訊（Now Playing）同步與省電輪詢**
  - 將目前播放的曲名、演出者、專輯名稱、封面圖片與播放進度傳送至 HomePod（在 iPhone 上檢視 HomePod 播放狀態時亦會同步顯示）。
  - 曲目資訊輪詢經過省電最佳化：工作階段建立期間每 15 秒更新一次，未建立時採階段式退避，避免不必要的喚醒與耗電。
- **自動適配多種裝置**
  - 在相容且具備 Root 權限的 AIDL Audio HAL 裝置上，可使用專用低延遲擷取路徑與較短的混音週期（約 1.09 ms）。
  - 在 HIDL Audio HAL 裝置或固定 48 kHz 的 `r_submix` 設定上，會自動切換至 System UI 擷取路徑並執行即時 48 kHz → 44.1 kHz 重新取樣。
- **完整支援 10 種語言**
  - 支援日文、英文、韓文、簡體中文、繁體中文、俄文、葡萄牙文（巴西）、印尼文、土耳其文與西班牙文共 10 種語言，並支援 Android 應用程式個別語言設定（`locales_config.xml`）。

---

## 系統需求

- **作業系統 / ABI**：Android 15–17（API 35–37），僅支援 `arm64-v8a`
- **系統整合模式（建議）**：於 Vector（或相容 Xposed 框架）中僅勾選 **System UI（`com.android.systemui`）** 作為作用範圍
- **Root 權限（選用，建議）**：
  - 系統級強制 Wi-Fi 低延遲模式與休眠自動省電
  - 使用 VPN 時的區域網路直連路由
  - 相容 AIDL Audio HAL 裝置上的專用 HAL 擷取路徑與短混音週期
- **標準分享模式（不需模組）**：透過 Android 原生畫面／音訊分享授權對話框於應用程式內連線（不支援播放中資訊與音量鍵連動）
- **接收端**：位於同一區域網路且允許同網路 AirPlay 連線的 HomePod / HomePod mini
- **不支援**：HomePod 立體聲配對、需要密碼的接收端、純 IPv6 網路

---

## 安裝與設定步驟

無論使用哪種模式，請先從 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest) 安裝最新穩定版（`v0.2.39`）的已簽章正式版 APK。

### 系統整合模式（建議，Android 15–17）

1. 在 Vector 中啟用 **HomePod Bridge**，並將作用範圍僅勾選為 **System UI（`com.android.systemui`）**。
2. 重新載入 System UI（Galaxy 裝置請使用 GalaxyReload，其他裝置請重新啟動 System UI 或重新啟動裝置）。
3. 如需使用 Root 功能（Wi-Fi 強制低延遲、VPN 繞過、專用 HAL 擷取），請在 KernelSU / Magisk 等管理工具中授予 HomePod Bridge 超級使用者權限。
4. 開啟 HomePod Bridge（在 Android 17 上請依提示允許區域網路存取權限）。
5. 點擊 **開始分享音訊**，接著點擊顯示的 HomePod 旁的 **連線**（亦可直接從系統媒體輸出選單或 Apple Music 投放清單中選取）。
6. 每次連線後預設一律從**靜音（0%）**開始，請使用應用程式或系統的音量滑桿調整音量。

### 標準分享模式（不使用模組）

點擊 **開始分享音訊**，若無法使用系統整合，請於顯示的提示對話框中選擇 **使用標準分享**。核准 Android 系統的分享授權畫面後，於應用程式內選擇 HomePod。視 Android 音訊路由規則而定，手機喇叭可能也會同時發出聲音。

---

## 應用程式畫面與設定

整體應用程式採用 Material 3 設計，提供 **連線**、**音訊**、**微調**、**診斷** 四個分頁。

- **Material You** 可於 **微調** 分頁中切換，預設為開啟。在支援的裝置上會透過 Dynamic Color 依據桌布套用主題色彩；關閉或於不支援的裝置上則採用標準藍色主題。
- 開啟 **微調 → 開源授權條款** 可在全螢幕清單中一次瀏覽與搜尋應用程式本體及開源函式庫的授權條款。點選項目即可在詳細畫面檢視全文，點擊 **複製** 即可複製至剪貼簿。

---

## 音訊設定檔與延遲設定

| 設定檔 | 說明 |
| --- | --- |
| **標準** | 傳送前緩衝區 `150 ms`、標準擷取 `10 ms`、接收端目標 `1500 ms`，著重連線穩定性。 |
| **低延遲模式** | 傳送前緩衝區 `0 ms`、保有餘裕的 `100 ms` 接收端目標、`88 影格` 封包、自動啟用 WMM 優先權與 Wi-Fi 低延遲。在相容的 Root 裝置上會使用專用 HAL 擷取與約 `1.09 ms` 混音週期。 |
| **超低延遲模式** | 傳送前緩衝區 `0 ms`、`88 影格（2.00 ms）` 封包、原生低延遲 PCM、低延遲環境工作階段（Ambient LLVAD）、自動啟用 Wi-Fi 低延遲。可在 **音訊** 分頁透過單一數值輸入框（`10–2000 ms`）或滑桿（`40–200 ms`，預設 `80 ms`）直接調整目標延遲。 |
| **高音質 · 無損** | 以充裕的 `150 / 10 / 1500 ms` 穩定緩衝空間無損傳送 `44.1 kHz / 16 位元` 立體聲。 |
| **完全手動** | 停用預設值覆寫。於 **微調 → 手動設定** 個別調整各項參數後點擊 **套用** 即可僅重新連線一次；切換至其他設定檔後仍會保留所儲存的手動數值。 |

### 手動設定項目

| 設定 | 支援範圍 |
| --- | --- |
| 傳送前緩衝區 | `0–300 ms` |
| 標準路徑擷取區塊 | `2–40 ms` |
| 專用路徑混音週期 | `1.09–21.04 ms`（自動四捨五入至支援的 21 個檔位之一） |
| 專用路徑擷取等待目標 | `1.45–18.14 ms`（`64–800` 影格） |
| 標準路徑手機緩衝區目標 | `0`（停用）、`928` 或 `1856` 影格 |
| 單一封包影格數 | `44`、`88` 或 `352`（標準與備援路徑於低延遲時為 `88`，一般情況為 `352`） |
| 音訊格式 | 未壓縮（原生低延遲 PCM `ct=1` 或 ALAC `ct=2`）／無損 ALAC 壓縮 |
| AirPlay 工作階段類型 | 標準媒體／低延遲環境（Ambient LLVAD，不支援的裝置會自動備援） |
| 接收等待最小／最大值與播放時刻偏移 | 各 `0–2000 ms`（最大值 ≥ 最小值） |

> [!NOTE]
> 實際可運作的最低延遲下限視 Wi-Fi 網路環境與接收端而定（一般低於約 `55 ms` 較容易出現無聲，數值愈小愈容易因網路抖動而斷音）。設定的目標值並非喇叭發聲的端對端實測總延遲。

---

## 診斷與量測

**診斷** 分頁會顯示連線準備的各個階段、UDP 傳送錯誤、重傳次數、延遲交遞數、擷取後的估計管線耗時，以及 Wi-Fi 低延遲狀態（例如運作中／休眠靜音自動省電待命）。無法實際量測的區段（如 Wi-Fi 單程傳輸時間與 HomePod 內部處理時間）會明確標示為未量測，不會將緩衝區目標值併入實測延遲。

---

## 開機後行為與更新相容性

- **等待開機後首次解鎖**：裝置開機後的 Hook 初始化採事件驅動方式，等待使用者首次解鎖後才執行。一般重新鎖定螢幕不會再次初始化，兼顧省電運作與安全性。
- **System UI 當機保護**（`SystemUiCrashGuard`）在 10 分鐘內偵測到 3 次 System UI 異常結束時，會自動暫停 HomePod Bridge 的 System UI Hook。
  - 保護機制啟動後，可於 **連線** 分頁的橫幅或 **微調 → System UI 當機保護** 檢視狀態。
  - 若要恢復，請於任一畫面點擊 **重設保護** 後重新載入 System UI。若已更新模組、作業系統或 System UI，無須手動重設，直接重新載入 System UI 即可自動解除保護。Galaxy 裝置請使用 GalaxyReload。
- **作業系統或 System UI 更新後**，請開啟一次 HomePod Bridge。在具備 One UI 音量函式庫的裝置上，DexKit 會動態解析音量控制所需的符號。相容性檢查結果會依模組、作業系統與 System UI 版本進行世代管理，並於重複使用前驗證快取完整性。
  - 若無法唯一識別目標，系統只會自動停用受影響的單一功能。在沒有 One UI 音量函式庫的裝置上，會自動偵測並切換至標準 AOSP 介面。

---

## 開發與建置

建置環境使用 JDK 27、Android SDK / Build Tools 37、NDK `30.0.16248370` 與 CMake `4.1.2`。

為精簡正式版 APK 容量，建置流程啟用了 R8 程式碼壓縮、資源縮減與原生二進位檔體積最佳化（`-Os`），原生函式庫僅封裝 `arm64-v8a`，並僅包含支援的 10 種語言資源（`en`、`ja`、`ko`、`zh-CN`、`zh-TW`、`ru`、`pt-BR`、`id`、`tr`、`es`）。

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

詳細說明請參閱：
- [建置環境](build-environment.md)
- [開發紀錄（日文）](development.md)
- [發布指南](releasing.md)

---

## 授權條款

本專案採用 **Apache-2.0** 授權。AirPlay 2 傳送端採用 [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp)，上游提交版本記錄於 [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt)。Mbed TLS、Apple ALAC 編解碼器及其他元件的授權與著作權聲明，皆可於應用程式內的 **微調 → 開源授權條款** 檢視。

本專案未挪用任何 AirMusic 原始碼或 APK，亦非 Apple、Samsung、FCNT、AirMusic 或 Vector 之官方應用程式。

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
