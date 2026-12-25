## 🚀 ReLife Update — v1.0.155

### 🚪 Fixed Logged-Out & Cancelled-Login Clones Auto-Launching
- **Never Launches Logged-Out or Cancelled-Login Clones on Start Rejoiner**:
  - Fixed an issue where opening a clone to try logging in and then cancelling left a partial/empty `.ROBLOSECURITY` WebView database entry or stale `UNKNOWN` cache state that caused **Start Rejoiner** to include and open that clone on the login screen even though it was logged out.
  - `RobloxAccountChecker` now verifies non-empty cookie values via `sqlite3` when available, requires corroborating disk account identity before keeping `UNKNOWN`, caches `UNKNOWN` for only `30s` (not 5 minutes), and flushes the entire account cache on every fresh **Start Rejoiner**.
  - `RejoinerEngine` now strictly skips launching any clone with no verified account/cookie, automatically closes any engine-launched clone confirmed `LOGGED OUT` (while never interrupting a clone you manually opened to sign in), and excludes logged-out clones from automatic Delta-key session restarts.
- **Includes**: Translucent shadowed Eco Mode live `320×180` preview (`v1.0.154`), white-screen auto-repair (`repairCloneDataPermissions`), Error 273 & disconnect auto-rejoin, stable low-pop servers, strict startup cooldown, Fresh Start on Rejoiner Start, Cloud Phone RAM Booster, Custom Links, and Custom Lua Scripts.
