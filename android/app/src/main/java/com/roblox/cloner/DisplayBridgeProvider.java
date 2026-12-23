package com.roblox.cloner;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Messenger;

/**
 * Root/shell-only Binder handoff endpoint allowing RootDisplayDaemon (running as UID 0 via app_process)
 * to register its control Messenger with ReLife so Surfaces pass zero-copy over Binder.
 */
public final class DisplayBridgeProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        // Strictly allow only root (0), system (1000), adb shell (2000), or our own UID
        if (uid != 0 && uid != 1000 && uid != 2000 && uid != android.os.Process.myUid()) {
            throw new SecurityException("Unauthorized caller uid=" + uid);
        }
        if ("register".equals(method) && extras != null) {
            IBinder binder = extras.getBinder("messenger");
            if (binder != null) {
                RootDisplayClient.onDaemonRegistered(new Messenger(binder));
                Bundle ok = new Bundle();
                ok.putBoolean("ok", true);
                return ok;
            }
        }
        return null;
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
