## 🚀 ReLife Update — v1.0.156

### 🔑 Fixed Missing Delta Key Link on New Delta UI (Website & Discord DM)
- **Fixed Clipboard Wipe Bug on Android 13/14**:
  - Replaced legacy `service call clipboard 3` calls (which mapped to `clearPrimaryClip` on Android 13/14 and wiped the Delta URL before ReLife could read it) with direct version-safe `IClipboard.getPrimaryClip` reflection inside `RootDisplayDaemon` (works across Android 9–15 without focus restrictions) plus read-only fallbacks.
- **Exact New Delta UI `Get key` Pill Detection**:
  - Visually detects the dark `Get key` pill directly below the solid blue `Continue` button and anchors coordinates to the button height (`continueHeight`) instead of fixed screen percentages — works accurately across **Eco Mode (`320×180`)**, **Fast (`640×360`)**, **SD (`960×540`)**, and **Portrait** layouts while strictly clamping taps below `Continue`.
  - Extended async link polling (`~3.1s` per tap) to capture PlatoBoost / PlatoRelay / Delta links even on slower cloud phone networks, and commits/refreshes the panel cleanly after saved-key auto-entry attempts.
- **No More Link-Less Delta Key Alerts**:
  - Stops spamming empty-link notifications on transient misses (automatically retries in `45s` up to 2 times), and upgrades any open website/Discord alert the moment a real Delta key link is captured.
- **Includes**: Logged-out/cancelled-login clone launch fix (`v1.0.155`), translucent shadowed Eco Mode live `320×180` preview (`v1.0.154`), white-screen auto-repair, Error 273 & disconnect auto-rejoin, stable low-pop servers, strict startup cooldown, Fresh Start on Rejoiner Start, Cloud Phone RAM Booster, Custom Links, and Custom Lua Scripts.
