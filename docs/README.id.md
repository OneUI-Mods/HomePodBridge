# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (BR)](README.pt-BR.md) | **Bahasa Indonesia** | [Türkçe](README.tr.md) | [Español](README.es.md)

Aplikasi Android sekaligus modul Vector (Xposed) untuk mengalirkan audio perangkat Android ke HomePod / HomePod mini melalui **AirPlay 2**. Memerlukan **Android 15 (API 35) atau yang lebih baru**.

HomePod Bridge berjalan di perangkat Galaxy (One UI) maupun perangkat Android berbasis AOSP dari produsen lain (seperti arrows). Aplikasi ini tidak pernah memodifikasi atau melakukan hook pada aplikasi pemutar seperti Apple Music; HomePod didaftarkan sebagai rute media Android, lalu audio diambil melalui System UI dan dikirim lewat AirPlay 2. Berbagi audio normal tidak menggunakan mikrofon (hanya uji pengukuran latensi khusus pengembangan yang mengaksesnya secara singkat, dan audio mikrofon tidak pernah dikirim ke HomePod).

---

## Fitur Utama

- **Integrasi Output Media Sistem & Daftar Cast**
  - Menampilkan HomePod sebagai rute media Android sehingga Anda dapat terhubung dan beralih kembali ke ponsel langsung dari pemilih Output Media sistem atau daftar cast Apple Music.
- **Dua Cakupan Pengambilan Audio**
  - **Aplikasi terpilih**: hanya meneruskan audio media dari aplikasi yang dipilih.
  - **Seluruh perangkat**: meneruskan audio pemutaran dari seluruh aplikasi (musik, video, game, browser, notifikasi), dengan mengecualikan mikrofon dan audio panggilan.
- **Streaming Latensi Rendah hingga Ultra-Rendah**
  - Mendukung PCM latensi rendah asli (`ct=1`) dan ALAC (`ct=2`).
  - Mendukung sesi Ambient latensi rendah untuk HomePod (Ambient LLVAD) guna menekan latensi secara signifikan.
  - **Mode latensi ultra-rendah** menyediakan input angka target latensi (`10–2000 ms`) serta slider (`40–200 ms`, langkah 1 ms, bawaan `80 ms`) untuk penyesuaian cepat sesuai jaringan Wi-Fi Anda.
- **Optimasi Latensi Wi-Fi & Penghematan Daya Otomatis Saat Tidur**
  - Secara otomatis mengaktifkan prioritas suara WMM (DSCP EF / AC_VO) dan mode Wi-Fi latensi rendah pada profil Latensi rendah dan Latensi ultra-rendah.
  - Di perangkat root, memaksa mode Wi-Fi latensi rendah sistem hanya selama streaming berlangsung untuk mengurangi putus-putus saat pemutaran di latar belakang maupun saat layar mati.
  - **Secara otomatis menjeda mode paksa Wi-Fi latensi rendah setelah 15 detik hening berturut-turut saat layar mati**, dan **langsung aktif kembali tanpa menyambung ulang atau mengatur ulang volume** begitu layar menyala atau ada audio yang diputar (musik, game, video, browser, notifikasi).
- **Tombol Volume Fisik & Panel Volume Sistem**
  - Dalam mode Seluruh perangkat, tombol dan panel volume ponsel langsung mengendalikan volume HomePod melalui API System UI tanpa layanan aksesibilitas.
- **Metadata Now Playing & Polling Hemat Daya**
  - Mengirimkan judul lagu, artis, album, sampul, dan posisi pemutaran ke HomePod (juga terlihat saat memeriksa HomePod dari iPhone).
  - Polling metadata dioptimalkan untuk efisiensi baterai: interval 15 detik saat sesi aktif dan backoff bertahap saat tidak ada sesi aktif guna menghindari bangun proses yang tidak perlu.
- **Adaptasi Otomatis untuk Beragam Perangkat**
  - Menggunakan jalur pengambilan HAL latensi rendah khusus serta periode mixer singkat (~1,09 ms) pada perangkat root dengan AIDL Audio HAL yang kompatibel.
  - Pada perangkat HIDL Audio HAL atau konfigurasi `r_submix` 48 kHz tetap, otomatis beralih ke jalur pengambilan System UI dengan resampling waktu nyata 48 kHz → 44,1 kHz.
- **Lokalisasi Penuh 10 Bahasa**
  - Tersedia dalam bahasa Jepang, Inggris, Korea, Mandarin Sederhana, Mandarin Tradisional, Rusia, Portugis (Brasil), Indonesia, Turki, dan Spanyol, serta mendukung pengaturan bahasa per aplikasi Android (`locales_config.xml`).

---

## Persyaratan

- **OS / ABI**: Android 15–17 (API 35–37), hanya `arm64-v8a`
- **Integrasi Sistem (disarankan)**: Vector (atau kerangka Xposed yang kompatibel) dengan cakupan hanya **System UI (`com.android.systemui`)**
- **Akses Root (opsional, disarankan)**:
  - Mode paksa Wi-Fi latensi rendah tingkat sistem dan penghematan daya otomatis saat layar mati
  - Rute jaringan lokal langsung saat VPN aktif
  - Jalur pengambilan HAL khusus dan periode mixer singkat pada perangkat AIDL Audio HAL yang kompatibel
- **Berbagi Standar (tanpa modul)**: bekerja melalui dialog izin berbagi audio standar Android di dalam aplikasi (tanpa metadata Now Playing dan tanpa integrasi tombol volume)
- **Penerima**: HomePod / HomePod mini di jaringan lokal yang sama dengan pengaturan akses AirPlay mengizinkan koneksi dari jaringan tersebut
- **Tidak didukung**: pasangan stereo HomePod, penerima berpassword, jaringan khusus IPv6

---

## Pemasangan & Pengaturan

Untuk kedua mode, instal terlebih dahulu APK rilis bertanda tangan versi stabil terbaru (`v0.2.39`) melalui [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest).

### Mode Integrasi Sistem (Disarankan, Android 15–17)

1. Aktifkan **HomePod Bridge** di Vector dan pilih hanya **System UI (`com.android.systemui`)** sebagai cakupannya.
2. Muat ulang System UI (gunakan GalaxyReload pada perangkat Galaxy, atau mulai ulang System UI / mulai ulang perangkat pada ponsel lain).
3. Jika ingin memakai fitur root (paksa Wi-Fi latensi rendah, pintas VPN, pengambilan HAL khusus), berikan izin superuser kepada HomePod Bridge di KernelSU / Magisk.
4. Buka HomePod Bridge (pada Android 17, izinkan akses jaringan lokal saat diminta).
5. Ketuk **Mulai berbagi audio**, lalu ketuk **Hubungkan** di samping HomePod (atau pilih langsung dari pemilih Output Media sistem atau daftar cast Apple Music).
6. Koneksi selalu dimulai dalam keadaan **bisu (0%)**. Atur volume melalui aplikasi atau pengatur volume sistem.

### Mode Berbagi Standar (Tanpa Modul)

Ketuk **Mulai berbagi audio**. Jika integrasi sistem tidak tersedia, pilih **Gunakan berbagi standar** pada dialog yang muncul. Setujui permintaan berbagi Android lalu pilih HomePod di dalam aplikasi. Bergantung pada aturan perutean Android, audio mungkin juga ikut keluar dari speaker ponsel.

---

## Tampilan & Pengaturan Aplikasi

Aplikasi ini menggunakan Material 3 secara menyeluruh dan memiliki empat tab: **Hubungkan**, **Audio**, **Setelan**, dan **Diagnostik**.

- **Material You** aktif secara bawaan di tab **Setelan**. Pada perangkat yang mendukung, Dynamic Color menyesuaikan warna tema aplikasi dengan wallpaper Anda; saat dimatikan atau pada perangkat yang tidak mendukung, aplikasi memakai tema biru standar.
- **Setelan → Lisensi sumber terbuka** membuka daftar layar penuh tempat Anda dapat menelusuri dan mencari lisensi aplikasi beserta seluruh pustaka sumber terbukanya sekaligus. Pilih salah satu item untuk membaca teks lengkapnya, lalu ketuk **Salin** untuk menyalin ke papan klip.

---

## Profil Audio & Latensi

| Profil | Deskripsi |
| --- | --- |
| **Standar** | Buffer pra-kirim `150 ms`, pengambilan standar `10 ms`, dan target penerima `1500 ms` untuk stabilitas maksimal. |
| **Mode latensi rendah** | Buffer pra-kirim `0 ms`, target penerima nyaman `100 ms`, paket `88 frame`, prioritas WMM & Wi-Fi latensi rendah otomatis. Menggunakan pengambilan HAL khusus dan periode mixer ~`1,09 ms` pada perangkat root yang kompatibel. |
| **Latensi ultra-rendah** | Buffer pra-kirim `0 ms`, paket `88 frame (2,00 ms)`, PCM latensi rendah asli, sesi Ambient LLVAD, dan Wi-Fi latensi rendah otomatis. Sesuaikan target latensi langsung di tab **Audio** lewat kolom angka (`10–2000 ms`) atau slider (`40–200 ms`, bawaan `80 ms`). |
| **Kualitas tinggi · Lossless** | Mempertahankan stereo `44,1 kHz / 16-bit` tanpa kehilangan sampel dengan margin stabilitas longgar `150 / 10 / 1500 ms`. |
| **Sepenuhnya manual** | Menonaktifkan penimpaan preset. Atur setiap parameter di **Setelan → Pengaturan manual**, lalu ketuk **Terapkan** untuk menyambung ulang sekali. Nilai manual tersimpan tetap dipertahankan saat berpindah profil. |

### Parameter Manual

| Pengaturan | Rentang yang didukung |
| --- | --- |
| Buffer pra-kirim | `0–300 ms` |
| Blok pengambilan standar | `2–40 ms` |
| Periode mixer jalur khusus | `1,09–21,04 ms` (dibulatkan ke salah satu dari 21 langkah yang didukung) |
| Target tunggu pengambilan khusus | `1,45–18,14 ms` (`64–800` frame) |
| Target buffer ponsel (jalur standar) | `0` (nonaktif), `928`, atau `1856` frame |
| Frame per paket | `44`, `88`, atau `352` (jalur standar & cadangan memakai `88` saat latensi rendah dan `352` pada kondisi normal) |
| Format audio | Tanpa kompresi (PCM latensi rendah asli `ct=1` atau ALAC `ct=2`) / kompresi ALAC lossless |
| Jenis sesi AirPlay | Media standar / Ambient latensi rendah (Ambient LLVAD; beralih otomatis jika tidak didukung) |
| Tunggu penerimaan min./maks. & offset pemutaran | Masing-masing `0–2000 ms` (maks. ≥ min.) |

> [!NOTE]
> Batas latensi terendah yang dapat digunakan bergantung pada jaringan Wi-Fi dan penerima Anda (nilai di bawah ~`55 ms` umumnya mudah menjadi sunyi, dan nilai lebih kecil lebih rentan terhadap jitter). Target waktu yang dikonfigurasi bukan merupakan pengukuran latensi ujung-ke-ujung total hingga suara keluar dari speaker.

---

## Diagnostik

Tab **Diagnostik** menampilkan tahap persiapan koneksi, kesalahan pengiriman UDP, pengiriman ulang, paket terlambat, perkiraan waktu tempuh pipeline sejak pengambilan, serta status Wi-Fi latensi rendah (termasuk aktif vs. mode hemat daya otomatis saat hening ketika tidur). Segmen yang tidak dapat diukur secara langsung, seperti propagasi Wi-Fi satu arah dan pemrosesan internal HomePod, ditandai dengan jelas sebagai tidak terukur alih-alih dijumlahkan dari target buffer.

---

## Perilaku Saat Mulai & Kompatibilitas Pembaruan

- **Buka kunci pertama setelah boot**: inisialisasi hook menunggu buka kunci pengguna pertama setelah boot secara berbasis peristiwa dan tidak pernah diulang pada penguncian layar biasa, sehingga menjaga hemat daya dan keamanan.
- **Perlindungan crash System UI** (`SystemUiCrashGuard`) secara otomatis menjeda hook System UI HomePod Bridge jika mendeteksi 3 kali penghentian tidak terduga System UI dalam 10 menit.
  - Saat perlindungan aktif, periksa banner di tab **Hubungkan** atau buka **Setelan → Perlindungan crash System UI** untuk melihat statusnya.
  - Untuk melanjutkan, ketuk **Reset perlindungan** di salah satu tempat tersebut lalu muat ulang System UI. Jika Anda memperbarui modul, OS, atau System UI, memuat ulang System UI akan mencabut jeda secara otomatis. Gunakan GalaxyReload pada perangkat Galaxy.
- **Setelah pembaruan OS atau System UI**, buka HomePod Bridge satu kali. Pada perangkat yang memiliki pustaka volume One UI, DexKit menyelesaikan simbol yang diperlukan untuk kontrol volume secara dinamis. Generasi cache kompatibilitas dikelola berdasarkan versi modul, OS, dan System UI, dan integritas cache diverifikasi sebelum digunakan kembali.
  - Jika aplikasi tidak dapat mengidentifikasi target secara unik, hanya fitur terdampak yang otomatis dinonaktifkan. Pada perangkat tanpa pustaka volume One UI, aplikasi otomatis beralih ke antarmuka AOSP standar yang terdeteksi.

---

## Pengembangan & Build

Menggunakan JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370`, dan CMake `4.1.2`.

Agar ukuran APK rilis tetap ramping, build mengaktifkan penyusutan kode dan resource R8 serta optimasi ukuran biner native (`-Os`), mengemas pustaka native hanya untuk `arm64-v8a`, dan hanya menyertakan 10 lokal bahasa yang didukung (`en`, `ja`, `ko`, `zh-CN`, `zh-TW`, `ru`, `pt-BR`, `id`, `tr`, `es`).

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

Lihat juga:
- [Lingkungan build](build-environment.md)
- [Catatan pengembangan (Bahasa Jepang)](development.md)
- [Panduan rilis](releasing.md)

---

## Lisensi

Dilisensikan di bawah **Apache-2.0**. Transportasi AirPlay 2 menggunakan [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) pada commit yang dicatat dalam [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt). Lisensi dan pemberitahuan hak cipta untuk Mbed TLS, codec Apple ALAC, serta komponen lainnya tersedia di dalam aplikasi pada **Setelan → Lisensi sumber terbuka**.

Tidak ada kode sumber maupun APK AirMusic yang digunakan kembali. Aplikasi ini tidak berafiliasi dengan Apple, Samsung, FCNT, AirMusic, atau Vector.

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
