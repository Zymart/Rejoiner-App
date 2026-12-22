package com.robloxcloner.runtime;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Multi-Instance Floating Window Engine for cloned Roblox / Delta apps.
 * - Dynamically adapts to Portrait / Landscape screen size on every Activity resume & rotation.
 * - Enforces exact Activity window position & size via `Window.setLayout` + `wm.updateViewLayout`
 *   + a lightweight `Window.Callback` / `OnGlobalLayoutListener` guard so Roblox cannot reset it to fullscreen.
 * - Dragging the neon title bar ALWAYS moves both the header overlay AND the cloned app window together.
 * - Tapping `[×]` removes overlays, removes the Recents task (`finishAndRemoveTask`), and kills the process completely.
 */
public final class FloatingWindowController implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "RobloxFloatingWin";
    private static volatile FloatingWindowController sInstance;

    private final Application app;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final float density;
    private final int headerHeightPx;
    private final int minWinW;
    private final int minWinH;
    private int statusBarH;
    private int navBarH;
    private int insetLeft;
    private int insetRight;

    private int screenW;
    private int screenH;
    private boolean lastIsLandscape;

    private final WindowManager wm;
    private View headerView;
    private WindowManager.LayoutParams headerLp;
    private View resizeView;
    private WindowManager.LayoutParams resizeLp;
    private View bubbleView;
    private WindowManager.LayoutParams bubbleLp;

    private TextView maxBtnView;
    private Activity activeActivity;
    private Rect currentRect;
    private Rect originalRect;
    private boolean isMaximized = false;
    private boolean isMinimized = false;
    private boolean isApplyingWindow = false;
    private long lastDragMs = 0L;
    private long lastAutoApplyMs = 0L;
    private int resumedCount = 0;

    private final Runnable hideOverlaysRunnable = new Runnable() {
        @Override
        public void run() {
            if (resumedCount == 0 && !isMinimized) {
                removeHeaderAndResizeOverlays();
            }
        }
    };

    private final ComponentCallbacks configCallbacks = new ComponentCallbacks() {
        @Override
        public void onConfigurationChanged(Configuration newConfig) {
            if (!CloneBootstrapProvider.floatingEnabled) return;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    boolean changed = refreshLiveScreenSize();
                    if (changed) {
                        handleScreenGeometryChanged();
                    }
                }
            });
        }

        @Override
        public void onLowMemory() {
        }
    };

    public static synchronized void attach(Application application) {
        if (sInstance == null) {
            sInstance = new FloatingWindowController(application);
            application.registerActivityLifecycleCallbacks(sInstance);
            application.registerComponentCallbacks(sInstance.configCallbacks);
        }
    }

    private FloatingWindowController(Application app) {
        this.app = app;
        this.density = app.getResources().getDisplayMetrics().density;
        this.headerHeightPx = Math.max(26, Math.round(32f * density));
        this.minWinW = Math.max(180, Math.round(160f * density));
        this.minWinH = Math.max(110, Math.round(105f * density));
        this.wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        this.statusBarH = readStatusBarHeight();
        this.navBarH = readNavBarHeight(true);

        refreshLiveScreenSize();
        this.lastIsLandscape = this.screenW >= this.screenH;
        loadOrComputeInitialBounds();
    }

    /**
     * Reads true physical display size + real system bar insets (top/bottom/left/right)
     * so windows and overlays never shift by statusBarH or clip into the bottom nav bar.
     * Returns true if screen size or orientation changed.
     */
    private boolean refreshLiveScreenSize() {
        int prevW = this.screenW;
        int prevH = this.screenH;
        int w = 720;
        int h = 1280;
        try {
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
            if (wm != null) {
                Point p = new Point();
                wm.getDefaultDisplay().getRealSize(p);
                if (p.x > 0 && p.y > 0) {
                    w = p.x;
                    h = p.y;
                }
            }
        } catch (Throwable ignored) {
        }
        this.screenW = Math.max(360, w);
        this.screenH = Math.max(360, h);
        boolean isLand = this.screenW >= this.screenH;

        int top = readStatusBarHeight();
        int bot = readNavBarHeight(isLand);
        int left = 0;
        int right = 0;

        // Refine using live WindowInsets when an Activity decor is attached (exact on gesture/3-button/notch)
        if (activeActivity != null && activeActivity.getWindow() != null) {
            try {
                View decor = activeActivity.getWindow().peekDecorView();
                if (decor != null && Build.VERSION.SDK_INT >= 23) {
                    WindowInsets insets = decor.getRootWindowInsets();
                    if (insets != null) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            android.graphics.Insets bars = insets.getInsetsIgnoringVisibility(
                                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                            );
                            if (bars.top > 0) top = Math.max(top, bars.top);
                            if (bars.bottom > 0) bot = bars.bottom;
                            left = Math.max(0, bars.left);
                            right = Math.max(0, bars.right);
                        } else {
                            if (insets.getStableInsetTop() > 0) top = Math.max(top, insets.getStableInsetTop());
                            if (insets.getStableInsetBottom() >= 0) bot = insets.getStableInsetBottom();
                            left = Math.max(0, insets.getStableInsetLeft());
                            right = Math.max(0, insets.getStableInsetRight());
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // Guard against bogus giant insets
        this.statusBarH = Math.max(0, Math.min(top, this.screenH / 6));
        this.navBarH = Math.max(0, Math.min(bot, this.screenH / 5));
        this.insetLeft = Math.max(0, Math.min(left, this.screenW / 8));
        this.insetRight = Math.max(0, Math.min(right, this.screenW / 8));

        return (prevW > 0 && prevH > 0) && (prevW != this.screenW || prevH != this.screenH);
    }

    private int readStatusBarHeight() {
        try {
            int resId = app.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                int px = app.getResources().getDimensionPixelSize(resId);
                if (px > 0) return px;
            }
        } catch (Throwable ignored) {
        }
        return Math.max(18, Math.round(24f * density));
    }

    private int readNavBarHeight(boolean isLandscape) {
        try {
            int showId = app.getResources().getIdentifier("config_showNavigationBar", "bool", "android");
            if (showId > 0 && !app.getResources().getBoolean(showId)) {
                return 0;
            }
            String name = isLandscape ? "navigation_bar_height_landscape" : "navigation_bar_height";
            int resId = app.getResources().getIdentifier(name, "dimen", "android");
            if (resId <= 0 && isLandscape) {
                resId = app.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            }
            if (resId > 0) {
                int px = app.getResources().getDimensionPixelSize(resId);
                if (px > 0) return px;
            }
        } catch (Throwable ignored) {
        }
        return Math.round(48f * density);
    }

    private void handleScreenGeometryChanged() {
        boolean nowLand = screenW >= screenH;
        if (isMaximized) {
            currentRect = computeMaximizedRect();
        } else if (nowLand != lastIsLandscape) {
            currentRect = computeDefaultFloatingTile();
            originalRect = new Rect(currentRect);
            saveBoundsToPrefs(currentRect, originalRect);
        } else if (currentRect != null) {
            currentRect = clampRect(currentRect);
            if (originalRect != null) originalRect = clampRect(originalRect);
        }
        lastIsLandscape = nowLand;
        if (activeActivity != null) applyWindowBounds(activeActivity);
        showOrUpdateOverlays();
    }

    private SharedPreferences prefs() {
        return app.getSharedPreferences(CloneBootstrapProvider.clonePkg + "_preferences", Context.MODE_PRIVATE);
    }

    private void loadOrComputeInitialBounds() {
        SharedPreferences p = prefs();
        int savedW = p.getInt("app_cloner_window_screen_w", 0);
        int savedH = p.getInt("app_cloner_window_screen_h", 0);
        boolean orientationMatches = (savedW <= 0 || savedH <= 0) || ((savedW >= savedH) == (screenW >= screenH));

        if (orientationMatches && p.contains("app_cloner_current_window_left") && p.contains("app_cloner_current_window_right")) {
            int l = p.getInt("app_cloner_current_window_left", 0);
            int t = p.getInt("app_cloner_current_window_top", statusBarH + headerHeightPx);
            int r = p.getInt("app_cloner_current_window_right", screenW - 40);
            int b = p.getInt("app_cloner_current_window_bottom", screenH - navBarH - 8);
            int w = r - l;
            int h = b - t;
            // Always reject stale skinny/portrait-shaped tiles on a landscape screen (even if savedW > 0!)
            int availW = Math.max(minWinW, usableRight() - usableLeft());
            boolean isBadAspect = (screenW >= screenH && CloneBootstrapProvider.tileTotal >= 2
                    && (h > w * 1.15f || (CloneBootstrapProvider.tileTotal <= 4 && w < availW * 0.30f)));
            if (!isBadAspect && w >= minWinW && h >= minWinH) {
                currentRect = clampRect(new Rect(l, t, r, b));
            }
        }
        if (currentRect == null) {
            currentRect = computeDefaultFloatingTile();
            saveBoundsToPrefs(currentRect, currentRect);
        }
        if (orientationMatches && p.contains("app_cloner_original_window_left")) {
            int l = p.getInt("app_cloner_original_window_left", currentRect.left);
            int t = p.getInt("app_cloner_original_window_top", currentRect.top);
            int r = p.getInt("app_cloner_original_window_right", currentRect.right);
            int b = p.getInt("app_cloner_original_window_bottom", currentRect.bottom);
            if ((r - l) >= minWinW && (b - t) >= minWinH) {
                originalRect = clampRect(new Rect(l, t, r, b));
            }
        }
        if (originalRect == null) {
            originalRect = new Rect(currentRect);
        }
    }

    private void syncBoundsFromPrefsIfStale() {
        if (isMaximized || (System.currentTimeMillis() - lastDragMs) < 1500L) return;
        SharedPreferences p = prefs();
        if (!p.contains("app_cloner_current_window_left") || !p.contains("app_cloner_current_window_right")) return;
        int savedW = p.getInt("app_cloner_window_screen_w", 0);
        int savedH = p.getInt("app_cloner_window_screen_h", 0);
        if (savedW > 0 && savedH > 0 && (savedW >= savedH) != (screenW >= screenH)) {
            currentRect = computeDefaultFloatingTile();
            originalRect = new Rect(currentRect);
            saveBoundsToPrefs(currentRect, originalRect);
            return;
        }
        int l = p.getInt("app_cloner_current_window_left", currentRect.left);
        int t = p.getInt("app_cloner_current_window_top", currentRect.top);
        int r = p.getInt("app_cloner_current_window_right", currentRect.right);
        int b = p.getInt("app_cloner_current_window_bottom", currentRect.bottom);
        int w = r - l;
        int h = b - t;
        int availW = Math.max(minWinW, usableRight() - usableLeft());
        boolean isBadAspect = (screenW >= screenH && CloneBootstrapProvider.tileTotal >= 2
                && (h > w * 1.15f || (CloneBootstrapProvider.tileTotal <= 4 && w < availW * 0.30f)));
        if (isBadAspect) {
            currentRect = computeDefaultFloatingTile();
            originalRect = new Rect(currentRect);
            saveBoundsToPrefs(currentRect, originalRect);
        } else if (w >= minWinW && h >= minWinH) {
            currentRect = clampRect(new Rect(l, t, r, b));
        }
    }

    private int usableLeft() {
        return insetLeft + Math.max(4, Math.round(4f * density));
    }

    private int usableRight() {
        return screenW - insetRight - Math.max(4, Math.round(4f * density));
    }

    private int usableTop() {
        return statusBarH + Math.max(4, Math.round(4f * density));
    }

    private int usableBottom() {
        return screenH - navBarH - Math.max(4, Math.round(6f * density));
    }

    private Rect computeMaximizedRect() {
        int l = insetLeft;
        int r = Math.max(l + minWinW, screenW - insetRight);
        int t = statusBarH + headerHeightPx;
        int b = Math.max(t + minWinH, screenH - navBarH);
        return new Rect(l, t, r, b);
    }

    private Rect computeDefaultFloatingTile() {
        int total = Math.max(1, CloneBootstrapProvider.tileTotal);
        int idx = Math.max(0, CloneBootstrapProvider.tileIndex);
        int gap = Math.max(6, Math.round(6f * density));
        int leftEdge = usableLeft();
        int rightEdge = usableRight();
        int topEdge = usableTop();
        int bottomEdge = usableBottom();
        int availW = Math.max(minWinW, rightEdge - leftEdge);
        int availH = Math.max(headerHeightPx + minWinH, bottomEdge - topEdge);

        if (total <= 1) {
            int w = Math.max(minWinW, Math.round(availW * 0.78f));
            int h = Math.max(minWinH, Math.round((availH - headerHeightPx) * 0.76f));
            int l = leftEdge + Math.max(0, (availW - w) / 2);
            int t = topEdge + headerHeightPx + Math.max(0, (availH - headerHeightPx - h) / 2);
            return clampRect(new Rect(l, t, l + w, t + h));
        }

        boolean isLandscape = screenW >= screenH;
        int cols = isLandscape ? (total <= 4 ? 2 : 3) : (total <= 2 ? 1 : 2);
        int rows = (total + cols - 1) / cols;
        int cellW = Math.max(minWinW, (availW - gap * (cols - 1)) / cols);
        int rowTotalH = Math.max(headerHeightPx + minWinH, (availH - gap * (rows - 1)) / rows);

        int row = (idx / cols) % rows;
        int col = idx % cols;
        int left = leftEdge + col * (cellW + gap);
        int cellTop = topEdge + row * (rowTotalH + gap);
        int contentTop = cellTop + headerHeightPx;
        int right = Math.min(rightEdge, left + cellW);
        int bottom = Math.min(bottomEdge, Math.max(contentTop + minWinH, cellTop + rowTotalH));
        return clampRect(new Rect(left, contentTop, right, bottom));
    }

    private Rect clampRect(Rect r) {
        int leftEdge = isMaximized ? insetLeft : usableLeft();
        int rightEdge = isMaximized ? (screenW - insetRight) : usableRight();
        int minTop = (isMaximized ? statusBarH : usableTop()) + headerHeightPx;
        int bottomEdge = isMaximized ? (screenH - navBarH) : usableBottom();

        int maxW = Math.max(minWinW, rightEdge - leftEdge);
        int maxH = Math.max(minWinH, bottomEdge - minTop);
        int w = Math.max(minWinW, Math.min(maxW, r.width()));
        int h = Math.max(minWinH, Math.min(maxH, r.height()));
        int l = Math.max(leftEdge, Math.min(rightEdge - w, r.left));
        int t = Math.max(minTop, Math.min(Math.max(minTop, bottomEdge - h), r.top));
        return new Rect(l, t, l + w, t + h);
    }

    private void saveBoundsToPrefs(Rect cur, Rect orig) {
        SharedPreferences.Editor ed = prefs().edit()
                .putInt("app_cloner_current_window_left", cur.left)
                .putInt("app_cloner_current_window_top", cur.top)
                .putInt("app_cloner_current_window_right", cur.right)
                .putInt("app_cloner_current_window_bottom", cur.bottom)
                .putInt("free_form_window_left", cur.left)
                .putInt("free_form_window_top", cur.top)
                .putInt("free_form_window_right", cur.right)
                .putInt("free_form_window_bottom", cur.bottom)
                .putInt("app_cloner_window_screen_w", screenW)
                .putInt("app_cloner_window_screen_h", screenH);
        if (orig != null) {
            ed.putInt("app_cloner_original_window_left", orig.left)
                    .putInt("app_cloner_original_window_top", orig.top)
                    .putInt("app_cloner_original_window_right", orig.right)
                    .putInt("app_cloner_original_window_bottom", orig.bottom);
        }
        ed.apply();
    }

    private boolean canDrawOverlays() {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(app);
    }

    private int initialSysDpi = 0;

    private void applyVirtual720DpIfNeeded(final Activity act) {
        if (act == null || screenW <= 0 || screenH <= 0) return;
        try {
            int shortPx = Math.min(screenW, screenH);
            if (initialSysDpi <= 0) {
                initialSysDpi = app.getResources().getDisplayMetrics().densityDpi;
            }
            if (initialSysDpi <= 0) return;
            float curSwDp = (shortPx * 160f) / initialSysDpi;
            // Only activate when the device locks Smallest Width under 650dp (e.g. Seaphone 411dp)
            if (curSwDp >= 650f) return;

            int targetDpi = Math.max(120, Math.min(640, Math.round((shortPx * 160f) / 720f)));
            float targetDensity = targetDpi / 160f;
            int wDp = Math.max(320, Math.round(screenW / targetDensity));
            int hDp = Math.max(320, Math.round(screenH / targetDensity));

            // Update BOTH Activity and Application resources (Roblox native UI reads Application DisplayMetrics!)
            android.content.res.Resources[] targets = new android.content.res.Resources[]{
                    act.getResources(),
                    app.getResources()
            };
            for (android.content.res.Resources res : targets) {
                if (res == null) continue;
                android.util.DisplayMetrics dm = res.getDisplayMetrics();
                Configuration cfg = res.getConfiguration();
                if (dm.densityDpi == targetDpi && cfg.smallestScreenWidthDp == 720) continue;
                float fontScale = cfg.fontScale > 0f ? cfg.fontScale : 1f;
                dm.density = targetDensity;
                dm.scaledDensity = targetDensity * fontScale;
                dm.densityDpi = targetDpi;
                cfg.densityDpi = targetDpi;
                cfg.smallestScreenWidthDp = 720;
                cfg.screenWidthDp = wDp;
                cfg.screenHeightDp = hDp;
                res.updateConfiguration(cfg, dm);
            }
        } catch (Throwable ignored) {
        }
    }

    private void applyWindowBounds(final Activity act) {
        if (act == null || !CloneBootstrapProvider.floatingEnabled || isApplyingWindow) return;
        isApplyingWindow = true;
        try {
            refreshLiveScreenSize();
            applyVirtual720DpIfNeeded(act);
            currentRect = clampRect(currentRect);

            final Window win = act.getWindow();
            if (win == null) return;

            installWindowCallbackGuard(act, win);

            // CRITICAL: clear fullscreen flags & use explicit floating pixel size + TOP|LEFT gravity
            win.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            if (CloneBootstrapProvider.keepScreenOn) {
                win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            win.setGravity(Gravity.TOP | Gravity.LEFT);
            win.setLayout(currentRect.width(), currentRect.height());
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

            WindowManager.LayoutParams lp = win.getAttributes();
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.x = currentRect.left;
            lp.y = currentRect.top;
            lp.width = currentRect.width();
            lp.height = currentRect.height();
            lp.dimAmount = 0f;
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            lp.flags &= ~(WindowManager.LayoutParams.FLAG_FULLSCREEN
                    | WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            win.setAttributes(lp);

            View decor = win.peekDecorView();
            if (decor != null && decor.isAttachedToWindow() && wm != null) {
                try {
                    wm.updateViewLayout(decor, lp);
                } catch (Throwable ignored) {
                }
            }

            try {
                java.lang.reflect.Method mSetTranslucent = Activity.class.getDeclaredMethod(
                        "convertToTranslucent",
                        Class.forName("android.app.Activity$TranslucentConversionListener"),
                        android.app.ActivityOptions.class
                );
                mSetTranslucent.setAccessible(true);
                mSetTranslucent.invoke(act, null, null);
            } catch (Throwable ignored) {
            }
        } finally {
            isApplyingWindow = false;
        }
    }

    private void installWindowCallbackGuard(final Activity act, final Window win) {
        final Window.Callback existing = win.getCallback();
        if (existing instanceof FloatingWindowCallback) return;
        win.setCallback(new FloatingWindowCallback(existing, act));

        final View decor = win.getDecorView();
        decor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                long now = System.currentTimeMillis();
                if (isApplyingWindow || isMinimized || (now - lastDragMs) < 120L || (now - lastAutoApplyMs) < 120L) return;
                if (act != activeActivity) return;
                int curW = decor.getWidth();
                int curH = decor.getHeight();
                if (curW > 0 && curH > 0) {
                    int[] loc = new int[2];
                    decor.getLocationOnScreen(loc);
                    if (Math.abs(curW - currentRect.width()) > 10
                            || Math.abs(curH - currentRect.height()) > 10
                            || Math.abs(loc[0] - currentRect.left) > 10
                            || Math.abs(loc[1] - currentRect.top) > 10) {
                        lastAutoApplyMs = now;
                        applyWindowBounds(act);
                    }
                    updateOverlayPositions();
                }
            }
        });
    }

    private void showOrUpdateOverlays() {
        if (!CloneBootstrapProvider.floatingEnabled || wm == null || !canDrawOverlays()) return;
        refreshLiveScreenSize();
        currentRect = clampRect(currentRect);
        if (isMinimized) {
            removeHeaderAndResizeOverlays();
            ensureBubbleOverlay();
            return;
        }
        removeBubbleOverlay();
        ensureHeaderOverlay();
        ensureResizeOverlay();
        updateOverlayPositions();
    }

    private int overlayWindowType() {
        return Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    private void ensureHeaderOverlay() {
        if (headerView != null) return;
        int accent = CloneBootstrapProvider.badgeColor;

        LinearLayout bar = new LinearLayout(app);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int padH = Math.round(6f * density);
        bar.setPadding(padH, 0, Math.round(4f * density), 0);

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF20B1020, 0xF215203B}
        );
        float rad = 7f * density;
        bg.setCornerRadii(new float[]{rad, rad, rad, rad, 0, 0, 0, 0});
        bg.setStroke(Math.max(1, Math.round(1.2f * density)), (accent & 0x00FFFFFF) | 0x99000000);
        bar.setBackground(bg);

        // Slot Pill + Title wrapped in a single flexible drag container
        LinearLayout dragHandle = new LinearLayout(app);
        dragHandle.setOrientation(LinearLayout.HORIZONTAL);
        dragHandle.setGravity(Gravity.CENTER_VERTICAL);

        TextView slotPill = new TextView(app);
        slotPill.setText("#" + CloneBootstrapProvider.slotNumber);
        slotPill.setTextColor(0xFF050811);
        slotPill.setTextSize(10f);
        slotPill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        slotPill.setPadding(Math.round(6f * density), Math.round(2f * density), Math.round(6f * density), Math.round(2f * density));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(accent);
        pillBg.setCornerRadius(4f * density);
        slotPill.setBackground(pillBg);
        dragHandle.addView(slotPill);

        TextView title = new TextView(app);
        title.setText(" " + CloneBootstrapProvider.cloneLabel);
        title.setTextColor(0xFFE6EDF7);
        title.setTextSize(11.5f);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        dragHandle.addView(title, tLp);

        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        bar.addView(dragHandle, handleLp);

        int btnSize = Math.max(26, Math.round(headerHeightPx * 0.84f));

        // Minimize Button [−]
        TextView minBtn = makeBarButton("−", 0xFFCBD5E1, btnSize);
        minBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleMinimize();
            }
        });
        bar.addView(minBtn);

        // Maximize / Restore Button [□]
        maxBtnView = makeBarButton(isMaximized ? "❐" : "□", accent, btnSize);
        maxBtnView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleMaximize();
            }
        });
        bar.addView(maxBtnView);

        // Close Button [×] — kills clone process completely
        TextView closeBtn = makeBarButton("×", 0xFFFF5C7A, btnSize);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeCloneWindowCompletely();
            }
        });
        bar.addView(closeBtn);

        // Drag-to-move on dragHandle ONLY so buttons never miss clicks & dragging ALWAYS moves both bar + window
        dragHandle.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startL, startT, startW, startH;
            boolean dragging = false;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        startL = currentRect.left;
                        startT = currentRect.top;
                        startW = currentRect.width();
                        startH = currentRect.height();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(ev.getRawX() - downRawX);
                        int dy = Math.round(ev.getRawY() - downRawY);
                        if (!dragging && (Math.abs(dx) > 4 || Math.abs(dy) > 4)) {
                            dragging = true;
                            if (isMaximized) {
                                isMaximized = false;
                                if (maxBtnView != null) maxBtnView.setText("□");
                            }
                        }
                        if (dragging) {
                            lastDragMs = System.currentTimeMillis();
                            currentRect = clampRect(new Rect(startL + dx, startT + dy, startL + dx + startW, startT + dy + startH));
                            if (activeActivity != null) {
                                applyWindowBounds(activeActivity);
                            }
                            updateOverlayPositions();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging) {
                            originalRect = new Rect(currentRect);
                            saveBoundsToPrefs(currentRect, originalRect);
                        } else if (activeActivity != null) {
                            applyWindowBounds(activeActivity);
                        }
                        return true;
                }
                return false;
            }
        });

        headerLp = new WindowManager.LayoutParams(
                currentRect.width(),
                headerHeightPx,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        if (Build.VERSION.SDK_INT >= 28) {
            headerLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        headerLp.gravity = Gravity.TOP | Gravity.LEFT;
        headerLp.x = currentRect.left;
        headerLp.y = Math.max(statusBarH, currentRect.top - headerHeightPx);

        headerView = bar;
        try {
            wm.addView(headerView, headerLp);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to attach header overlay: " + t.getMessage());
            headerView = null;
        }
    }

    private TextView makeBarButton(String glyph, int color, int size) {
        TextView tv = new TextView(app);
        tv.setText(glyph);
        tv.setTextColor(color);
        tv.setTextSize(15f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, LinearLayout.LayoutParams.MATCH_PARENT);
        lp.leftMargin = Math.round(2f * density);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void ensureResizeOverlay() {
        if (resizeView != null) return;
        int gripSize = Math.max(20, Math.round(22f * density));
        FrameLayout grip = new FrameLayout(app);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0x660B1020);
        gd.setCornerRadius(4f * density);
        gd.setStroke(Math.max(1, Math.round(1.5f * density)), CloneBootstrapProvider.badgeColor);
        grip.setBackground(gd);

        TextView dot = new TextView(app);
        dot.setText("◢");
        dot.setTextColor(CloneBootstrapProvider.badgeColor);
        dot.setTextSize(10f);
        dot.setGravity(Gravity.CENTER);
        grip.addView(dot);

        grip.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startW, startH, startL, startT;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        startL = currentRect.left;
                        startT = currentRect.top;
                        startW = currentRect.width();
                        startH = currentRect.height();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lastDragMs = System.currentTimeMillis();
                        int maxW = Math.max(minWinW, usableRight() - startL);
                        int maxH = Math.max(minWinH, usableBottom() - startT);
                        int newW = Math.max(minWinW, Math.min(maxW, startW + Math.round(ev.getRawX() - downX)));
                        int newH = Math.max(minWinH, Math.min(maxH, startH + Math.round(ev.getRawY() - downY)));
                        isMaximized = false;
                        currentRect = new Rect(startL, startT, startL + newW, startT + newH);
                        if (activeActivity != null) applyWindowBounds(activeActivity);
                        updateOverlayPositions();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        originalRect = new Rect(currentRect);
                        saveBoundsToPrefs(currentRect, originalRect);
                        if (maxBtnView != null) maxBtnView.setText("□");
                        return true;
                }
                return false;
            }
        });

        resizeLp = new WindowManager.LayoutParams(
                gripSize,
                gripSize,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        if (Build.VERSION.SDK_INT >= 28) {
            resizeLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        resizeLp.gravity = Gravity.TOP | Gravity.LEFT;
        resizeLp.x = Math.max(insetLeft, Math.min(screenW - insetRight - gripSize, currentRect.right - gripSize));
        resizeLp.y = Math.max(statusBarH, Math.min(screenH - navBarH - gripSize, currentRect.bottom - gripSize));
        resizeView = grip;
        try {
            wm.addView(resizeView, resizeLp);
        } catch (Throwable t) {
            resizeView = null;
        }
    }

    private void ensureBubbleOverlay() {
        if (bubbleView != null) return;
        int sz = Math.max(44, Math.round(46f * density));
        TextView bubble = new TextView(app);
        bubble.setText("#" + CloneBootstrapProvider.slotNumber);
        bubble.setTextColor(0xFF050811);
        bubble.setTextSize(15f);
        bubble.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        bubble.setGravity(Gravity.CENTER);

        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(CloneBootstrapProvider.badgeColor);
        circle.setStroke(Math.round(2f * density), 0xFFFFFFFF);
        bubble.setBackground(circle);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        startX = bubbleLp.x;
                        startY = bubbleLp.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(ev.getRawX() - downX);
                        int dy = Math.round(ev.getRawY() - downY);
                        if (!moved && (Math.abs(dx) > 6 || Math.abs(dy) > 6)) moved = true;
                        if (moved) {
                            bubbleLp.x = Math.max(0, Math.min(screenW - bubbleLp.width, startX + dx));
                            bubbleLp.y = Math.max(statusBarH, Math.min(screenH - bubbleLp.height, startY + dy));
                            try {
                                wm.updateViewLayout(bubbleView, bubbleLp);
                            } catch (Throwable ignored) {
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) restoreFromMinimize();
                        return true;
                }
                return false;
            }
        });

        bubbleLp = new WindowManager.LayoutParams(
                sz,
                sz,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        bubbleLp.gravity = Gravity.TOP | Gravity.LEFT;
        bubbleLp.x = Math.max(8, currentRect.left + 8);
        bubbleLp.y = Math.max(statusBarH + 8, currentRect.top);
        bubbleView = bubble;
        try {
            wm.addView(bubbleView, bubbleLp);
        } catch (Throwable t) {
            bubbleView = null;
        }
    }

    private void updateOverlayPositions() {
        if (wm == null) return;
        int targetL = currentRect.left;
        int targetT = currentRect.top;
        int targetR = currentRect.right;
        int targetB = currentRect.bottom;

        // Pixel-lock header & resize grip directly to the actual rendered Activity window rect when valid
        if (activeActivity != null && activeActivity.getWindow() != null) {
            try {
                View decor = activeActivity.getWindow().peekDecorView();
                if (decor != null && decor.isAttachedToWindow()
                        && decor.getWidth() >= minWinW && decor.getHeight() >= minWinH) {
                    int[] loc = new int[2];
                    decor.getLocationOnScreen(loc);
                    int actualW = decor.getWidth();
                    int actualH = decor.getHeight();
                    if (Math.abs(loc[0] - currentRect.left) <= 120
                            && Math.abs(loc[1] - currentRect.top) <= 140
                            && actualW <= screenW + 8 && actualH <= screenH + 8) {
                        targetL = loc[0];
                        targetT = loc[1];
                        targetR = loc[0] + actualW;
                        targetB = loc[1] + actualH;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        int targetW = Math.max(minWinW, targetR - targetL);
        if (headerView != null && headerLp != null) {
            headerLp.x = Math.max(insetLeft, Math.min(screenW - insetRight - minWinW, targetL));
            headerLp.y = Math.max(statusBarH, Math.min(screenH - navBarH - headerHeightPx, targetT - headerHeightPx));
            headerLp.width = Math.max(minWinW, Math.min(targetW, screenW - insetRight - headerLp.x));
            headerLp.height = headerHeightPx;
            try {
                wm.updateViewLayout(headerView, headerLp);
            } catch (Throwable ignored) {
            }
        }
        if (resizeView != null && resizeLp != null) {
            resizeView.setVisibility(isMaximized ? View.GONE : View.VISIBLE);
            resizeLp.x = Math.max(insetLeft, Math.min(screenW - insetRight - resizeLp.width, targetR - resizeLp.width));
            resizeLp.y = Math.max(statusBarH + headerHeightPx, Math.min(screenH - navBarH - resizeLp.height, targetB - resizeLp.height));
            try {
                wm.updateViewLayout(resizeView, resizeLp);
            } catch (Throwable ignored) {
            }
        }
    }

    public void toggleMaximize() {
        refreshLiveScreenSize();
        if (!isMaximized) {
            originalRect = new Rect(currentRect);
            isMaximized = true;
            currentRect = computeMaximizedRect();
            if (maxBtnView != null) maxBtnView.setText("❐");
        } else {
            isMaximized = false;
            Rect target = (originalRect != null && originalRect.width() < screenW - insetLeft - insetRight - 40)
                    ? originalRect
                    : computeDefaultFloatingTile();
            currentRect = clampRect(target);
            if (maxBtnView != null) maxBtnView.setText("□");
        }
        saveBoundsToPrefs(currentRect, originalRect);
        if (activeActivity != null) applyWindowBounds(activeActivity);
        updateOverlayPositions();
    }

    public void toggleMinimize() {
        isMinimized = true;
        if (activeActivity != null) {
            try {
                activeActivity.moveTaskToBack(true);
            } catch (Throwable ignored) {
            }
        }
        showOrUpdateOverlays();
    }

    public void restoreFromMinimize() {
        isMinimized = false;
        showOrUpdateOverlays();
        if (activeActivity != null) {
            try {
                Intent intent = new Intent(app, activeActivity.getClass());
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                app.startActivity(intent);
            } catch (Throwable ignored) {
            }
        }
    }

    private void closeCloneWindowCompletely() {
        removeAllOverlays();
        if (activeActivity != null) {
            try {
                if (Build.VERSION.SDK_INT >= 21) {
                    activeActivity.finishAndRemoveTask();
                } else {
                    activeActivity.finishAffinity();
                }
            } catch (Throwable ignored) {
            }
        }
        // Guarantee full process termination so zero background services/threads keep the clone alive
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Process.killProcess(Process.myPid());
                } catch (Throwable ignored) {
                }
                try {
                    System.exit(0);
                } catch (Throwable ignored) {
                }
            }
        }, 120L);
    }

    private void removeHeaderAndResizeOverlays() {
        if (wm == null) return;
        if (headerView != null) {
            try { wm.removeViewImmediate(headerView); } catch (Throwable ignored) {}
            headerView = null;
        }
        if (resizeView != null) {
            try { wm.removeViewImmediate(resizeView); } catch (Throwable ignored) {}
            resizeView = null;
        }
    }

    private void removeBubbleOverlay() {
        if (wm != null && bubbleView != null) {
            try { wm.removeViewImmediate(bubbleView); } catch (Throwable ignored) {}
            bubbleView = null;
        }
    }

    private void removeAllOverlays() {
        removeHeaderAndResizeOverlays();
        removeBubbleOverlay();
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        if (!CloneBootstrapProvider.floatingEnabled) return;
        activeActivity = activity;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                applyWindowBounds(activity);
            }
        });
    }

    @Override
    public void onActivityStarted(Activity activity) {
        if (!CloneBootstrapProvider.floatingEnabled) return;
        mainHandler.removeCallbacks(hideOverlaysRunnable);
        activeActivity = activity;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                applyWindowBounds(activity);
            }
        });
    }

    @Override
    public void onActivityResumed(Activity activity) {
        if (!CloneBootstrapProvider.floatingEnabled) return;
        mainHandler.removeCallbacks(hideOverlaysRunnable);
        resumedCount++;
        activeActivity = activity;
        isMinimized = false;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                refreshLiveScreenSize();
                syncBoundsFromPrefsIfStale();
                applyWindowBounds(activity);
                showOrUpdateOverlays();
            }
        });
        // Re-align after Roblox swaps GL surface / finishes orientation transition
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (activity == activeActivity && !isMinimized && resumedCount > 0) {
                    refreshLiveScreenSize();
                    applyWindowBounds(activity);
                    showOrUpdateOverlays();
                }
            }
        }, 200L);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (activity == activeActivity && !isMinimized && resumedCount > 0) {
                    refreshLiveScreenSize();
                    applyWindowBounds(activity);
                    showOrUpdateOverlays();
                }
            }
        }, 600L);
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (!CloneBootstrapProvider.floatingEnabled) return;
        resumedCount = Math.max(0, resumedCount - 1);
        mainHandler.removeCallbacks(hideOverlaysRunnable);
        mainHandler.postDelayed(hideOverlaysRunnable, 300L);
    }

    @Override
    public void onActivityStopped(Activity activity) {
        if (activity == activeActivity && !isMinimized && resumedCount == 0) {
            removeHeaderAndResizeOverlays();
        }
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        if (activity == activeActivity) {
            removeAllOverlays();
            activeActivity = null;
        }
    }

    private final class FloatingWindowCallback implements Window.Callback {
        private final Window.Callback base;
        private final Activity activity;

        FloatingWindowCallback(Window.Callback base, Activity activity) {
            this.base = base;
            this.activity = activity;
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) { return base != null && base.dispatchKeyEvent(event); }
        @Override public boolean dispatchKeyShortcutEvent(KeyEvent event) { return base != null && base.dispatchKeyShortcutEvent(event); }
        @Override public boolean dispatchTouchEvent(MotionEvent event) { return base != null && base.dispatchTouchEvent(event); }
        @Override public boolean dispatchTrackballEvent(MotionEvent event) { return base != null && base.dispatchTrackballEvent(event); }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent event) { return base != null && base.dispatchGenericMotionEvent(event); }
        @Override public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent event) { return base != null && base.dispatchPopulateAccessibilityEvent(event); }
        @Override public View onCreatePanelView(int featureId) { return base != null ? base.onCreatePanelView(featureId) : null; }
        @Override public boolean onCreatePanelMenu(int featureId, Menu menu) { return base != null && base.onCreatePanelMenu(featureId, menu); }
        @Override public boolean onPreparePanel(int featureId, View view, Menu menu) { return base != null && base.onPreparePanel(featureId, view, menu); }
        @Override public boolean onMenuOpened(int featureId, Menu menu) { return base != null && base.onMenuOpened(featureId, menu); }
        @Override public boolean onMenuItemSelected(int featureId, MenuItem item) { return base != null && base.onMenuItemSelected(featureId, item); }

        @Override
        public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) {
            if (base != null) base.onWindowAttributesChanged(attrs);
            if (!isApplyingWindow && !isMinimized && activity == activeActivity) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        applyWindowBounds(activity);
                        updateOverlayPositions();
                    }
                });
            }
        }

        @Override public void onContentChanged() { if (base != null) base.onContentChanged(); }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            if (base != null) base.onWindowFocusChanged(hasFocus);
            if (hasFocus && !isMinimized && activity == activeActivity) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        applyWindowBounds(activity);
                        showOrUpdateOverlays();
                    }
                });
            }
        }

        @Override public void onAttachedToWindow() {
            if (base != null) base.onAttachedToWindow();
            if (activity == activeActivity) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        applyWindowBounds(activity);
                        showOrUpdateOverlays();
                    }
                });
            }
        }

        @Override public void onDetachedFromWindow() { if (base != null) base.onDetachedFromWindow(); }
        @Override public void onPanelClosed(int featureId, Menu menu) { if (base != null) base.onPanelClosed(featureId, menu); }
        @Override public boolean onSearchRequested() { return base != null && base.onSearchRequested(); }
        @Override public boolean onSearchRequested(SearchEvent searchEvent) { return base != null && Build.VERSION.SDK_INT >= 23 && base.onSearchRequested(searchEvent); }
        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) { return base != null ? base.onWindowStartingActionMode(callback) : null; }
        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) { return base != null && Build.VERSION.SDK_INT >= 23 ? base.onWindowStartingActionMode(callback, type) : null; }
        @Override public void onActionModeStarted(ActionMode mode) { if (base != null) base.onActionModeStarted(mode); }
        @Override public void onActionModeFinished(ActionMode mode) { if (base != null) base.onActionModeFinished(mode); }
    }
}
