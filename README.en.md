# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](README.md) · English · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

A Vector module with in-app switches for installation compatibility. It applies to installs through file managers, stores, and ADB.

## Installation and updates

Supports only `arm64-v8a` devices running Android 15 (API 35) or later. It requires root and a Vector build supporting libxposed API 102.

1. Install or update the module using the signed APK from [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) or through [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager).
2. Enable the module in Vector for **Android System**, **Package Installer**, **Galaxy Store**, and **Google Play Store**. Reload the framework once during initial setup.
3. Turn on the switches you need. Changes apply to subsequent installations.

## Switches

| Switch | Effect | Default |
| --- | --- | --- |
| Allow low target SDK installs | Bypasses rejection solely due to an old target SDK | Off |
| Allow signature changes for all apps | Allows updates signed with a different certificate and lets the app redeclare its own permissions. Also applies to on-device certificate checks in Galaxy Store and Google Play Store | Off |
| Allow downgrades for all apps | Bypasses ordinary version and revision downgrade rejection | Off |
| Skip Play Protect prompt for all apps | Skips install-time app verification | Off |
| Explain install errors | Shows the specific failure reason and code in the system installer | On |

Signature changes and downgrades can be enabled together. Individual APK and package selections from earlier versions do not carry over to the all-app settings. These switches are off by default, so enable the ones you need after upgrading.

System apps, shared UIDs, APEX packages, and other unsupported structures remain excluded where the corresponding hook cannot safely handle them. APK signature validation, permission-model and sandbox checks, and device policy remain in place. Older app code may not understand data written by a newer version. The module cannot make a store offer an update that its server does not provide.

## DexKit cache and crash protection

- **Cached results** — The module resolves hook targets for Package Installer, Google Play Store, and Galaxy Store per feature and caches the results by target APK, OS build, and module version. Temporary scan errors are never cached as missing targets.
- **System scanning** — The module app scans `services.jar` and shares the results with Android System (`system_server`) through preferences to avoid rescanning on every boot. After updating the OS or a target app, open the module app once to refresh the cache.
- **Protection status** — Repeated startup failures automatically pause hooks only for the affected host. It checks `ApplicationExitInfo` so benign process exits are not mistakenly counted as crashes. **Crash protection** in the app lists the names of any hosts with paused hooks (`system_server`, Package Installer, Google Play Store, or Galaxy Store). Each host's status is saved in device-encrypted (DE) storage for Direct Boot support.
- **Resetting protection** — Updating the module, OS build, or target APK automatically clears the corresponding block. Select **Reset crash protection** to clear blocks for all hosts manually. Restart the affected apps after a reset. For `system_server`, reboot the device.

## Supported languages

The app supports all 10 languages and integrates with Android 13+ per-app language settings (`android:localeConfig`):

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

## Appearance and licenses

The app uses Material 3 (DayNight). The **Material You** switch controls whether app colors follow your wallpaper (Dynamic Color). It is on by default. The app uses the standard blue theme when the switch is off or the device does not support Dynamic Color.

The app is distributed under the [MIT License](LICENSE). Third-party notices are available in [NOTICE.md](NOTICE.md) and under **Open source licenses** in the app.

The full-screen license view groups the app and libraries separately. Search by name, license, or ID. For entries with attribution or notices, switch between **License text** and **Notices**. You can copy the displayed text.

## Development

Use JDK 27, Android SDK 37.2, and Build Tools 37.0.0. The SDK settings are `minSdk 35`, `targetSdk 37`, and `compileSdk 37.2`.

The release APK targets only `arm64-v8a` and keeps only the 10 supported locales (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) to exclude unused dependency translations. The build enables R8 code shrinking and resource shrinking and excludes unnecessary metadata. JNI libraries are stored uncompressed for direct loading from the APK (`useLegacyPackaging = false`).

Verify with `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` and build the signed APK with `bash tools/build-release.sh`. See the [development notes](docs/development.md).

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
