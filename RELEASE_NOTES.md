## 🚀 ReLife Update — v1.0.159

### ⚡ Priority #1 ReLife Anti-Lag & VFX Remover (`00_relife_antilag.lua`)
- **Executes First in Delta Autoexecute (`00_` Priority)**:
  - Enable **ReLife Anti-Lag** in **Setup Rejoiner → Step 3 (Scripts)** alongside Nousigi, Buang, BigFroot, Hina Hub, or your Custom Script.
  - Saved as `00_relife_antilag.lua` so Delta runs it **first** before other scripts, wrapped in non-blocking `task.spawn` + `pcall` so it **never slows down, delays, or breaks** any other Autoexecute script.
- **Visual-Only Lag Reduction (Safe for Auto-Farm)**:
  - Disables all existing and newly spawned combat/skill VFX (`ParticleEmitter`, `Trail`, `Beam`, `Fire`, `Smoke`, `Sparkles`, `Explosion`, `Highlight`, dynamic lights) in real time.
  - Forces lowest rendering quality (`Level01`), disables `GlobalShadows`, post-processing effects (`Bloom`, `Blur`, `SunRays`, `Atmosphere`, `Clouds`), Terrain water waves & grass decoration.
  - Strips heavy map textures/decals/shadows and visually hides non-collidable background map props **without destroying map geometry or colliders**, so raycasts, waypoints, and tower/unit placement keep working 100% normally!
- **Includes**: Private on-demand **My Device** Live Preview (`v1.0.158`), In-App Free HWID Reset Picker & Resend Code (`v1.0.157`), New Delta UI key-link fix (`v1.0.156`), logged-out clone skip fix (`v1.0.155`), and Eco Mode `320×180` translucent preview (`v1.0.154`).
