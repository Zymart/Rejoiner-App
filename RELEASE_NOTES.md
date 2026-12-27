## 🚀 ReLife Update — v1.0.167

### 🛡️ Wait-Until-Online Sequential Rejoin & Anti-Freeze Recovery
- **Wait for Each Clone to Go Online Before Launching the Next**:
  - Auto-Rejoiner now waits until the currently launching Roblox clone actually connects **online in-game** (heartbeat detected + **20s** map settle buffer) before launching or rejoining the next clone — stopping multiple clones from loading heavy maps simultaneously and starving cloud-phone RAM/CPU.
  - Queued tiles clearly show **`Waiting for #1 online`** / **`Settling #1 (14s)`**, while terminal states (`LOGGED OUT`, `KEY NEEDED`, `CRASHED`) never block other clones.
- **Increased Launch & Rejoin Cooldown (`15s → 45s`, up to `3m`)**:
  - Raised the default **Launch Stagger Delay (Anti-Lag)** from `15s` to **`45s`** (auto-migrating older `15s` defaults while keeping custom values) and expanded the slider in **Configure** up to **`180s` (3 minutes)**.
- **Always-Visible Loading Grace & Live RAM/Ping Telemetry on Live Tiles**:
  - Fixed Live Dashboard tiles hiding loading grace and RAM details behind generic `Live view` text. Tiles now show live **`STARTING · Loading (Xs grace) • XXXMB`** while loading, **`STARTING · Settling (Xs) • XXXMB`** while map UI finishes, and **`ONLINE · XXms • XXXMB RAM`** once active so you can spot RAM pressure immediately.
- **Faster Recovery for Frozen Loading & Post-Heartbeat Black Screens**:
  - Added hard-frozen CPU detection during loading (only triggers after 5 consecutive 0-CPU-tick checks past 60s — never killing legitimately slow-loading clones) and post-heartbeat black-screen recovery when a clone's display turns solid black after its heartbeat stops updating for 60s+.
- **Includes**: Warm HTTP map-cache preservation, false-crash guard, pillarboxed white-screen recovery (`v1.0.166`), opt-in website Live Previews (`v1.0.165`), auto-rotation & `00_relife_antilag.lua` (`v1.0.164`), and 6-minute slow-load grace (`v1.0.162`).
