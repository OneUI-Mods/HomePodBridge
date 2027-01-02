# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

**日本語** | [English](README.en.md) | [한국어](docs/README.ko.md) | [简体中文](docs/README.zh-CN.md) | [繁體中文](docs/README.zh-TW.md) | [Русский](docs/README.ru.md) | [Português (BR)](docs/README.pt-BR.md) | [Bahasa Indonesia](docs/README.id.md) | [Türkçe](docs/README.tr.md) | [Español](docs/README.es.md)

Android 端末の音声を **AirPlay 2** で HomePod / HomePod mini へ送信する Android アプリ兼 Vector（Xposed）モジュールです。インストールには **Android 15（API 35）以降** が必要です。

Galaxy（One UI）に加えて、AOSP ベースの他社 Android 端末（arrows 等）でも動作します。Apple Music などの再生アプリ本体は変更・フックしません。HomePod を Android のメディアルートとして登録し、System UI 経由で音声を取得して AirPlay 2 で送信します。通常の共有ではマイクを使用しません（明示的な開発用遅延測定のみ一時使用し、録音音声を HomePod へ送信することはありません）。

---

## 主な機能

- **システムの「メディア出力」／キャスト一覧への統合**
  - HomePod を Android の出力先として公開し、システムのメディア出力や Apple Music のキャスト一覧から接続・端末への切り戻しができます。
- **2つの取り込み範囲**
  - **選択アプリ**: 指定アプリのメディア音声のみを送信します。
  - **端末全体**: 音楽・動画・ゲーム・ブラウザ・通知音など端末全体の再生音を送信します（マイク・通話音声は除外）。
- **低遅延〜超低遅延ストリーミング**
  - ネイティブ低遅延 PCM（`ct=1`）と ALAC（`ct=2`）に対応。
  - HomePod 向け低遅延アンビエントセッション（Ambient LLVAD）に対応し、遅延を大幅に短縮できます。
  - **超低遅延モード**では目標遅延の数値入力枠（`10〜2000 ms`）とスライダー（`40〜200 ms`・1 ms 刻み、既定 `80 ms`）から環境に合わせて素早く調整できます。
- **Wi-Fi 低遅延最適化とスリープ時自動省電力**
  - 低遅延・超低遅延モードでは WMM 優先キュー（DSCP EF / AC_VO）と Wi-Fi 低遅延モードを自動有効化します。
  - root 環境ではストリーミング中のみシステムの Wi-Fi 強制低遅延モードを有効にし、バックグラウンド再生中や画面オフ中の音切れを抑えます。
  - **スリープ中に無音が 15 秒続くと、節電のため Wi-Fi 強制低遅延モードを自動で一時解除**します。画面が点灯するか、音楽・ゲーム・動画・ブラウザ・通知などの音声が再開すると、**再接続・音量リセットなしで即座に復帰**します。
- **ハードウェア音量キー・システム音量パネル連動**
  - 端末全体モードで接続中は、端末の音量操作を HomePod 音量へ連動します（ユーザー補助サービス不要）。
- **曲情報（Now Playing）送信と省電力ポーリング**
  - 再生中の曲名・アーティスト・アルバム名・アートワーク・再生位置を HomePod へ送信します（iPhone からの再生表示にも反映されます）。
  - 曲情報更新は省電力化されており、セッション確立中は 15 秒間隔、未確立時は段階バックオフで不要な起床・処理を抑えます。
- **幅広い端末への自動適合**
  - AIDL Audio HAL 搭載の対応 root 端末では専用の低遅延取り込み経路・短縮ミキサー周期（約 1.09 ms）を利用できます。
  - HIDL Audio HAL 端末や 48 kHz 固定の `r_submix` 端末では、自動で System UI 経路＋リアルタイム 48 kHz → 44.1 kHz 変換へ切り替わります。
- **全 10 言語対応**
  - 日本語・英語・韓国語・簡体字中国語・繁体字中国語・ロシア語・ポルトガル語（ブラジル）・インドネシア語・トルコ語・スペイン語の全 10 言語に対応し、Android のアプリ別言語設定（`locales_config.xml`）に対応します。

---

## 対応環境

- **OS / ABI**: Android 15〜17（API 35〜37）、`arm64-v8a` のみ
- **システム連携（推奨）**: Vector（または互換 Xposed 環境）で **System UI（`com.android.systemui`）** のみを対象に指定
- **root 権限（任意・推奨）**:
  - Wi-Fi 強制低遅延モードとスリープ時自動省電力
  - VPN 併用時の直接ローカルネットワーク経路確保
  - 対応する AIDL Audio HAL 端末での専用取り込み経路・短縮ミキサー周期
- **標準共有（モジュールなし）**: Android 標準の画面・音声共有許可ダイアログ経由でアプリ内から接続可能（曲情報・音量キー連動は非対応）
- **受信機**: 同じローカルネットワーク上の HomePod / HomePod mini（同じネットワークからの AirPlay 接続が許可されていること）
- **未対応**: HomePod ステレオペア、パスワードが必要な受信機、IPv6 のみのネットワーク

---

## 導入手順

どちらのモードでも、まず [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest) から最新安定版（`v0.2.39`）の署名済み release APK をインストールします。

### システム連携モード（推奨・Android 15〜17）

1. Vector で **HomePod Bridge** を有効化し、スコープに **System UI（`com.android.systemui`）** のみを選択します。
2. Galaxy では GalaxyReload で、その他の端末では System UI の再起動（または端末再起動）でモジュールを読み込みます。
3. root 機能（Wi-Fi 強制低遅延・VPN 回避・専用 HAL 経路）を使う場合は、KernelSU / Magisk 等で HomePod Bridge にスーパーユーザー権限を許可します。
4. HomePod Bridge を開きます（Android 17 ではローカルネットワークへのアクセスを許可）。
5. 「音声共有を開始」を押し、表示された HomePod の「接続」を押します（システムのメディア出力や Apple Music のキャスト一覧からも選択できます）。
6. 接続直後は常に**ミュート（0%）**から始まります。アプリまたはシステムの音量スライダーで調整してください。

### 標準共有モード（モジュールを使わない場合）

「音声共有を開始」を押し、システム連携が利用できない場合に表示される案内ダイアログで **「標準の共有を使う」** を選択します。Android の共有許可画面を承認してからアプリ内で HomePod を選びます。なお、Android の仕様により端末スピーカーからも同時に音が出る場合があります。

---

## アプリの画面と設定

アプリ全体で Material 3 を採用し、**「接続」「音声」「調整」「診断」** の 4 つのタブから操作できます。

- **Material You** は「調整」タブで切り替えられます。初期設定はオンで、対応端末では Dynamic Color により壁紙に合わせたテーマカラーを適用します。オフにした場合や非対応端末では、標準のブルーテーマを使用します。
- **「調整」→「オープンソースライセンス」** を開くと、アプリ本体とオープンソースライブラリのライセンスをフルスクリーンの一覧でまとめて検索できます。項目を選ぶと詳細画面に全文が表示され、「コピー」を押すとクリップボードにコピーできます。

---

## 音声プロファイルと遅延設定

| プロファイル | 概要 |
|---|---|
| **標準** | 送信前 `150 ms`・標準取り込み `10 ms`・受信目標 `1500 ms` の安定重視設定。 |
| **低遅延** | 送信前 `0 ms`・受信目標 `100 ms`（実用的な余裕を持たせた低遅延）・`88 フレーム` パケット・WMM 優先＆Wi-Fi 低遅延自動有効化。対応 root 端末では専用取り込み＋約 `1.09 ms` ミキサー周期を使用。 |
| **超低遅延** | 送信前 `0 ms`・`88 フレーム（2.00 ms）` パケット・ネイティブ低遅延 PCM・低遅延アンビエントセッション（Ambient LLVAD）・Wi-Fi 低遅延自動有効化。目標遅延は「音声」タブの単一入力枠（`10〜2000 ms`）とスライダー（`40〜200 ms`・初期値 `80 ms`）で直接調整可能。 |
| **高音質・ロスレス** | `44.1 kHz / 16 bit` ステレオを余裕ある `150 / 10 / 1500 ms` 設定で安定送信。 |
| **完全マニュアル** | プリセットによる上書きを無効化し、「調整 → マニュアル設定」の各項目を個別指定。「適用」で一度だけ再接続し、他のプロファイルへ切り替えた後もマニュアル値を保持します。 |

### マニュアル設定項目

| 設定 | 対応範囲 |
|---|---|
| 送信前バッファー | `0〜300 ms` |
| 標準経路の取り込み単位 | `2〜40 ms` |
| 専用経路のミキサー周期 | `1.09〜21.04 ms`（対応する 21 段階へ丸め） |
| 専用経路の取り込み待ち目標 | `1.45〜18.14 ms`（`64〜800` フレーム） |
| 標準経路のスマホバッファー目標 | `0`（無効）、`928`、`1856` フレーム |
| 1 パケットのフレーム数 | `44`、`88`、`352`（標準・代替経路は低遅延時 `88`、通常時 `352`） |
| 音声形式 | 非圧縮（ネイティブ低遅延 PCM `ct=1` または ALAC `ct=2`）／可逆圧縮 ALAC |
| AirPlay セッション種別 | 標準メディア／低遅延アンビエント（Ambient LLVAD、非対応機は自動フォールバック） |
| 受信待機の最小・最大／再生時刻オフセット | 各 `0〜2000 ms`（最大値は最小値以上） |

> [!NOTE]
> 低遅延の下限は Wi-Fi 環境と受信機により異なります（目安として `55 ms` 前後未満では無音になりやすく、小さい値ほど音切れが増えます）。設定値はスピーカーから音が出るまでの総遅延そのものではありません。

---

## 診断と計測

「診断」タブでは、接続準備の各段階、UDP 送信エラー・再送・遅れパケット数、取り込みからの推定経過時間、Wi-Fi 低遅延状態（有効／スリープ無音で自動省電力待機中など）を確認できます。Wi-Fi の片道時間や HomePod 内部処理など実測できない項目は未測定として区別し、バッファー目標値を実測遅延として合算しません。

---

## 起動後の挙動と更新後の互換性

- **初回ロック解除待機**: 端末起動後のフック初期化は初回ロック解除をイベント駆動で待ってから行います。通常の再ロックでは再初期化せず、省電力動作やセキュリティを維持します。
- **System UI クラッシュ保護**（`SystemUiCrashGuard`）は、10 分以内に System UI の異常終了を 3 回検知すると、HomePod Bridge の System UI フックを自動で一時停止します。
  - 保護が発動したら、「接続」タブのバナーまたは「調整」→「System UI クラッシュ保護」で状態を確認できます。
  - 再開するには、どちらかの画面で「保護をリセット」を押してから System UI を再読み込みします。モジュール・OS・System UI のいずれかを更新した場合は、手動リセットなしで System UI を再読み込みすると保護が解除されます。Galaxy では GalaxyReload を使用してください。
- **OS / System UI 更新後**は、HomePod Bridge を一度開いてください。One UI の音量ライブラリがある端末では、DexKit が音量操作に必要なシンボルを動的に解決します。互換性チェックの結果はモジュール・OS・System UI のバージョンごとに世代管理し、キャッシュの整合性を検証してから再利用します。
  - 対象を一意に特定できない場合は、該当する機能だけを自動で停止します。One UI の音量ライブラリがない端末では、標準の AOSP インターフェースを検出して自動で切り替えます。

---

## 開発・ビルド

JDK 27、Android SDK / Build Tools 37、NDK `30.0.16248370`、CMake `4.1.2` を使用します。

release APK は R8 によるコード圧縮・リソース縮小とネイティブバイナリのサイズ最適化（`-Os`）を有効にし、ネイティブライブラリを `arm64-v8a` のみ、言語リソースを対応する全 10 言語（`en` / `ja` / `ko` / `zh-CN` / `zh-TW` / `ru` / `pt-BR` / `id` / `tr` / `es`）に絞って軽量化しています。

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

詳細は以下を参照してください。
- [ビルド環境](docs/build-environment.md)
- [開発記録](docs/development.md)
- [配布手順](docs/releasing.md)

---

## ライセンス

本プロジェクトは **Apache-2.0** です。AirPlay 2 送信部分は [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) を利用し、上流コミットを [UPSTREAM.txt](third_party/airplay2-sender-cpp/UPSTREAM.txt) に記録しています。Mbed TLS・Apple ALAC コーデック等のライセンスと著作権表示も、アプリ内の「調整」→「オープンソースライセンス」から確認できます。

AirMusic のソースや APK は一切流用していません。Apple、Samsung、FCNT、AirMusic、Vector の公式アプリではありません。

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
