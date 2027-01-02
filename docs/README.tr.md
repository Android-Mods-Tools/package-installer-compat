# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · Türkçe · [Español](README.es.md)

Kurulum uyumluluk kısıtlamalarını uygulama içi anahtarlarla yönetmenizi sağlayan bir Vector modülüdür. Dosya yöneticileri, mağazalar ve ADB üzerinden yapılan kurulumlara uygulanır.

## Kurulum ve güncelleme

Yalnızca Android 15 (API 35) veya üzerini çalıştıran `arm64-v8a` cihazları destekler. Root erişimi ve libxposed API 102 destekli bir Vector sürümü gerektirir.

1. Modülü [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) üzerindeki imzalı APK ile veya [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager) üzerinden kurup güncelleyebilirsiniz.
2. Vector içinde modülü **Android Sistemi**, **Paket Yükleyici**, **Galaxy Store** ve **Google Play Store** için etkinleştirin. İlk kurulumda framework'ü bir kez yeniden yükleyin.
3. Uygulama ekranında gerekli anahtarları açın. Değişiklikler sonraki kurulumlarda geçerli olur.

## Anahtarlar

| Anahtar | Etki | Varsayılan |
| --- | --- | --- |
| Düşük target SDK kurulumuna izin ver | Yalnızca eski target SDK nedeniyle yapılan reddi kaldırır | Kapalı |
| Tüm uygulamalar için imza değişikliğine izin ver | Farklı sertifikayla imzalanmış APK ile güncellemeyi ve uygulamanın kendi izinlerini yeniden bildirmesini sağlar. Galaxy Store ve Google Play Store'daki cihaz içi sertifika kontrollerine de uygulanır | Kapalı |
| Tüm uygulamalar için sürüm düşürmeye izin ver | Normal sürüm ve revizyon düşürme reddini kaldırır | Kapalı |
| Tüm uygulamalar için Play Protect kontrolünü atla | Kurulum sırasındaki uygulama doğrulamasını atlar | Kapalı |
| Kurulum hata nedenlerini göster | Sistem yükleyicisinde ayrıntılı hata nedenini ve kodunu gösterir | Açık |

İmza değişikliği ve sürüm düşürme anahtarları birlikte kullanılabilir. Eski sürümlerde tekil olarak seçilen APK ve paketler otomatik olarak tüm uygulama ayarlarına aktarılmaz. Bu anahtarlar varsayılan olarak kapalıdır; güncelleme sonrasında gerekenleri açın.

Sistem uygulamaları, paylaşılan UID'ler, APEX paketleri ve ilgili hook'un güvenli biçimde işleyemediği diğer yapılar hariç tutulur. APK imza doğrulaması, izin modeli, sandbox ve cihaz politikası kontrolleri korunur. Eski bir sürüm, yeni sürümün yazdığı verileri okuyamayabilir. Modül, mağaza sunucusunun sunmadığı bir güncellemeyi gösteremez.

## DexKit önbelleği ve çökme koruması

- **Önbelleğe alınmış sonuçlar** — Modül; Paket Yükleyici, Google Play Store ve Galaxy Store için hook hedeflerini özellik bazında çözümler ve hedef APK, OS derlemesi ve modül sürümüne göre önbelleğe alır. Geçici tarama hataları hiçbir zaman "bulunamadı" olarak kaydedilmez.
- **Sistem taraması** — Modül uygulaması `services.jar` dosyasını tarar ve her açılışta yeniden taramayı önlemek için sonuçları ayarlar aracılığıyla Android Sistemi (`system_server`) ile paylaşır. OS veya hedef uygulama güncellendikten sonra önbelleği yenilemek için modül uygulamasını bir kez açın.
- **Koruma durumu** — Ardışık başlatma hataları oluştuğunda yalnızca etkilenen hedefin hook'ları otomatik olarak duraklatılır. `ApplicationExitInfo` kontrolü sayesinde normal süreç kapanışları yanlışlıkla çökme sayılmaz. Uygulamadaki **Çökme koruması** bölümü duraklatılan hedefleri (`system_server`, Paket Yükleyici, Google Play Store, Galaxy Store) listeler; her hedefin durumu Direct Boot destekli cihaz şifreli (DE) depolamada saklanır.
- **Korumayı sıfırlama** — Modül, OS derlemesi veya hedef APK güncellendiğinde ilgili engel otomatik olarak temizlenir. Tüm hedeflerin engelini manuel olarak kaldırmak için **Çökme korumasını sıfırla** seçeneğini kullanabilirsiniz. Sıfırlamadan sonra ilgili uygulamaları yeniden başlatın; `system_server` için cihazı yeniden başlatın.

## Desteklenen diller

Uygulama 10 dilin tamamını destekler ve Android 13+ işletim sisteminin uygulama bazlı dil ayarlarıyla (`android:localeConfig`) uyumludur:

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

## Görünüm ve lisanslar

Uygulama Material 3 (DayNight) kullanır. **Material You** (Dynamic Color) anahtarı varsayılan olarak açıktır ve duvar kağıdına göre renklenir; kapalıysa veya cihaz desteklemiyorsa standart mavi tema kullanılır.

Uygulama [MIT License](../LICENSE) altında dağıtılır. Üçüncü taraf bildirimleri [NOTICE.md](../NOTICE.md) dosyasında ve uygulama içindeki **Açık kaynak lisansları** ekranında yer alır.

Tam ekran lisans görünümü uygulamayı ve kütüphaneleri ayrı listeler; ad, lisans veya kimliğe göre arama yapabilir, **Lisans metni** ile **Bildirimler** arasında geçiş yapabilir ve görüntülenen metni kopyalayabilirsiniz.

## Geliştirme

JDK 27, Android SDK 37.2 ve Build Tools 37.0.0 kullanılır. SDK ayarları `minSdk 35`, `targetSdk 37`, `compileSdk 37.2` şeklindedir.

Yayın APK'sı yalnızca `arm64-v8a` mimarisini hedefler ve bağımlılıklardaki gereksiz çevirileri dışlamak için yalnızca desteklenen 10 dili (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) korur. R8 kod ve kaynak küçültme etkindir, gereksiz meta veriler çıkarılır ve JNI kütüphaneleri APK'dan doğrudan yüklenebilmesi için sıkıştırılmadan paketlenir (`useLegacyPackaging = false`).

Doğrulama için `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease`, imzalı APK oluşturmak için `bash tools/build-release.sh` komutunu çalıştırın. Ayrıntılar için [geliştirme notlarına](development.md) bakın.

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
