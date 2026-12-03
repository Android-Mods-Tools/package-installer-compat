# Package Installer Compatibility 引き継ぎ

## 2026-12-02 追記

以下は2026-12-01時点の記録であり、公開状態と実装状況の記述は更新前のものです。
v0.2.7で選択したパッケージに限り、異なる署名のAPKを旧版の削除なしで上書きできる機能を追加しました。選択時に表示するAPKの署名指紋は、その後の更新APKを制限しません。機能は初期設定OFFです。

Galaxy S26 Ultra（Android 17、S948QOPS1BZK6）で、通常時には署名不一致で失敗するテストアプリの更新が、機能ONで成功することを確認しました。別の鍵で再更新してもUIDとアプリ内データを保持しました。機能OFF時と選択対象外のアプリは従来どおり拒否されました。システムアプリと共有UIDのアプリは対象外です。現在の仕様と検証結果はREADMEと `docs/development.md` を参照してください。

更新日: 2026-12-01

## 1. 現在地

- GitHub: https://github.com/Android-Mods-Tools/package-installer-compat
- Macの作業リポジトリ: `/Users/ryuya/Documents/OneUIMods/package-installer-compat`
- ブランチ: `main`
- 公開ソース基準コミット: `f00aa78` (`Require Android 17 for new installs`)
- 資料作成前の `main` と `origin/main` の差分: なし
- 公開版: [v0.2.17](https://github.com/Android-Mods-Tools/package-installer-compat/releases/tag/v0.2.17)
- 公開版の `versionCode`: 7
- アプリID: `net.ryuya_dev.packageinstallercompat`
- 必要環境: Android 17 / API 37、root、libxposed API 102対応Vector

資料作成前の公開ソース作業ツリーはクリーンで、v0.2.5相当の状態である。新機能の公開、実機導入、GitHubへのpushは行っていない。

## 2. 公開版の機能

Samsung Android 17のパッケージ準備処理へ、一時的に `INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK` を追加する。目的は、低いtarget SDKだけを理由に拒否されるAPKの導入を許可することに限定している。

- 初期設定はOFF
- Vectorの適用先は `Androidシステム`
- 設定はlibxposed API 102のリモート設定へ保存
- 対象のインストール要求だけにフラグを追加
- 処理終了時に、このモジュールが追加したビットだけを復元
- 元の戻り値と例外を維持
- 必要なクラス、メソッド、フィールド型が一致しない環境ではフックを登録しない
- 署名、バージョン、端末ポリシーなど低target SDK以外の検証はAndroidへ任せる

主要ファイル:

- `app/src/main/java/net/ryuya_dev/packageinstallercompat/HookEntry.kt`
- `app/src/main/java/net/ryuya_dev/packageinstallercompat/TemporaryInstallFlag.kt`
- `app/src/main/java/net/ryuya_dev/packageinstallercompat/CompatApplication.kt`
- `app/src/main/java/net/ryuya_dev/packageinstallercompat/MainActivity.kt`
- `docs/development.md`

## 3. 実装済みの互換性と検証

公開版では次を確認済み。

- Samsung Android 17の抽出済み `services.jar` で、対象メソッド、要求オブジェクト、インストールフラグの型を照合
- Android 17 AOSPでフィールドがfinalの構造を検出し、フック登録を中止
- Android 17の純正ROM 28本でフレームワーク参照4件が一致
- 単体試験4件
- release Lintと署名済みAPKのビルド

実機で未確認の項目:

- 低target SDKのテストAPKをAndroid標準画面から導入する一連の操作
- 各対応ファームでのインストール後処理
- Vectorのホット更新後に、実際の次回インストールへ設定が反映されること

## 4. 新しい署名での更新要求

要求の経緯:

1. 署名鍵を失った場合に備え、選択APKのパッケージ名と署名を表示し、新しい署名で再インストールする案が出た。
2. Android標準の確認画面を使い、旧版を削除してから新版を導入する試作を作成した。
3. その後、要件が「旧版を削除せず、アプリ内データを維持したまま異なる署名で上書き」に変更された。
4. 非公開かつ個人のテスト環境だけで使う案も出た。

現在の結論:

- 異なる署名を同一アプリとして扱い、旧版のUID、データ、権限を引き継ぐ署名検証回避は実装していない。
- 公開版v0.2.5にも、そのためのコードや設定は含まれていない。
- 非公開版、実機版、GitHub Releaseも作成していない。
- 正規の上書き更新には、元の署名鍵、または元の鍵から承認されたAPK Signature Scheme v3の署名履歴が必要。
- Play App Signingで失ったものがアップロード鍵だけなら、Play Consoleのアップロード鍵再設定を利用できる。

参考:

- Android APK Signature Scheme v3: https://source.android.com/docs/security/features/apksigning/v3
- Play App Signing: https://developer.android.com/studio/publish/app-signing#reset_upload_key

## 5. 未公開の削除・再インストール試作

試作は次のstashへ退避済み。

```text
stash@{0}: On main: Unpublished reinstall prototype (requirement changed to in-place updates)
```

変更は11ファイル、追加432行。主な内容は次のとおり。

- `ACTION_OPEN_DOCUMENT`による完全APKの選択
- APKのパッケージ名、バージョン、SHA-256署名指紋の表示
- 導入済みアプリとの署名・署名履歴比較
- `ACTION_APPLICATION_DETAILS_SETTINGS`で旧版のアプリ情報を開く
- `FileProvider`経由でAndroid標準インストーラーを開く
- 旧版削除時にデータが消えることの表示

API 37のヘッドレスAOSP AVDで、別々の一時署名鍵を使った試験アプリにより、標準の削除確認とインストール確認を通過した。これは削除後の再インストール案の試験であり、異署名の上書きではない。

このstashは現在の「削除せず上書き」という要件を満たさない。明示的に削除・再インストール方式へ戻す場合だけ、一時ブランチへ展開して再評価する。stash自体は引き継ぎ判断が終わるまで削除しない。

## 6. ビルド中間物の注意

`app/build` には未公開試作をビルドしたときの `0.2.6` / `versionCode 8` の中間生成物が残っている。一方、追跡対象の `app/build.gradle` はv0.2.5 / versionCode 7である。

- `app/build` はGit管理外
- 中間生成物を配布物や現行ソースの証拠として使わない
- 次の開発開始前に `./gradlew clean` を実行
- `dist/` もGit管理外で、ローカルの `release-metadata.json` は0.2.4のまま古い
- 公開状態はGitHub Releaseと、現在の追跡ソースから確認する

## 7. 安全に追加できる候補

署名検証を回避せず、Package Installer Compatibilityへ追加できる候補:

- 選択APKのパッケージ名、versionCode、versionName、署名SHA-256の表示
- 導入済みアプリの署名SHA-256とAPK Signature Scheme v3履歴の比較
- 同一署名または有効な署名履歴の場合だけAndroid標準の更新画面を開く
- 不一致時に理由を明示し、既存アプリを変更しない
- Play App Signingで、アプリ署名鍵とアップロード鍵の違いを案内
- 自作アプリの署名証明書一覧をエクスポートし、鍵紛失を早期検出
- 別applicationIdのテスト版として併存するための案内

## 8. 再開手順

```bash
cd /Users/ryuya/Documents/OneUIMods/package-installer-compat
git status --short --branch
git fetch origin
git rev-list --left-right --count main...origin/main
git stash list
./gradlew clean
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

新しい版を作る場合:

1. `versionCode` と `versionName` を必ず上げる。
2. 単体試験と、対応する純正フレームワークの型照合を追加する。
3. `bash tools/build-release.sh` で継続署名した完全APKを作る。
4. `zipalign -c -P 16 4` と `apksigner verify --verbose --print-certs` を確認する。
5. エミュレーターへ完全APKを通常インストールし、設定OFF時とON時を比較する。
6. 実機更新が明示的に求められた場合だけ、現在版との継続署名を先に確認する。
7. ネットワークADBでは増分インストールを使わず、完全APKを `adb install --no-incremental` で導入する。
8. 端末の通常再起動は行わない。必要な場合もユーザー指示に従いソフトリブートまたは対象プロセスの再読み込みを使う。

## 9. リリース時の確認項目

- Git作業ツリーがクリーン
- 署名鍵とパスワードをログ、ソース、配布ZIPへ含めていない
- 既存公開版と新APKの署名継続性が一致
- APKが16 KiB zip-aligned
- APK、署名情報、source ZIP、SHA256SUMS、release metadataの版が一致
- GitHubから再取得した配布物のSHA-256がローカル確定値と一致
- READMEと `docs/development.md` の対応範囲・未確認項目を更新

## 10. 引き継ぎ時点で行っていないこと

- 署名検証回避の実装
- 未公開試作の復元、コミット、push、release
- Package Installer CompatibilityのGalaxy実機更新
- 端末の画面操作、SystemUI再読み込み、ソフトリブート、通常再起動
- 既存アプリの削除やアプリ内データの変更
