## 🚀 ReLife Update — v1.0.148

### ⚡ Ultra Low-RAM & Performance Suite (Adapted for 4–9 Clones)
- **One-Tap Cloud Phone RAM Booster (Reversible)** — Added **Boost RAM (Disable Play Bloat)** + **Restore** in **Configure → Performance & Permissions**:
  - Disables non-essential Google Play Services / Play Store / bloat packages, stops Play Store background updates (while keeping Android System WebView intact for Roblox 2FA/login), forces **0x system animations**, and trims OS caches to free extra RAM for clones.
- **Slim Cloned APKs (Single ABI + Lite Assets)** — When cloning or updating clones:
  - Automatically detects your device's primary CPU ABI (e.g. `arm64-v8a` on Seaphone) and strips unused native `lib/` architectures.
  - Safely replaces heavy non-UI skybox textures, terrain textures, and bundled WAV sounds inside `assets/content/` with tiny 1×1 / silent dummies (preserving all UI sprites, fonts, shaders, and Delta files).
- **Per-Clone Potato FFlags (`ClientAppSettings.json`)** — Automatically injects low-lag Roblox FFlags into each clone's real data directory with matching UID/GID ownership: configurable **Target FPS Cap** (`5–60 FPS`, default `15 FPS`), zero shadows, disabled PostFX, and lowest texture quality.
- **Pre-Launch Cache & Log Wipe** — Automatically clears each clone's `/cache`, `/code_cache`, and old Roblox `.log` directories right before launch/rejoin (never touching login cookies, `appStorage.json`, or Delta keys/scripts), paired with staggered anti-lag launch delays (15s default).
- **Also Includes**: Custom Link support in Setup Rejoiner (Same & Per-Clone), Low-Population Server auto-join, Custom Lua Scripts, and Dual Old + New Delta UI Auto-Key support.
