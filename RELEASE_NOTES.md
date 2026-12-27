## 🚀 ReLife Update — v1.0.172

### 🧠 Pilot-App Visual Disconnect & Home Recovery + Anti-LMKD Protection
- **Visual Disconnected Modal Detector (`Error 277` / `267` / `279` / Kicked)**:
  - Ported the proven visual detector from our old Pilot App directly onto Live Dashboard snapshots: catches Roblox's centered gray **Disconnected** popup with bright-white **`Reconnect` / `Leave`** button in **2 checks (~40s)** even when Lua heartbeat never loaded!
- **Visual Roblox Home Screen Detector (`For you / Chat`)**:
  - Catches clones stuck on Roblox's white Home screen (both portrait and pillarboxed views) in **2 checks (~40s)** — even when `userId` isn't cached yet — and cleanly rejoins them into your target game.
- **Anti-LMKD Process Protection (`oom_score_adj = -800`)**:
  - Protects running Roblox clones inside the batched `/proc` check so Android's low-memory killer stops randomly killing clones during map loads.

### 📱 Fixed Oversized / Overlapping Live UI Icons (`LITE` & `FAST` Scaling)
- Upgraded **`LITE`** from `512×288 @ 96dpi` → **`768×432 @ 144dpi`** and **`FAST`** from `640×360 @ 120dpi` → **`896×504 @ 160dpi`** so Roblox's topbar, Delta's floating icon, and hub icons (Buang/Nousigi) render at clean, normal mobile proportions instead of overlapping giant icons in the middle of the screen.

### ⚡ Lite Cloning Enabled by Default (Roblox & Delta)
- **Lite Clone APKs** is now ON by default for **both Roblox Delta and Normal Roblox**, removing unused CPU architectures (`lib/<other-abi>/`) and slimming heavy non-UI world textures (skyboxes, terrain, water normals, particles, PBR materials) & bundled WAV sounds.
- **100% Delta & Icon Protection**: Strictly preserves all Delta runtime libraries, Delta assets/icons, launcher icons (`res/`), UI sprites, cursors, fonts, shaders, scripts, and avatar rigs.
- **Includes all `v1.0.171` fixes**: UGPhone shared `/storage/emulated/0/Delta` routing (including keyed Nousigi/Buang) + SeaPhone/Redfinger/VSPhone `Android/data` routing, true kill-all fresh start, and Priority #1 real anti-lag purge.
