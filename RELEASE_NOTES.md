## 🚀 ReLife Update — v1.0.150

### 🛠️ Fixes & Improvements
- **Delta Preservation Fix (No More Missing Delta / Re-Cloning!)**:
  - Fixed pre-launch cache cleanup so it **never** deletes `/data/data/<pkg>/code_cache` or root `/data/data/<pkg>/cache/*` (where Delta Executor stores unpacked runtime/dex files) — only safe Roblox HTTP cache & `.log` files are cleaned.
  - Stopped the Cloner from deleting your downloaded source Delta APK file after cloning finishes.
  - Added a library-parity guard to Single-ABI stripping so it never strips any native library that Delta relies on.
- **Strict Startup Cooldown Between Clones**:
  - Enforced a minimum 10s–60s (15s default) cooldown between launching each clone during Rejoiner startup, measured **after** each clone actually finishes dispatching so clones never pile up at the same second.
  - Queued clones now display a live **Startup cooldown (`Xs`)** countdown before the next slot launches.
- **Includes**: Fresh Start on Rejoiner Start, Cloud Phone RAM Booster, Per-Clone Potato FFlags, Custom Links (Same & Per-Clone), Low-Pop Server Auto-Join, and Custom Lua Scripts.
