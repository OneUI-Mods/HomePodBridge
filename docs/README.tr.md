# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (BR)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | **Türkçe** | [Español](README.es.md)

Android cihazınızdaki sesi **AirPlay 2** üzerinden HomePod / HomePod mini'ye aktaran bir Android uygulaması ve Vector (Xposed) modülüdür. Kurulum için **Android 15 (API 35) veya üzeri** gerekir.

HomePod Bridge yalnızca Galaxy (One UI) cihazlarda değil, diğer üreticilerin AOSP tabanlı Android cihazlarında (ör. arrows) da çalışır. Apple Music gibi oynatma uygulamalarını asla değiştirmez veya hook'lamaz; HomePod'ları Android medya rotası olarak kaydeder, sesi System UI üzerinden yakalar ve AirPlay 2 ile aktarır. Normal paylaşımda mikrofon kullanılmaz (yalnızca geliştirme amaçlı açık gecikme ölçüm testinde kısa süreliğine erişilir ve mikrofon sesi kesinlikle HomePod'a gönderilmez).

---

## Temel Özellikler

- **Sistem Medya Çıkışı ve Yayın Listesi Entegrasyonu**
  - HomePod'ları Android medya çıkışı olarak yayınlar; böylece sistem Medya Çıkışı seçicisinden veya Apple Music yayın listesinden bağlanabilir ve sesi tekrar telefona alabilirsiniz.
- **İki Yakalama Kapsamı**
  - **Seçili uygulama**: Yalnızca seçilen uygulamanın medya sesini iletir.
  - **Tüm cihaz**: Mikrofon ve arama sesi hariç olmak üzere tüm uygulamalardaki (müzik, video, oyun, tarayıcı, bildirimler) sesi iletir.
- **Düşük Gecikmeden Ultra Düşük Gecikmeye Aktarım**
  - Yerel düşük gecikmeli PCM (`ct=1`) ve ALAC (`ct=2`) desteği.
  - Gecikmeyi önemli ölçüde azaltan HomePod düşük gecikmeli Ambient oturumu (Ambient LLVAD) desteği.
  - **Ultra düşük gecikme modu**, Wi-Fi ortamınıza göre hızlı ayar yapabilmeniz için hedef gecikme sayısal girişi (`10–2000 ms`) ve kaydırıcı (`40–200 ms`, 1 ms adım, varsayılan `80 ms`) sunar.
- **Wi-Fi Gecikme Optimizasyonu ve Uykuda Otomatik Güç Tasarrufu**
  - Düşük gecikme ve Ultra düşük gecikme profillerinde WMM ses önceliği QoS'unu (DSCP EF / AC_VO) ve Wi-Fi düşük gecikme modunu otomatik etkinleştirir.
  - Root'lu cihazlarda yalnızca aktarım sırasında sistem geneli zorunlu Wi-Fi düşük gecikme modunu açarak arka planda veya ekran kapalıyken ses kesilmelerini azaltır.
  - **Ekran kapalıyken 15 saniye kesintisiz sessizlik olduğunda güç tasarrufu için zorunlu Wi-Fi düşük gecikme modunu otomatik olarak duraklatır**; ekran açıldığında veya herhangi bir ses (müzik, oyun, video, tarayıcı, bildirim) yeniden başladığında **yeniden bağlanmadan ve ses düzeyini sıfırlamadan anında geri döner**.
- **Donanım Ses Tuşları ve Sistem Ses Paneli Entegrasyonu**
  - Tüm cihaz modunda bağlıyken, erişilebilirlik hizmetine gerek kalmadan telefonun ses kontrolleriyle HomePod ses düzeyini yönetir.
- **Şimdi Çalınıyor (Now Playing) Bilgisi ve Güç Tasarruflu Sorgulama**
  - Parça adı, sanatçı, albüm, kapak görseli ve oynatma konumunu HomePod'a gönderir (iPhone üzerinden HomePod denetlendiğinde de görünür).
  - Meta veri sorgulaması pil dostudur: oturum açıkken 15 saniyede bir güncellenir, aktif oturum yokken gereksiz uyanmaları önlemek için kademeli geri çekilme uygular.
- **Farklı Cihazlara Otomatik Uyum**
  - Uyumlu root'lu AIDL Audio HAL cihazlarda özel düşük gecikmeli HAL yakalama yolunu ve kısa mikser periyodunu (~1,09 ms) kullanır.
  - HIDL Audio HAL cihazlarda veya 48 kHz sabit `r_submix` yapılandırmalarında gerçek zamanlı 48 kHz → 44,1 kHz yeniden örnekleme ile otomatik olarak System UI yakalama yoluna geçer.
- **Tam 10 Dil Desteği**
  - Japonca, İngilizce, Korece, Basitleştirilmiş Çince, Geleneksel Çince, Rusça, Portekizce (Brezilya), Endonezce, Türkçe ve İspanyolca dillerini destekler; Android uygulama başına dil ayarlarıyla (`locales_config.xml`) uyumludur.

---

## Gereksinimler

- **İşletim Sistemi / ABI**: Android 15–17 (API 35–37), yalnızca `arm64-v8a`
- **Sistem Entegrasyonu (önerilen)**: Vector (veya uyumlu Xposed çerçevesi) kapsamında yalnızca **System UI (`com.android.systemui`)** seçili olmalıdır
- **Root Erişimi (isteğe bağlı, önerilen)**:
  - Sistem geneli zorunlu Wi-Fi düşük gecikme modu ve uykuda otomatik güç tasarrufu
  - VPN etkinken yerel ağa doğrudan yönlendirme
  - Uyumlu AIDL Audio HAL cihazlarda özel HAL yakalama yolu ve kısa mikser periyodu
- **Standart Paylaşım (modülsüz)**: Uygulama içinden Android'in standart ses paylaşım izni penceresiyle çalışır (Now Playing bilgisi ve ses tuşu entegrasyonu desteklenmez)
- **Alıcı**: Aynı yerel ağda bulunan ve aynı ağdan AirPlay bağlantılarına izin veren HomePod / HomePod mini
- **Desteklenmeyenler**: HomePod stereo çiftleri, parola korumalı alıcılar, yalnızca IPv6 ağlar

---

## Kurulum

Her iki mod için de öncelikle [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest) üzerinden en son kararlı sürümün (`v0.2.39`) imzalı sürüm APK'sini yükleyin.

### Sistem Entegrasyonu Modu (Önerilen, Android 15–17)

1. Vector'da **HomePod Bridge** modülünü etkinleştirin ve kapsam olarak yalnızca **System UI (`com.android.systemui`)** öğesini seçin.
2. System UI'yi yeniden yükleyin (Galaxy cihazlarda GalaxyReload ile; diğer cihazlarda System UI'yi veya cihazı yeniden başlatarak).
3. Root özelliklerini (zorunlu Wi-Fi düşük gecikme, VPN atlama, özel HAL yakalama) kullanmak istiyorsanız KernelSU / Magisk üzerinden HomePod Bridge'e süper kullanıcı izni verin.
4. HomePod Bridge uygulamasını açın (Android 17'de istendiğinde yerel ağ erişimine izin verin).
5. **Ses paylaşımını başlat** düğmesine dokunun, ardından listelenen HomePod'un yanındaki **Bağlan** seçeneğine dokunun (veya doğrudan sistem Medya Çıkışı seçicisinden ya da Apple Music yayın listesinden seçin).
6. Bağlantılar her zaman **sessiz (%0)** olarak başlar. Ses düzeyini uygulama içinden veya sistem ses kontrollerinden ayarlayın.

### Standart Paylaşım Modu (Modül Olmadan)

**Ses paylaşımını başlat** düğmesine dokunun. Sistem entegrasyonu kullanılamıyorsa açılan iletişim kutusunda **Standart paylaşımı kullan** seçeneğini seçin. Android paylaşım iznini onayladıktan sonra uygulama içinden HomePod'unuzu seçin. Android yönlendirme kurallarına bağlı olarak ses aynı anda telefon hoparlöründen de gelebilir.

---

## Uygulama Arayüzü ve Ayarlar

Uygulama baştan sona Material 3 tasarımı kullanır ve dört sekmeden oluşur: **Bağlan**, **Ses**, **Ayar** ve **Tanılama**.

- **Material You**, **Ayar** sekmesinde varsayılan olarak açıktır. Desteklenen cihazlarda Dynamic Color uygulama renklerini duvar kağıdınıza uyarlar; kapatıldığında veya desteklenmeyen cihazlarda standart mavi tema kullanılır.
- **Ayar → Açık kaynak lisansları** bölümü, uygulamanın ve kullandığı açık kaynak kitaplıkların lisanslarını birlikte arayabileceğiniz tam ekran bir liste açar. Tam metni okumak için bir öğe seçin ve panoya kopyalamak için **Kopyala**'ya dokunun.

---

## Ses Profilleri ve Gecikme

| Profil | Açıklama |
| --- | --- |
| **Standart** | Maksimum kararlılık için `150 ms` gönderim öncesi arabellek, `10 ms` standart yakalama ve `1500 ms` alıcı hedefi. |
| **Düşük gecikme modu** | `0 ms` gönderim öncesi arabellek, rahat `100 ms` alıcı hedefi, `88 kare` paketler, otomatik WMM önceliği ve Wi-Fi düşük gecikme. Uyumlu root'lu cihazlarda özel HAL yakalama ve ~`1,09 ms` mikser periyodu kullanır. |
| **Ultra düşük gecikme** | `0 ms` gönderim öncesi arabellek, `88 kare (2,00 ms)` paketler, yerel düşük gecikmeli PCM, Ambient LLVAD oturumu ve otomatik Wi-Fi düşük gecikme. Hedef gecikme **Ses** sekmesindeki sayısal giriş (`10–2000 ms`) veya kaydırıcı (`40–200 ms`, varsayılan `80 ms`) ile doğrudan ayarlanır. |
| **Yüksek kalite · Kayıpsız** | Geniş `150 / 10 / 1500 ms` kararlılık payıyla `44,1 kHz / 16 bit` stereo sesi kayıpsız aktarır. |
| **Tamamen manuel** | Ön ayar geçersiz kılmalarını devre dışı bırakır. Her parametreyi **Ayar → Manuel ayarlar** altında yapılandırın ve bir kez yeniden bağlanmak için **Uygula**'ya dokunun. Kaydedilen manuel değerler profil değişikliklerinde korunur. |

### Manuel Parametreler

| Ayar | Desteklenen aralık |
| --- | --- |
| Gönderim öncesi arabellek | `0–300 ms` |
| Standart yakalama bloğu | `2–40 ms` |
| Özel yol mikser periyodu | `1,09–21,04 ms` (desteklenen 21 kademeden en yakınına yuvarlanır) |
| Özel yakalama bekleme hedefi | `1,45–18,14 ms` (`64–800` kare) |
| Standart yol telefon arabellek hedefi | `0` (devre dışı), `928` veya `1856` kare |
| Paket başına kare sayısı | `44`, `88` veya `352` (standart ve yedek yollar düşük gecikmede `88`, normalde `352` kullanır) |
| Ses biçimi | Sıkıştırılmamış (yerel düşük gecikmeli PCM `ct=1` veya ALAC `ct=2`) / kayıpsız ALAC sıkıştırma |
| AirPlay oturum türü | Standart medya / düşük gecikmeli Ambient (Ambient LLVAD; desteklenmiyorsa otomatik geri dönüş) |
| Alım bekleme min./maks. ve oynatma zamanı kaydırması | Her biri `0–2000 ms` (maks. ≥ min.) |

> [!NOTE]
> Kullanılabilir en düşük gecikme sınırı Wi-Fi ağınıza ve alıcınıza bağlıdır (~`55 ms` altındaki değerler genellikle sessizliğe yol açar ve daha küçük değerler titreşime/jitter'a daha duyarlıdır). Yapılandırılan zamanlama hedefleri hoparlörden ses çıkana kadarki toplam uçtan uca ölçülmüş gecikme değildir.

---

## Tanılama

**Tanılama** sekmesi bağlantı hazırlık aşamalarını, UDP gönderim hatalarını, yeniden iletimleri, geciken paketleri, yakalamadan itibaren tahmini aktarım süresini ve Wi-Fi düşük gecikme durumunu (etkin veya uykuda sessizlik nedeniyle otomatik güç tasarrufu beklemesi dahil) gösterir. Tek yönlü Wi-Fi iletim süresi ve HomePod dahili işleme süresi gibi doğrudan ölçülemeyen aşamalar arabellek hedeflerine eklenmek yerine açıkça ölçülmemiş olarak işaretlenir.

---

## Başlangıç Davranışı ve Güncelleme Uyumluluğu

- **Açılış sonrası ilk kilit açma**: Hook başlatma işlemi cihaz açıldıktan sonraki ilk kullanıcı kilit açmasını olay güdümlü olarak bekler ve normal ekran kilitlemelerinde tekrarlanmaz; böylece güç tasarrufu ve güvenlik korunur.
- **System UI çökme koruması** (`SystemUiCrashGuard`), 10 dakika içinde 3 beklenmedik System UI kapanması algılarsa HomePod Bridge'in System UI hook'larını otomatik olarak duraklatır.
  - Koruma etkinleştiğinde **Bağlan** sekmesindeki başlıktan veya **Ayar → System UI çökme koruması** bölümünden durumu görebilirsiniz.
  - Devam etmek için iki konumdan birinde **Korumayı sıfırla**'ya dokunun ve System UI'yi yeniden yükleyin. Modül, işletim sistemi veya System UI güncellendiğinde System UI'yi yeniden yüklemek duraklatmayı otomatik olarak kaldırır. Galaxy cihazlarda GalaxyReload kullanın.
- **İşletim sistemi veya System UI güncellemesinden sonra** HomePod Bridge'i bir kez açın. One UI ses kitaplığına sahip cihazlarda DexKit, ses kontrolü için gerekli sembolleri dinamik olarak çözümler. Uyumluluk önbelleğinin sürümü modül, işletim sistemi ve System UI sürümlerine göre yönetilir ve yeniden kullanılmadan önce önbellek bütünlüğü doğrulanır.
  - Bir hedef benzersiz biçimde belirlenemezse yalnızca etkilenen özellik otomatik olarak devre dışı bırakılır. One UI ses kitaplığı bulunmayan cihazlarda algılanan standart AOSP arayüzlerine otomatik geçiş yapılır.

---

## Geliştirme ve Derleme

JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370` ve CMake `4.1.2` kullanılır.

Sürüm APK boyutunu küçük tutmak için R8 kod ve kaynak küçültme ile yerel ikili boyut optimizasyonu (`-Os`) etkinleştirilir; yerel kitaplıklar yalnızca `arm64-v8a` için paketlenir ve yalnızca desteklenen 10 dil kaynağı (`en`, `ja`, `ko`, `zh-CN`, `zh-TW`, `ru`, `pt-BR`, `id`, `tr`, `es`) dahil edilir.

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

Ayrıntılar için:
- [Derleme ortamı](build-environment.md)
- [Geliştirme günlüğü (Japonca)](development.md)
- [Sürüm rehberi](releasing.md)

---

## Lisans

**Apache-2.0** lisansı altında dağıtılmaktadır. AirPlay 2 aktarımı, [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt) dosyasında kaydedilen commit üzerinden [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) kütüphanesini kullanır. Mbed TLS, Apple ALAC kodeği ve diğer bileşenlere ait lisanslar ile telif hakkı bildirimleri uygulama içinde **Ayar → Açık kaynak lisansları** bölümünde yer alır.

Hiçbir AirMusic kaynak kodu veya APK'si yeniden kullanılmamıştır. Apple, Samsung, FCNT, AirMusic veya Vector ile herhangi bir bağlantısı yoktur.

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
