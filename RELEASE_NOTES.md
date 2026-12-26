## ReLife Update — v1.0.162

### More time for slow connections
- The default startup grace period is now 6 minutes. Existing 3-minute settings move to 6 minutes. Other saved durations stay unchanged.
- Choose 45 seconds to 15 minutes in Configure → Startup Load Grace Period. Each slot gets its own loading window when Android starts the game.
- A single missed process check during loading no longer triggers an immediate restart. The first valid ping can show the session as running before the countdown ends. Confirmed crashes and disconnects can still retry sooner.

### Playing outside ReLife
- Back now closes an idle dashboard and releases its resources. If you want to play one game by itself, stop Rejoiner and any active Live sessions first. Active launches, installs and monitoring can continue in the background.
- Device optimization keeps cached app files to avoid repeat downloads.
- For a lower resolution on Android 10, use Configure → Fullscreen Lite → Preview before opening Roblox or a clone from the home screen. Keep applies the change to the whole phone even after ReLife closes. The preview reverts after about 25 seconds unless you confirm. Keep root access available and use Restore before uninstalling.
