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
    static final int CMD_RESIZE = 6;
    static final int CMD_TEXT = 7;
    static final int CMD_KEY = 8;
    static final int CMD_SNAPSHOT = 9;
    static final int CMD_PAUSE_SURFACE = 10;
    static final int CMD_RESUME_SURFACE = 11;

    static final int EV_READY = 10;
    static final int EV_ERROR = 11;
    static final int EV_CLOSED = 12;
    static final int EV_RESIZED = 13;
    static final int EV_SNAPSHOT = 14;

    private static final int FLAG_PUBLIC = 1;
    private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;

    private static final class Entry {
        final String pkg;
        final VirtualDisplay vd;
        final int displayId;
        int width;
        int height;
        int touchW;
        int touchH;
        int rotStreak = 0;
        long manualResizeUntilMs = 0L;
        boolean surfacePaused = false;
        boolean capturing = false;
        Surface surface;
        Messenger replyTo;
        long downTime = 0L;
        long lastEventTime = 0L;
        Runnable pendingUpRunnable = null;
        final LinkedHashMap<Integer, PointerState> pointers = new LinkedHashMap<>();

        Entry(String pkg, VirtualDisplay vd, int displayId, int width, int height, Surface surface, Messenger replyTo) {
            this.pkg = pkg;
            this.vd = vd;
            this.displayId = displayId;
            this.width = width;
            this.height = height;
            this.touchW = width;
            this.touchH = height;
            this.surface = surface;
            this.replyTo = replyTo;
        }
    }

    private static final class PointerState {
        final MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        final MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        float lastX = Float.NaN;
        float lastY = Float.NaN;
        int moveCount = 0;

        PointerState(int id) {
            props.id = id;
            props.toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords.pressure = 1f;
            coords.size = 0.04f;
            coords.touchMajor = 8f;
            coords.touchMinor = 8f;
            coords.toolMajor = 8f;
            coords.toolMinor = 8f;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final Handler handler;
    private final Messenger messenger;

    private Object inputManager;
    private Method injectMethod;
    private Method setDisplayIdMethod;
    private Object windowManager;
    private Method setFocusedDisplayMethod;

    public static void main(String[] args) {
        try {
            // Drop from UID 0 (owns no Android package -> DisplayManagerService rejects createVirtualDisplay)
            // to UID 1000 (SYSTEM_UID: owns "android" + has ADD_TRUSTED_DISPLAY & INJECT_EVENTS on Android 9-15).
            if (android.os.Process.myUid() == 0) {
                try (java.io.FileOutputStream oom = new java.io.FileOutputStream("/proc/self/oom_score_adj")) {
                    oom.write("-900\n".getBytes());
                } catch (Throwable ignored) {}
                try {
                    android.system.Os.setgid(1000);
                    android.system.Os.setuid(1000);
                } catch (Throwable t) {
                    try {
                        android.system.Os.setgid(2000);
                        android.system.Os.setuid(2000);
                    } catch (Throwable ignored) {}
                }
            }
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
        this.handler.postDelayed(this::checkRotations, 700L);
    }

    private void checkRotations() {
        try {
            long nowMs = SystemClock.uptimeMillis();
            for (Entry e : entries.values()) {
                if (e.vd == null) continue;
                // Skip Eco / Ultra-AFK displays (320x180 or 180x320).
                if ((long) e.width * e.height <= 90000L) {
                    e.rotStreak = 0;
                    continue;
                }
                if (nowMs < e.manualResizeUntilMs) {
                    e.rotStreak = 0;
                    continue;
                }
                Display d = e.vd.getDisplay();
                if (d == null) continue;
                refreshCachedTouchSize(e, d);
                int rot = d.getRotation();
                boolean rotatedSideways = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270);
                if (!rotatedSideways) {
                    e.rotStreak = 0;
                    continue;
                }
                e.rotStreak++;
                // Require 2 consecutive ticks (~1.4s) so splash transitions never flicker.
                if (e.rotStreak < 2) continue;
                e.rotStreak = 0;
                e.manualResizeUntilMs = nowMs + 2500L;
                if (e.width < e.height) {
                    // Portrait display rotated sideways -> Roblox entered a Landscape 3D game!
                    System.err.println(TAG + " auto-switching to Landscape for " + e.pkg);
                    sendResized(e.replyTo, e.pkg, e.displayId, 854, 480, 160);
                } else {
                    // Landscape display rotated sideways -> Roblox returned to Portrait Home / Login / 2FA!
                    System.err.println(TAG + " auto-switching back to Portrait for " + e.pkg);
                    sendResized(e.replyTo, e.pkg, e.displayId, 1080, 1920, 320);
                }
            }
        } catch (Throwable ignored) {
        }
        this.handler.postDelayed(this::checkRotations, 700L);
    }

    private void initInputInjection() {
        // Path 1: Direct IInputManager binder via ServiceManager (works across Android 9-15 with UID 1000/2000!)
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) smClass.getMethod("getService", String.class).invoke(null, "input");
            if (binder != null) {
                Class<?> stubClass = Class.forName("android.hardware.input.IInputManager$Stub");
                Object iim = stubClass.getMethod("asInterface", IBinder.class).invoke(null, binder);
                if (iim != null) {
                    inputManager = iim;
                    injectMethod = iim.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
                    System.err.println(TAG + " Input injection ready via IInputManager");
                }
            }
        } catch (Throwable t) {
            System.err.println(TAG + " IInputManager lookup failed: " + t);
        }
        // Path 2: InputManagerGlobal (Android 14+)
        if (inputManager == null || injectMethod == null) {
            try {
                Class<?> imgClass = Class.forName("android.hardware.input.InputManagerGlobal");
                inputManager = imgClass.getDeclaredMethod("getInstance").invoke(null);
                injectMethod = imgClass.getMethod("injectInputEvent", InputEvent.class, int.class);
                System.err.println(TAG + " Input injection ready via InputManagerGlobal");
            } catch (Throwable t2) {
                System.err.println(TAG + " InputManagerGlobal failed: " + t2);
            }
        }
        // Path 3: Legacy InputManager.getInstance()
        if (inputManager == null || injectMethod == null) {
            try {
                Class<?> imClass = Class.forName("android.hardware.input.InputManager");
                inputManager = imClass.getDeclaredMethod("getInstance").invoke(null);
                injectMethod = imClass.getMethod("injectInputEvent", InputEvent.class, int.class);
                System.err.println(TAG + " Input injection ready via InputManager");
            } catch (Throwable t3) {
                System.err.println(TAG + " InputManager failed: " + t3);
            }
        }
        try {
            setDisplayIdMethod = InputEvent.class.getMethod("setDisplayId", int.class);
        } catch (Throwable ignored) {
            try {
                setDisplayIdMethod = MotionEvent.class.getMethod("setDisplayId", int.class);
            } catch (Throwable ignored2) {
            }
        }
        // Optional: cache IWindowManager.setFocusedDisplay(int) so typing/clicking immediately focuses the VirtualDisplay.
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder wmBinder = (IBinder) smClass.getMethod("getService", String.class).invoke(null, "window");
            if (wmBinder != null) {
                Class<?> wmStub = Class.forName("android.view.IWindowManager$Stub");
                Object wm = wmStub.getMethod("asInterface", IBinder.class).invoke(null, wmBinder);
                if (wm != null) {
                    windowManager = wm;
                    for (Method m : wm.getClass().getMethods()) {
                        if (("setFocusedDisplay".equals(m.getName()) || "moveDisplayToTop".equals(m.getName()))
                                && m.getParameterTypes().length == 1
                                && m.getParameterTypes()[0] == int.class) {
                            setFocusedDisplayMethod = m;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void focusDisplay(int displayId) {
        if (windowManager == null || setFocusedDisplayMethod == null || displayId <= 0) return;
        try {
            setFocusedDisplayMethod.invoke(windowManager, displayId);
        } catch (Throwable ignored) {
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
            case CMD_RESIZE:
                resizeDisplay(pkg, b);
                break;
            case CMD_TEXT:
                handleText(pkg, b);
                break;
            case CMD_KEY:
                handleKey(pkg, b);
                break;
            case CMD_SNAPSHOT:
                handleSnapshot(pkg, b, msg.replyTo);
                break;
            case CMD_PAUSE_SURFACE:
                setSurfacePaused(pkg, true);
                break;
            case CMD_RESUME_SURFACE:
                setSurfacePaused(pkg, false);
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
        int width = Math.max(160, b.getInt("width", 640));
        int height = Math.max(160, b.getInt("height", 360));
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
                sendEvent(reply, EV_READY, pkg, existing.displayId, "");
                return;
            } catch (Throwable ignored) {
                closeDisplay(pkg, false);
            }
        }

        VirtualDisplay vd = createTrustedVirtualDisplay("ReLife-" + pkg, width, height, dpi, surface);
        if (vd == null) {
            surface.release();
            String errDetail = (lastVdError != null && !lastVdError.isEmpty())
                    ? ("VD failed: " + lastVdError)
                    : "Could not create root VirtualDisplay";
            sendEvent(reply, EV_ERROR, pkg, -1, errDetail);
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
        refreshCachedTouchSize(entry, disp);
        entries.put(pkg, entry);
        // Host (ReLife) launches the clone on displayId via UID 0 `am start --display <id>` upon EV_READY.
        sendEvent(reply, EV_READY, pkg, displayId, "");
    }

    private String lastVdError = "";

    private class FakeContext extends android.content.ContextWrapper {
        final String pkgName;

        FakeContext(String pkgName) {
            super(null);
            this.pkgName = pkgName;
        }

        @Override
        public String getPackageName() {
            return pkgName;
        }

        // Hidden AOSP Context method — do NOT annotate @Override
        public String getOpPackageName() {
            return pkgName;
        }

        @Override
        public android.content.Context getApplicationContext() {
            return this;
        }

        @Override
        public String getAttributionTag() {
            return null;
        }
    }

    @android.annotation.TargetApi(31)
    private final class FakeContextApi31 extends FakeContext {
        FakeContextApi31(String pkgName) {
            super(pkgName);
        }

        @Override
        public android.content.AttributionSource getAttributionSource() {
            Object attr = buildAttributionSource(android.os.Process.myUid(), pkgName);
            return (attr instanceof android.content.AttributionSource)
                    ? (android.content.AttributionSource) attr
                    : null;
        }
    }

    private FakeContext makeFakeContext(String pkgName) {
        return Build.VERSION.SDK_INT >= 31 ? new FakeContextApi31(pkgName) : new FakeContext(pkgName);
    }

    private VirtualDisplay createTrustedVirtualDisplay(String name, int width, int height, int dpi, Surface surface) {
        lastVdError = "";
        // Do NOT set FLAG_PRESENTATION — presentation displays block touch & IME focus on Android 10-14!
        int[] flagSets = new int[]{
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY
        };

        int myUid = android.os.Process.myUid();
        String primaryPkg = (myUid == 2000) ? "com.android.shell" : "android";
        String secondaryPkg = (myUid == 2000) ? "android" : "com.android.shell";

        // Path 1: DisplayManager(FakeContext) -> createVirtualDisplay (UID 1000="android" or UID 2000="com.android.shell")
        try {
            java.lang.reflect.Constructor<DisplayManager> ctor = DisplayManager.class.getDeclaredConstructor(android.content.Context.class);
            ctor.setAccessible(true);
            for (String pName : new String[]{primaryPkg, secondaryPkg}) {
                DisplayManager dm = ctor.newInstance(makeFakeContext(pName));
                for (int flags : flagSets) {
                    try {
                        VirtualDisplay vd = dm.createVirtualDisplay(name, width, height, dpi, surface, flags);
                        if (vd != null) {
                            System.err.println(TAG + " created VD via DisplayManager(" + pName + ") flags=" + flags + " id=" + vd.getDisplay().getDisplayId());
                            return vd;
                        }
                    } catch (Throwable inner) {
                        Throwable c = inner.getCause() != null ? inner.getCause() : inner;
                        lastVdError = "dm(" + pName + "," + flags + "): " + c.getClass().getSimpleName() + ": " + c.getMessage();
                        System.err.println(TAG + " " + lastVdError);
                    }
                }
            }
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            lastVdError = "dmCtor: " + c.getClass().getSimpleName() + ": " + c.getMessage();
            System.err.println(TAG + " " + lastVdError);
        }

        // Path 2: DisplayManagerGlobal reflection with exact parameter matching (Android 9–15)
        try {
            Class<?> dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dmg = dmgClass.getMethod("getInstance").invoke(null);
            FakeContext[] contexts = new FakeContext[]{makeFakeContext(primaryPkg), makeFakeContext(secondaryPkg)};
            for (FakeContext ctx : contexts) {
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
                                // (Context, MediaProjection, VirtualDisplayConfig, Callback, Executor, [Context?])
                                int cfgIdx = -1;
                                for (int i = 0; i < pt.length; i++) {
                                    if (pt[i].getName().endsWith("VirtualDisplayConfig")) {
                                        cfgIdx = i;
                                        break;
                                    }
                                }
                                if (cfgIdx >= 0) {
                                    Object[] args = new Object[pt.length];
                                    args[0] = ctx;
                                    args[cfgIdx] = cfg;
                                    Object vd = m.invoke(dmg, args);
                                    if (vd instanceof VirtualDisplay) {
                                        System.err.println(TAG + " created VD via DMG(cfg) id=" + ((VirtualDisplay) vd).getDisplay().getDisplayId());
                                        return (VirtualDisplay) vd;
                                    }
                                }
                            }
                        }
                        // Legacy Android 9–10 overloads: (Context, MediaProjection, String, int, int, int, Surface, int, ...)
                        for (Method m : dmgClass.getMethods()) {
                            if (!"createVirtualDisplay".equals(m.getName())) continue;
                            Class<?>[] pt = m.getParameterTypes();
                            if (pt.length >= 8 && pt[2] == String.class && pt[3] == int.class && pt[6] == Surface.class) {
                                Object[] args = new Object[pt.length];
                                args[0] = ctx;
                                args[1] = null;
                                args[2] = name;
                                args[3] = width;
                                args[4] = height;
                                args[5] = dpi;
                                args[6] = surface;
                                args[7] = flags;
                                Object vd = m.invoke(dmg, args);
                                if (vd instanceof VirtualDisplay) {
                                    System.err.println(TAG + " created VD via DMG(legacy) id=" + ((VirtualDisplay) vd).getDisplay().getDisplayId());
                                    return (VirtualDisplay) vd;
                                }
                            }
                        }
                    } catch (Throwable inner) {
                        Throwable c = inner.getCause() != null ? inner.getCause() : inner;
                        lastVdError = "dmg(" + ctx.pkgName + "," + flags + "): " + c.getClass().getSimpleName() + ": " + c.getMessage();
                        System.err.println(TAG + " " + lastVdError);
                    }
                }
            }
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            lastVdError = "dmgInit: " + c.getClass().getSimpleName() + ": " + c.getMessage();
            System.err.println(TAG + " " + lastVdError);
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

    private void setSurfacePaused(String pkg, boolean paused) {
        Entry e = entries.get(pkg);
        if (e == null || e.vd == null) return;
        e.surfacePaused = paused;
        if (e.capturing) return;
        try {
            if (paused) {
                e.vd.setSurface(null);
            } else if (e.surface != null && e.surface.isValid()) {
                e.vd.setSurface(e.surface);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void resizeDisplay(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        if (e == null || e.vd == null) return;
        int w = Math.max(160, b.getInt("width", e.width));
        int h = Math.max(160, b.getInt("height", e.height));
        int dpi = Math.max(80, Math.min(480, b.getInt("dpi", 160)));
        boolean manual = b.getBoolean("manual", false);
        Surface newSurface = b.getParcelable("surface");
        try {
            // Detach -> resize -> re-attach fresh Surface so BufferQueue matches new (w, h) with ZERO stretching!
            e.vd.setSurface(null);
            e.vd.resize(w, h, dpi);
            e.width = w;
            e.height = h;
            e.touchW = w;
            e.touchH = h;
            e.rotStreak = 0;
            refreshCachedTouchSize(e, e.vd.getDisplay());
            if (manual) {
                e.manualResizeUntilMs = SystemClock.uptimeMillis() + 8000L;
            }
            if (newSurface != null && newSurface.isValid()) {
                if (e.surface != null && e.surface != newSurface) {
                    try { e.surface.release(); } catch (Throwable ignored) {}
                }
                e.surface = newSurface;
            }
            if (!e.surfacePaused && e.surface != null && e.surface.isValid()) {
                e.vd.setSurface(e.surface);
            }
            System.err.println(TAG + " resized+reattached " + pkg + " -> " + w + "x" + h + "@" + dpi + " paused=" + e.surfacePaused);
        } catch (Throwable t) {
            System.err.println(TAG + " resize failed: " + t);
        }
    }

    private void refreshCachedTouchSize(Entry e, Display d) {
        if (e == null) return;
        int w = e.width;
        int h = e.height;
        if (d != null) {
            try {
                android.graphics.Point sz = new android.graphics.Point();
                d.getRealSize(sz);
                if (sz.x > 0 && sz.y > 0) {
                    w = sz.x;
                    h = sz.y;
                }
            } catch (Throwable ignored) {
            }
        }
        e.touchW = w;
        e.touchH = h;
    }

    private void flushPendingUp(Entry e) {
        if (e != null && e.pendingUpRunnable != null) {
            Runnable r = e.pendingUpRunnable;
            e.pendingUpRunnable = null;
            handler.removeCallbacks(r);
            r.run();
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
        // Pure in-memory math using cached live Display size (zero blocking Binder IPC per touch!).
        int touchW = e.touchW > 0 ? e.touchW : e.width;
        int touchH = e.touchH > 0 ? e.touchH : e.height;
        float px = Math.max(0f, Math.min(touchW - 1f, nx * touchW));
        float py = Math.max(0f, Math.min(touchH - 1f, ny * touchH));

        if ("cancel".equals(action)) {
            flushPendingUp(e);
            if (!e.pointers.isEmpty()) {
                injectMotion(e, MotionEvent.ACTION_CANCEL, null);
                e.pointers.clear();
            }
            return;
        }

        if ("down".equals(action)) {
            // If a prior quick-tap UP is waiting for its 32ms hold window, complete it immediately before the new tap!
            flushPendingUp(e);
            PointerState ps = e.pointers.get(pointer);
            long nowMs = SystemClock.uptimeMillis();
            // Clear stale stuck pointers (e.g. dropped ACTION_UP during rotation/lag) so clicks never freeze.
            if (!e.pointers.isEmpty() && (nowMs - e.lastEventTime) > 4000L) {
                e.pointers.clear();
                ps = null;
            }
            if (ps != null || e.pointers.size() >= 10) return;
            if (e.pointers.isEmpty()) {
                e.downTime = nowMs;
                e.lastEventTime = e.downTime - 1;
            }
            int used = 0;
            for (PointerState p : e.pointers.values()) used |= 1 << p.props.id;
            ps = new PointerState(Integer.numberOfTrailingZeros(~used));
            ps.lastX = px;
            ps.lastY = py;
            ps.coords.x = px;
            ps.coords.y = py;
            e.pointers.put(pointer, ps);
            int evAction = e.pointers.size() == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN;
            injectMotion(e, evAction, ps);
            return;
        }

        PointerState ps = e.pointers.get(pointer);
        if (ps == null) return;

        if ("move".equals(action)) {
            ps.moveCount++;
            ps.lastX = px;
            ps.lastY = py;
            ps.coords.x = px;
            ps.coords.y = py;
            injectMotion(e, MotionEvent.ACTION_MOVE, ps);
        } else if ("up".equals(action)) {
            // Only synthesize a final flick ACTION_MOVE for genuine large swipes (>30px), NEVER on normal finger taps!
            float dx = Float.isNaN(ps.lastX) ? 0f : (px - ps.lastX);
            float dy = Float.isNaN(ps.lastY) ? 0f : (py - ps.lastY);
            if ((dx * dx + dy * dy) > 900f) {
                ps.coords.x = px;
                ps.coords.y = py;
                ps.coords.pressure = 1f;
                injectMotion(e, MotionEvent.ACTION_MOVE, ps);
            }
            final int upAction = e.pointers.size() == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP;
            final PointerState targetPs = ps;
            final float upX = px;
            final float upY = py;
            long heldMs = SystemClock.uptimeMillis() - e.downTime;
            // Ensure single-finger taps span at least 32ms (1-2 Roblox/WebView frames) so bundled IPC taps
            // never get dropped as 1ms micro-pulses!
            if (upAction == MotionEvent.ACTION_UP && heldMs < 32L) {
                long delayMs = Math.max(12L, 32L - heldMs);
                final Runnable upTask = () -> {
                    e.pendingUpRunnable = null;
                    if (e.pointers.get(pointer) != targetPs) return;
                    targetPs.coords.x = upX;
                    targetPs.coords.y = upY;
                    targetPs.coords.pressure = 0f;
                    injectMotion(e, MotionEvent.ACTION_UP, targetPs);
                    e.pointers.remove(pointer);
                };
                e.pendingUpRunnable = upTask;
                handler.postDelayed(upTask, delayMs);
            } else {
                ps.coords.x = px;
                ps.coords.y = py;
                ps.coords.pressure = 0f;
                injectMotion(e, upAction, ps);
                e.pointers.remove(pointer);
            }
        }
    }

    private void injectMotion(Entry e, int action, PointerState changed) {
        if (inputManager == null || injectMethod == null) {
            // Fallback only on ROMs that block IInputManager reflection: dispatch quick taps via shell input.
            if (action == MotionEvent.ACTION_UP && changed != null) {
                final int dId = e.displayId;
                final int tx = Math.round(changed.coords.x);
                final int ty = Math.round(changed.coords.y);
                new Thread(() -> {
                    try {
                        Runtime.getRuntime().exec(new String[]{"sh", "-c", "input -d " + dId + " tap " + tx + " " + ty + " >/dev/null 2>&1"});
                    } catch (Throwable ignored) {}
                }).start();
            }
            return;
        }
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
        // Strictly monotonic eventTime (+1ms floor) so VelocityTracker never sees dt=0 on queued swipes
        long now = Math.max(Math.max(e.downTime, e.lastEventTime + 1), SystemClock.uptimeMillis());
        e.lastEventTime = now;
        // Use deviceId=0 (real touchscreen spec, matching AOSP Input.java & scrcpy — NOT -1!).
        MotionEvent ev = MotionEvent.obtain(
                e.downTime, now, action,
                count, props, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
        );
        // Use WAIT_FOR_RESULT (1) for DOWN/UP so InputDispatcher synchronously confirms delivery
        // and never drops taps during Display 0 -> Display N focus transitions; keep ASYNC (0) for MOVE.
        int masked = action & MotionEvent.ACTION_MASK;
        int mode = (masked == MotionEvent.ACTION_MOVE) ? 0 : 1;
        if (masked == MotionEvent.ACTION_DOWN) {
            focusDisplay(e.displayId);
        }
        try {
            if (setDisplayIdMethod != null) {
                setDisplayIdMethod.invoke(ev, e.displayId);
            }
            Object ok = injectMethod.invoke(inputManager, ev, mode);
            if (Boolean.FALSE.equals(ok)) {
                System.err.println(TAG + " injectInputEvent returned false for display=" + e.displayId + " action=" + masked);
                // Immediate 1-shot retry on ACTION_DOWN/UP in case Display 0 focus handoff raced.
                if (masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_UP) {
                    focusDisplay(e.displayId);
                    injectMethod.invoke(inputManager, ev, 0);
                }
            }
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            System.err.println(TAG + " injectInputEvent failed: " + c.getClass().getSimpleName() + ": " + c.getMessage());
        } finally {
            ev.recycle();
        }
    }

    private void runShellInput(final String args) {
        new Thread(() -> {
            try {
                Runtime.getRuntime().exec(new String[]{"sh", "-c", "input " + args + " >/dev/null 2>&1"});
            } catch (Throwable ignored) {}
        }).start();
    }

    private void handleText(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        if (e == null) return;
        String text = b.getString("text", "");
        boolean enter = b.getBoolean("enter", false);
        focusDisplay(e.displayId);
        if (!text.isEmpty()) {
            boolean allInjected = false;
            if (inputManager != null && injectMethod != null) {
                try {
                    android.view.KeyCharacterMap kcm = android.view.KeyCharacterMap.load(
                            android.view.KeyCharacterMap.VIRTUAL_KEYBOARD);
                    android.view.KeyEvent[] events = kcm.getEvents(text.toCharArray());
                    if (events != null && events.length > 0) {
                        allInjected = true;
                        for (android.view.KeyEvent kev : events) {
                            if (!injectKeyEvent(e.displayId, kev)) {
                                allInjected = false;
                                break;
                            }
                        }
                    }
                } catch (Throwable t) {
                    System.err.println(TAG + " handleText failed: " + t);
                    allInjected = false;
                }
            }
            // Fallback to Android's native `input -d <id> text` if IInputManager rejected or couldn't map characters.
            if (!allInjected) {
                String safe = text.replace("'", "'\\''").replace(" ", "%s");
                runShellInput("-d " + e.displayId + " text '" + safe + "'");
            }
        }
        if (enter) {
            if (!injectKeyPair(e.displayId, android.view.KeyEvent.KEYCODE_ENTER, 0)) {
                runShellInput("-d " + e.displayId + " keyevent 66");
            }
        }
    }

    private void handleKey(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        if (e == null) return;
        int keyCode = b.getInt("keyCode", 0);
        int meta = b.getInt("metaState", 0);
        int action = b.getInt("action", -1);
        if (keyCode <= 0) return;
        focusDisplay(e.displayId);
        if (inputManager == null || injectMethod == null) {
            if (action != android.view.KeyEvent.ACTION_UP) {
                runShellInput("-d " + e.displayId + " keyevent " + keyCode);
            }
            return;
        }
        if (action == android.view.KeyEvent.ACTION_DOWN || action == android.view.KeyEvent.ACTION_UP) {
            long now = SystemClock.uptimeMillis();
            android.view.KeyEvent kev = new android.view.KeyEvent(
                    now, now, action, keyCode, 0, meta,
                    android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                    InputDevice.SOURCE_KEYBOARD);
            injectKeyEvent(e.displayId, kev);
        } else {
            if (!injectKeyPair(e.displayId, keyCode, meta)) {
                runShellInput("-d " + e.displayId + " keyevent " + keyCode);
            }
        }
    }

    private boolean injectKeyPair(int displayId, int keyCode, int meta) {
        long now = SystemClock.uptimeMillis();
        boolean dOk = injectKeyEvent(displayId, new android.view.KeyEvent(
                now, now, android.view.KeyEvent.ACTION_DOWN, keyCode, 0, meta,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD));
        boolean uOk = injectKeyEvent(displayId, new android.view.KeyEvent(
                now, Math.max(now + 1, SystemClock.uptimeMillis()), android.view.KeyEvent.ACTION_UP, keyCode, 0, meta,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD));
        return dOk && uOk;
    }

    private boolean injectKeyEvent(int displayId, android.view.KeyEvent kev) {
        try {
            if (setDisplayIdMethod != null) {
                setDisplayIdMethod.invoke(kev, displayId);
            }
            Object ok = injectMethod.invoke(inputManager, kev, 1 /* INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT */);
            return !Boolean.FALSE.equals(ok);
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            System.err.println(TAG + " injectKeyEvent failed: " + c.getClass().getSimpleName() + ": " + c.getMessage());
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private void handleSnapshot(final String pkg, Bundle b, final Messenger reply) {
        final Entry e = entries.get(pkg);
        final android.os.ParcelFileDescriptor pfd = b.getParcelable("pfd");
        if (e == null || e.vd == null || pfd == null || e.width <= 0 || e.height <= 0 || e.capturing) {
            if (pfd != null) {
                try { pfd.close(); } catch (Throwable ignored) {}
            }
            sendSnapshotResult(reply, pkg, false, 0, 0);
            return;
        }
        final int w = e.width;
        final int h = e.height;
        e.capturing = true;
        final android.media.ImageReader reader;
        try {
            reader = android.media.ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 2);
        } catch (Throwable t) {
            e.capturing = false;
            try { pfd.close(); } catch (Throwable ignored) {}
            sendSnapshotResult(reply, pkg, false, 0, 0);
            return;
        }
        final boolean[] finished = new boolean[]{false};
        final Runnable finishFail = new Runnable() {
            @Override
            public void run() {
                if (finished[0]) return;
                finished[0] = true;
                e.capturing = false;
                try {
                    if (entries.get(pkg) == e && e.vd != null) {
                        e.vd.setSurface((!e.surfacePaused && e.surface != null && e.surface.isValid()) ? e.surface : null);
                    }
                } catch (Throwable ignored) {}
                try { reader.close(); } catch (Throwable ignored) {}
                try { pfd.close(); } catch (Throwable ignored) {}
                sendSnapshotResult(reply, pkg, false, w, h);
            }
        };
        reader.setOnImageAvailableListener(new android.media.ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(android.media.ImageReader r) {
                if (finished[0]) return;
                android.media.Image img = null;
                try {
                    img = r.acquireLatestImage();
                } catch (Throwable ignored) {}
                if (img == null) return;
                finished[0] = true;
                handler.removeCallbacks(finishFail);
                e.capturing = false;
                try {
                    if (entries.get(pkg) == e && e.vd != null) {
                        e.vd.setSurface((!e.surfacePaused && e.surface != null && e.surface.isValid()) ? e.surface : null);
                    }
                } catch (Throwable ignored) {}
                boolean ok = false;
                try {
                    android.media.Image.Plane plane = img.getPlanes()[0];
                    java.nio.ByteBuffer buffer = plane.getBuffer();
                    int pixelStride = plane.getPixelStride();
                    int rowStride = plane.getRowStride();
                    int rowPadding = rowStride - pixelStride * w;
                    int paddedW = w + (pixelStride > 0 ? rowPadding / pixelStride : 0);
                    android.graphics.Bitmap full = android.graphics.Bitmap.createBitmap(
                            paddedW, h, android.graphics.Bitmap.Config.ARGB_8888);
                    full.copyPixelsFromBuffer(buffer);
                    android.graphics.Bitmap outBmp = (paddedW == w)
                            ? full
                            : android.graphics.Bitmap.createBitmap(full, 0, 0, w, h);
                    if (outBmp != full) full.recycle();
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(pfd.getFileDescriptor())) {
                        ok = outBmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, fos);
                        fos.flush();
                    } finally {
                        outBmp.recycle();
                    }
                } catch (Throwable t) {
                    System.err.println(TAG + " snapshot encode failed: " + t);
                } finally {
                    try { img.close(); } catch (Throwable ignored) {}
                    try { r.close(); } catch (Throwable ignored) {}
                    try { pfd.close(); } catch (Throwable ignored) {}
                }
                sendSnapshotResult(reply, pkg, ok, w, h);
            }
        }, handler);
        try {
            e.vd.setSurface(reader.getSurface());
            handler.postDelayed(finishFail, 750L);
        } catch (Throwable t) {
            finishFail.run();
        }
    }

    private void sendSnapshotResult(Messenger target, String pkg, boolean ok, int w, int h) {
        if (target == null) return;
        Message m = Message.obtain(null, EV_SNAPSHOT);
        Bundle b = m.getData();
        b.putString("pkg", pkg);
        b.putBoolean("ok", ok);
        b.putInt("width", w);
        b.putInt("height", h);
        try {
            target.send(m);
        } catch (RemoteException ignored) {
        }
    }

    private void closeDisplay(String pkg, boolean killApp) {
        Entry e = entries.remove(pkg);
        if (e != null) {
            if (e.pendingUpRunnable != null) {
                handler.removeCallbacks(e.pendingUpRunnable);
                e.pendingUpRunnable = null;
            }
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

    private void sendResized(Messenger target, String pkg, int displayId, int w, int h, int dpi) {
        if (target == null) return;
        Message m = Message.obtain(null, EV_RESIZED);
        Bundle b = m.getData();
        b.putString("pkg", pkg);
        b.putInt("displayId", displayId);
        b.putInt("width", w);
        b.putInt("height", h);
        b.putInt("dpi", dpi);
        try {
            target.send(m);
        } catch (RemoteException ignored) {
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
