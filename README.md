# nawv

> **Ship your vibe coded apps with ease. Sign, Install, Update!**

`nawv` is a lightweight Android APK signing, patching, and installation utility built with Kotlin and Jetpack Compose. It lets you scan local folders, unzip APK archives in one tap, edit basic APK metadata, sign APKs locally with **APK Signature Scheme v3**, and install or update them directly on your device—with zero accounts, zero servers, and zero ADB setup required.

## Features

- **Tap `.apk` to Sign & Install** — Clicking a `.apk` file in any file manager, browser, or messaging app displays **Sign & Install** via `nawv`, opening the APK straight into the signing drawer to inspect/patch metadata, sign with your local V3 key, and install.
- **Intercept Shared URLs & Files** — Sharing a URL (`http://` / `https://`) or file (`.apk` / `.zip`) from another app into `nawv` (**Sign & Install w/ nawv**) intercepts the share and continues straight into downloading, extracting, signing, and installing.
- **Local V3 APK Signing & Encrypted Backup** — Automatically generates an on-device RSA-2048 keystore and signs unsigned or modified APKs using APK Signature Scheme v3. Rotate your signing key or create/restore a PIN-encrypted key backup anytime from Settings.
- **Metadata & Icon Patching** — Customize app name, package ID, version name, version code, or app icon before signing and installing.
- **Folder Scanning & 1-Click Unzip** — Scans Downloads, Nawv folders, and any extra folders you grant access to. Quickly inspect and extract `.zip` archives containing APKs without unpacking unrelated files.
- **Installed Apps Manager** — View apps installed with `nawv`, launch them, open Android App Info, or uninstall them via standard Android system prompts.
- **Adaptive Layout** — Edge-to-edge dark UI with a floating bottom navigation bar on phones and an adaptive navigation rail on wider screens.

## Permissions

Only the permissions needed for local signing, folder scanning, and installation are used:

- **All Files Access** (Android 11+) / **Storage** (Android 10 and below) — Scan Downloads and extract local `.zip` archives.
- **Install Unknown Apps** — Hand signed APKs off to Android's package installer.
- **Internet** — Download APKs or ZIPs when you import or share an `http://` or `https://` URL.

## Project Structure

Sources live under `src/main/kotlin/nawv/` across modular Gradle subprojects:

```text
app/               Main application entry point, manifest, launcher icons, and tests
core/
  model/           Shared config, navigation tab, and theme models
  datastore/       DataStore-backed local preferences
  signing/         On-device V3 APK signer, certificate generator, key backup crypto, and APK patcher
  appops/          Lightweight PackageManager listing/action models
  installer/       Android PackageInstaller session manager and result receiver
ui/
  theme/           Material 3 dark theme, typography (Inter + JetBrains Mono), and colors
  components/      Reusable cards, badges, buttons, and adaptive navigation chrome
  state/           MainViewModel, local folder explorer, BYO APK, key backup, ZIP scanner, URL downloader
  screens/         Onboarding, Explore, Import, Installed, Settings, and permission guide screens
```

## Build

Requires Android Studio / JDK 11+ and Android SDK 36 (minimum Android 7.0 / API 24).

Debug APK:

```bash
./gradlew :app:assembleDebug
```

Signed release APK (using the CI init script and your keystore or debug fallback):

```bash
./gradlew :app:assembleRelease \
  --init-script .github/gradle/ci-release.init.gradle \
  -PciKeystorePath=path/to/release.keystore \
  -PciStorePassword=*** \
  -PciKeyAlias=*** \
  -PciKeyPassword=***
```

Run local unit & Robolectric tests:

```bash
./gradlew :app:testDebugUnitTest
```

## Notes

- Rotating your local V3 signing key means previously installed apps signed with the old key must be uninstalled before installing updates signed with the new key.
- `nawv` works completely locally without requiring ADB, root, or third-party helper apps.
