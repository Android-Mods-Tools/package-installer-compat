# Package Installer Compatibility

Installation requires Android 17 (API 37) or later.

[日本語](README.md)

A Vector module that handles low target SDK APKs and updates to apps signed with a new key. Root and a Vector build with libxposed API 102 are required.

1. Install the signed APK.
2. Enable the module in Vector, scope it to **Android System**, and reload the framework once.
3. Open the module app and turn on **Allow low target SDK installs**. The switch defaults to off. After the initial load, switch changes apply to subsequent installations.
4. Open the APK in Android's regular package installer.

For an update signed with a new key, choose the APK under **Update with a new signature**. The app shows the package name and certificate, enables the selected package, and opens Android's installer. While the switch is on, an update to that package can use any new certificate fingerprint. Turn it off after use.

Shared-UID apps, system apps, and APKs with a different package name are excluded. Android continues to verify the APK's own signature, version and device policy. Permissions or integrations tied to the old certificate may change after an update. Each hook requires a compatible framework structure.

For build instructions and verification scope, see the [development notes](docs/development.md).
