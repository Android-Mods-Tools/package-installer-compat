# 実装と検証範囲

## Android 15・16のAOSP系実行試験（v0.2.17）

- Android 15 / API 35とAndroid 16 / API 36のGoogle APIsエミュレーターにMagisk 30.7、Vector 2.2、署名済みモジュールを導入しました。対象は各使い捨てAVDの`system_server`とGoogle Package Installerだけです。AOSP系の実行時に低target SDK、署名変更、同一アプリ権限、ダウングレード、インストール検証のフックが登録されました。旧インストーラーのダイアログと従来のエラー画面へのフックも登録されました。
- 低target SDK 22の試験APKは、スイッチがオフなら両OSで`INSTALL_FAILED_DEPRECATED_SDK_VERSION`、オンなら完全APKで導入成功、再びオフにすると拒否に戻りました。どの切り替えもシステム再起動なしです。
- 別の証明書で署名した上位版は、署名変更オフで`INSTALL_FAILED_UPDATE_INCOMPATIBLE`、オンで上書き成功でした。下位版はダウングレードオフで`INSTALL_FAILED_VERSION_DOWNGRADE`、オンで上書き成功でした。署名変更とダウングレードが重なる更新も、両方オンで成功しました。両スイッチをオフに戻すと各拒否が復活しました。両OSとも完全APKで確認しました。
- Vector 2.2では`system_server`にリモート設定の変更通知が届かない場合があり、設定画面上は切り替わっても旧値が再起動まで残りました。v0.2.17ではアプリが設定保存時に共有ファイルへ1バイトの状態を記録し、`system_server`が最大250ms間隔でその値を読み直します。ファイルが使えない環境では従来のリモート設定へ戻ります。補助プロセスは常駐させません。Vectorの原因は[上流の報告 #1083](https://github.com/JingMatrix/Vector/issues/1083)に記録されています。
- AOSP系でフック登録は確認しましたが、エラー画面の見た目、Playプロテクト画面、実ストア経由の更新は未検証です。One UI 7・8のファーム解析は静的照合であり、当該端末での実行試験ではありません。

## Android 15・16対応（v0.2.16）

- One UI 7 / Android 15の4ファーム（S24 Ultra `S928QOPS1BYI1`、Z Flip6 `F741QOPS1BYFC`、Z Fold6 `F956QOPS1BYH1`、A25 `A253QOPS1AYH2`）と、One UI 8 / Android 16の2ファーム（S24 Ultra `S928QOPS1DZH1`、A25 `A253QOPS1CZI2`）の `services.jar` を照合しました。パッケージ準備、署名照合、権限所有者の照合、検証セッションの対象メソッドが存在します。実行時にも引数・戻り値とフィールド型を確認し、一致しないフックは登録しません。
- Android 15の `InstallArgs.mInstallFlags` はfinal、Android 16のSamsung版では可変です。Android 15では `InstallRequest.getInstallFlags()` の返り値を、現在準備中の要求だけに限って補正します。Android 16では既存の一時フラグ変更を使います。検証セッションのフラグがfinalでも、反映後の値を確認できた要求だけ処理し、終了時に元へ戻します。
- AOSP系エミュレーターのAPI 35・36でv0.2.15検証APKを完全インストールし、設定画面が起動してスイッチを表示することを確認しました。両方の `services.jar` でも上記のメソッドと型を照合しました。この段階ではエミュレーターにVectorを導入していませんでした。v0.2.17で実行試験を追加しました。
- API 35・36のGoogle Package Installerは `InstallationFragment` ではなく `InstallFailedFragment.onCreateDialog(Bundle)` と `InstallFailed` の詳細コードを使います。v0.2.16では表示後のダイアログ本文を書き換える経路を追加し、従来の `InstallFailed` Activityも維持します。純AOSPの `com.android.packageinstaller` も適用範囲に含めます。エラー画面の実表示はVector導入後に検証が必要です。

## インストールエラーの説明

- Galaxy S26 Ultra `S948QOPS1BZK6` の `GooglePackageInstaller.apk` を解析しました。v2の `InstallRepository.setStageBasedOnResult` は公開ステータスと詳細なレガシーコード、システムのメッセージを `InstallFailed` へ渡します。`InstallationFragment.updateUI` は多くの詳細コードを汎用エラーへまとめていました。
- パッケージインストーラーのプロセスだけで表示処理をフックします。v2と従来の失敗画面のクラス・メソッド・フィールド型を照合し、一致した実装だけに登録します。失敗画面を描いた後でタイトルと本文を差し替えます。インストール結果やシステム側の検証には触れません。
- 設定の初期値はオンです。詳細コードが不明な場合は誤った理由を推測せず、コードとシステムの詳細を表示します。「別ユーザーに残る」は同名パッケージが既存というコードからの確認候補であり、他ユーザーの存在を確定した表示ではありません。
- 対応表はAndroid 17の `PackageManager` のレガシーコードに合わせ、`-1`～`-29` と `-100`～`-131` の全61コードに説明を割り当てています。`-29` は低target SDK、`-12` は端末OSがAPKの必要版より古い場合です。実機の `framework.jar` でSamsung独自の `-3000`～`-3007` も確認しました。これら8件は対応する定数の存在と値を実行中のフレームワークで確認できた場合だけSamsung向けの説明を使います。独自コードの説明は定数名からの推定であり、システムの詳細メッセージも併記します。将来の新コードは、誤判定せず番号とシステム詳細をそのまま表示します。


- Samsung Android 17の抽出済み `services.jar` から、`InstallPackageHelper.preparePackage(InstallRequest)` が低target SDK判定に使うフラグと、リクエスト専用の `InstallArgs` が可変であることを確認しました。抽出物のSHA-256は `f91580934cb971715a117ac640be05c62668c8a30a7d9c1d25f17243a924bce7` です。
- Android 17エミュレーターのAOSPビルドでは同じ判定を確認しましたが、フラグのフィールドはfinalでした。v0.2.16からは、この構造でも `InstallRequest.getInstallFlags()` の返り値に、パッケージ準備処理中の対象リクエストに限り一時的にフラグを加えます。
- スイッチはAPI 102のリモート設定で保存されます。モジュールはパッケージ準備処理が始まるときに値を参照し、その処理中だけ低target SDKの例外フラグを立てます。処理が終了すると、自分が立てたビットだけを元に戻します。元の戻り値と例外は維持します。
- 0.2.2から設定と処理を低target SDKの互換性に限定しました。上書き更新では既存の低target SDK設定を引き継ぎます。
- 初回はVectorがAndroidシステムにモジュールを読み込む必要があります。読み込み済みのモジュールは、対応するVectorが署名済みAPKの更新を検出するとホット更新を試みます。

## 新しい署名による上書き更新

- Galaxy Store `461211100` の抽出済みAPKでは、アプリ詳細 `getGUID()` に対応する証明書事前比較が不一致時に `SIGNATURE_PRECHECK_FAIL` でURL要求を止めることを確認しました。全アプリ署名変更スイッチがオンなら、パッケージ名を取得できた要求の事前比較コールバックを成功として渡します。APK自体の署名検証は対象外です。
- Google Play ストア `85441140` の抽出済みAPKでは、配信候補の証明書配列と端末側の証明書配列を比較する `akhb.a(String[])` とその呼び出しを確認しました。全アプリ署名変更スイッチがオンでパッケージ名を取得できた要求について、端末側の比較結果を成功にします。サーバー側の候補判定は未確認です。
- 両ストアとも既知のクラスは引数・戻り値・フィールド型で確認し、名前が変わった場合はDexKitによる文字列アンカーと型の照合を試みます。既知のクラス名を故意に不一致にした試験版を実機へ完全APKで導入し、両ストアでDexKit経由のフック登録を確認しました。対応する構造を発見できなければフックを登録しません。実際のストア更新を使った通過試験は未実施です。

- v0.2.13からAPK選択を不要にし、別のリモート設定キーで全アプリスイッチを保存します。旧版の個別対象設定はグローバル設定へ自動移行せず、初期値はオフです。
- `InstallPackageHelper.preparePackage` では全アプリ署名変更スイッチがオンの要求中だけ署名能力の判定を通します。続く `PackageManagerServiceUtils.verifySignatures` では、引数と戻り値、`PackageSetting.mName` の型を確認し、署名不一致エラーだけを解除します。共有UIDとシステム更新の引数がある要求、他のエラーは元の判定に従います。
- APK自体の署名、バージョン、端末ポリシーの検証は元のインストール処理に任せます。処理後の署名情報は新APKの内容になります。旧証明書に基づく権限やアプリ間連携には互換性がない場合があります。
- Samsung Android 17の抽出済み `services.jar` で上記メソッドとフィールドを照合しました。Android 17エミュレーターではアプリ画面の起動と操作項目の表示を確認しました。
- v0.2.12までの個別対象版は、Galaxy S26 Ultra（One UI 9、`S948QOPS1BZK6`）にVectorのホット更新で導入しました。異なる署名の試験APKを旧版へ通常上書きすると `INSTALL_FAILED_UPDATE_INCOMPATIBLE` でした。対象パッケージを選択してスイッチをオンにすると新版へ上書きでき、UID `10767` とアプリ内の試験データが残りました。選択外のパッケージは拒否されました。

## バージョンのダウングレード

- Galaxy S26 Ultra `S948QOPS1BZK6` の `services.jar` では `PackageManagerService.verifyReplacingVersionCode(PackageInfoLite,long,int)` が `PackageManagerServiceUtils.checkDowngrade` の結果を `-25` として返します。`INSTALL_ALLOW_DOWNGRADE` 相当のフラグだけでは製品ビルドの非デバッグアプリを通せません。
- 設定は署名変更とは独立し、v0.2.13から全アプリへ適用します。APKやパッケージ名の事前指定は不要です。署名も異なる旧版には両方のスイッチをオンにします。
- フックは戻り値が `-25` の場合に限り、導入要求のパッケージと `PackageSetting` の型・システムアプリ・APEX・共有UIDの状態を検証して成功に変更します。分割APK情報の破損を示す失敗や他のエラーコードは変更しません。
- 初期設定はオフです。ストアが古い版を提供する機能ではありません。v0.2.12の個別対象版では、試験用パッケージのv3から同一署名のv1へ、フルAPKで上書きできました。スイッチをオフに戻すと同じ要求は `INSTALL_FAILED_VERSION_DOWNGRADE` で拒否されました。異なる署名のv2も、署名変更との併用で上書きできました。

## インストール時のアプリ検証

- Galaxy S26 Ultra `S948QOPS1BZK6` の `VerifyingSession.handleStartVerify()` は検証開始前に `mInstallFlags` を参照します。全アプリの確認省略スイッチがオンのとき、処理中だけ `INSTALL_DISABLE_VERIFICATION` を立て、終了時に元の値へ戻します。APEXは対象外です。
- Play ストアの確認画面は `com.android.vending` の `PlayProtectDialogsActivity` でした。端末の `package_verifier_enable` を一時的に `0` にしても画面は出たため、設定は元に戻しました。
- v0.2.12の個別対象版では、試験用パッケージでスイッチをオフにするとPlayプロテクトの確認画面が出て、オンにすると画面を経ずに通常の更新完了画面まで進みました。v0.2.13は設定の適用対象を全アプリに変更しています。APK署名検証、バージョン検査などは引き続き行われます。

## v0.2.13 実機確認

- Galaxy S26 Ultra `S948QOPS1BZK6` に署名済みAPKを `adb install --no-incremental -r --user 0` で完全上書きしました。VectorのログでAndroidシステム、Google Play ストア、Galaxy Storeへのv15ホット更新と、各フックの登録を確認しました。
- APK選択欄がないこと、旧版の個別設定から全アプリ設定へ自動移行せず、署名変更・ダウングレード・アプリ検証の3スイッチがオフで始まることを画面で確認しました。
- 試験用アプリの同一署名v3からv1への上書きは、ダウングレードがオフなら `INSTALL_FAILED_VERSION_DOWNGRADE`、オンなら成功しました。異なる署名のv1からv2への更新は、署名変更がオフなら `INSTALL_FAILED_UPDATE_INCOMPATIBLE`、オンなら成功しました。両方オンでは、異なる署名のv2から古いv1へ上書きできました。いずれも完全APKで実施しました。
- アプリ検証を省略するスイッチがオンの間に試験用アプリを更新すると、`INSTALL_VERIFICATION_SKIPPED` が記録されました。この版でPlayプロテクトの確認画面自体を使った試験は未実施です。
- 試験後は3スイッチをすべてオフに戻し、試験用アプリを削除しました。ストアからの実際の更新は未確認です。

## v0.2.14 同一アプリの権限定義

- 署名の異なるAPKで既存アプリを更新すると、アプリ自身が所有する権限の再宣言で `INSTALL_FAILED_DUPLICATE_PERMISSION` となる場合があります。これは通常の署名更新判定とは別の検査です。
- BZK6の `InstallPackageHelper.doesSignatureMatchForPermissions(String, ParsedPackage, int)` は通常の署名更新判定とは別に、権限・権限グループの所有者の署名能力を照合します。新しいフックは元の結果がfalseのときだけ、所有者と更新対象が同じパッケージであり、更新処理中の対象とも一致し、既存アプリが非システム・非APEX・共有UIDなしの場合に限ってtrueにします。他のアプリやシステムが所有する権限は対象外です。メソッド名が変わっても引数・戻り値が一意に一致する場合は使えます。

参照: [Androidのtarget SDK制限と公式例外](https://developer.android.com/about/versions/15/behavior-changes-all#minimum-target-api-level) · [AOSP InstallPackageHelper](https://android.googlesource.com/platform/frameworks/base/+/main/services/core/java/com/android/server/pm/InstallPackageHelper.java)
