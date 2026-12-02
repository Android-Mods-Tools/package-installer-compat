# Package Installer Compatibility

Installation requires Android 17 (API 37) or later.

[日本語](README.md)

A Vector module that handles low target SDK APKs, updates to apps signed with a new key, and detailed installation errors. Root and a Vector build with libxposed API 102 are required.

1. Install the signed APK.
2. Enable the module in Vector and scope it to **Android System**, **Package Installer**, **Galaxy Store**, and **Google Play Store**. Reload the framework once for system hooks.
3. Open the module app and turn on **Allow low target SDK installs**. The switch defaults to off. After the initial load, switch changes apply to subsequent installations.
4. Open the APK in Android's regular package installer.

For an update signed with a new key, choose the APK under **Update with a new signature**. The app shows the package name and certificate, enables the selected package, and opens Android's installer. While the switch is on, an update to that package can use any new certificate fingerprint. Turn it off after use.

To replace an app with an older version, choose its APK under **Install an older app version**. The switch bypasses ordinary version and revision downgrade rejection only for that package. When the selected APK also has a different signing certificate, the app enables the signature switch at the same time. System apps, shared UIDs, APEX, permission-model downgrades, and sandbox downgrades remain excluded. Older code may not understand data written by a newer version.

**Skip Play Protect prompt for selected apps** defaults to off. When enabled, install-time app verification is skipped only for packages selected and enabled in the signature or downgrade sections. APK signature and package checks still run.

The same switch covers device-side certificate matching in Galaxy Store and Google Play Store for the selected package. Updates still depend on each store offering the release; server-side eligibility is outside this hook.

**Explain install errors** defaults to on. When scoped to Package Installer, it shows distinct reasons for signature conflicts, version downgrades, deprecated target SDKs, incompatible Android versions, missing storage or split APKs, and other failures. An app remaining in another user or work profile is presented as a possibility when the package already exists. Unknown failures retain the system code and detail. This feature changes only the displayed error.

Shared-UID apps, system apps, and APKs with a different package name are excluded. Android continues to verify the APK's own signature, version and device policy. Permissions or integrations tied to the old certificate may change after an update. Each hook requires a compatible framework structure.

For build instructions and verification scope, see the [development notes](docs/development.md).
