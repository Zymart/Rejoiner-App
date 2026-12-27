## 🚀 ReLife Update — v1.0.166

### 🛠️ Loading-Screen Freeze, False Crash-Relaunch & White-Screen Recovery Fix
- **Preserved Warm Roblox HTTP Asset Cache on Launch**:
  - Pre-launch cleanup now trims stale `.log`/`.txt` files while keeping downloaded Roblox map assets in `cache/http` (only pruning if bloated over `180 MB`), so clones stop re-downloading heavy maps like Anime Adventures Neo-Tokyo from 0% on every launch!
- **One-at-a-Time Heavy Load Gate (Stops 4-Clone Loading Freezes & OOM Crashes)**:
  - Queues waiting clones cleanly while another clone is in its initial 55-second map-loading burst (or until it connects in-game), preventing 4+ clones from starving CPU/RAM and freezing simultaneously on the loading screen.
- **Zero False "Closed / Crashed" Relaunches Under Heavy Load**:
  - Added a completion sentinel to the root process query (`readBatchProcessStatsChecked`) so a momentarily busy `su` shell during map loading never falsely marks an active loading clone as dead and relaunches it after ~1 minute.
- **Fast Pillarboxed White-Screen Detection & Auto-Recovery**:
  - Upgraded the Live Dashboard blank-screen detector to catch **portrait pure-white screens inside black pillarbox bars** (not just 98% fullscreen white) and begin checking after **45 seconds** instead of waiting through the entire 6-minute startup grace period.
- **Includes**: Opt-in website Live Previews (`v1.0.165`), auto-rotation & `00_relife_antilag.lua` visual filtering (`v1.0.164`), 6-minute slow-load startup grace (`v1.0.162`), Android 10 scaling (`v1.0.161`), and Normal Roblox Live slots (`v1.0.160`).
