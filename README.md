# nawv

Sign, patch, and install APKs on-device with APK Signature Scheme v3.

[![Download Latest APK](https://img.shields.io/github/v/release/4rpan/nawv?style=for-the-badge&logo=android&logoColor=white&label=Download%20Latest%20APK&color=238636)](https://github.com/4rpan/nawv/releases/latest)

> **Status — Feature Complete:** The full scope of `nawv` is realized and roughly done adding new features. Bug fixes will continue to land as needed, and **pull requests are welcome**.

## Screenshots

| Explore | Import | Installed | Settings |
| :---: | :---: | :---: | :---: |
| ![Explore](docs/screenshots/explore.png) | ![Import](docs/screenshots/import.png) | ![Installed](docs/screenshots/installed.png) | ![Settings](docs/screenshots/settings.png) |

## Features

- **Local V3 signing** — on-device RSA-2048 keystore, auto-signs unsigned APKs
- **Tap & share intents** — open `.apk` files or share URLs/ZIPs straight into `nawv`
- **APK patching** — edit app name, package ID, version, and icon before install
- **Folder scanning** — scans `Download`, `Nawv`, `Cache`, and custom folders; 1-tap ZIP extraction
- **GitHub release tracking** — tracks public repos, checks updates every 8h, downloads latest APK/ZIP
- **Smart ABI detection** — auto-selects matching split ABI variants, falls back to universal builds, and disables auto-update with a hint & manual file picker when no compatible build exists
- **Installed apps** — launch or uninstall apps installed via `nawv`
- **Key backup & secrets** — encrypted `.zip` backup/restore, `.env` import/export, key rotation

## Permissions

- **All Files Access / Storage** — scan folders and extract ZIPs
- **Install unknown apps** — hand signed APKs to Android's installer
- **Internet** — download APKs/ZIPs and check GitHub releases

## Build & Test

Requires JDK 11+, Android SDK 36, minSdk 24.

```bash
# Debug APK
./gradlew :app:assembleDebug

# Release APK
./gradlew :app:assembleRelease \
  --init-script .github/gradle/ci-release.init.gradle \
  -PciKeystorePath=path/to/release.keystore \
  -PciStorePassword=*** \
  -PciKeyAlias=*** \
  -PciKeyPassword=***

# Unit & Robolectric tests
./gradlew :app:testDebugUnitTest

# Regenerate screenshots
CAPTURE_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest --tests nawv.ScreenshotGeneratorTest
```

## Notes

- No ADB, root, or accounts required.
- Debug builds include sample seeded data across Explore, Import, Installed, and Settings.
- Rotating your signing key requires uninstalling previously signed apps before updating.
