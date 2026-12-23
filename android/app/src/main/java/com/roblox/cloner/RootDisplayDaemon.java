package com.roblox.cloner;

import android.annotation.SuppressLint;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Root-privileged headless display host launched via `app_process` (`UID 0`).
 * Creates trusted VirtualDisplays (`PUBLIC | PRESENTATION | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | TRUSTED`),
 * receives ReLife's Flutter `Surface` directly over Binder (zero-copy GPU rendering), launches each
 * headless Roblox clone strictly on its own displayId (`am start --display <id>`), and injects real
 * per-display MotionEvents directly onto that displayId via InputManager.
 */
@SuppressLint({"PrivateApi", "DiscouragedPrivateApi"})
public final class RootDisplayDaemon {
    private static final String TAG = "ReLifeRootDisplay";
    private static final String AUTHORITY = "com.roblox.cloner.display_bridge";

    static final int CMD_OPEN = 1;
    static final int CMD_TOUCH = 2;
    static final int CMD_CLOSE = 3;
    static final int CMD_SET_SURFACE = 4;
    static final int CMD_STOP_ALL = 5;

    static final int EV_READY = 10;
    static final int EV_ERROR = 11;
    static final int EV_CLOSED = 12;

    private static final int FLAG_PUBLIC = 1;
    private static final int FLAG_PRESENTATION = 1 << 1;
    private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_TRUSTED = 1 << 10;

    private static final class Entry {
        final String pkg;
        final VirtualDisplay vd;
        final int displayId;
        final int width;
        final int height;
        Surface surface;
        Messenger replyTo;
        long downTime = 0L;
        final LinkedHashMap<Integer, PointerState> pointers = new LinkedHashMap<>();

        Entry(String pkg, VirtualDisplay vd, int displayId, int width, int height, Surface surface, Messenger replyTo) {
            this.pkg = pkg;
            this.vd = vd;
            this.displayId = displayId;
            this.width = width;
            this.height = height;
            this.surface = surface;
            this.replyTo = replyTo;
        }
    }

    private static final class PointerState {
        final MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        final MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();

        PointerState(int id) {
            props.id = id;
            props.toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords.pressure = 1f;
            coords.size = 1f;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final Handler handler;
    private final Messenger messenger;

    private Object inputManager;
    private Method injectMethod;
    private Method setDisplayIdMethod;

    public static void main(String[] args) {
        try {
            System.err.println(TAG + " starting uid=" + android.os.Process.myUid() + " sdk=" + Build.VERSION.SDK_INT);
            Looper.prepareMainLooper();
            RootDisplayDaemon daemon = new RootDisplayDaemon();
            daemon.registerWithHost();
            Looper.loop();
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            System.err.println(TAG + " FATAL: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            t.printStackTrace(System.err);
            Log.e(TAG, "Daemon fatal", t);
            System.err.flush();
            System.exit(1);
        }
    }

    private RootDisplayDaemon() {
        this.handler = new Handler(Looper.getMainLooper(), this::handleMessage);
        this.messenger = new Messenger(this.handler);
        initInputInjection();
    }

    private void initInputInjection() {
        try {
            Class<?> imClass = Class.forName("android.hardware.input.InputManager");
            inputManager = imClass.getDeclaredMethod("getInstance").invoke(null);
            injectMethod = imClass.getMethod("injectInputEvent", InputEvent.class, int.class);
        } catch (Throwable t) {
            try {
                Class<?> imgClass = Class.forName("android.hardware.input.InputManagerGlobal");
                inputManager = imgClass.getDeclaredMethod("getInstance").invoke(null);
                injectMethod = imgClass.getMethod("injectInputEvent", InputEvent.class, int.class);
            } catch (Throwable t2) {
                Log.w(TAG, "InputManager unavailable: " + t2.getMessage());
            }
        }
        try {
            setDisplayIdMethod = MotionEvent.class.getMethod("setDisplayId", int.class);
        } catch (Throwable ignored) {
            try {
                setDisplayIdMethod = InputEvent.class.getMethod("setDisplayId", int.class);
            } catch (Throwable ignored2) {
            }
        }
    }

    private void registerWithHost() throws Exception {
        IBinder token = new Binder();
        Object am = getActivityManager();
        Method getProvider = null;
        for (Method m : am.getClass().getMethods()) {
            if ("getContentProviderExternal".equals(m.getName())) {
                getProvider = m;
                break;
            }
        }
        if (getProvider == null) {
            throw new IllegalStateException("getContentProviderExternal missing");
        }
        Object holder;
        Class<?>[] params = getProvider.getParameterTypes();
        if (params.length == 4) {
            holder = getProvider.invoke(am, AUTHORITY, 0, token, TAG);
        } else {
            holder = getProvider.invoke(am, AUTHORITY, 0, token);
        }
        if (holder == null) {
            throw new IllegalStateException("DisplayBridgeProvider not found");
        }
        Object provider = holder.getClass().getField("provider").get(holder);
        if (provider == null) {
            throw new IllegalStateException("DisplayBridgeProvider binder null");
        }
        Bundle extras = new Bundle();
        extras.putBinder("messenger", messenger.getBinder());

        // Support Android 9–15 IContentProvider.call signatures
        boolean called = false;
        String lastErr = "";
        for (Method m : provider.getClass().getMethods()) {
            if (!"call".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            try {
                if (pt.length == 4) {
                    m.invoke(provider, "android", "register", null, extras);
                    called = true;
                    break;
                } else if (pt.length == 5 && pt[0].getName().endsWith("AttributionSource")) {
                    // Android 12–15: UID 0 owns "android" (not "com.android.shell" which is UID 2000!)
                    String[] pkgs = new String[]{"android", "com.android.shell", null};
                    for (String pkgName : pkgs) {
                        try {
                            Object attr = buildAttributionSource(android.os.Process.myUid(), pkgName);
                            if (attr != null) {
                                m.invoke(provider, attr, AUTHORITY, "register", null, extras);
                                called = true;
                                break;
                            }
                        } catch (Throwable inner) {
                            Throwable c = inner.getCause() != null ? inner.getCause() : inner;
                            lastErr = c.getClass().getSimpleName() + "(" + pkgName + "): " + c.getMessage();
                            System.err.println(TAG + " call5-attr failed: " + lastErr);
                        }
                    }
                    if (called) break;
                } else if (pt.length == 5 && pt[0] == String.class) {
                    // Android 10: (callingPkg, authority, method, arg, extras)
                    for (String pkgName : new String[]{"android", "com.android.shell"}) {
                        try {
                            m.invoke(provider, pkgName, AUTHORITY, "register", null, extras);
                            called = true;
                            break;
                        } catch (Throwable inner) {
                            Throwable c = inner.getCause() != null ? inner.getCause() : inner;
                            lastErr = c.getClass().getSimpleName() + "(" + pkgName + "): " + c.getMessage();
                            System.err.println(TAG + " call5-str failed: " + lastErr);
                        }
                    }
                    if (called) break;
                } else if (pt.length == 6 && pt[0] == String.class) {
                    // Android 11: (callingPkg, attributionTag, authority, method, arg, extras)
                    for (String pkgName : new String[]{"android", "com.android.shell"}) {
                        try {
                            m.invoke(provider, pkgName, null, AUTHORITY, "register", null, extras);
                            called = true;
                            break;
                        } catch (Throwable inner) {
                            Throwable c = inner.getCause() != null ? inner.getCause() : inner;
                            lastErr = c.getClass().getSimpleName() + "(" + pkgName + "): " + c.getMessage();
                            System.err.println(TAG + " call6 failed: " + lastErr);
                        }
                    }
                    if (called) break;
                }
            } catch (Throwable inner) {
                Throwable c = inner.getCause() != null ? inner.getCause() : inner;
                lastErr = c.getClass().getSimpleName() + ": " + c.getMessage();
                System.err.println(TAG + " call(" + pt.length + ") failed: " + lastErr);
            }
        }
        if (!called) {
            throw new IllegalStateException("register call failed: " + lastErr);
        }
        Log.i(TAG, "Registered RootDisplayDaemon with ReLife host");
        System.err.println(TAG + " registered successfully");
    }

    private Object buildAttributionSource(int uid, String pkgName) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                Class<?> builderCls = Class.forName("android.content.AttributionSource$Builder");
                Object b = builderCls.getConstructor(int.class).newInstance(uid);
                if (pkgName != null) {
                    builderCls.getMethod("setPackageName", String.class).invoke(b, pkgName);
                }
                return builderCls.getMethod("build").invoke(b);
            }
        } catch (Throwable ignored) {
            try {
                Class<?> cls = Class.forName("android.content.AttributionSource");
                return cls.getConstructor(int.class, String.class, String.class)
                        .newInstance(uid, pkgName, null);
            } catch (Throwable ignored2) {
            }
        }
        return null;
    }

    private Object getActivityManager() throws Exception {
        Class<?> amClass = Class.forName("android.app.ActivityManager");
        try {
            return amClass.getMethod("getService").invoke(null);
        } catch (Throwable ignored) {
            Class<?> amn = Class.forName("android.app.ActivityManagerNative");
            return amn.getMethod("getDefault").invoke(null);
        }
    }

    private boolean handleMessage(Message msg) {
        Bundle b = msg.getData();
        String pkg = b.getString("pkg", "");
        switch (msg.what) {
            case CMD_OPEN:
                openDisplay(pkg, b, msg.replyTo);
                break;
            case CMD_TOUCH:
                handleTouch(pkg, b);
                break;
            case CMD_SET_SURFACE:
                updateSurface(pkg, b);
                break;
            case CMD_CLOSE:
                closeDisplay(pkg, b.getBoolean("killApp", true));
                break;
            case CMD_STOP_ALL:
                for (String k : new HashMap<>(entries).keySet()) {
                    closeDisplay(k, false);
                }
                System.exit(0);
                break;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private void openDisplay(String pkg, Bundle b, Messenger reply) {
        if (pkg.isEmpty()) return;
        Surface surface = b.getParcelable("surface");
        int width = Math.max(320, b.getInt("width", 640));
        int height = Math.max(240, b.getInt("height", 360));
        int dpi = Math.max(80, Math.min(480, b.getInt("dpi", 160)));
        String comp = b.getString("component", "");
        String uri = b.getString("uri", "");
        boolean launch = b.getBoolean("launch", true);

        if (surface == null || !surface.isValid()) {
            sendEvent(reply, EV_ERROR, pkg, -1, "Invalid output surface");
            return;
        }

        Entry existing = entries.get(pkg);
        if (existing != null && existing.vd != null) {
            try {
                existing.vd.setSurface(surface);
                if (existing.surface != null && existing.surface != surface) existing.surface.release();
                existing.surface = surface;
                existing.replyTo = reply;
                if (launch) launchOnDisplay(existing.displayId, pkg, comp, uri);
                sendEvent(reply, EV_READY, pkg, existing.displayId, "");
                return;
            } catch (Throwable ignored) {
                closeDisplay(pkg, false);
            }
        }

        VirtualDisplay vd = createTrustedVirtualDisplay("ReLife-" + pkg, width, height, dpi, surface);
        if (vd == null) {
            surface.release();
            sendEvent(reply, EV_ERROR, pkg, -1, "Could not create root VirtualDisplay");
            return;
        }
        Display disp = vd.getDisplay();
        int displayId = disp != null ? disp.getDisplayId() : -1;
        if (displayId <= 0) {
            vd.release();
            surface.release();
            sendEvent(reply, EV_ERROR, pkg, -1, "Invalid VirtualDisplay id");
            return;
        }

        Entry entry = new Entry(pkg, vd, displayId, width, height, surface, reply);
        entries.put(pkg, entry);

        if (launch) {
            String err = launchOnDisplay(displayId, pkg, comp, uri);
            if (err != null) {
                sendEvent(reply, EV_ERROR, pkg, displayId, err);
                return;
            }
        }
        sendEvent(reply, EV_READY, pkg, displayId, "");
    }

    private Object getSystemContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object at = null;
            try {
                at = atClass.getMethod("currentActivityThread").invoke(null);
            } catch (Throwable ignored) {}
            if (at == null) {
                at = atClass.getMethod("systemMain").invoke(null);
            }
            if (at != null) {
                return atClass.getMethod("getSystemContext").invoke(at);
            }
        } catch (Throwable t) {
            System.err.println(TAG + " getSystemContext failed: " + t);
        }
        return null;
    }

    private VirtualDisplay createTrustedVirtualDisplay(String name, int width, int height, int dpi, Surface surface) {
        int[] flagSets = new int[]{
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED,
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH,
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY,
                FLAG_OWN_CONTENT_ONLY | FLAG_PRESENTATION
        };
        Object sysCtx = getSystemContext();
        // Fast path: standard DisplayManager.createVirtualDisplay using root systemContext
        if (sysCtx instanceof android.content.Context) {
            try {
                DisplayManager dm = (DisplayManager) ((android.content.Context) sysCtx)
                        .getSystemService(android.content.Context.DISPLAY_SERVICE);
                if (dm != null) {
                    for (int flags : flagSets) {
                        try {
                            VirtualDisplay vd = dm.createVirtualDisplay(name, width, height, dpi, surface, flags);
                            if (vd != null) {
                                System.out.println(TAG + " created VirtualDisplay via DisplayManager flags=" + flags + " id=" + vd.getDisplay().getDisplayId());
                                return vd;
                            }
                        } catch (Throwable inner) {
                            System.err.println(TAG + " dm.createVirtualDisplay flags=" + flags + " failed: " + inner);
                        }
                    }
                }
            } catch (Throwable t) {
                System.err.println(TAG + " DisplayManager service unavailable: " + t);
            }
        }
        // Fallback path: DisplayManagerGlobal reflection (Android 9–15)
        try {
            Class<?> dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dmg = dmgClass.getMethod("getInstance").invoke(null);
            for (int flags : flagSets) {
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        Class<?> cfgBuilderCls = Class.forName("android.hardware.display.VirtualDisplayConfig$Builder");
                        Object builder = cfgBuilderCls.getConstructor(String.class, int.class, int.class, int.class)
                                .newInstance(name, width, height, dpi);
                        cfgBuilderCls.getMethod("setFlags", int.class).invoke(builder, flags);
                        cfgBuilderCls.getMethod("setSurface", Surface.class).invoke(builder, surface);
                        Object cfg = cfgBuilderCls.getMethod("build").invoke(builder);
                        for (Method m : dmgClass.getMethods()) {
                            if (!"createVirtualDisplay".equals(m.getName())) continue;
                            Class<?>[] pt = m.getParameterTypes();
                            if (pt.length == 5 && pt[1].getName().endsWith("VirtualDisplayConfig")) {
                                Object vd = m.invoke(dmg, sysCtx, cfg, null, null, null);
                                if (vd instanceof VirtualDisplay) return (VirtualDisplay) vd;
                            } else if (pt.length == 4 && pt[1].getName().endsWith("VirtualDisplayConfig")) {
                                Object vd = m.invoke(dmg, sysCtx, cfg, null, null);
                                if (vd instanceof VirtualDisplay) return (VirtualDisplay) vd;
                            }
                        }
                    }
                    for (Method m : dmgClass.getMethods()) {
                        if (!"createVirtualDisplay".equals(m.getName())) continue;
                        Class<?>[] pt = m.getParameterTypes();
                        if (pt.length == 7 && pt[1] == String.class) {
                            Object vd = m.invoke(dmg, sysCtx, name, width, height, dpi, surface, flags);
                            if (vd instanceof VirtualDisplay) return (VirtualDisplay) vd;
                        }
                    }
                } catch (Throwable inner) {
                    System.err.println(TAG + " dmg.createVirtualDisplay flags=" + flags + " failed: " + inner);
                }
            }
        } catch (Throwable t) {
            System.err.println(TAG + " DisplayManagerGlobal failed: " + t);
        }
        return null;
    }

    private String launchOnDisplay(int displayId, String pkg, String comp, String uri) {
        try {
            String safePkg = pkg.replace("'", "");
            String safeComp = comp.replace("'", "");
            String safeUri = uri.replace("'", "");
            String cmd;
            if (!safeUri.isEmpty()) {
                String target = safeComp.isEmpty() ? (safePkg + "/com.roblox.client.ActivityProtocolLaunch") : safeComp;
                cmd = "am start --display " + displayId + " -n '" + target + "' -a android.intent.action.VIEW -d '" + safeUri + "' -f 0x10000000 2>&1";
            } else if (!safeComp.isEmpty()) {
                cmd = "am start --display " + displayId + " -n '" + safeComp + "' -f 0x10000000 2>&1";
            } else {
                cmd = "am start --display " + displayId + " -p '" + safePkg + "' -a android.intent.action.MAIN -f 0x10000000 2>&1";
            }
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            java.io.InputStream is = p.getInputStream();
            byte[] buf = new byte[1024];
            int r;
            while ((r = is.read(buf)) != -1) {
                baos.write(buf, 0, r);
            }
            p.waitFor();
            String out = baos.toString("UTF-8").trim();
            if (out.contains("Error:") || out.contains("Exception") || out.contains("unable to resolve")) {
                return out.length() > 100 ? out.substring(0, 100) : out;
            }
            return null;
        } catch (Throwable t) {
            return t.getMessage();
        }
    }

    @SuppressWarnings("deprecation")
    private void updateSurface(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        Surface s = b.getParcelable("surface");
        if (e == null || s == null || !s.isValid()) return;
        try {
            e.vd.setSurface(s);
            if (e.surface != null && e.surface != s) e.surface.release();
            e.surface = s;
        } catch (Throwable ignored) {
        }
    }

    private void handleTouch(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        if (e == null) return;
        String action = b.getString("action", "");
        int pointer = b.getInt("pointer", -1);
        float nx = b.getFloat("x", Float.NaN);
        float ny = b.getFloat("y", Float.NaN);
        if (pointer < 0 || !Float.isFinite(nx) || !Float.isFinite(ny)) return;
        float px = Math.max(0f, Math.min(e.width - 1f, nx * e.width));
        float py = Math.max(0f, Math.min(e.height - 1f, ny * e.height));

        if ("cancel".equals(action)) {
            if (!e.pointers.isEmpty()) {
                injectMotion(e, MotionEvent.ACTION_CANCEL, null);
                e.pointers.clear();
            }
            return;
        }

        PointerState ps = e.pointers.get(pointer);
        int evAction;
        if ("down".equals(action)) {
            if (ps != null || e.pointers.size() >= 10) return;
            if (e.pointers.isEmpty()) e.downTime = SystemClock.uptimeMillis();
            int used = 0;
            for (PointerState p : e.pointers.values()) used |= 1 << p.props.id;
            ps = new PointerState(Integer.numberOfTrailingZeros(~used));
            e.pointers.put(pointer, ps);
            evAction = e.pointers.size() == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN;
        } else if (ps == null) {
            return;
        } else if ("move".equals(action)) {
            evAction = MotionEvent.ACTION_MOVE;
        } else if ("up".equals(action)) {
            evAction = e.pointers.size() == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP;
            ps.coords.pressure = 0f;
        } else {
            return;
        }
        ps.coords.x = px;
        ps.coords.y = py;
        injectMotion(e, evAction, ps);
        if ("up".equals(action)) e.pointers.remove(pointer);
    }

    private void injectMotion(Entry e, int action, PointerState changed) {
        if (inputManager == null || injectMethod == null) return;
        int count = e.pointers.size();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        int i = 0;
        for (PointerState p : e.pointers.values()) {
            if (changed == p && (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
                action |= i << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            }
            props[i] = p.props;
            coords[i++] = p.coords;
        }
        MotionEvent ev = MotionEvent.obtain(
                e.downTime, SystemClock.uptimeMillis(), action,
                count, props, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
        );
        try {
            if (setDisplayIdMethod != null) {
                setDisplayIdMethod.invoke(ev, e.displayId);
            }
            injectMethod.invoke(inputManager, ev, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */);
        } catch (Throwable t) {
            Log.w(TAG, "injectInputEvent failed: " + t.getMessage());
        } finally {
            ev.recycle();
        }
    }

    private void closeDisplay(String pkg, boolean killApp) {
        Entry e = entries.remove(pkg);
        if (e != null) {
            try { e.vd.release(); } catch (Throwable ignored) {}
            try { if (e.surface != null) e.surface.release(); } catch (Throwable ignored) {}
            sendEvent(e.replyTo, EV_CLOSED, pkg, e.displayId, "");
        }
        if (killApp) {
            try {
                Runtime.getRuntime().exec(new String[]{"sh", "-c", "am force-stop '" + pkg.replace("'", "") + "' >/dev/null 2>&1"});
            } catch (Throwable ignored) {}
        }
    }

    private void sendEvent(Messenger target, int what, String pkg, int displayId, String message) {
        if (target == null) return;
        Message m = Message.obtain(null, what);
        Bundle b = m.getData();
        b.putString("pkg", pkg);
        b.putInt("displayId", displayId);
        b.putString("message", message == null ? "" : message);
        try {
            target.send(m);
        } catch (RemoteException ignored) {
        }
    }
}
