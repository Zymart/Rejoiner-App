## 🚀 ReLife Update — v1.0.168

### 🔧 Fixed Dead Clones Stuck on Black Screen (`Starting (Xs grace)`) Without Rejoining
- **Fast Dead-Boot Detection (`45s` cap instead of `6 minutes`)**:
  - Fixed a bug where clones that died on startup before Android ever spawned a PID (`#3`, `#4` showing black screen + `STARTING · Starting (Xs grace)`) stayed stuck waiting for the entire **360s (6-minute)** grace timer without rejoining.
  - Now if a launched clone still has **no active Linux process (`pid=0`) after 45s across 2 verified checks**, ReLife immediately marks it dead, closes its empty black VirtualDisplay to free GPU/RAM, and queues it to rejoin cleanly.
- **Includes all `v1.0.167` improvements**:
  - **Wait-Until-Online Sequential Launch Gate**: Waits for the currently launching clone to connect online in-game (+ 20s map settle) before launching the next clone.
  - **Increased Launch/Rejoin Cooldown**: `45s` default (up to `3m` in Configure).
  - **Visible Loading Grace & Live RAM/Ping** on every Live Dashboard tile + hard-freeze & post-heartbeat black-screen auto-recovery.
