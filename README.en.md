# Package Installer Compatibility

Requires Android 15 (API 35) or later, root, and a Vector build supporting libxposed API 102.

[日本語](README.md) · English

[GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases)

A Vector module with in-app switches for installation compatibility. It applies to installs through file managers, stores, and ADB.

1. Install the signed APK.
2. Enable the module in Vector for **Android System**, **Package Installer**, **Galaxy Store**, and **Google Play Store**. Load the system hooks once.
3. Turn on the switches you need. Changes apply to subsequent installations.

## Switches

| Switch | Effect | Default |
| --- | --- | --- |
| Allow low target SDK installs | Bypasses rejection solely due to an old target SDK | Off |
| Allow signature changes for all apps | Permits updates signed with another certificate, including permissions owned by that app; also applies to on-device certificate checks in Galaxy Store and Google Play Store | Off |
| Allow downgrades for all apps | Bypasses ordinary version and revision downgrade rejection | Off |
| Skip Play Protect prompt for all apps | Skips install-time app verification | Off |
| Explain install errors | Shows the specific failure reason and code in the system installer | On |

Signature changes and downgrades can be enabled together. Previously selected APKs and packages are **not** migrated into the new all-app settings. The new switches start off, so enable the ones you want after upgrading.

System apps, shared UIDs, APEX packages, and other unsupported structures remain excluded where the corresponding hook cannot safely handle them. APK signature validation, permission-model and sandbox checks, and device policy remain in place. Older app code may not understand data written by a newer version. The module cannot make a store offer an update that its server does not provide.

## Cached discovery and crash protection

- **Per-feature cache and system scanning**: App-side hook targets (Package Installer, Google Play Store, and Galaxy Store) are resolved dynamically per feature and cached persistently per APK and module version. System framework (`services.jar`) targets are scanned from the module app process and shared via cached preferences to avoid rescanning on every boot. After an OS or target-app update, open the app once to refresh the cache.
- **Crash protection**: Repeated startup failures automatically pause hooks for the affected host (Android System, Package Installer, Google Play Store, or Galaxy Store). Blocks reset automatically when the module, OS build, or target app is updated, and can also be cleared manually from **Reset crash protection** in the app (reopen affected apps, or reboot for Android System, to apply).

## Development

Use JDK 27, Android SDK 37.2, and Build Tools 37.0.0. Verify with `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` and build the signed APK with `bash tools/build-release.sh`. See the [development notes](docs/development.md).
