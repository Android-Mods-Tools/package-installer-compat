# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · 한국어 · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

앱 화면의 스위치로 설치 호환성 제한을 전환할 수 있는 Vector 모듈입니다. 파일 관리자, 스토어, ADB 등을 통한 설치에 적용됩니다.

## 설치 및 업데이트

Android 15(API 35) 이상의 `arm64-v8a` 기기 전용입니다. root 환경과 libxposed API 102를 지원하는 Vector가 필요합니다.

1. [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases)의 서명된 APK 또는 [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)에서 설치 및 업데이트할 수 있습니다.
2. Vector에서 이 모듈을 활성화하고 **Android 시스템**, **패키지 설치 프로그램**, **Galaxy Store**, **Google Play 스토어**를 적용 범위에 추가합니다. 초기 설정 시 프레임워크를 한 번 다시 로드해 주세요.
3. 앱 화면에서 필요한 스위치를 켭니다. 변경 사항은 이후 설치부터 반영됩니다.

## 스위치

| 스위치 | 동작 | 기본값 |
| --- | --- | --- |
| 낮은 target SDK 설치 허용 | 오래된 target SDK만을 이유로 한 거부를 해제 | 꺼짐 |
| 모든 앱의 서명 변경 거부 해제 | 기존 앱과 인증서가 다른 APK로 업데이트하고 해당 앱이 소유한 권한을 재선언할 수 있도록 허용. Galaxy Store 및 Google Play 스토어의 기기 내 인증서 확인에도 적용 | 꺼짐 |
| 모든 앱의 다운그레이드 거부 해제 | 일반적인 버전 및 리비전 다운그레이드 거부를 해제 | 꺼짐 |
| 모든 앱의 Play 프로텍트 확인 건너뛰기 | 설치 시 앱 검증을 생략 | 꺼짐 |
| 설치 오류 이유 표시 | 기본 설치 프로그램에 구체적인 실패 이유와 코드를 표시 | 켜짐 |

서명 변경과 다운그레이드 스위치는 함께 사용할 수 있습니다. 이전 버전에서 개별 선택한 APK·패키지는 전체 앱 설정으로 자동 이전되지 않습니다. 전체 앱 설정은 기본값이 꺼짐이므로 업데이트 후 필요한 스위치를 켜 주세요.

시스템 앱, 공유 UID, APEX 등 해당 후크가 안전하게 처리할 수 없는 구조는 제외됩니다. APK 자체의 서명 검증, 권한 모델, 샌드박스 및 기기 정책 검사는 유지됩니다. 이전 버전의 앱이 최신 버전에서 기록한 데이터를 정상적으로 읽지 못할 수 있으며, 스토어 서버가 제공하지 않는 업데이트를 이 모듈로 표시할 수는 없습니다.

## DexKit 캐시 및 충돌 보호

- **분석 결과 재사용** — 패키지 설치 프로그램, Google Play 스토어, Galaxy Store의 후크 대상을 기능별로 확인하여 대상 APK, OS 빌드, 모듈 버전에 따라 캐시합니다. 일시적인 분석 오류는 "미발견"으로 저장하지 않습니다.
- **시스템 분석** — 모듈 앱이 `services.jar`를 분석하고 설정을 통해 Android 시스템(`system_server`)과 공유하여 매 부팅마다 재분석하는 것을 방지합니다. OS나 대상 앱을 업데이트한 후에는 모듈 앱을 한 번 열어 캐시를 갱신해 주세요.
- **보호 상태 확인** — 시작에 연속으로 실패하면 문제가 발생한 호스트의 후크만 자동으로 일시 중지합니다. `ApplicationExitInfo`를 확인하여 정상적인 프로세스 종료가 충돌로 오탐지되지 않도록 합니다. 앱의 **충돌 보호**에서 일시 중지된 호스트(`system_server`, 패키지 설치 프로그램, Google Play 스토어, Galaxy Store)를 확인할 수 있으며, 각 호스트의 상태는 Direct Boot를 지원하는 기기 암호화(DE) 저장소에 보관됩니다.
- **보호 해제** — 모듈, OS 빌드 또는 대상 APK가 업데이트되면 해당 차단이 자동으로 해제됩니다. **충돌 보호 초기화**를 선택해 모든 호스트의 차단을 수동으로 해제할 수도 있습니다. 해제 후에는 대상 앱을 다시 시작하고, `system_server`인 경우 기기를 재부팅하세요.

## 지원 언어

앱은 총 10개 언어를 지원하며, Android 13 이상 OS의 **앱 언어** 설정(`android:localeConfig`)을 통해 앱별로 언어를 전환할 수 있습니다.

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

## 테마 및 라이선스

앱은 Material 3(DayNight)를 사용합니다. **Material You**(Dynamic Color) 스위치를 켜면 배경화면에 맞춘 색상을 적용하며(기본값 켜짐), 끄거나 미지원 기기에서는 기본 블루 테마를 사용합니다.

이 앱은 [MIT License](../LICENSE)로 배포됩니다. 서드파티 고지는 [NOTICE.md](../NOTICE.md)와 앱 내 **오픈 소스 라이선스**에서 확인할 수 있습니다.

전체 화면 라이선스 보기에서는 앱 본체와 라이브러리를 구분해 표시하며 이름, 라이선스, ID로 검색할 수 있습니다. 고지가 있는 항목에서는 **라이선스 본문**과 **저작권·고지**를 전환해 표시된 텍스트를 복사할 수 있습니다.

## 개발

JDK 27, Android SDK 37.2, Build Tools 37.0.0을 사용합니다. SDK 설정은 `minSdk 35`, `targetSdk 37`, `compileSdk 37.2`입니다.

릴리스 APK는 `arm64-v8a` 전용이며, 지원하는 10개 언어(`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) 리소스만 유지하여 의존 라이브러리의 불필요한 번역을 제외합니다. R8 코드 축소 및 리소스 축소를 활성화하고 불필요한 메타데이터를 제거했으며, JNI 라이브러리는 APK에서 직접 로드할 수 있도록 비압축으로 저장합니다(`useLegacyPackaging = false`).

`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease`로 검증하고 `bash tools/build-release.sh`로 서명된 APK를 빌드합니다. 자세한 내용은 [개발 노트](development.md)를 참고하세요.

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
