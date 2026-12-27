## 🚀 ReLife Update — v1.0.171

### 📂 Unified Cloud-Phone File Routing (UGPhone Shared `/Delta` + SeaPhone / Redfinger / VSPhone `Android/data`)
- **Fixed UGPhone Shared Folder Routing (`/storage/emulated/0/Delta`)**:
  - Previously, keyed scripts (**Nousigi** and **Buang**) were skipped and deleted from UGPhone's shared `/Delta/Autoexecute`, and shared `Delta/Cache` / `Delta/External/Autoexecute` / `Delta/External/Internals/Cache` paths were missed.
  - ReLife now routes **ALL** enabled Autoexecute scripts (including **Nousigi with key**, **Buang with key**, **`00_relife_antilag.lua`**, **BigFroot**, **HinaHub**, **Custom scripts**, and **`relife_heartbeat.lua`**), **Delta `license` keys**, and **Workspace heartbeats** directly through `/storage/emulated/0/Delta/...` on UGPhone (using FUSE-coherent writes + `0664` permissions so Delta sees changes immediately).
- **Full Per-Clone `Android/data` Routing on SeaPhone / Redfinger / VSPhone**:
  - Devices without a shared `/Delta` folder automatically skip shared sync (never creating stray `/Delta` directories) and route all scripts, license keys, and heartbeats cleanly through each clone's `Android/data/<pkg>/files/...` folder.
- **Includes all recent updates**: True kill-all fresh start (`v1.0.170`), real anti-lag map/VFX/player deletion (`v1.0.169`), 45s dead-boot recovery (`v1.0.168`), and wait-until-online sequential rejoin (`v1.0.167`).
