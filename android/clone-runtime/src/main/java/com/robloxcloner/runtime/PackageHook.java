package com.robloxcloner.runtime;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Proxies ActivityThread's IPackageManager singleton so queries directed at the original
 * `com.roblox.client` package (e.g., Roblox asset/intent checks) transparently resolve to this
 * clone's real package without breaking ContextImpl isolated `/data/data/<clonePkg>` storage.
 */
public final class PackageHook {
    private static final String TAG = "RobloxClonerPkg";

    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi"})
    public static void install(Context ctx, final String origPkg, final String clonePkg) {
        if (origPkg == null || clonePkg == null || origPkg.equals(clonePkg)) return;
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentAt = atClass.getDeclaredMethod("currentActivityThread");
            currentAt.setAccessible(true);
            Object at = currentAt.invoke(null);
            if (at == null) return;

            Field pmField = atClass.getDeclaredField("sPackageManager");
            pmField.setAccessible(true);
            final Object basePm = pmField.get(at);
            if (basePm == null) return;

            Class<?> iPmClass = Class.forName("android.content.pm.IPackageManager");
            Object proxy = Proxy.newProxyInstance(
                    iPmClass.getClassLoader(),
                    new Class<?>[]{iPmClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object p, Method m, Object[] args) throws Throwable {
                            try {
                                String name = m.getName();
                                if (args != null && args.length > 0 && args[0] instanceof String) {
                                    String argPkg = (String) args[0];
                                    if (origPkg.equals(argPkg) && (
                                            "getPackageInfo".equals(name) ||
                                            "getApplicationInfo".equals(name) ||
                                            "getPackageGids".equals(name) ||
                                            "getPackageUid".equals(name) ||
                                            "isPackageAvailable".equals(name) ||
                                            "checkPermission".equals(name)
                                    )) {
                                        args[0] = clonePkg;
                                    }
                                }
                                // Support checkPermission(perm, origPkg, userId)
                                if ("checkPermission".equals(name) && args != null && args.length >= 2 && origPkg.equals(args[1])) {
                                    args[1] = clonePkg;
                                }
                                Object res = m.invoke(basePm, args);
                                if (res instanceof PackageInfo) {
                                    PackageInfo pi = (PackageInfo) res;
                                    if (pi.applicationInfo != null && clonePkg.equals(pi.packageName)) {
                                        pi.applicationInfo.packageName = clonePkg;
                                    }
                                } else if (res instanceof ApplicationInfo) {
                                    ApplicationInfo ai = (ApplicationInfo) res;
                                    if (clonePkg.equals(ai.packageName)) {
                                        ai.packageName = clonePkg;
                                    }
                                }
                                return res;
                            } catch (java.lang.reflect.InvocationTargetException ite) {
                                throw ite.getTargetException() != null ? ite.getTargetException() : ite;
                            }
                        }
                    }
            );
            pmField.set(at, proxy);

            // Clear cached static package manager on ApplicationPackageManager if present
            try {
                Object ctxPm = ctx.getPackageManager();
                if (ctxPm != null) {
                    Field mPmField = ctxPm.getClass().getDeclaredField("mPM");
                    mPmField.setAccessible(true);
                    mPmField.set(ctxPm, proxy);
                }
            } catch (Throwable ignored) {
            }
            Log.d(TAG, "IPackageManager proxy installed: " + origPkg + " <-> " + clonePkg);
        } catch (Throwable t) {
            Log.w(TAG, "PackageHook skipped: " + t.getMessage());
        }
    }
}
