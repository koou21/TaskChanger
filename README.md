<div align="center">
  <img src="docs/assets/icon.png" alt="Task Changer Icon" width="112" height="112" />
  <h1>Task Changer</h1>
  <p>
    <strong>One UI Home Up–inspired Task Changer for rooted Pixel &amp; AOSP devices.</strong><br/>
    Customize Pixel Launcher Recents with Stack, Tilt Stack, 2-Row Grid, Carousel, and Mini layouts — powered by LSPosed / Vector with a Material You interface.
  </p>
  <p>
    <a href="https://github.com/koou21/TaskChanger/releases/latest">
      <img src="https://img.shields.io/github/v/release/koou21/TaskChanger?style=for-the-badge&color=1a73e8" alt="Latest Release" />
    </a>
    <img src="https://img.shields.io/badge/Android-10%20--%2017-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 10-17" />
    <img src="https://img.shields.io/badge/Xposed-Vector%20%2F%20LSPosed-6750A4?style=for-the-badge" alt="Vector / LSPosed" />
    <img src="https://img.shields.io/badge/License-MIT-blue?style=for-the-badge" alt="MIT License" />
  </p>
</div>

---

## Screenshots

### Layouts in Action

| Stack | Tilt Stack | Grid |
| :---: | :---: | :---: |
| <img src="docs/assets/preview_stack.png" alt="Stack Layout" width="240" /> | <img src="docs/assets/preview_tilt_stack.png" alt="Tilt Stack Layout" width="240" /> | <img src="docs/assets/preview_grid.png" alt="Grid Layout" width="240" /> |

| Carousel | Mini | App UI (Material You) |
| :---: | :---: | :---: |
| <img src="docs/assets/preview_carousel.png" alt="Carousel Layout" width="240" /> | <img src="docs/assets/preview_mini.png" alt="Mini Layout" width="240" /> | <img src="docs/assets/app_ui.png" alt="Task Changer App UI" width="240" /> |

---

## Features

### Recents Layouts
- **List** — Stock Pixel horizontal card layout.
- **Stack** — Samsung One UI Home Up signature overlapping cascade deck with depth scaling, elevation layering, and subtle dimming.
- **Tilt Stack** — 3D perspective overlapping stack with smooth angle transitions and center-glide launch handoff.
- **Grid** — Native 2-row horizontal grid ported smoothly to phones with symmetrical top-row balancing, clamped app chips, and per-cell launch animations.
- **Carousel** — Centered hero card flanked by symmetric angled side cards.
- **Mini** — Compact, thumb-reachable cards shifted lower with clean, uniform spacing.

### Quick Tweaks & Geometry
- **Center currently running app** — Keep the current app centered or auto-shift to the previous app on Recents open.
- **Quick Close All button** — Places a Material You–styled **Close all** pill directly in the bottom Overview action bar (no need to scroll to the end of Recents).
- **Hide Overview actions** — Cleanly hides Screenshot, Select, and Split buttons (including asynchronous Pixel AiAi Select updates).
- **Circular scroll** — Smoothly wraps around when scrolling past the first or last app in Overview (while keeping navbar Quick Switch boundaries completely stock).
- **Live Card Geometry** — Adjust **Card scale** (`70%–115%`), **Card spacing** (`-30% to +40%`), and **Corner radius** (`System` or `0–40 dp`) with instant live updates.
- **Material You App** — Jetpack Compose + Material 3 Dynamic Color adapts automatically to your wallpaper in Light & Dark modes, complete with a monochrome themed app icon and real screenshot previews.

---

## Compatibility & Requirements

### Requirements
- **Rooted Android device** (Magisk, KernelSU, or APatch) with **Zygisk** enabled.
- **Vector** (v2.2+) or **LSPosed** supporting Xposed API 93+ and `xposedsharedprefs` (`MODE_WORLD_READABLE`).
- **Pixel Launcher** (`com.google.android.apps.nexuslauncher`) or **AOSP Quickstep / Launcher3** (`com.android.launcher3`) as the active Recents provider.

### Compatibility Matrix

| Component | Support | Notes |
| :--- | :---: | :--- |
| **Pixel Launcher (Android 14 – 17)** | ✅ Full | Tested live on PixelOS Android 17 (API 37, Pixel Launcher v17) |
| **AOSP Launcher3 / Quickstep** | ✅ Supported | Included in default Xposed scope |
| **Vector / LSPosed (Zygisk)** | ✅ Full | Uses `xposedsharedprefs` + live broadcast config sync |
| **Android 12+ Material You** | ✅ Full | Dynamic color palette + Android 13+ monochrome themed icon |
| **Android 10 – 11** | ⚠️ Basic | `minSdk 29`; some Android 14+ Quickstep hooks gracefully no-op |
| **OEM Launchers (One UI, HyperOS, etc.)** | ❌ Not supported | Designed specifically for Pixel Launcher & AOSP Quickstep |

> **Tip:** Even if you use a third-party home launcher, Android's Recents screen is still rendered by Pixel Launcher / Quickstep. Keep Pixel Launcher checked in your Xposed module scope.

---

## Installation

1. Download the latest APK from [**Releases**](https://github.com/koou21/TaskChanger/releases/latest).
2. Install the APK normally.
3. Open **Vector** or **LSPosed Manager** → **Modules** → enable **Task Changer**.
4. Ensure **Pixel Launcher** (`com.google.android.apps.nexuslauncher`) — or **Launcher3** (`com.android.launcher3`) on AOSP ROMs — is checked in the scope.
5. Open **Task Changer** and tap **Restart Launcher** (grant root if prompted), or manually force-stop Pixel Launcher / reboot once.
6. Confirm the status badge in the top-right reads **Active**, choose your layout, and swipe up into Recents — all changes apply live!

---

## Troubleshooting

- **Status says `Inactive` or `Waiting`:** Make sure **Task Changer** is enabled in Vector/LSPosed for **Pixel Launcher**, then tap **Restart Launcher** (or reboot once after initial install).
- **Changes don't appear immediately:** Tap **Sync Live** inside the app and open Recents once.
- **Gesture navbar Quick Switch:** Quick Switch always stays stock fullscreen horizontal so app switching feels native and responsive across every layout mode.

---

## Building from Source

### Prerequisites
- **JDK 17**
- **Android SDK** (API 34 platform & build-tools)
- **Gradle 8.7+**

### Build Commands
```bash
git clone https://github.com/koou21/TaskChanger.git
cd TaskChanger
./gradlew assembleRelease
```
The compiled APK will be generated at:
```text
app/build/outputs/apk/release/app-release.apk
```

---

## License

This project is licensed under the [MIT License](LICENSE).
