## 🚀 ReLife Update — v1.0.144

### ✨ Major New Features
- **Live Dashboard for Everyone (Up to 9 Clones)** — Live Dashboard is now the default experience for all licensed users with support for up to **9 Roblox clones** using standard `com.roblox.clien*` packages.
- **Floating Clones Permanently Removed** — Clones now run as clean, normal fullscreen Roblox instances inside Live Dashboard. Old floating clones are auto-detected with a **1-tap in-place update** (keeps all your accounts & login data).
- **Eco / Ultra-AFK Mode** — Toggle **ECO** to shrink idle background clones to ultra-low resolution (`320×180`) so cheaper cloud phones smoothly hold 6–9+ clones 24/7, then auto-expand to full quality the moment you tap a card.
- **Obsidian Bento UI Redesign** — Brand-new Obsidian Violet & Cyan Bento interface across both the **ReLife App** and **Website**, with a floating bottom nav pill and redesigned Start Rejoiner hero card.
- **FAST / SD / HD Quality Switcher** — Switch live gameplay quality right from the top bar (`FAST 640×360`, `SD 960×540`, `HD 1280×720`) anytime.
- **Built-in Type & Paste Bar (`⌨`)** — Tap the keyboard icon in Live view to type or 1-tap paste 2FA codes, passwords, and chat messages straight into Roblox.

### ⚡ Performance & Fixes
- **Major FPS Boost on Cloud Phones** — Disabled Impeller software copyback (switched to hardware Skia textures), hid background grid textures while playing fullscreen, and added staggered launches so heavy games like *Anime Adventures* stay smooth.
- **Auto Portrait ↔ Landscape Rotation** — Automatically stays Portrait on Login / 2-Step Verification / Home screens and switches both the live display and device cleanly to upright Landscape when entering a game.
- **Fixed Tiny Top-Left Corner Bug on Landscape Resize** — Fresh GPU surfaces are now allocated whenever resolution or orientation changes so games always render 100% fullscreen edge-to-edge.
- **Fixed 2-Step Verification Zoom / Clipping** — Portrait scaling now fits Roblox's 2FA WebView cleanly with zero cut-off text or buttons.
- **Fixed Live Touch, Typing & Scrolling** — Instant, accurate clicking and typing in Live view, plus scroll-safe dashboard cards so scrolling over previews never accidentally opens a game.

> **Note:** After updating, if you see **"Update old clone(s) (remove floating)"** on the Live Dashboard, tap it once to upgrade existing clones in place without losing any logins.
