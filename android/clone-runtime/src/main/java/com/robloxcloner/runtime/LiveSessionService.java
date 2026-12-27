package com.robloxcloner.runtime;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.Application;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.Display;
import android.view.Surface;

import java.util.LinkedHashSet;
import java.util.Locale;

/** Owns one private, non-mirroring display in the same UID as the displayed game. */
public final class LiveSessionService extends Service implements Application.ActivityLifecycleCallbacks {
    private static final String HOST = "com.roblox.cloner";
    private static final String HOST_SHA256 =
            "3be9f30a8efd6fde29e80ba6d3e1897bd454aa22601501d5016af65c42a4da36";
    private static final int START = 1, TOUCH = 2, END = 3;
    private static final int READY = 10, ERROR = 11, CLOSED = 13, RESTORED = 14, NEED_ROOT_LAUNCH = 15;

    // Both IPC and Activity callbacks use the main looper. No shell input or screen capture.
    private final Handler handler = new Handler(Looper.getMainLooper(), this::handle);
    private final Messenger endpoint = new Messenger(handler);
    private final LinkedHashSet<Activity> started = new LinkedHashSet<>();
    private final LiveTouches touches = new LiveTouches();
    private VirtualDisplay display;
    private Surface output;
    private Messenger host;
    private int hostUid = -1;
    private boolean bound;
    private boolean ready;
    private boolean restoring;
    private Activity target;

    private final Runnable startupTimeout = () -> {
        if (display != null && !ready) fail("The game did not open on its private display.");
    };
    private final Runnable closedTimeout = () -> {
        if (ready && target == null) {
            send(CLOSED, "Game window closed.");
            releaseSession();
        }
    };
    private final Runnable finishRestore = () -> {
        if (!restoring) return;
        send(RESTORED, "");
        releaseSession();
    };
    // Android may move an already-resumed task to another display without restarting it.
    private final Runnable checkMovedTask = new Runnable() {
        @Override public void run() {
            if (display == null || ready || restoring) return;
            Activity activity = FloatingWindowController.resumedActivity();
            if (onDisplay(activity)) onActivityStarted(activity);
            else handler.postDelayed(this, 250);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        getApplication().registerActivityLifecycleCallbacks(this);
    }

    @Override public IBinder onBind(Intent intent) {
        bound = true;
        return endpoint.getBinder();
    }

    @Override public boolean onUnbind(Intent intent) {
        bound = false;
        releaseSession();
        return false;
    }

    @Override public void onDestroy() {
        bound = false;
        getApplication().unregisterActivityLifecycleCallbacks(this);
        releaseSession();
        super.onDestroy();
    }

    private boolean trustedHost(int uid) {
        if (Build.VERSION.SDK_INT < 28 || uid < 0) return false;
        try {
            PackageManager pm = getPackageManager();
            if (pm.getPackageUid(HOST, 0) != uid) return false;
            byte[] expected = new byte[32];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = (byte) Integer.parseInt(HOST_SHA256.substring(i * 2, i * 2 + 2), 16);
            }
            return pm.hasSigningCertificate(HOST, expected, PackageManager.CERT_INPUT_SHA256);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean handle(Message msg) {
        if (!bound || msg.replyTo == null) return true;
        if (msg.what == START) {
            if (!trustedHost(msg.sendingUid)) return true;
            host = msg.replyTo;
            hostUid = msg.sendingUid;
            try {
                start(msg.getData());
            } catch (RuntimeException e) {
                fail("Android could not start this live session.");
            }
        } else if (host != null && msg.sendingUid == hostUid && host.equals(msg.replyTo)) {
            // The verified binding and UID are both required for every subsequent event.
            if (msg.what == END) {
                if (msg.getData().getBoolean("restore", false)) restoreOnPhone();
                else releaseSession();
            } else if (msg.what == TOUCH && ready && onDisplay(target)) {
                touches.dispatch(target, msg.getData());
            }
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private void start(Bundle data) {
        handler.removeCallbacks(finishRestore);
        restoring = false;
        Surface next = data.getParcelable("surface");
        if (next == null || !next.isValid()) {
            if (next != null) next.release();
            fail("Live view has no output surface.");
            return;
        }
        Surface previous = output;
        output = next;
        boolean first = display == null;
        try {
            if (first) {
                int width = data.getInt("width"), height = data.getInt("height"), dpi = data.getInt("dpi");
                if (width < height || width > 1920 || height < 240 || dpi < 80 || dpi > 480) {
                    fail("Invalid live display size.");
                    return;
                }
                display = getSystemService(DisplayManager.class).createVirtualDisplay(
                        "ReLife-" + getPackageName(), width, height, dpi, output,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                                | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
                if (display == null) {
                    fail("Private displays are unavailable on this device.");
                    return;
                }
            } else {
                display.setSurface(output);
            }
        } finally {
            if (previous != null && previous != output) previous.release();
        }
        if (!first && !data.getBoolean("launch", true)) {
            if (ready && onDisplay(target)) send(READY, "");
            return;
        }
        ready = false;
        handler.removeCallbacks(startupTimeout);
        handler.removeCallbacks(closedTimeout);
        handler.postDelayed(startupTimeout, 20_000);
        String uri = data.getBoolean("launch", true) ? data.getString("uri", "") : "";
        Intent launch = gameIntent(uri);
        if (launch == null) {
            fail("No game activity can handle this launch.");
            return;
        }
        if (first) {
            // Note: on rooted cloud phones (Seaphone/Redfinger/UGPhone) `FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS`
            // may be omitted from XML even when `am start --display <id>` works cleanly!
        }
        int displayId = display.getDisplay().getDisplayId();
        boolean launchedDirect = false;
        try {
            launchedDirect = launchOn(launch, displayId);
        } catch (RuntimeException ignored) {
            launchedDirect = false;
        }
        if (!launchedDirect) {
            // Ask ReLife host (which holds root su) to run `am start --display <displayId>` directly
            // so the clone opens strictly inside its private VirtualDisplay — NEVER on the main phone screen!
            requestRootLaunch(displayId, launch, uri);
        }
        handler.removeCallbacks(checkMovedTask);
        if (onDisplay(target)) select(target);
        else handler.post(checkMovedTask);
    }

    private void requestRootLaunch(int displayId, Intent launch, String uri) {
        if (host == null) {
            fail("Display launch blocked by Android.");
            return;
        }
        Message event = Message.obtain(null, NEED_ROOT_LAUNCH);
        Bundle b = event.getData();
        b.putInt("displayId", displayId);
        b.putString("component", launch.getComponent() != null ? launch.getComponent().flattenToShortString() : "");
        b.putString("uri", uri == null ? "" : uri);
        try {
            host.send(event);
        } catch (RemoteException e) {
            releaseSession();
        }
    }

    private boolean launchOn(Intent launch, int id) {
        if (Build.VERSION.SDK_INT >= 29 && !getSystemService(ActivityManager.class)
                .isActivityStartAllowedOnDisplay(this, id, launch)) {
            return false;
        }
        // NEW_TASK reuses the game's task when Android allows it. Exclude secondary-display
        // launches from Android Recent Apps so clones run completely inside ReLife.
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK;
        if (id != Display.DEFAULT_DISPLAY) {
            flags |= Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
        }
        launch.addFlags(flags);
        startActivity(launch, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle());
        return true;
    }

    private void restoreOnPhone() {
        if (restoring) return;
        restoring = true;
        ready = false;
        touches.cancel(target);
        handler.removeCallbacks(startupTimeout);
        handler.removeCallbacks(closedTimeout);
        try {
            Intent launcher = display == null ? null : gameIntent("");
            if (launcher != null && launchOn(launcher, Display.DEFAULT_DISPLAY)) {
                // Leave the old display attached while Android transfers the task.
                handler.postDelayed(finishRestore, 1200);
                return;
            }
        } catch (RuntimeException ignored) {
            // Rejoiner will detect a missing game and launch it via the floating path.
        }
        finishRestore.run();
    }

    private Intent gameIntent(String link) {
        String pkg = getPackageName();
        PackageManager pm = getPackageManager();
        Intent intent;
        if (link.isEmpty()) {
            intent = pm.getLaunchIntentForPackage(pkg);
        } else {
            Uri uri = Uri.parse(link);
            String scheme = uri.getScheme();
            String domain = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean webLink = ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && ("roblox.com".equals(domain) || domain.endsWith(".roblox.com"));
            if (!"roblox".equalsIgnoreCase(scheme) && !"robloxmobile".equalsIgnoreCase(scheme) && !webLink) return null;
            intent = new Intent(Intent.ACTION_VIEW, uri).setPackage(pkg);
            android.content.ComponentName protocol = new android.content.ComponentName(pkg, "com.roblox.client.ActivityProtocolLaunch");
            try {
                pm.getActivityInfo(protocol, 0);
                intent.setComponent(protocol);
            } catch (PackageManager.NameNotFoundException ignored) {
                // A differently named protocol handler may still match within this clone.
            }
        }
        if (intent == null) return null;
        android.content.ComponentName activity = intent.resolveActivity(pm);
        if (activity == null || !pkg.equals(activity.getPackageName())) return null;
        return intent.setComponent(activity);
    }

    private boolean onDisplay(Activity activity) {
        return activity != null && !activity.isDestroyed() && !activity.isFinishing()
                && display != null && display.getDisplay().isValid()
                && activity.getWindowManager().getDefaultDisplay().getDisplayId() == display.getDisplay().getDisplayId();
    }

    private void select(Activity activity) {
        if (target != activity) {
            touches.cancel(target);
            target = activity;
        }
        if (activity == null) {
            if (ready) handler.postDelayed(closedTimeout, 3500);
            return;
        }
        handler.removeCallbacks(closedTimeout);
        handler.removeCallbacks(startupTimeout);
        if (!ready) {
            ready = true;
            send(READY, "");
        }
    }

    @Override public void onActivityStarted(Activity activity) {
        if (restoring) {
            if (activity.getWindowManager().getDefaultDisplay().getDisplayId() == Display.DEFAULT_DISPLAY) {
                handler.post(finishRestore);
            }
            return;
        }
        if (onDisplay(activity)) {
            started.add(activity);
            select(activity);
        }
    }

    @Override public void onActivityResumed(Activity activity) {
        onActivityStarted(activity);
    }

    @Override public void onActivityStopped(Activity activity) {
        started.remove(activity);
        if (!restoring && activity == target) {
            Activity previous = null;
            for (Activity candidate : started) if (onDisplay(candidate)) previous = candidate;
            select(previous);
        }
    }

    @Override public void onActivityDestroyed(Activity activity) { onActivityStopped(activity); }
    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

    private void send(int what, String detail) {
        if (host == null) return;
        Message event = Message.obtain(null, what);
        event.getData().putString("message", detail);
        try {
            host.send(event);
        } catch (RemoteException e) {
            releaseSession();
        }
    }

    private void fail(String detail) {
        send(ERROR, detail);
        releaseSession();
    }

    private void releaseSession() {
        handler.removeCallbacks(startupTimeout);
        handler.removeCallbacks(closedTimeout);
        handler.removeCallbacks(checkMovedTask);
        handler.removeCallbacks(finishRestore);
        restoring = false;
        touches.cancel(target);
        started.clear();
        target = null;
        ready = false;
        host = null;
        hostUid = -1;
        if (display != null) display.release();
        display = null;
        if (output != null) output.release();
        output = null;
    }
}
