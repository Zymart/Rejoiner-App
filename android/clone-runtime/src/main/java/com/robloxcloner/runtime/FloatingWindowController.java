package com.robloxcloner.runtime;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Built-in Multi-Instance Floating Window Engine for cloned Roblox / Delta apps.
 * Features:
 * - Persists exact App Cloner compatible window rect keys (`app_cloner_current_window_*`,
 *   `app_cloner_original_window_*`, `free_form_window_*`) inside `<pkg>_preferences.xml`.
 * - Sleek Obsidian + Neon Cyber `40dp` draggable title bar overlay above the window:
 *   Slot pill + Label + [−] Minimize to Bubble + [□] Maximize/Restore + [×] Close.
 * - Bottom-right drag corner handle to resize live.
 * - Tap the minimized floating slot bubble to restore immediately to its exact prior size.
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
    private final int screenW;
    private final int screenH;
    private final int statusBarH;

    private WindowManager wm;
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

    public static synchronized void attach(Application application) {
        if (sInstance == null) {
            sInstance = new FloatingWindowController(application);
            application.registerActivityLifecycleCallbacks(sInstance);
        }
    }

    private FloatingWindowController(Application app) {
        this.app = app;
        this.density = app.getResources().getDisplayMetrics().density;
        this.headerHeightPx = Math.max(26, Math.round(40f * density));
        this.minWinW = Math.max(180, Math.round(160f * density));
        this.minWinH = Math.max(130, Math.round(120f * density));
        this.wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);

        Point sz = queryLandscapeDisplaySize();
        this.screenW = sz.x;
        this.screenH = sz.y;
        this.statusBarH = readStatusBarHeight();
        loadOrComputeInitialBounds();
    }

    private Point queryLandscapeDisplaySize() {
        int w = 1280;
        int h = 720;
        try {
            if (wm != null) {
                Point p = new Point();
                wm.getDefaultDisplay().getRealSize(p);
                w = Math.max(640, p.x);
                h = Math.max(360, p.y);
            }
        } catch (Throwable ignored) {
        }
        // Roblox Delta is landscape locked
        return new Point(Math.max(w, h), Math.min(w, h));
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
            int r = p.getInt("app_cloner_current_window_right", screenW / 2);
            int b = p.getInt("app_cloner_current_window_bottom", screenH / 2);
            if ((r - l) >= minWinW && (b - t) >= minWinH) {
                currentRect = clampRect(new Rect(l, t, r, b));
            }
        }
        if (currentRect == null) {
            currentRect = computeDefaultSlotTile();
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
        isMaximized = currentRect.width() >= (screenW - 80) &&
                currentRect.height() >= (screenH - statusBarH - headerHeightPx - 80);
    }

    private Rect computeDefaultSlotTile() {
        int total = Math.max(1, CloneBootstrapProvider.tileTotal);
        int idx = Math.max(0, CloneBootstrapProvider.tileIndex);
        int gapX = Math.max(4, Math.round(4f * density));
        int gapY = Math.max(4, Math.round(4f * density));
        int marginX = Math.max(4, Math.round(4f * density));
        int topEdge = statusBarH + Math.max(2, Math.round(2f * density));
        int bottomEdge = screenH - Math.max(4, Math.round(4f * density));
        int usableH = Math.max(headerHeightPx + minWinH, bottomEdge - topEdge);

        int cols = (total == 1) ? 1 : (total <= 4 ? 2 : 3);
        int rows = (total + cols - 1) / cols;
        int cellW = Math.max(minWinW, (screenW - marginX * 2 - gapX * (cols - 1)) / cols);
        int rowTotalH = Math.max(headerHeightPx + minWinH, (usableH - gapY * (rows - 1)) / rows);

        int row = (idx / cols) % rows;
        int col = idx % cols;
        int left = marginX + col * (cellW + gapX);
        int cellTop = topEdge + row * (rowTotalH + gapY);
        int contentTop = cellTop + headerHeightPx;
        int right = left + cellW;
        int bottom = Math.max(contentTop + minWinH, cellTop + rowTotalH);
        return clampRect(new Rect(left, contentTop, right, bottom));
    }

    private Rect clampRect(Rect r) {
        int w = Math.max(minWinW, Math.min(screenW, r.width()));
        int h = Math.max(minWinH, Math.min(screenH - headerHeightPx - 4, r.height()));
        int l = Math.max(0, Math.min(screenW - w, r.left));
        int minTop = headerHeightPx + 4;
        int t = Math.max(minTop, Math.min(screenH - h, r.top));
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
        if (Build.VERSION.SDK_INT >= 23) {
            return Settings.canDrawOverlays(app);
        }
        return true;
    }

    private void applyWindowBounds(final Activity act) {
        if (act == null || !CloneBootstrapProvider.floatingEnabled) return;
        // Re-sync from prefs in case external grid tool updated tiled bounds before launch
        SharedPreferences p = prefs();
        if (p.contains("app_cloner_current_window_left")) {
            int l = p.getInt("app_cloner_current_window_left", currentRect.left);
            int t = p.getInt("app_cloner_current_window_top", currentRect.top);
            int r = p.getInt("app_cloner_current_window_right", currentRect.right);
            int b = p.getInt("app_cloner_current_window_bottom", currentRect.bottom);
            if ((r - l) >= minWinW && (b - t) >= minWinH) {
                currentRect = clampRect(new Rect(l, t, r, b));
            }
        }
        Window win = act.getWindow();
        if (win == null) return;
        WindowManager.LayoutParams lp = win.getAttributes();
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = currentRect.left;
        lp.y = currentRect.top;
        lp.width = currentRect.width();
        lp.height = currentRect.height();
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        lp.flags &= ~WindowManager.LayoutParams.FLAG_FULLSCREEN;
        lp.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        lp.dimAmount = 0f;
        if (CloneBootstrapProvider.keepScreenOn) {
            lp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        }
        win.setAttributes(lp);
        try {
            // Reflectively mark window translucent so underlying clones stay visible on Android
            java.lang.reflect.Method mSetTranslucent = Activity.class.getDeclaredMethod("convertToTranslucent", Class.forName("android.app.Activity$TranslucentConversionListener"), android.app.ActivityOptions.class);
            mSetTranslucent.setAccessible(true);
            mSetTranslucent.invoke(act, null, null);
        } catch (Throwable ignored) {
        }
        win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
    }

    private void showOrUpdateOverlays() {
        if (!CloneBootstrapProvider.floatingEnabled || wm == null || !canDrawOverlays()) return;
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
                new int[]{0xEE0B1020, 0xEE141E38}
        );
        float rad = 6f * density;
        bg.setCornerRadii(new float[]{rad, rad, rad, rad, 0, 0, 0, 0});
        bg.setStroke(Math.max(1, Math.round(1f * density)), (accent & 0x00FFFFFF) | 0x88000000);
        bar.setBackground(bg);

        // Slot Pill
        TextView slotPill = new TextView(app);
        slotPill.setText("#" + CloneBootstrapProvider.slotNumber);
        slotPill.setTextColor(0xFF050811);
        slotPill.setTextSize(10f);
        slotPill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        int pillPxH = Math.round(6f * density);
        int pillPxV = Math.round(2f * density);
        slotPill.setPadding(pillPxH, pillPxV, pillPxH, pillPxV);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(accent);
        pillBg.setCornerRadius(4f * density);
        slotPill.setBackground(pillBg);
        bar.addView(slotPill);

        // Title Label (Draggable area)
        TextView title = new TextView(app);
        title.setText(" " + CloneBootstrapProvider.cloneLabel);
        title.setTextColor(0xFFE6EDF7);
        title.setTextSize(11.5f);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        title.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(title, titleLp);

        int btnSize = Math.max(22, Math.round(headerHeightPx * 0.78f));

        // Minimize Button [−]
        TextView minBtn = makeBarButton("−", 0xFF94A3B8, btnSize);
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

        // Close Button [×]
        TextView closeBtn = makeBarButton("×", 0xFFFF5C7A, btnSize);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeCloneWindow();
            }
        });
        bar.addView(closeBtn);

        // Drag-to-move touch listener on the title bar itself
        bar.setOnTouchListener(new View.OnTouchListener() {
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
                        if (isMaximized) return true;
                        int dx = Math.round(ev.getRawX() - downRawX);
                        int dy = Math.round(ev.getRawY() - downRawY);
                        if (!dragging && (Math.abs(dx) > 4 || Math.abs(dy) > 4)) {
                            dragging = true;
                        }
                        if (dragging) {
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
                            saveBoundsToPrefs(currentRect, isMaximized ? originalRect : currentRect);
                        } else if (activeActivity != null) {
                            // Tapping title bar brings clone to focus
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
        headerLp.gravity = Gravity.TOP | Gravity.LEFT;
        headerLp.x = currentRect.left;
        headerLp.y = Math.max(0, currentRect.top - headerHeightPx);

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
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, LinearLayout.LayoutParams.MATCH_PARENT);
        lp.leftMargin = Math.round(2f * density);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void ensureResizeOverlay() {
        if (resizeView != null) return;
        int gripSize = Math.max(18, Math.round(20f * density));
        FrameLayout grip = new FrameLayout(app);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0x550B1020);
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
                        int newW = Math.max(minWinW, Math.min(screenW - startL, startW + Math.round(ev.getRawX() - downX)));
                        int newH = Math.max(minWinH, Math.min(screenH - startT, startH + Math.round(ev.getRawY() - downY)));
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
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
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
            headerLp.y = Math.max(0, currentRect.top - headerHeightPx);
            headerLp.width = currentRect.width();
            headerLp.height = headerHeightPx;
            try {
                wm.updateViewLayout(headerView, headerLp);
            } catch (Throwable ignored) {
            }
        }
        if (resizeView != null && resizeLp != null) {
            resizeView.setVisibility(isMaximized ? View.GONE : View.VISIBLE);
            resizeLp.x = currentRect.right - resizeLp.width;
            resizeLp.y = currentRect.bottom - resizeLp.height;
            try {
                wm.updateViewLayout(resizeView, resizeLp);
            } catch (Throwable ignored) {
            }
        }
    }

    public void toggleMaximize() {
        if (!isMaximized) {
            originalRect = new Rect(currentRect);
            currentRect = new Rect(0, statusBarH + headerHeightPx, screenW, screenH);
            isMaximized = true;
            if (maxBtnView != null) maxBtnView.setText("❐");
        } else {
            Rect target = (originalRect != null && originalRect.width() < screenW - 60)
                    ? originalRect
                    : computeDefaultSlotTile();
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
                android.content.Intent intent = new android.content.Intent(app, activeActivity.getClass());
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                app.startActivity(intent);
            } catch (Throwable ignored) {
            }
        }
    }

    private void closeCloneWindow() {
        removeAllOverlays();
        if (activeActivity != null) {
            try {
                activeActivity.finishAffinity();
            } catch (Throwable ignored) {
            }
        }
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
    }

    @Override
    public void onActivityStopped(Activity activity) {
        if (activity == activeActivity && !isMinimized) {
            // Keep bubble/header clean if activity goes completely off-screen
            if (activity.isFinishing()) {
                removeAllOverlays();
            }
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
}
