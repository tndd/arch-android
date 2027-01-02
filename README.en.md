<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="108" alt="Arch for Android Icon" />
</p>

<h1 align="center">Arch for Android</h1>

<p align="center">
  Desktop-class tab management, one swipe away.<br />
  A lightweight, native Arc-inspired Android browser modeled after Arch for macOS.
</p>

<p align="center">
  <a href="README.md">日本語</a> | <strong>English</strong> | <a href="README.zh-CN.md">简体中文</a>
</p>

<p align="center">
  <a href="https://github.com/tndd/arch-android/actions/workflows/build.yml"><img src="https://github.com/tndd/arch-android/actions/workflows/build.yml/badge.svg" alt="Build CI" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-17-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <a href="https://github.com/tndd/arch-android/releases"><img src="https://img.shields.io/badge/Release-latest-0A84FF?logo=github&logoColor=white" alt="Latest Release" /></a>
</p>

---

## Overview

**Arch for Android** is an Arc-style browser built on Android's system WebView.  
Swipe from the left edge to summon the sidebar and manage **Spaces, Favorites, Stock (pinned tabs), Folders, and the Command Bar** seamlessly on a phone.

> **Status**: Stable release (`1.0` / Package ID: `ai.muse.archproto`)\
> **Requirements**: Android 8.0 (API 26)+ (physically verified on Galaxy Z Fold)

## Features

- **Arc-style Sidebar & Spaces**
  - Swipe right to reveal the sidebar and organize tabs across Spaces, the Favorites grid, Stock (pinned items), and folders
- **Command Bar (Arc-style)**
  - Quickly jump to open tabs grouped by Space, enter URLs, or browse search suggestions
  - Swipe left-to-right on the command bar to smoothly return to the previous tab
- **Intuitive Drag-and-Drop & Swipe Actions**
  - Long-press a tab, folder, or favorite, then move it to reorder; moving right away scrolls the list. Release a long-pressed folder without moving to edit it
  - Drag items between the tab list, Favorites grid, and Stock shelf
  - Where a page uses horizontal swipes (image viewers, carousels), the page wins; swipes that start at a screen edge always control the app
  - Swipe rows to pin, rename, or archive tabs
- **History Navigation**
  - Swipe the address pill to open and close the history view
  - Consecutive visits to the same domain collapse into one row; tap to expand, swipe right to delete
- **Passkey (WebAuthn) Support**
  - Supports WebAuthn / passkeys inside WebView via `androidx.webkit` and Android Credential Manager
- **Ad Blocking & Dark Mode**
  - Built-in filter list ad blocking (including sponsored results on Google Search) and the app's own web dark mode, which inverts page colors; both can be switched per site
- **Adaptive Icon**
  - Shares the Arch for macOS visual identity, adapted for Android launcher masks (circle, squircle, rounded square, etc.)

## Installation & Updates

On every push to `main`, CI creates tag `v1.1.N` and an official GitHub Release (N counts first-parent commits since v1.0.346, versionCode counts all commits) and publishes the smoke-tested APK as `arch-1.1.N.apk`. Every version's APK is kept, and each release records the changes, the APK SHA256 and the source commit.

### Option 1: Direct Download
1. Open the latest release on the [Releases page](https://github.com/tndd/arch-android/releases) from your phone
2. Download and tap `arch-<version>.apk` to install (no unzipping required)

### Option 2: Auto-Update with Obtainium (Recommended)
Register this repository (`https://github.com/tndd/arch-android`) in [Obtainium](https://github.com/ImranR98/Obtainium) to receive update notifications and install new builds in one tap.  
Because CI signs APKs with the shared debug keystore, updates install directly over previous builds while preserving your data.

> [!NOTE]
> If the repository is private, add a read-only GitHub Personal Access Token (PAT) in Obtainium's settings.

## Development & Build

### Prerequisites
- JDK 17
- Android SDK (`compileSdk 34` / `minSdk 26`)
- Gradle (via the bundled `./gradlew`)

### Local Build

```bash
./gradlew assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`

Install over an existing build on an emulator or connected device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### CI & Testing Pipeline

[.github/workflows/build.yml](.github/workflows/build.yml) runs automatically on every push to `main` and every pull request. Pull requests run only `assemble`; the other jobs run on `main` pushes and manual runs. Before merging, run the instrumentation tests related to your change with `bash scripts/run-local-tests.sh 1 Arch5021 <test name>...`; CI runs the full suite after the merge:

| Job | Description |
| :--- | :--- |
| `assemble` | Runs unit tests and builds both APKs once, verifying version, signatures and SHA-256 digests |
| `instrumentation` | Splits the full instrumentation suite across five independent API 34 emulators, verifying installed APK digests, startup, test IDs and JUnit results |
| `build` | Verifies the combined results cover every test and uploads the verified APKs |
| `release` | Publishes the same signed APK after all checks pass. PRs never publish and superseded main runs do not publish and re-runs never duplicate a release |

> [!TIP]
> A fallback manual pipeline (`aapt2 → kotlinc → d8 → zipalign → apksigner`) is provided in [manual-build.sh](manual-build.sh) for environments where the Gradle daemon cannot start. See the script header for setup details.

## Project Structure

```text
app/src/main/
├── AndroidManifest.xml
├── java/ai/muse/archproto/
│   ├── MainActivity.kt                       # Startup, lifecycle, and back handling
│   ├── MainActivity*.kt                      # Per-screen UI and interaction (sidebar, command bar, settings, history, drag)
│   ├── UiParts.kt / ThemePalette.kt          # Shared UI parts, dimensions, and colors
│   ├── BrowserState*.kt / StateStore.kt      # Tab, Space, Favorite, and history state and persistence
│   ├── CommandSearch.kt                      # Command bar search and suggestion engine
│   ├── WebViewPoolManager.kt / Tab*Client.kt # WebView management and page callbacks
│   ├── AdBlocker.kt / WebDarkModeEngine.kt   # Ad blocking and web page darkening
│   ├── Media*.kt / PipMediaController.kt     # Background media playback and picture-in-picture
│   └── FaviconCache.kt                       # Favicon fetching and caching
└── res/
    ├── drawable/            # Adaptive Icon background
    ├── mipmap-anydpi-v26/   # Adaptive Icon XML definitions
    └── mipmap-*/            # App icon bitmaps across screen densities
```
