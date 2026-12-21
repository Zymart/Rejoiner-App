package com.robloxcloner.runtime;

import android.app.Activity;
import android.app.Application;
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
    private final int statusBarH;

    private int screenW;
    private int screenH;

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
    private int resumedCount = 0;

    public static synchronized void attach(Application application) {
        if (sInstance == null) {
            sInstance = new FloatingWindowController(application);
            application.registerActivityLifecycleCallbacks(sInstance);
        }
    }

    private FloatingWindowController(Application app) {
        this.app = app;
        this.density = app.getResources().getDisplayMetrics().density;
        this.headerHeightPx = Math.max(28, Math.round(38f * density));
        this.minWinW = Math.max(200, Math.round(180f * density));
        this.minWinH = Math.max(150, Math.round(130f * density));
        this.wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        this.statusBarH = readStatusBarHeight();

        refreshLiveScreenSize();
        loadOrComputeInitialBounds();
    }

    private void refreshLiveScreenSize() {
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
    }

    private int readStatusBarHeight() {
        int resId = app.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            int px = app.getResources().getDimensionPixelSize(resId);
            if (px > 0) return px;
        }
        return Math.max(18, Math.round(24f * density));
    }

    private SharedPreferences prefs() {
        return app.getSharedPreferences(CloneBootstrapProvider.clonePkg + "_preferences", Context.MODE_PRIVATE);
    }

    private void loadOrComputeInitialBounds() {
        SharedPreferences p = prefs();
        if (p.contains("app_cloner_current_window_left") && p.contains("app_cloner_current_window_right")) {
            int l = p.getInt("app_cloner_current_window_left", 0);
            int t = p.getInt("app_cloner_current_window_top", statusBarH + headerHeightPx);
            int r = p.getInt("app_cloner_current_window_right", screenW - 40);
            int b = p.getInt("app_cloner_current_window_bottom", screenH - 80);
            if ((r - l) >= minWinW && (b - t) >= minWinH) {
                currentRect = clampRect(new Rect(l, t, r, b));
            }
        }
        if (currentRect == null) {
            currentRect = computeDefaultFloatingTile();
            saveBoundsToPrefs(currentRect, currentRect);
        }
        if (p.contains("app_cloner_original_window_left")) {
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

    private Rect computeDefaultFloatingTile() {
        int total = Math.max(1, CloneBootstrapProvider.tileTotal);
        int idx = Math.max(0, CloneBootstrapProvider.tileIndex);
        int gap = Math.max(6, Math.round(6f * density));
        int topEdge = statusBarH + gap;
        int bottomEdge = screenH - Math.max(16, Math.round(28f * density));

        if (total <= 1) {
            // Single clone still starts cleanly as a true movable floating window (78% width x 70% height)
            int w = Math.max(minWinW, Math.round(screenW * 0.78f));
            int h = Math.max(minWinH, Math.round((bottomEdge - topEdge - headerHeightPx) * 0.72f));
            int l = Math.max(gap, (screenW - w) / 2);
            int t = Math.max(topEdge + headerHeightPx, (screenH - h) / 2);
            return clampRect(new Rect(l, t, l + w, t + h));
        }

        boolean isLandscape = screenW >= screenH;
        int cols = isLandscape ? (total <= 4 ? 2 : 3) : (total <= 2 ? 1 : 2);
        int rows = (total + cols - 1) / cols;
        int usableH = Math.max(headerHeightPx + minWinH, bottomEdge - topEdge);
        int cellW = Math.max(minWinW, (screenW - gap * (cols + 1)) / cols);
        int rowTotalH = Math.max(headerHeightPx + minWinH, (usableH - gap * (rows - 1)) / rows);

        int row = (idx / cols) % rows;
        int col = idx % cols;
        int left = gap + col * (cellW + gap);
        int cellTop = topEdge + row * (rowTotalH + gap);
        int contentTop = cellTop + headerHeightPx;
        int right = left + cellW;
        int bottom = Math.max(contentTop + minWinH, cellTop + rowTotalH);
        return clampRect(new Rect(left, contentTop, right, bottom));
    }

    private Rect clampRect(Rect r) {
        int maxW = Math.max(minWinW, screenW - 8);
        int maxH = Math.max(minWinH, screenH - statusBarH - headerHeightPx - 8);
        int w = Math.max(minWinW, Math.min(maxW, r.width()));
        int h = Math.max(minWinH, Math.min(maxH, r.height()));
        int l = Math.max(4, Math.min(screenW - w - 4, r.left));
        int minTop = statusBarH + headerHeightPx + 2;
        int maxTop = Math.max(minTop, screenH - h - 4);
        int t = Math.max(minTop, Math.min(maxTop, r.top));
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
                .putInt("free_form_window_bottom", cur.bottom);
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

    private void applyWindowBounds(final Activity act) {
        if (act == null || !CloneBootstrapProvider.floatingEnabled || isApplyingWindow) return;
        isApplyingWindow = true;
        try {
            refreshLiveScreenSize();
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
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            lp.flags &= ~(WindowManager.LayoutParams.FLAG_FULLSCREEN
                    | WindowManager.LayoutParams.FLAG_DIM_BEHIND
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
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
                if (isApplyingWindow || isMinimized || (System.currentTimeMillis() - lastDragMs) < 80L) return;
                if (act != activeActivity) return;
                int curW = decor.getWidth();
                int curH = decor.getHeight();
                if (curW > 0 && curH > 0) {
                    int[] loc = new int[2];
                    decor.getLocationOnScreen(loc);
                    if (Math.abs(curW - currentRect.width()) > 8
                            || Math.abs(curH - currentRect.height()) > 8
                            || Math.abs(loc[0] - currentRect.left) > 8
                            || Math.abs(loc[1] - currentRect.top) > 8) {
                        applyWindowBounds(act);
                        updateOverlayPositions();
                    }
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
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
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
                        int newW = Math.max(minWinW, Math.min(screenW - startL - 4, startW + Math.round(ev.getRawX() - downX)));
                        int newH = Math.max(minWinH, Math.min(screenH - startT - 4, startH + Math.round(ev.getRawY() - downY)));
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
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        resizeLp.gravity = Gravity.TOP | Gravity.LEFT;
        resizeLp.x = currentRect.right - gripSize;
        resizeLp.y = currentRect.bottom - gripSize;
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
        if (headerView != null && headerLp != null) {
            headerLp.x = currentRect.left;
            headerLp.y = Math.max(statusBarH, currentRect.top - headerHeightPx);
            headerLp.width = Math.min(currentRect.width(), screenW - headerLp.x);
            headerLp.height = headerHeightPx;
            try {
                wm.updateViewLayout(headerView, headerLp);
            } catch (Throwable ignored) {
            }
        }
        if (resizeView != null && resizeLp != null) {
            resizeView.setVisibility(isMaximized ? View.GONE : View.VISIBLE);
            resizeLp.x = Math.max(0, currentRect.right - resizeLp.width);
            resizeLp.y = Math.max(0, currentRect.bottom - resizeLp.height);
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
            currentRect = new Rect(0, statusBarH + headerHeightPx, screenW, screenH);
            isMaximized = true;
            if (maxBtnView != null) maxBtnView.setText("❐");
        } else {
            Rect target = (originalRect != null && originalRect.width() < screenW - 40)
                    ? originalRect
                    : computeDefaultFloatingTile();
            currentRect = clampRect(target);
            isMaximized = false;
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
        resumedCount++;
        activeActivity = activity;
        isMinimized = false;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                applyWindowBounds(activity);
                showOrUpdateOverlays();
            }
        });
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (!CloneBootstrapProvider.floatingEnabled) return;
        resumedCount = Math.max(0, resumedCount - 1);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                // Only keep bar visible while an Activity of this clone is actively in the foreground;
                // prevents orphaned title bars lingering over Launcher / Play Store when backgrounded.
                if (resumedCount == 0 && !isMinimized) {
                    removeHeaderAndResizeOverlays();
                }
            }
        }, 250L);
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
