## 🚀 ReLife Update — v1.0.174

### 🌀 Autoplay Place-Teleport Grace (No More False Rejoins During Lag!)
- **Native + Lua Teleport Detection (`relife_heartbeat.lua` v3 + `RobloxLogWatcher`)**:
  - Hooks `LocalPlayer.OnTeleport` AND scans Roblox's native `.log` for `TeleportService` / `TeleportImpl` / `RequestGame` / `GameJoin` transitions so the instant your autoplay script leaves a lobby to join another game/raid/stage, ReLife automatically grants a **5-minute Teleport Grace (`Teleporting (Xs grace)`)**.
  - Writes the very first heartbeat immediately once `LocalPlayer` appears (without waiting for full `game:IsLoaded()`), so even fast autoplay scripts that teleport right out of the lobby register cleanly.
  - Clears Teleport Grace early as soon as the new place finishes loading and sends its first ping.
- **Lag-Proof Disconnect & Freeze Tolerances**:
  - Ignores lobby-teardown disconnect lines, black/white transition screens, and lag spikes during Teleport Grace (only Error `273` "Same account launched" still rejoins immediately).
  - Outside teleports, raised lag tolerances: log-only disconnects require **3 consecutive checks (~60s)**, stale-heartbeat blank checks wait **`>= 120s`** + **4 strikes**, and stale-heartbeat CPU-freeze checks wait **`>= 300s`** + **5 strikes**.

### 🛠️ Fixed Clone #1 Repeatedly Dropping Back to `▶ Launch`
- **Eliminated Stale `EV_CLOSED` Session-Kill Race**:
  - `RootDisplayDaemon` no longer sends a delayed `EV_CLOSED` callback when the host intentionally closes/recreates a display, and `RootDisplayClient` now validates `displayId` on `EV_CLOSED` & `EV_ERROR` so an old closed display can never kill a brand-new clone session right after opening.
- **Protected `relaunchFresh` & Instant Desync Recovery**:
  - `LiveDashboard.relaunchFresh` now locks `pendingRestarts` during its 450ms stop-and-reopen window so the monitor tick can never abort a relaunch back to `▶ Launch`, retries transient `am start` failures once cleanly with `-S`, and immediately requeues any dead tile instead of leaving it stuck on `▶ Launch` with `Starting (Xs grace)`.
- **Includes all `v1.0.173` fixes**: Android multi-resume + anti-freezer so all clones run concurrently, and `EXCLUDE_FROM_RECENTS` so Roblox clones stay completely inside ReLife and out of Recent Apps.
