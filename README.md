# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

日本語 · [English](README.en.md) · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

インストールに関する制限をアプリ画面のスイッチで切り替える Vector モジュールです。ファイルマネージャー、ストア、ADB などからのインストールに適用します。

## 導入と更新

Android 15（API 35）以降の `arm64-v8a` 端末専用です。root 環境と libxposed API 102 対応の Vector が必要です。

1. [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) の署名済み APK または [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager) からインストール・更新できます。
2. Vector でこのモジュールを有効にし、「Androidシステム」「パッケージインストーラー」「Galaxy Store」「Google Play ストア」を適用範囲に含めます。初回だけフレームワークを再読み込みしてください。
3. アプリ画面で必要なスイッチをオンにします。変更は以降のインストールに反映されます。

## スイッチ

| スイッチ | 動作 | 初期値 |
| --- | --- | --- |
| 低いtarget SDKのインストールを許可 | 古い target SDK だけを理由とする拒否を解除 | オフ |
| 全アプリの署名変更拒否を解除 | 既存アプリと証明書が異なる APK による更新と、そのアプリ自身が所有する権限の再宣言を許可。Galaxy Store と Google Play ストアの端末側の証明書照合にも適用 | オフ |
| 全アプリのダウングレード拒否を解除 | 通常のバージョン・リビジョンのダウングレード拒否を解除 | オフ |
| 全アプリのPlayプロテクト確認を省略 | インストール時のアプリ検証を省略 | オフ |
| インストールエラーの理由を表示 | 標準インストーラーに詳しい失敗理由とコードを表示 | オン |

署名変更とダウングレードのスイッチは併用できます。旧版で個別に選んだ APK・パッケージは全アプリ設定へ自動移行しません。全アプリ設定は初期値がオフなので、更新後に必要なスイッチをオンにしてください。

システムアプリ、共有 UID、APEX などは、対応するフックが安全に扱えない場合に除外されます。APK 自体の署名、権限モデル、サンドボックス、端末ポリシーの検査は維持します。古い版が新しい版のデータを読めるとは限りません。ストア側が提供していない更新を、このモジュールで表示させることはできません。

## DexKit のキャッシュとクラッシュ保護

- **解析結果の再利用** — パッケージインストーラー、Google Play ストア、Galaxy Store のフック先を機能別に調べ、対象 APK・OS ビルド・モジュールのバージョンに応じて結果を保存します。一時的な解析エラーは「未検出」として保存しません。
- **システム解析** — このアプリが `services.jar` を解析し、設定を通じて結果を Android システム（`system_server`）と共有するため、起動ごとの再解析を省けます。OS や対象アプリの更新後は、このアプリを一度開いてキャッシュを更新してください。
- **保護状態の確認** — 起動に連続して失敗すると、該当するホストのフックだけを自動停止します。`ApplicationExitInfo` により通常のプロセス終了を誤検知しないよう判定します。アプリの「クラッシュ保護」には、停止中のホスト（`system_server`、パッケージインストーラー、Google Play ストア、Galaxy Store）の名前が表示されます。ホストごとの状態は Direct Boot に対応したデバイス暗号化（DE）ストレージに保存されます。
- **解除方法** — モジュール、OS ビルド、対象 APK のいずれかが更新されると、該当するブロックは自動で解除されます。「クラッシュ保護を解除」で全ホストのブロックを手動で解除することもできます。解除後は対象アプリを再起動してください。`system_server` の場合は端末を再起動します。

## 対応言語

アプリは全 10 言語に対応しています。Android 13 以降の OS「アプリの言語」設定（`android:localeConfig`）からアプリ単体の表示言語を切り替えられます。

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

## 外観とライセンス

アプリは Material 3（DayNight）を採用しています。アプリ画面で壁紙の色に合わせる **Material You**（Dynamic Color）を切り替えられます。初期値はオンで、オフの場合や非対応端末では標準のブルーテーマを使います。

本アプリは [MIT License](LICENSE) で配布しています。サードパーティの通知は [NOTICE.md](NOTICE.md) とアプリ内の「オープンソースライセンス」で確認できます。

フルスクリーンのライセンス画面では、アプリ本体とライブラリを分けて表示し、名前・ライセンス・ID で検索できます。通知がある項目では「ライセンス本文」と「帰属・通知」を切り替えられます。表示中の本文はコピーできます。

## 開発

JDK 27、Android SDK 37.2、Build Tools 37.0.0 を使用します。SDK 設定は `minSdk 35`、`targetSdk 37`、`compileSdk 37.2` です。

リリース APK は `arm64-v8a` のみを対象とし、対応 10 言語（`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`）の翻訳リソースのみを保持して依存ライブラリの不要な翻訳を除外しています。R8 によるコード縮小とリソース縮小を有効にし、不要なメタデータを除外しています。JNI ライブラリは APK から直接読み込めるよう非圧縮で格納します（`useLegacyPackaging = false`）。

`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` で検証し、`bash tools/build-release.sh` で署名済み APK を作成します。詳細は[開発ノート](docs/development.md)を参照してください。

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
