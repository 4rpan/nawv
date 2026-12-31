# nawv

Sign, patch, and install APKs on-device with APK Signature Scheme v3.

[![Download Latest APK](https://img.shields.io/github/v/release/4rpan/nawv?style=for-the-badge&logo=android&logoColor=white&label=Download%20Latest%20APK&color=238636)](https://github.com/4rpan/nawv/releases/latest)

> **Status — Feature Complete:** The full scope of `nawv` is realized and roughly done adding new features. Bug fixes will continue to land as needed, and **pull requests are welcome**.

## Screenshots

| Explore | Import | Installed | Settings |
| :---: | :---: | :---: | :---: |
| ![Explore](docs/screenshots/explore.png) | ![Import](docs/screenshots/import.png) | ![Installed](docs/screenshots/installed.png) | ![Settings](docs/screenshots/settings.png) |

## Features

### Signing & Patching
- **On-device V3 signing** — generates and manages a local RSA-2048 PKCS#12 keystore and signs with APK Signature Scheme v3 (`minSdkVersion` 28 for the v3 block), with an auto-sign toggle for unsigned APKs.
- **Hardware-sealed keystore recovery** — keeps an AndroidKeyStore-sealed snapshot (StrongBox / hardware-backed when available) inside app-private storage to recover automatically from local corruption without a PIN.
- **Low-memory streaming signer** — automatically falls back to a single-threaded, constant-memory V3 signer (`StreamingV3ApkSigner`) when available heap is low or an `OutOfMemoryError` occurs, allowing large APKs to be signed on constrained devices.
- **APK patching (Bring Your Own APK)** — inspect any `.apk` (size, SHA-256 checksum, current signature status, installed version) and customize before install:
  - App name
  - Application ID (package name)
  - Version name and version code
  - Custom launcher icon (automatically downsampled and scaled to PNG)
  - Optional local re-signing toggle
- **Overrides & Cache output** — writes patch metadata to `assets/nawv_byo_overrides.json` inside patched APKs and saves signed builds to `Nawv/Cache/`. Detects whether the package is already installed and lets you launch it directly or update it.
- **Fast pass-through** — when no metadata or icon edits are requested, signing runs directly on disk without decompressing or repacking ZIP entries.

### Explore (Local File Scanner)
- **Multi-folder scanning** — automatically scans `Download`, `Cache` (`Nawv/Cache`), `nawv` (`Nawv/` excluding `Cache`), and any custom folders added via Android's Storage Access Framework (SAF).
- **Search & filtering** — filter by folder or file type (`All`, `APK`, `ZIP`) and search by name or subfolder path.
- **Fast ZIP inspection** — scans only the ZIP Central Directory (with ZIP64 support) without decompressing archive contents, showing only `.zip` files that contain at least one `.apk` entry.
- **1-tap ZIP extraction** — extracts APK(s) from discovered archives into storage for signing and installation.
- **Direct install & cleanup** — install already-signed/Cache APKs with zero re-signing, launch already-installed apps, and delete single or multiple installed `.apk` files from storage.

### Import & GitHub Release Tracking
- **Local & remote import** — pick local `.apk` files, extract `.zip` archives into `Nawv/Download`, or download directly from `http://` / `https://` URLs.
- **Resilient downloader** — follows up to 8 HTTP/HTTPS redirects, reports live progress, supports cancellation, rejects HTML web pages and non-APK/ZIP files using magic-byte and archive inspection, and prompts before re-downloading an existing file.
- **GitHub release tracking** — add public repositories by `owner/repo` or GitHub URL to fetch their latest release assets (the `4rpan/nawv` repo is seeded by default).
- **Automatic update checks** — checks tracked repos in the background every 8 hours via `AlarmManager` (rescheduled on device boot), silently when opening the Import tab, or on demand per repo / for all repos.
- **Smart ABI detection** — inspects asset filenames against the device's supported ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`, etc.) without false-positive token matches:
  1. Prefers matching split ABI APK variants (ordered by device ABI priority, APKs over ZIPs).
  2. Falls back to explicitly labeled universal builds (`universal`, `fat`, `allabi`, `allarch`, `multiabi`, `noarch`).
  3. Falls back to untagged APKs/ZIPs without mislabeling them as universal.
  4. If no compatible or universal build exists, disables auto-download, shows an explanatory hint listing available ABIs, and opens the manual asset picker.
- **Strict GitHub download hosts** — release API asset URLs are only accepted over `https://` from `github.com`, `www.github.com`, `api.github.com`, and `*.githubusercontent.com` (with no embedded userinfo).

### Installed Apps
- **Managed app list** — displays apps installed through `nawv` with quick actions via Android's native `PackageManager`: launch app, uninstall, or open system app details.

### Keystore Backup, Secrets & Rotation
- **Encrypted `.zip` backup & restore** — exports `nawv-signing-backup.zip` containing `signing.env` encrypted with standard AES-256 (compatible with 7-Zip and desktop/mobile archive tools). Automatically detects backups saved at `Internal storage/Nawv/nawv-signing-backup.zip`.
- **Legacy `.enc` restore** — remains backward-compatible with older PIN-protected `.nawv_key_backup.enc` backups (PBKDF2-HMAC-SHA256 + AES-256-GCM with AAD-authenticated headers).
- **`.env` secrets import/export** — uses the exact 4 keys consumed by CI release workflows:
  - `SIGNING_KEYSTORE_BASE64`
  - `SIGNING_STORE_PASSWORD`
  - `SIGNING_KEY_ALIAS`
  - `SIGNING_KEY_PASSWORD`
- **Editable keystore credentials** — customize your key alias and generate strong CSPRNG passwords; repacks the PKCS#12 keystore while keeping the signing certificate and SHA-256 fingerprint unchanged (handles Android PKCS#12 providers that require matching store/key passwords automatically). Also supports importing legacy `JKS` keystores.
- **Key rotation** — generate a brand-new RSA-2048 signing key at any time.

### System & UX
- **Adaptive layout** — floating bottom navigation bar on phones and a side navigation rail on wide screens (`>= 840.dp`).
- **Guided onboarding & diagnostics** — startup permission checklist, install-unknown-apps guide, and structured error reports for inspection/signing failures.
- **No ADB, root, or accounts required.**

---

## Application ID

- **Application ID:** `eas.nawv.installer`

<details>
<summary>Check whether <code>nawv</code> is installed (Kotlin)</summary>

On Android 11+ (API 30+), add package visibility in your app's `AndroidManifest.xml`:

```xml
<manifest ...>
    <queries>
        <package android:name="eas.nawv.installer" />
    </queries>
</manifest>
```

Then check installation status with `PackageManager`:

```kotlin
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

const val NAWV_APPLICATION_ID = "eas.nawv.installer"

fun isNawvInstalled(context: Context): Boolean {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                NAWV_APPLICATION_ID,
                PackageManager.PackageInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(NAWV_APPLICATION_ID, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
```

</details>

---

## Deep Linking URL Structure (`nawv://`)

Other apps, browsers, release pages, and scripts can launch `nawv` directly using the `nawv://` custom URI scheme.

- **Action:** `android.intent.action.VIEW`
- **Categories:** `android.intent.category.DEFAULT`, `android.intent.category.BROWSABLE`
- **Scheme:** `nawv`
- **Application ID:** `eas.nawv.installer`
- **Launch Mode:** `singleTask` (reuses an existing `nawv` task via `onNewIntent`)

### Supported URL Patterns

| URL Pattern | Behavior |
| :--- | :--- |
| `nawv://` | Opens the **Import** tab. |
| `nawv://github/<owner>/<repo>` | Opens **Import**, tracks the repo, and fetches its latest release. |
| `nawv://github.com/<owner>/<repo>` | Same as above (also accepts `/releases` or `/releases/latest` suffixes). |
| `nawv://repo?owner=<owner>&repo=<repo>` | Same as above using query parameters. |
| `nawv://github?repo=<owner>/<repo>` | Same as above with `owner/repo` in the `repo` query param (also works with `github.com` or `repo` host). |
| `nawv://<owner>/<repo>` | Shorthand path-only form for fetching a GitHub repo's latest release. |
| `nawv://import?owner=<owner>&repo=<repo>` | Opens **Import** and fetches the repo's latest release. |
| `nawv://import/<owner>/<repo>` | Same as above. |
| `nawv://import?url=<encoded_url>` | Opens **Import** and resolves `<encoded_url>` (GitHub repo or direct APK/ZIP). |
| `nawv://download?url=<encoded_url>` | Opens **Import** and downloads the target APK/ZIP (or resolves a GitHub repo URL). |
| `nawv://install?url=<encoded_url>` | Alias for `nawv://download?url=...`. |
| `nawv://open?url=<encoded_url>` | Alias for `nawv://download?url=...`. |
| `nawv://https://<url>` / `nawv://http://<url>` | Direct prefixed shortcut (no URL encoding required). |
| `nawv://explore` | Opens the **Explore** tab. |
| `nawv://import` | Opens the **Import** tab. |
| `nawv://installed` | Opens the **Installed** tab. |
| `nawv://settings` | Opens the **Settings** tab. |

### Target URL Resolution & Validation Rules
- **URL encoding:** Always percent-encode the `url` query parameter (e.g., `https%3A%2F%2Fexample.com%2Fapp.apk`) so nested query strings or fragments survive parsing.
- **Allowed schemes:** Embedded target URLs must use `http://` or `https://`. Schemes like `file://`, `javascript:`, or missing hostnames are rejected with an error toast.
- **GitHub repo vs. direct asset:** When an embedded URL points to `github.com` or `www.github.com`:
  - Repo roots and release pages (e.g., `https://github.com/4rpan/nawv` or `.../releases/latest`) resolve to the latest release flow with smart ABI selection.
  - Direct asset URLs (paths containing `/download/` or ending in `.apk` / `.zip`) are downloaded directly.
- **GitHub owner/repo validation:** Owners and repo names are validated strictly (leading `@` on owner and trailing `.git` on repo are stripped automatically; `.` and `..` are rejected).
- **Query keys are case-insensitive** and the first occurrence of a key wins.

### Implementation Examples

**Android (Kotlin):**
```kotlin
// Open a GitHub repo's latest release in nawv
val githubIntent = Intent(
    Intent.ACTION_VIEW,
    Uri.parse("nawv://github/4rpan/nawv")
)
startActivity(githubIntent)

// Download & open a direct APK or ZIP URL
val encodedUrl = Uri.encode("https://example.com/app-release.apk")
val downloadIntent = Intent(
    Intent.ACTION_VIEW,
    Uri.parse("nawv://download?url=$encodedUrl")
)
startActivity(downloadIntent)
```

**HTML / Web Link:**
```html
<a href="nawv://github/4rpan/nawv">Install latest with nawv</a>
<a href="nawv://download?url=https%3A%2F%2Fexample.com%2Fapp-release.apk">Sign &amp; Install APK</a>
```

**Testing via ADB:**
```bash
adb shell am start -a android.intent.action.VIEW -d "nawv://github/4rpan/nawv"
adb shell am start -a android.intent.action.VIEW -d "nawv://download?url=https%3A%2F%2Fexample.com%2Fapp.apk"
adb shell am start -a android.intent.action.VIEW -d "nawv://settings"
```

---

## Sharing Links & Opening APKs from File Explorer

`nawv` registers both `ACTION_VIEW` and `ACTION_SEND` intent filters so users can open files from any file explorer or share links/files directly from browsers, GitHub, messengers, and download managers.

### 1. Opening `.apk` Files from a File Explorer (`ACTION_VIEW`)
Appears in the Android "Open with" chooser as **Sign & Install**.

- **Schemes:** `content://` and `file://`
- **Matched MIME types / extensions:**
  - `application/vnd.android.package-archive`
  - `application/octet-stream` when the path ends with `.apk` or `.APK` (matches up to 4 dots in the filename, e.g. `app.v1.2.3.apk`)
- **Behavior:** Copies the APK into staging and opens the **Sign & Patch** drawer immediately. The original source file on disk is **kept** (`deleteSourceAfterSign = false`).

> **Note:** Opening an unsigned APK from *inside* `nawv`'s own **Explore** tab deletes the original source file after signing and saving the signed copy to `Nawv/Cache/`. Opening or sharing from an external file explorer never deletes your source file.

**Sending an APK from another Android app:**
```kotlin
val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
val viewIntent = Intent(Intent.ACTION_VIEW).apply {
    setDataAndType(uri, "application/vnd.android.package-archive")
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
context.startActivity(viewIntent)
```

### 2. Sharing Files (`ACTION_SEND`, `EXTRA_STREAM`, `*/*`)
Appears in the Android Share Sheet as **Sign & Install w/ nawv**.

- **How it detects file type:** Copies the shared stream into app cache via `contentResolver` and inspects its actual structure (works even if the file lacks an extension or has a generic MIME type):
  - **Contains `AndroidManifest.xml`** → treated as an `.apk` and opened in the **Sign & Patch** drawer.
  - **ZIP Central Directory contains an `.apk` entry** → treated as an APK bundle `.zip`, extracted to `Nawv/Download/`, and opens the **Explore** tab on the `nawv` folder.
  - **Anything else** → discarded and displays an error toast.

### 3. Sharing Links or Text (`ACTION_SEND`, `EXTRA_TEXT`, `text/plain`)
Appears in the Android Share Sheet as **Sign & Install w/ nawv**.

- **URL extraction:** Automatically extracts the first supported URL from shared text (ignoring trailing punctuation like `.`, `,`, `;`, `)`, `]`, `>`, `"`, `'`), so messages like `"Try this release: https://github.com/4rpan/nawv"` work seamlessly.
- **Routing by scheme:**
  - `nawv://...` → passed directly to the deep link parser (see [Deep Linking URL Structure](#deep-linking-url-structure-nawv)).
  - `http://` / `https://` → opens the **Import** tab, prefills the URL field, and starts downloading immediately (validates APK/ZIP magic bytes, rejects HTML pages, and prompts if the file already exists).
  - `file://` → prefills the URL field on the **Import** tab.
  - `ftp://` / `magnet:?` → recognized and shows a notice that those protocols are not implemented yet.
  - Any other text → shows a toast indicating the text is not a supported URL.

**Sharing a link from another Android app:**
```kotlin
val shareIntent = Intent(Intent.ACTION_SEND).apply {
    type = "text/plain"
    putExtra(Intent.EXTRA_TEXT, "https://example.com/app-release.apk")
}
context.startActivity(Intent.createChooser(shareIntent, "Sign & Install w/ nawv"))
```

---

## Permissions

- **All Files Access / Storage** (`MANAGE_EXTERNAL_STORAGE` on Android 11+; legacy `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` on older versions) — scan `Download`, `Nawv`, and `Nawv/Cache` folders, extract ZIPs, and detect local key backups.
- **Install unknown apps** (`REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`) — hand signed APKs to Android's package installer.
- **Delete packages** (`REQUEST_DELETE_PACKAGES`) — uninstall apps from the **Installed** tab.
- **Internet & Network State** (`INTERNET`, `ACCESS_NETWORK_STATE`) — download APKs/ZIPs and check GitHub releases.
- **Run at startup** (`RECEIVE_BOOT_COMPLETED`) — reschedule periodic 8-hour GitHub release checks after reboot.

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
