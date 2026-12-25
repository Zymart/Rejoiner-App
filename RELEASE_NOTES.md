## 🚀 ReLife Update — v1.0.152

### 🛠️ Fixed "Same Account Launched" (Error 273) & All Disconnect Auto-Rejoins
- **Native Roblox Log Disconnect Detector (`RobloxLogWatcher`)** — Scans each clone's newest Roblox `.log` file in one fast batched pass to immediately detect:
  - **Error 273 (`Same account launched experience from different device`)**
  - **Error 277 (`Connection lost`)**, **Error 278 (`Idle kicked`)**, **Error 267 (`Kicked`)**, and **`This experience has ended`**
  - Works even before Delta loads or if Delta isn't injected yet, and no longer waits 3 full minutes of startup grace (rejoins after 2 confirmed checks once 20s past launch).
- **Per-Clone SeaPhone Heartbeat Fix (`DeltaHeartbeatManager v2`)** — Now installs `relife_heartbeat.lua` into each clone's own `Android/data/<pkg>/files/gloop/.../Autoexecute` folder (not just `/sdcard/Delta`) and reads heartbeats from each clone's own `Workspace`, plus hooks `ErrorPrompt` & `GuiService.ErrorMessageChanged` for instant disconnect reporting.
- **Includes**: Stable low-pop server joins (2+ players), Delta runtime & source APK preservation, strict startup cooldown between clones (`10s–60s`), Fresh Start on Rejoiner Start, Cloud Phone RAM Booster, Per-Clone Potato FFlags, Custom Links, and Custom Lua Scripts.
