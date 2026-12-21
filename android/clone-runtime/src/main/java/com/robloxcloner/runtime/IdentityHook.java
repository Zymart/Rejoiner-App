package com.robloxcloner.runtime;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Per-clone privacy / hardware identity isolation:
 * Pre-populates Android's Settings.Secure NameValueCache in-memory with a deterministic
 * per-clone 16-hex-character `android_id` so Roblox sees each clone as a distinct device.
 */
public final class IdentityHook {
    private static final String TAG = "RobloxClonerID";

    public static void install(Context ctx, String clonePkg, String explicitId) {
        String fakeId = (explicitId != null && explicitId.length() >= 8)
                ? explicitId
                : deriveHexId(clonePkg);
        hookSettingsSecureCache(ctx, fakeId);
    }

    private static String deriveHexId(String seed) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(("rc_id_" + seed).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Long.toHexString(seed.hashCode() & 0xFFFFFFFFL) + "9a4c7b10";
        }
    }

    @SuppressWarnings("unchecked")
    @SuppressLint("PrivateApi")
    private static void hookSettingsSecureCache(Context ctx, String fakeAndroidId) {
        try {
            // Prime cache first so Settings.Secure.sNameValueCache is allocated
            try {
                Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Throwable ignored) {
            }
            Field cacheField = Settings.Secure.class.getDeclaredField("sNameValueCache");
            cacheField.setAccessible(true);
            Object cache = cacheField.get(null);
            if (cache == null) return;

            Field valuesField = null;
            for (String fn : new String[]{"mValues", "sValues"}) {
                try {
                    valuesField = cache.getClass().getDeclaredField(fn);
                    break;
                } catch (NoSuchFieldException ignored) {
                }
            }
            if (valuesField != null) {
                valuesField.setAccessible(true);
                Object mapObj = valuesField.get(cache);
                if (mapObj instanceof Map) {
                    ((Map<Object, Object>) mapObj).put(Settings.Secure.ANDROID_ID, fakeAndroidId);
                    Log.d(TAG, "Injected per-clone ANDROID_ID (" + fakeAndroidId + ") via cache");
                }
            }
        } catch (Throwable t) {
            // Android 12+ hides NameValueCache mValues under hiddenapi on non-rooted/strict contexts
            if (Build.VERSION.SDK_INT < 30) {
                Log.w(TAG, "Identity cache hook warning: " + t.getMessage());
            }
        }
    }
}
