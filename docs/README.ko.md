# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | **한국어** | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (BR)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

Android 기기의 오디오를 **AirPlay 2**로 HomePod / HomePod mini에 전송하는 Android 앱 겸 Vector(Xposed) 모듈입니다. 설치에는 **Android 15(API 35) 이상**이 필요합니다.

Galaxy(One UI)뿐만 아니라 AOSP 기반의 타사 Android 기기(arrows 등)에서도 동작합니다. Apple Music 같은 재생 앱 자체는 수정하거나 후킹하지 않습니다. HomePod을 Android의 미디어 경로로 등록하고 System UI를 통해 오디오를 캡처해 AirPlay 2로 전송합니다. 일반 공유 중에는 마이크를 사용하지 않습니다(명시적인 개발용 지연 시간 측정 시에만 일시적으로 접근하며, 녹음된 오디오는 HomePod으로 전송되지 않습니다).

---

## 주요 기능

- **시스템 ‘미디어 출력’ 및 캐스트 목록 통합**
  - HomePod을 Android의 출력 대상으로 공개하여, 시스템 미디어 출력 선택기나 Apple Music의 캐스트 목록에서 연결하고 다시 휴대전화로 전환할 수 있습니다.
- **2가지 캡처 범위**
  - **선택한 앱**: 지정한 앱의 미디어 오디오만 전송합니다.
  - **기기 전체**: 음악, 동영상, 게임, 브라우저, 알림음 등 기기 전체의 재생음을 전송합니다(마이크 및 통화 오디오 제외).
- **저지연~초저지연 스트리밍**
  - 네이티브 저지연 PCM(`ct=1`)과 ALAC(`ct=2`)을 지원합니다.
  - HomePod용 저지연 앰비언트 세션(Ambient LLVAD)을 지원하여 지연 시간을 대폭 줄일 수 있습니다.
  - **초저지연 모드**에서는 목표 지연 시간 숫자 입력란(`10–2000 ms`)과 슬라이더(`40–200 ms`, 1 ms 단위, 기본값 `80 ms`)로 Wi-Fi 환경에 맞게 빠르게 조정할 수 있습니다.
- **Wi-Fi 저지연 최적화 및 절전 모드 자동 전력 절감**
  - 저지연 및 초저지연 프로필에서는 WMM 우선순위 큐(DSCP EF / AC_VO)와 Wi-Fi 저지연 모드를 자동으로 활성화합니다.
  - 루팅 환경에서는 스트리밍 중에만 시스템의 Wi-Fi 강제 저지연 모드를 활성화해 백그라운드 재생이나 화면 꺼짐 상태에서의 소리 끊김을 줄입니다.
  - **화면이 꺼진 상태에서 무음이 15초 동안 지속되면 절전을 위해 Wi-Fi 강제 저지연 모드를 자동으로 일시 해제**합니다. 화면이 켜지거나 음악, 게임, 동영상, 브라우저, 알림 등의 오디오가 재생되면 **재연결이나 음량 초기화 없이 즉시 복귀**합니다.
- **하드웨어 음량 버튼 및 시스템 음량 패널 연동**
  - 기기 전체 모드로 연결 중에는 접근성 서비스 없이도 기기의 음량 조절로 HomePod 음량을 제어할 수 있습니다.
- **재생 중인 곡 정보(Now Playing) 전송 및 절전 폴링**
  - 재생 중인 곡 제목, 아티스트, 앨범명, 아트워크, 재생 위치를 HomePod으로 전송합니다(iPhone에서 HomePod 재생 상태를 확인할 때도 반영됩니다).
  - 곡 정보 폴링은 절전에 최적화되어 세션이 연결된 동안에는 15초 간격으로, 연결되지 않았을 때는 단계적 백오프로 불필요한 기기 깨우기 및 처리를 줄입니다.
- **다양한 기기에 대한 자동 적응**
  - 호환되는 루팅 AIDL Audio HAL 기기에서는 전용 저지연 캡처 경로와 짧은 믹서 주기(약 1.09 ms)를 사용합니다.
  - HIDL Audio HAL 기기나 48 kHz 고정 `r_submix` 구성에서는 자동으로 System UI 경로 및 실시간 48 kHz → 44.1 kHz 리샘플링으로 전환합니다.
- **10개 언어 완전 지원**
  - 일본어, 영어, 한국어, 중국어(간체), 중국어(번체), 러시아어, 포르투갈어(브라질), 인도네시아어, 튀르키예어, 스페인어 등 총 10개 언어를 지원하며 Android의 앱별 언어 설정(`locales_config.xml`)에 대응합니다.

---

## 지원 환경

- **OS / ABI**: Android 15–17(API 35–37), `arm64-v8a` 전용
- **시스템 연동(권장)**: Vector(또는 호환 Xposed 프레임워크)에서 **System UI(`com.android.systemui`)**만 범위로 지정
- **루트 권한(선택, 권장)**:
  - 시스템 전역 Wi-Fi 강제 저지연 모드 및 화면 꺼짐 시 자동 절전
  - VPN 사용 중 로컬 네트워크 직접 라우팅 확보
  - 호환 AIDL Audio HAL 기기에서 전용 HAL 캡처 경로 및 짧은 믹서 주기 사용
- **표준 공유(모듈 미사용)**: Android 표준 화면·오디오 공유 권한 대화상자를 통해 앱 내에서 연결 가능(곡 정보 및 하드웨어 음량 버튼 연동 미지원)
- **수신기**: 같은 로컬 네트워크에 있으며 해당 네트워크에서의 AirPlay 연결이 허용된 HomePod / HomePod mini
- **미지원**: HomePod 스테레오 쌍, 암호가 필요한 수신기, IPv6 전용 네트워크

---

## 설치 및 시작 방법

어느 모드를 사용하든 먼저 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)에서 최신 안정 버전(`v0.2.39`)의 서명된 릴리스 APK를 설치하세요.

### 시스템 연동 모드(권장, Android 15–17)

1. Vector에서 **HomePod Bridge**를 활성화하고 범위에 **System UI(`com.android.systemui`)**만 선택합니다.
2. System UI를 다시 불러옵니다(Galaxy에서는 GalaxyReload 사용, 기타 기기에서는 System UI 재시작 또는 기기 재부팅).
3. 루트 기능(Wi-Fi 강제 저지연, VPN 우회, 전용 HAL 캡처)을 사용하려면 KernelSU / Magisk 등에서 HomePod Bridge에 슈퍼유저 권한을 허용합니다.
4. HomePod Bridge를 엽니다(Android 17에서는 로컬 네트워크 접근 권한 요청을 허용).
5. **오디오 공유 시작**을 누르고 표시된 HomePod 옆의 **연결**을 누릅니다(시스템 미디어 출력 선택기나 Apple Music의 캐스트 목록에서도 직접 선택 가능).
6. 연결 직후에는 항상 **음소거(0%)** 상태로 시작합니다. 앱 또는 시스템의 음량 슬라이더로 음량을 조절하세요.

### 표준 공유 모드(모듈을 사용하지 않는 경우)

**오디오 공유 시작**을 누른 뒤 시스템 연동을 사용할 수 없을 때 표시되는 안내 대화상자에서 **표준 공유 사용**을 선택합니다. Android의 공유 권한 화면을 승인한 후 앱 내에서 HomePod을 선택하세요. Android 라우팅 정책에 따라 휴대전화 스피커에서도 동시에 소리가 날 수 있습니다.

---

## 앱 화면 및 설정

앱 전체에 Material 3 디자인을 적용했으며 **연결**, **오디오**, **조정**, **진단**의 4개 탭으로 구성되어 있습니다.

- **Material You**는 **조정** 탭에서 전환할 수 있습니다. 기본값은 켜짐이며, 지원 기기에서는 Dynamic Color를 통해 배경화면에 맞는 테마 색상이 적용됩니다. 끄거나 미지원 기기에서는 기본 블루 테마를 사용합니다.
- **조정 → 오픈소스 라이선스**를 열면 앱 본체와 오픈소스 라이브러리의 라이선스를 전체 화면 목록에서 한꺼번에 검색하고 확인할 수 있습니다. 항목을 선택하면 상세 화면에 전문이 표시되며, **복사**를 눌러 클립보드에 복사할 수 있습니다.

---

## 오디오 프로필 및 지연 시간 설정

| 프로필 | 개요 |
| --- | --- |
| **표준** | 전송 전 버퍼 `150 ms`, 표준 캡처 `10 ms`, 수신기 목표 `1500 ms`의 안정성 중시 설정입니다. |
| **저지연 모드** | 전송 전 버퍼 `0 ms`, 여유 있는 `100 ms` 수신기 목표, `88 프레임` 패킷, WMM 우선순위 및 Wi-Fi 저지연 자동 활성화. 호환 루팅 기기에서는 전용 HAL 캡처와 약 `1.09 ms` 믹서 주기를 사용합니다. |
| **초저지연 모드** | 전송 전 버퍼 `0 ms`, `88 프레임(2.00 ms)` 패킷, 네이티브 저지연 PCM, 저지연 앰비언트 세션(Ambient LLVAD), Wi-Fi 저지연 자동 활성화. **오디오** 탭의 단일 숫자 입력란(`10–2000 ms`)과 슬라이더(`40–200 ms`, 기본값 `80 ms`)로 목표 지연 시간을 직접 조절할 수 있습니다. |
| **고음질 · 무손실** | `44.1 kHz / 16비트` 스테레오를 넉넉한 `150 / 10 / 1500 ms` 안정 여유치로 안정적으로 전송합니다. |
| **완전 수동** | 프리셋 덮어쓰기를 비활성화합니다. **조정 → 수동 설정**에서 각 항목을 개별 지정하고 **적용**을 눌러 한 번만 다시 연결합니다. 저장된 수동 값은 다른 프로필로 전환한 뒤에도 유지됩니다. |

### 수동 설정 항목

| 설정 | 지원 범위 |
| --- | --- |
| 전송 전 버퍼 | `0–300 ms` |
| 표준 경로 캡처 블록 | `2–40 ms` |
| 전용 경로 믹서 주기 | `1.09–21.04 ms` (지원되는 21단계 중 가장 가까운 값으로 반올림) |
| 전용 경로 캡처 대기 목표 | `1.45–18.14 ms` (`64–800` 프레임) |
| 표준 경로 휴대전화 버퍼 목표 | `0`(사용 안 함), `928`, `1856` 프레임 |
| 패킷당 프레임 수 | `44`, `88`, `352` (표준·대체 경로는 저지연 시 `88`, 일반 시 `352`) |
| 오디오 형식 | 비압축(네이티브 저지연 PCM `ct=1` 또는 ALAC `ct=2`) / 무손실 ALAC 압축 |
| AirPlay 세션 유형 | 표준 미디어 / 저지연 앰비언트(Ambient LLVAD, 미지원 기기에서는 자동 폴백) |
| 수신 대기 최소·최대 / 재생 시각 오프셋 | 각 `0–2000 ms` (최댓값 ≥ 최솟값) |

> [!NOTE]
> 실사용 가능한 최저 지연 시간은 Wi-Fi 네트워크 환경과 수신기에 따라 다릅니다(대략 `55 ms` 미만에서는 무음이 발생하기 쉬우며, 값이 작을수록 지터로 인한 끊김이 늘어납니다). 설정된 목표값은 스피커에서 소리가 나오기까지의 전체 종단 간 실측 지연 시간이 아닙니다.

---

## 진단 및 측정

**진단** 탭에서는 연결 준비 단계, UDP 전송 오류·재전송·지연 패킷 수, 캡처 이후 추정 경과 시간, Wi-Fi 저지연 상태(활성 / 화면 꺼짐 무음으로 자동 절전 대기 중 등)를 확인할 수 있습니다. Wi-Fi 단방향 전파 시간이나 HomePod 내부 처리 시간처럼 직접 측정할 수 없는 구간은 미측정으로 명확히 구분하며, 버퍼 목표값을 실측 지연 시간에 합산하지 않습니다.

---

## 부팅 후 동작 및 업데이트 호환성

- **부팅 후 첫 잠금 해제 대기**: 기기 부팅 후 후크 초기화는 첫 사용자 잠금 해제를 이벤트 기반으로 기다린 뒤 수행됩니다. 일반적인 화면 잠금에서는 다시 초기화하지 않아 절전 동작과 보안을 유지합니다.
- **System UI 비정상 종료 보호**(`SystemUiCrashGuard`)는 10분 이내에 System UI의 비정상 종료가 3회 감지되면 HomePod Bridge의 System UI 후크를 자동으로 일시 중지합니다.
  - 보호가 활성화되면 **연결** 탭의 배너 또는 **조정 → System UI 비정상 종료 보호**에서 상태를 확인할 수 있습니다.
  - 재개하려면 둘 중 한 화면에서 **보호 기능 초기화**를 누른 뒤 System UI를 다시 불러오세요. 모듈, OS, System UI 중 하나를 업데이트한 경우에는 수동 초기화 없이 System UI를 다시 불러오면 보호가 자동으로 해제됩니다. Galaxy 기기에서는 GalaxyReload를 사용하세요.
- **OS 또는 System UI 업데이트 후**에는 HomePod Bridge를 한 번 실행하세요. One UI 음량 라이브러리가 있는 기기에서는 DexKit이 음량 제어에 필요한 심볼을 동적으로 해석합니다. 호환성 검사 결과는 모듈, OS, System UI 버전별로 세대 관리되며, 캐시 무결성을 검증한 뒤 재사용합니다.
  - 대상을 고유하게 식별할 수 없는 경우 해당 기능만 자동으로 비활성화합니다. One UI 음량 라이브러리가 없는 기기에서는 감지된 표준 AOSP 인터페이스로 자동 전환합니다.

---

## 개발 및 빌드

JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370`, CMake `4.1.2`를 사용합니다.

릴리스 APK 크기를 줄이기 위해 R8 코드 축소, 리소스 축소 및 네이티브 바이너리 크기 최적화(`-Os`)를 활성화했으며, 네이티브 라이브러리는 `arm64-v8a`만 패키징하고 언어 리소스는 지원하는 10개 언어(`en`, `ja`, `ko`, `zh-CN`, `zh-TW`, `ru`, `pt-BR`, `id`, `tr`, `es`)만 포함합니다.

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

자세한 내용은 아래 문서를 참고하세요.
- [빌드 환경](build-environment.md)
- [개발 기록(일본어)](development.md)
- [배포 가이드](releasing.md)

---

## 라이선스

본 프로젝트는 **Apache-2.0** 라이선스를 따릅니다. AirPlay 2 전송부는 [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp)를 사용하며 업스트림 커밋은 [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt)에 기록되어 있습니다. Mbed TLS, Apple ALAC 코덱 및 기타 구성 요소의 라이선스와 저작권 고지는 앱 내 **조정 → 오픈소스 라이선스**에서 확인할 수 있습니다.

AirMusic의 소스 코드나 APK는 일절 재사용하지 않았습니다. Apple, Samsung, FCNT, AirMusic, Vector의 공식 앱이 아닙니다.

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
