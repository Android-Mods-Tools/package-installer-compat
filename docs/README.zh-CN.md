# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · 简体中文 · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

一款通过应用内开关控制安装兼容性限制的 Vector 模块，适用于文件管理器、应用商店以及 ADB 等安装方式。

## 安装与更新

仅支持运行 Android 15（API 35）及以上的 `arm64-v8a` 设备，需要 root 环境以及支持 libxposed API 102 的 Vector。

1. 可通过 [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) 的签名 APK 或 [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager) 安装和更新。
2. 在 Vector 中启用本模块，并将 **Android 系统**、**软件包安装程序**、**Galaxy Store** 与 **Google Play 商店** 加入作用域。首次配置时请重新加载一次框架。
3. 在应用界面打开所需开关，更改将应用于后续安装。

## 开关说明

| 开关 | 作用 | 默认值 |
| --- | --- | --- |
| 允许安装较低 target SDK 的应用 | 解除仅因 target SDK 过旧导致的安装拒绝 | 关闭 |
| 解除所有应用的签名变更拒绝 | 允许使用不同证书签名的 APK 覆盖更新，并允许应用重新声明其自身拥有的权限；同时适用于 Galaxy Store 和 Google Play 商店的本地证书校验 | 关闭 |
| 解除所有应用的降级拒绝 | 解除常规版本号与修订号的降级安装拒绝 | 关闭 |
| 跳过所有应用的 Play 保护机制检查 | 跳过安装时的应用验证提示 | 关闭 |
| 显示安装错误原因 | 在系统安装程序中显示具体的失败原因与错误代码 | 开启 |

签名变更与降级开关可以同时开启。旧版本中单独选择的 APK 或包名不会自动迁移至全局设置；这些全局开关默认为关闭，更新后请按需开启。

系统应用、共享 UID、APEX 等对应 Hook 无法安全处理的场景仍会被排除。APK 本身的签名校验、权限模型、沙盒检查及设备策略保持不变。旧版应用代码不一定能读取新版写入的数据，本模块也无法让商店显示其服务器未提供的更新。

## DexKit 缓存与崩溃保护

- **缓存解析结果** — 按功能分别解析软件包安装程序、Google Play 商店和 Galaxy Store 的 Hook 目标，并按目标 APK、系统构建版本和模块版本缓存结果。临时解析错误不会被缓存为“未找到”。
- **系统解析** — 模块应用会解析 `services.jar`，并通过配置将结果共享给 Android 系统（`system_server`），避免每次开机重复解析。更新系统或目标应用后，请打开一次模块应用以刷新缓存。
- **保护状态** — 若连续启动失败，将仅自动暂停受影响宿主的 Hook。模块会检查 `ApplicationExitInfo`，避免将正常进程退出误判为崩溃。应用内的 **崩溃保护** 会显示已暂停的宿主名称（`system_server`、软件包安装程序、Google Play 商店、Galaxy Store），各宿主状态保存在支持 Direct Boot 的设备加密（DE）存储中。
- **解除保护** — 当模块、系统构建版本或目标 APK 更新时，对应阻断会自动解除。也可以选择 **重置崩溃保护** 手动解除所有宿主的阻断。解除后请重启对应应用；若涉及 `system_server`，请重启设备。

## 支持语言

本应用支持全部 10 种语言，并支持在 Android 13 及以上的系统“应用语言”设置（`android:localeConfig`）中单独切换语言：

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

## 外观与许可证

应用采用 Material 3（DayNight）。**Material You**（动态取色）开关默认开启，可根据壁纸自动配色；关闭或设备不支持时使用标准蓝色主题。

本应用基于 [MIT License](../LICENSE) 发布。第三方声明可在 [NOTICE.md](../NOTICE.md) 以及应用内的 **开源许可证** 中查看。

全屏许可证页面将应用本体与依赖库分组展示，支持按名称、许可证或 ID 搜索；包含归属信息的条目可在 **许可证正文** 与 **归属与声明** 之间切换，并支持复制当前显示的文本。

## 开发

构建环境使用 JDK 27、Android SDK 37.2 和 Build Tools 37.0.0。SDK 配置为 `minSdk 35`、`targetSdk 37`、`compileSdk 37.2`。

发布版 APK 仅包含 `arm64-v8a`，并仅保留支持的 10 种语言资源（`en`、`ja`、`ko`、`zh-rCN`、`zh-rTW`、`ru`、`pt-rBR`、`in`、`tr`、`es`）以剔除依赖库的多余翻译。构建启用了 R8 代码与资源缩减并排除了无用元数据，JNI 库以未压缩方式打包以便从 APK 直接加载（`useLegacyPackaging = false`）。

使用 `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` 进行验证，使用 `bash tools/build-release.sh` 构建签名 APK。详情请参阅[开发笔记](development.md)。

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
