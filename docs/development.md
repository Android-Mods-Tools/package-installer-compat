# 実装と検証範囲

## インストールエラーの説明

- Galaxy S26 Ultra `S948QOPS1BZK6` の `GooglePackageInstaller.apk` を解析しました。v2の `InstallRepository.setStageBasedOnResult` は公開ステータスと詳細なレガシーコード、システムのメッセージを `InstallFailed` へ渡します。`InstallationFragment.updateUI` は多くの詳細コードを汎用エラーへまとめていました。
- パッケージインストーラーのプロセスだけで表示処理をフックします。v2と従来の失敗画面のクラス・メソッド・フィールド型を照合し、一致した実装だけに登録します。失敗画面を描いた後でタイトルと本文を差し替えます。インストール結果やシステム側の検証には触れません。
- 設定の初期値はオンです。詳細コードが不明な場合は誤った理由を推測せず、コードとシステムの詳細を表示します。「別ユーザーに残る」は同名パッケージが既存というコードからの確認候補であり、他ユーザーの存在を確定した表示ではありません。
- 対応表はAndroid 17の `PackageManager` のレガシーコードに合わせ、`-1`～`-29` と `-100`～`-131` の全61コードに説明を割り当てています。`-29` は低target SDK、`-12` は端末OSがAPKの必要版より古い場合です。実機の `framework.jar` でSamsung独自の `-3000`～`-3007` も確認し、計69コードを対応表に入れました。独自コードの説明は定数名からの推定であり、システムの詳細メッセージも併記します。将来の新コードは、誤判定せず番号とシステム詳細をそのまま表示します。


- Samsung Android 17の抽出済み `services.jar` から、`InstallPackageHelper.preparePackage(InstallRequest)` が低target SDK判定に使うフラグと、リクエスト専用の `InstallArgs` が可変であることを確認しました。抽出物のSHA-256は `f91580934cb971715a117ac640be05c62668c8a30a7d9c1d25f17243a924bce7` です。
- Android 17エミュレーターのAOSPビルドでは同じ判定を確認しましたが、フラグのフィールドはfinalでした。この構造ではフックを登録しません。
- スイッチはAPI 102のリモート設定で保存されます。モジュールはパッケージ準備処理が始まるときに値を参照し、その処理中だけ低target SDKの例外フラグを立てます。処理が終了すると、自分が立てたビットだけを元に戻します。元の戻り値と例外は維持します。
- 0.2.2から設定と処理を低target SDKの互換性に限定しました。上書き更新では既存の低target SDK設定を引き継ぎます。
- 初回はVectorがAndroidシステムにモジュールを読み込む必要があります。読み込み済みのモジュールは、対応するVectorが署名済みAPKの更新を検出するとホット更新を試みます。

## 新しい署名による上書き更新

- 選択したAPKをキャッシュへコピーして署名とパッケージ名を読み、導入済みアプリの情報と照合します。システムアプリと共有UIDを持つアプリは対象外です。
- 設定はリモート設定に保存します。パッケージ名を選んでスイッチを有効にしたときだけ、そのパッケージの更新要求を扱います。選択APKの証明書SHA-256は画面表示に使い、許可の条件には使いません。
- `InstallPackageHelper.preparePackage` では選択したパッケージの要求中だけ署名能力の判定を通します。続く `PackageManagerServiceUtils.verifySignatures` では、引数と戻り値、`PackageSetting.mName` の型を確認し、選択パッケージの署名不一致エラーだけを解除します。共有UIDとシステム更新の引数がある要求、他のエラー、ほかのパッケージは元の判定に従います。
- APK自体の署名、バージョン、端末ポリシーの検証は元のインストール処理に任せます。処理後の署名情報は新APKの内容になります。旧証明書に基づく権限やアプリ間連携には互換性がない場合があります。
- Samsung Android 17の抽出済み `services.jar` で上記メソッドとフィールドを照合しました。Android 17エミュレーターではアプリ画面の起動と操作項目の表示を確認しました。
- Galaxy S26 Ultra（One UI 9、`S948QOPS1BZK6`）にVectorのホット更新で導入しました。異なる署名の試験APKを旧版へ通常上書きすると `INSTALL_FAILED_UPDATE_INCOMPATIBLE` でした。対象パッケージを選択してスイッチをオンにすると新版へ上書きでき、UID `10767` とアプリ内の試験データが残りました。
- 表示中の証明書指紋とは別の鍵で署名した次の版も、スイッチのオンで上書きできました。オフでは同じ要求が署名不一致で拒否され、旧版とデータが維持されました。スイッチがオンでも、選択外のパッケージの異署名更新は拒否されました。

参照: [Androidのtarget SDK制限と公式例外](https://developer.android.com/about/versions/15/behavior-changes-all#minimum-target-api-level) · [AOSP InstallPackageHelper](https://android.googlesource.com/platform/frameworks/base/+/main/services/core/java/com/android/server/pm/InstallPackageHelper.java)
