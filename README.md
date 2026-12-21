# Delta Cloner (Roblox Multi-Instance Engine)

Dedicated Roblox & Delta APK Cloner built with **Flutter (Dart)** + **Native Android / Kotlin APIs**.

## Architecture
- **Obsidian Cyber Deck UI (`lib/`)**
  - **Fleet Deck (`lib/screens/fleet_screen.dart`):** Live slot status, live RAM telemetry, 1-tap `2×2` / `1×2` / `3×2` Floating Grid Launcher, Launch / Stop / Cache Wipe / Uninstall.
  - **Cloner Studio (`lib/screens/studio_screen.dart`):** 4-step interactive Roblox & Delta cloner with auto-detected installed packages / storage `.apk` files / native picker, `clienv`..`clienu` slot presets, real-time badged icon preview (hue shift + corner slot badge), floating window & `ANDROID_ID` spoof toggles, and live build console.
  - **Grid & Tools (`lib/screens/tools_screen.dart`):** Multi-Slot Batch Factory, interactive Floating Grid Layout previewer, root/overlay/storage readiness checks, and `/sdcard/Delta` inspector.
- **Native Kotlin Cloner Engine (`android/app/src/main/kotlin/com/roblox/cloner/`)**
  - `AxmlBinaryEditor.kt`: Full Android Binary XML parser & rewriter (package, label, provider authorities, custom permissions, `SYSTEM_ALERT_WINDOW`, metadata, bootstrap provider).
  - `ArscPackageEditor.kt`: `resources.arsc` `ResTable_package` package-name rewriter.
  - `IconBadgeRenderer.kt`: Mipmap PNG/WebP hue shifter & slot badge painter.
  - `ApkClonerEngine.kt`: Streaming 4KB page-aligned `.so` / `resources.arsc` packer, DEX injector, Google `apksig` v1/v2/v3 signer, and silent root `pm install -r -g` + system installer fallback.
  - `RobloxInspector.kt`: Package scanner, live `/proc/<pid>/status` RAM & bounds inspector, floating layout applier.
- **Built-in Clone Runtime (`android/clone-runtime/`)**
  - Zero-dependency Java module compiled via Android SDK `d8` into `assets/clone_runtime.dex`:
  - `CloneBootstrapProvider`: Runs first on clone boot, installs `PackageHook` + `IdentityHook` + `FloatingWindowController` (draggable `40dp` neon header bar, corner resize grip, `[−]` floating bubble, `[□]` maximize/restore, `[×]` close, persistent `app_cloner_current_window_*` prefs).
