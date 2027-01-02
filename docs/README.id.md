# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · Bahasa Indonesia · [Türkçe](README.tr.md) · [Español](README.es.md)

Modul Vector dengan sakelar di dalam aplikasi untuk mengatur batasan kompatibilitas pemasangan. Berlaku untuk pemasangan melalui pengelola berkas, toko aplikasi, dan ADB.

## Pemasangan dan pembaruan

Hanya mendukung perangkat `arm64-v8a` dengan Android 15 (API 35) atau lebih baru. Memerlukan akses root dan Vector yang mendukung libxposed API 102.

1. Pasang atau perbarui modul menggunakan APK bertanda tangan dari [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) atau melalui [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager).
2. Aktifkan modul di Vector untuk **Sistem Android**, **Pemasang Paket**, **Galaxy Store**, dan **Google Play Store**. Muat ulang framework sekali pada pengaturan awal.
3. Aktifkan sakelar yang diperlukan di aplikasi. Perubahan berlaku untuk pemasangan berikutnya.

## Sakelar

| Sakelar | Efek | Bawaan |
| --- | --- | --- |
| Izinkan pemasangan target SDK rendah | Menghapus penolakan yang hanya disebabkan oleh target SDK lama | Nonaktif |
| Izinkan perubahan tanda tangan untuk semua aplikasi | Mengizinkan pembaruan dengan APK bersertifikat berbeda serta deklarasi ulang izin milik aplikasi itu sendiri. Juga berlaku untuk pemeriksaan sertifikat di perangkat pada Galaxy Store dan Google Play Store | Nonaktif |
| Izinkan downgrade untuk semua aplikasi | Menghapus penolakan downgrade versi dan revisi biasa | Nonaktif |
| Lewati verifikasi Play Protect untuk semua aplikasi | Melewati verifikasi aplikasi saat pemasangan | Nonaktif |
| Tampilkan alasan kesalahan pemasangan | Menampilkan alasan kegagalan dan kode spesifik pada pemasang bawaan sistem | Aktif |

Sakelar perubahan tanda tangan dan downgrade dapat digunakan bersamaan. Pilihan APK dan paket individual dari versi lama tidak dipindahkan otomatis ke pengaturan semua aplikasi. Karena sakelar global nonaktif secara bawaan, aktifkan yang dibutuhkan setelah memperbarui.

Aplikasi sistem, shared UID, APEX, dan struktur lain yang tidak didukung tetap dikecualikan bila hook terkait tidak dapat menanganinya dengan aman. Validasi tanda tangan APK, model izin, sandbox, dan kebijakan perangkat tetap dipertahankan. Kode versi lama mungkin tidak dapat membaca data yang dibuat versi lebih baru. Modul ini tidak dapat membuat toko menawarkan pembaruan yang tidak disediakan servernya.

## Cache DexKit dan perlindungan crash

- **Hasil ter-cache** — Modul memetakan target hook untuk Pemasang Paket, Google Play Store, dan Galaxy Store per fitur, lalu menyimpannya berdasarkan APK target, build OS, dan versi modul. Kesalahan pemindaian sementara tidak pernah disimpan sebagai target tidak ditemukan.
- **Pemindaian sistem** — Aplikasi modul memindai `services.jar` dan membagikan hasilnya ke Sistem Android (`system_server`) melalui preferensi untuk menghindari pemindaian ulang setiap boot. Setelah memperbarui OS atau aplikasi target, buka aplikasi modul sekali untuk menyegarkan cache.
- **Status perlindungan** — Kegagalan mulai berulang otomatis menjeda hook hanya pada host yang terdampak. Pemeriksaan `ApplicationExitInfo` mencegah penghentian proses normal dihitung sebagai crash. Bagian **Perlindungan crash** menampilkan nama host yang dijeda (`system_server`, Pemasang Paket, Google Play Store, atau Galaxy Store), dengan status tiap host disimpan di penyimpanan terenkripsi perangkat (DE) untuk dukungan Direct Boot.
- **Mereset perlindungan** — Memperbarui modul, build OS, atau APK target otomatis menghapus blokir terkait. Pilih **Reset perlindungan crash** untuk menghapus semua blokir secara manual. Mulai ulang aplikasi terdampak setelah reset; untuk `system_server`, mulai ulang perangkat.

## Bahasa yang didukung

Aplikasi ini mendukung 10 bahasa dan terintegrasi dengan pengaturan bahasa per aplikasi di Android 13+ (`android:localeConfig`):

- 日本語 (`ja`)
- English (`en`)
- 한국어 (`ko`)
- 简体中文 (`zh-CN`)
- 繁體中文 (`zh-TW`)
- Русский (`ru`)
- Português (Brasil) (`pt-BR`)
- Bahasa Indonesia (`id`)
- Türkçe (`tr`)
- Español (`es`)

## Tampilan dan lisensi

Aplikasi menggunakan Material 3 (DayNight). Sakelar **Material You** (Dynamic Color) aktif secara bawaan agar warna mengikuti wallpaper; jika dimatikan atau perangkat tidak mendukung, tema biru standar digunakan.

Aplikasi ini didistribusikan di bawah [MIT License](../LICENSE). Pemberitahuan pihak ketiga tersedia di [NOTICE.md](../NOTICE.md) dan menu **Lisensi sumber terbuka** di dalam aplikasi.

Tampilan lisensi layar penuh memisahkan aplikasi dan pustaka, mendukung pencarian berdasarkan nama, lisensi, atau ID, beralih antara **Teks lisensi** dan **Pemberitahuan**, serta menyalin teks yang ditampilkan.

## Pengembangan

Menggunakan JDK 27, Android SDK 37.2, dan Build Tools 37.0.0. Konfigurasi SDK: `minSdk 35`, `targetSdk 37`, dan `compileSdk 37.2`.

APK rilis hanya menargetkan `arm64-v8a` dan mempertahankan 10 lokal yang didukung (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) untuk membuang terjemahan dependensi yang tidak dipakai. Build mengaktifkan pengecilan kode dan sumber daya R8 serta mengecualikan metadata yang tidak perlu. Pustaka JNI disimpan tanpa kompresi agar dapat dimuat langsung dari APK (`useLegacyPackaging = false`).

Verifikasi dengan `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` dan bangun APK bertanda tangan dengan `bash tools/build-release.sh`. Lihat [catatan pengembangan](development.md).

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
