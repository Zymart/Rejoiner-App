## 🚀 ReLife Update — v1.0.170

### 🔄 True Clean Fresh Start on Start Rejoiner
- **Clean Kill-All Before Fresh Launch**:
  - Pressing **Start Rejoiner** now clears all cached Live Dashboard launch timestamps (`launchTimes`), shuts down all previous VirtualDisplays (`RootDisplayClient.stopAll()`), force-stops every running clone cleanly, and starts each clone fresh one-by-one.
- **No More False `Relaunched (Closed / Crashed)` on Startup**:
  - Initial launches after pressing **Start Rejoiner** now display **`STARTING · Launching fresh...`** (and do not inflate the relaunch counter). Only genuine crashes, disconnects, black screens, or freezes after startup are labeled **`Relaunched (...)`**.
- **Includes all recent stability upgrades**:
  - Priority #1 real anti-lag deletion (`00_relife_antilag.lua` — deletes maps, Terrain, VFX, textures, lighting, sounds, and other players locally, `v1.0.169`), fast `45s` dead-boot recovery (`v1.0.168`), wait-until-online sequential launch gate, `45s–180s` stagger cooldown, and visible grace + live RAM telemetry (`v1.0.167`).
