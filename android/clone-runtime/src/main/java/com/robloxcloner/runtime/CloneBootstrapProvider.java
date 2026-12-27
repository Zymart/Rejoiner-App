package com.robloxcloner.runtime;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

/**
 * Bootstrap ContentProvider injected into cloned Roblox / Delta APKs with highest initOrder.
 * Runs BEFORE Application.onCreate() and BEFORE Roblox native Loader / FirebaseInitProvider,
 * wiring up package-name/signature hooks and per-clone Android ID spoofing (normal fullscreen mode — no floating windows).
 */
public final class CloneBootstrapProvider extends ContentProvider {
    private static final String TAG = "RobloxClonerRuntime";
    private static volatile boolean sInitialized = false;

    public static String origPkg = "com.roblox.client";
    public static String clonePkg = "com.roblox.clienv";
    public static String cloneLabel = "Roblox Delta";
    public static int slotNumber = 1;
    public static boolean floatingEnabled = false;
    public static boolean spoofIdentity = false;
    public static boolean keepScreenOn = true;
    public static int badgeColor = 0xFF00F0FF;
    public static int tileIndex = 0;
    public static int tileTotal = 4;
    public static String spoofedAndroidId = "";

    @Override
    public boolean onCreate() {
        Context ctx = getContext();
        if (ctx != null) {
            init(ctx);
        }
        return true;
    }

    public static synchronized void init(Context ctx) {
        if (sInitialized || ctx == null) return;
        sInitialized = true;
        try {
            clonePkg = ctx.getPackageName();
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(clonePkg, PackageManager.GET_META_DATA);
            Bundle meta = ai != null ? ai.metaData : null;
            if (meta != null) {
                origPkg = meta.getString("com.robloxcloner.orig_pkg", "com.roblox.client");
                cloneLabel = meta.getString("com.robloxcloner.label", "Roblox Delta");
                slotNumber = meta.getInt("com.robloxcloner.slot_number", 1);
                floatingEnabled = false;
                spoofIdentity = meta.getBoolean("com.robloxcloner.spoof_id", false);
                keepScreenOn = meta.getBoolean("com.robloxcloner.keep_awake", true);
                badgeColor = meta.getInt("com.robloxcloner.badge_color", 0xFF00F0FF);
                tileIndex = meta.getInt("com.robloxcloner.tile_index", 0);
                tileTotal = meta.getInt("com.robloxcloner.tile_total", 4);
                spoofedAndroidId = meta.getString("com.robloxcloner.android_id", "");
            }

            if (spoofIdentity) {
                IdentityHook.install(ctx, clonePkg, spoofedAndroidId);
                PackageHook.install(ctx, origPkg, clonePkg);
            }

            // Keep clone tasks strictly inside ReLife and out of Android's Recent Apps overview.
            Context appCtx = ctx.getApplicationContext();
            if (appCtx instanceof Application) {
                ((Application) appCtx).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    private void excludeFromRecents(android.app.Activity activity) {
                        try {
                            android.app.ActivityManager am =
                                    (android.app.ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
                            if (am != null) {
                                java.util.List<android.app.ActivityManager.AppTask> tasks = am.getAppTasks();
                                if (tasks != null) {
                                    for (android.app.ActivityManager.AppTask t : tasks) {
                                        t.setExcludeFromRecents(true);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }

                    @Override public void onActivityCreated(android.app.Activity a, Bundle b) { excludeFromRecents(a); }
                    @Override public void onActivityStarted(android.app.Activity a) {}
                    @Override public void onActivityResumed(android.app.Activity a) { excludeFromRecents(a); }
                    @Override public void onActivityPaused(android.app.Activity a) {}
                    @Override public void onActivityStopped(android.app.Activity a) {}
                    @Override public void onActivitySaveInstanceState(android.app.Activity a, Bundle b) {}
                    @Override public void onActivityDestroyed(android.app.Activity a) {}
                });
            }

            // Floating windows are permanently removed — never attach FloatingWindowController.
            Log.i(TAG, "Clone runtime active: " + clonePkg + " (" + cloneLabel + ", slot=" + slotNumber + ", mode=normal)");
        } catch (Throwable t) {
            Log.w(TAG, "Runtime init warning: " + t.getMessage());
        }
    }

    private static boolean isMainProcess(Context ctx, String pkg) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                String proc = Application.getProcessName();
                if (proc != null) return pkg.equals(proc);
            }
            int pid = android.os.Process.myPid();
            android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                java.util.List<android.app.ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                if (procs != null) {
                    for (android.app.ActivityManager.RunningAppProcessInfo p : procs) {
                        if (p.pid == pid && p.processName != null) {
                            return pkg.equals(p.processName);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
