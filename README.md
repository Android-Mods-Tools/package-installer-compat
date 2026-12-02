# Package Installer Compatibility

Android 15（API 35）以降、root環境、libxposed API 102対応のVectorが必要です。

[English](README.en.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases)

インストールに関する制限をアプリ画面のスイッチで切り替えるVectorモジュールです。ファイルマネージャー、ストア、ADBなどからのインストールに適用します。

1. 署名済みAPKをインストールします。
2. Vectorでこのモジュールを有効にし、「Androidシステム」「パッケージインストーラー」「Galaxy Store」「Google Play ストア」を適用範囲に含めます。初回だけシステム側へ読み込ませます。
3. アプリ画面で必要なスイッチをオンにします。変更は以降のインストールに反映されます。

## スイッチ

| スイッチ | 動作 | 初期値 |
| --- | --- | --- |
| 低いtarget SDKのインストールを許可 | 古いtarget SDKだけを理由とする拒否を解除 | オフ |
| 全アプリの署名変更拒否を解除 | 既存アプリと証明書が異なるAPKによる更新と、そのアプリ自身が所有する権限の再宣言を許可。Galaxy StoreとGoogle Play ストアの端末側の証明書照合にも適用 | オフ |
| 全アプリのダウングレード拒否を解除 | 通常のバージョン・リビジョンのダウングレード拒否を解除 | オフ |
| 全アプリのPlayプロテクト確認を省略 | インストール時のアプリ検証を省略 | オフ |
| インストールエラーの理由を表示 | 標準インストーラーに詳しい失敗理由とコードを表示 | オン |

署名変更とダウングレードのスイッチは併用できます。既存の設定で選んでいたAPK・パッケージは、この版では全アプリ設定へ自動移行しません。全アプリ設定は初期値オフなので、必要なスイッチを改めてオンにしてください。

システムアプリ、共有UID、APEXなどは、対応するフックが安全に扱えない場合に除外されます。APK自体の署名、権限モデル、サンドボックス、端末ポリシーの検査は維持します。古い版が新しい版のデータを読めるとは限りません。ストア側が更新を提示しない場合は、このモジュールでは変更できません。

## 開発

JDK 27、Android SDK 37.2、Build Tools 37.0.0を使用します。`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` で検証し、`bash tools/build-release.sh` で署名済みAPKを作成します。詳細は[開発ノート](docs/development.md)を参照してください。
