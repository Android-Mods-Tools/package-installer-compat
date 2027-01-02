# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · 繁體中文 · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

透過應用程式內開關控制安裝相容性限制的 Vector 模組，適用於檔案管理員、應用程式商店及 ADB 等安裝來源。

## 安裝與更新

僅支援執行 Android 15（API 35）以上的 `arm64-v8a` 裝置，需具備 root 環境與支援 libxposed API 102 的 Vector。

1. 可從 [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) 的簽署 APK 或 [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager) 安裝與更新。
2. 在 Vector 中啟用此模組，並將 **Android 系統**、**套件安裝程式**、**Galaxy Store** 與 **Google Play 商店** 加入套用範圍。首次設定時請重新載入一次框架。
3. 在應用程式畫面中開啟需要的開關，變更會套用於之後的安裝作業。

## 開關說明

| 開關 | 作用 | 預設值 |
| --- | --- | --- |
| 允許安裝較低 target SDK 的應用程式 | 解除僅因 target SDK 過舊而遭到拒絕的限制 | 關閉 |
| 解除所有應用程式的簽章變更拒絕 | 允許使用不同憑證簽署的 APK 更新，並允許該應用程式重新宣告自身擁有的權限；亦套用於 Galaxy Store 與 Google Play 商店的本機憑證比對 | 關閉 |
| 解除所有應用程式的降級拒絕 | 解除一般版本與修訂版本的降級安裝拒絕 | 關閉 |
| 略過所有應用程式的 Play 防護檢查 | 略過安裝時的應用程式驗證 | 關閉 |
| 顯示安裝錯誤原因 | 在系統安裝程式中顯示詳細失敗原因與代碼 | 開啟 |

簽章變更與降級開關可同時啟用。舊版個別選取的 APK 或套件不會自動移轉至全部應用程式設定；全部應用程式設定預設為關閉，更新後請自行開啟所需開關。

系統應用程式、共用 UID、APEX 等對應 Hook 無法安全處理的結構仍會被排除。APK 本身的簽章驗證、權限模型、沙盒檢查與裝置原則皆維持不變。舊版程式碼未必能讀取新版寫入的資料，本模組也無法讓商店顯示伺服器未提供的更新。

## DexKit 快取與當機保護

- **重用解析結果** — 依功能分別解析套件安裝程式、Google Play 商店與 Galaxy Store 的 Hook 目標，並依目標 APK、作業系統組建與模組版本快取結果。暫時性的解析錯誤不會被快取為「未找到」。
- **系統解析** — 模組應用程式會解析 `services.jar`，並透過設定將結果分享給 Android 系統（`system_server`），免去每次開機重新解析。更新作業系統或目標應用程式後，請開啟一次模組應用程式以更新快取。
- **保護狀態** — 連續啟動失敗時，僅會自動暫停受影響宿主的 Hook。透過 `ApplicationExitInfo` 檢查避免將正常程序結束誤判為當機。應用程式中的 **當機保護** 會顯示暫停中的宿主名稱（`system_server`、套件安裝程式、Google Play 商店、Galaxy Store），各宿主狀態儲存在支援 Direct Boot 的裝置加密（DE）儲存空間中。
- **解除保護** — 當模組、系統組建或目標 APK 更新時，對應封鎖會自動解除。亦可點選 **重設當機保護** 手動解除所有宿主封鎖。解除後請重新啟動受影響的應用程式；若為 `system_server`，請重新啟動裝置。

## 支援語言

本應用程式支援全部 10 種語言，可透過 Android 13 以上的系統「應用程式語言」設定（`android:localeConfig`）單獨切換顯示語言：

- 日本語（`ja`）
- English（`en`）
- 한국어（`ko`）
- 简体中文（`zh-CN`）
- 繁體中文（`zh-TW`）
- Русский（`ru`）
- Português (Brasil)（`pt-BR`）
- Bahasa Indonesia（`id`）
- Türkçe（`tr`）
- Español（`es`）

## 外觀與授權

應用程式採用 Material 3（DayNight）。**Material You**（Dynamic Color）預設為開啟，會隨桌布調整配色；關閉或裝置不支援時則使用標準藍色主題。

本應用程式依 [MIT License](../LICENSE) 釋出。第三方聲明請參閱 [NOTICE.md](../NOTICE.md) 與應用程式內的 **開放原始碼授權**。

全螢幕授權畫面會將應用程式本體與程式庫分開列出，支援依名稱、授權或 ID 搜尋；附有歸屬聲明的項目可在 **授權本文** 與 **歸屬與聲明** 間切換，並可複製目前顯示的內容。

## 開發

使用 JDK 27、Android SDK 37.2 與 Build Tools 37.0.0。SDK 設定為 `minSdk 35`、`targetSdk 37`、`compileSdk 37.2`。

釋出版 APK 僅支援 `arm64-v8a`，並僅保留支援的 10 種語系資源（`en`、`ja`、`ko`、`zh-rCN`、`zh-rTW`、`ru`、`pt-rBR`、`in`、`tr`、`es`）以排除相依程式庫的多餘翻譯。建置啟用 R8 程式碼與資源縮減並排除無用中繼資料，JNI 程式庫以未壓縮方式封裝以利直接從 APK 載入（`useLegacyPackaging = false`）。

請以 `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` 進行驗證，並以 `bash tools/build-release.sh` 建置簽署 APK。詳情請參閱[開發筆記](development.md)。

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
