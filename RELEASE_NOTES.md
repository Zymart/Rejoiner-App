## 🚀 ReLife Update — v1.0.153

### 🚨 Critical White-Screen Fix on Roblox Clones
- **Fixed Pure White Screen on Newly Cloned Roblox Apps**:
  - Fixed a root-permission bug where injecting `ClientSettings` right after install created `/data/data/<pkg>/files` owned by `root:root`, blocking Roblox & Delta from writing app data on startup.
  - Added automatic self-healing (`repairCloneDataPermissions`) that restores exact package UID/GID ownership and SELinux context on `/data/data/<pkg>/files` before launch — existing affected clones recover automatically!
  - Made **Slim Clone APKs** and **Potato FFlags** safely **opt-in (OFF by default)** so newly cloned APKs stay 100% faithful to your original Delta APK unless you explicitly enable slimming in **Configure**.
- **Includes**: Error 273 (`Same account launched`) & disconnect auto-rejoin via native Roblox logs + per-clone SeaPhone heartbeat, stable low-pop servers (2+ players), strict startup cooldown (`10s–60s`), Fresh Start on Rejoiner Start, Cloud Phone RAM Booster, Custom Links, and Custom Lua Scripts.
