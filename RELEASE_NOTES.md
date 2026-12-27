## 🚀 ReLife Update — v1.0.173

### ⚡ Fixed 1-Account-Running / Other-Clones-Frozen Bug (True Multi-Resume)
- **Android Multi-Display & Multi-Resume Activation**:
  - Automatically enables Android's multi-resume & multi-window system flags (`force_resizable_activities`, `enable_freeform_support`, `enable_non_resizable_multi_window`, `persist.sys.multi_resume`) and disables the Android `cached_apps_freezer` so Android stops calling `onPause()` on clones 2–9 when another display launches or gains focus.
- **Per-Clone Anti-Throttle & Independent Display Groups**:
  - Whitelists every clone from Android background restrictions, Doze, and App Standby (`RUN_IN_BACKGROUND`, `RUN_ANY_IN_BACKGROUND`, `deviceidle whitelist`, `active` standby bucket) right on launch.
  - Upgraded VirtualDisplays on Android 12+ with `FLAG_OWN_DISPLAY_GROUP` + `FLAG_ALWAYS_UNLOCKED` (with clean fallback on Android 9–11) so every clone display stays independently awake and rendering simultaneously.
- **Eliminated 20s Snapshot Surface-Swap Freezes**:
  - Strictly throttled diagnostic visual snapshots (`>= 60s` cooldown and `90s–120s` startup wait + shorter `400ms` capture timeout) so `ImageReader` surface swaps never interrupt or stall other loading/running tiles on cloud phone GPU drivers.

### 🔒 Clones Run Completely Inside ReLife (Hidden from Recent Apps Tabs)
- **Zero Recents Clutter — Works Immediately on Existing Clones**:
  - All VirtualDisplay clone launches now pass `FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS` (`-f 0x10800000`) and clear stale/stopped Recents task cards before starting fresh so Roblox clones stay 100% inside ReLife instead of crowding Android's Recent Apps switcher.
- **Permanent Manifest & Runtime Exclusion for Cloned APKs**:
  - Cloned & updated APKs now include `android:excludeFromRecents="true"`, `android:resizeableActivity="true"`, `android.allow_multiple_resumed_activities="true"`, and runtime `AppTask.setExcludeFromRecents(true)` so even secondary Roblox activities stay hidden from Recents and keep running concurrently.
