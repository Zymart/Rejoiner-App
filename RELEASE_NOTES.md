## 🚀 ReLife Update — v1.0.151

### 🛠️ Low-Population Server Stability Fix
- **Fixed "This experience has ended" on Low-Pop Joins**:
  - Updated the low-population server picker to only select **stable live servers (2+ active players & 2+ open slots)** instead of 1-player servers that shut down mid-load when the last player leaves or teleports.
  - Reduced the public server list cache from `45s` → `15s` so server IDs are always fresh across staggered clone launches.
  - Added automatic retry fallback: if a clone fails to load into a low-pop server, its retry automatically joins via standard Place ID matchmaking so it never gets stuck.
- **Includes**: Delta runtime & source APK preservation, strict startup cooldown between clones (`10s–60s`), Fresh Start on Rejoiner Start, Cloud Phone RAM Booster, Per-Clone Potato FFlags, Custom Links (Same & Per-Clone), and Custom Lua Scripts.
