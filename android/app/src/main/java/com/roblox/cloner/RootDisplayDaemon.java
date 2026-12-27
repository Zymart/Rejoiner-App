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
    static final int CMD_READ_CLIPBOARD = 10;
    static final int CMD_CLEAR_CLIPBOARD = 11;

    static final int EV_READY = 10;
    static final int EV_ERROR = 11;
    static final int EV_CLOSED = 12;
    static final int EV_ROTATION = 13;
    static final int EV_SNAPSHOT = 14;
    static final int EV_TEXT_RESULT = 15;
    static final int EV_CLIPBOARD_RESULT = 16;

    private static final int FLAG_PUBLIC = 1;
    private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;

    private static final class Entry {
        final String pkg;
        final VirtualDisplay vd;
        final int displayId;
        int width;
        int height;
        int rotation;
        int publishedRotation = -1;
        boolean capturing = false;
        Surface surface;
        Surface pendingSurface;
        Messenger replyTo;
        long downTime = 0L;
        long lastEventTime = 0L;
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
        float lastX = Float.NaN;
        float lastY = Float.NaN;
        int moveCount = 0;

        PointerState(int id) {
            props.id = id;
            props.toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords.pressure = 1f;
            // Normalized contact area, not pressure. 1.0 describes the largest contact.
            coords.size = 0.05f;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final Handler handler;
    private final Messenger messenger;
    private DisplayManager observedDisplays;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            for (Entry e : entries.values()) {
                if (e.displayId == id) {
                    checkRotation(e);
                    break;
                }
            }
        }
    };

    private Object inputManager;
    private Method injectMethod;
    private Method setDisplayIdMethod;

    public static void main(String[] args) {
        try {
            // Drop from UID 0 (owns no Android package -> DisplayManagerService rejects createVirtualDisplay)
            // to UID 1000 (SYSTEM_UID: owns "android" + has ADD_TRUSTED_DISPLAY & INJECT_EVENTS on Android 9-15).
            if (android.os.Process.myUid() == 0) {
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
        this.handler.postDelayed(this::checkRotations, 1000L);
    }

    private void observeDisplays(DisplayManager dm) {
        if (observedDisplays != null) return;
        try {
            dm.registerDisplayListener(displayListener, handler);
            observedDisplays = dm;
        } catch (Throwable ignored) {
            // Some cloud Android builds don't deliver display callbacks to app_process.
        }
    }

    private void checkRotations() {
        for (Entry e : entries.values()) checkRotation(e);
        handler.postDelayed(this::checkRotations, observedDisplays == null ? 350L : 1000L);
    }

    private void checkRotation(Entry e) {
        try {
            Display display = e.vd.getDisplay();
            if (display == null || !display.isValid() || e.replyTo == null) return;
            int rotation = display.getRotation();
            if (rotation == e.publishedRotation) return;
            if (rotation != e.rotation) cancelGesture(e);
            e.rotation = rotation;
            Message message = Message.obtain(null, EV_ROTATION);
            Bundle data = message.getData();
            data.putString("pkg", e.pkg);
            data.putInt("displayId", e.displayId);
            data.putInt("rotation", rotation);
            e.replyTo.send(message);
            e.publishedRotation = rotation;
        } catch (RuntimeException | RemoteException ignored) {
            // Retry independently of the other active sessions.
        }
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
                sendEvent(msg.replyTo, EV_TEXT_RESULT, pkg, b.getInt("displayId", -1), handleText(pkg, b));
                break;
            case CMD_KEY:
                handleKey(pkg, b);
                break;
            case CMD_SNAPSHOT:
                handleSnapshot(pkg, b, msg.replyTo);
                break;
            case CMD_READ_CLIPBOARD:
                sendEvent(msg.replyTo, EV_CLIPBOARD_RESULT, pkg, b.getInt("requestId", 0), readSystemClipboard());
                break;
            case CMD_CLEAR_CLIPBOARD:
                clearSystemClipboard();
                break;
            case CMD_CLOSE:
                closeDisplay(pkg, b.getBoolean("killApp", true), false);
                break;
            case CMD_STOP_ALL:
                for (String k : new HashMap<>(entries).keySet()) {
                    closeDisplay(k, false, false);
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
                cancelGesture(existing);
                discardPendingSurface(existing);
                if (existing.width != width || existing.height != height) {
                    existing.vd.resize(width, height, dpi);
                    existing.width = width;
                    existing.height = height;
                }
                existing.vd.setSurface(surface);
                if (existing.surface != null && existing.surface != surface) existing.surface.release();
                existing.surface = surface;
                existing.replyTo = reply;
                sendEvent(reply, EV_READY, pkg, existing.displayId, "");
                existing.publishedRotation = -1;
                checkRotation(existing);
                return;
            } catch (Throwable ignored) {
                closeDisplay(pkg, false, false);
            }
        }

        if (launch) {
            removeStaleRecentsForPackage(pkg, false);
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
        entries.put(pkg, entry);
        // Host (ReLife) launches the clone on displayId via UID 0 `am start --display <id>` upon EV_READY.
        sendEvent(reply, EV_READY, pkg, displayId, "");
        checkRotation(entry);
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
        // Include FLAG_OWN_DISPLAY_GROUP + FLAG_ALWAYS_UNLOCKED on Android 12+ so every VirtualDisplay
        // stays independently awake/unlocked and never freezes when another clone display launches.
        int[] flagSets = new int[]{
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_ROTATES_WITH_CONTENT | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_ROTATES_WITH_CONTENT | FLAG_SUPPORTS_TOUCH,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_ROTATES_WITH_CONTENT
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
                observeDisplays(dm);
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
                cmd = "am start --display " + displayId + " -n '" + target + "' -a android.intent.action.VIEW -d '" + safeUri + "' -f 0x10800000 2>&1";
            } else if (!safeComp.isEmpty()) {
                cmd = "am start --display " + displayId + " -n '" + safeComp + "' -f 0x10800000 2>&1";
            } else {
                cmd = "am start --display " + displayId + " -p '" + safePkg + "' -a android.intent.action.MAIN -f 0x10800000 2>&1";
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
            discardPendingSurface(e);
            e.vd.setSurface(s);
            if (e.surface != null && e.surface != s) e.surface.release();
            e.surface = s;
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void resizeDisplay(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        Surface newSurface = b.getParcelable("surface");
        if (e == null || e.vd == null) {
            if (newSurface != null) newSurface.release();
            return;
        }
        int w = Math.max(160, b.getInt("width", e.width));
        int h = Math.max(160, b.getInt("height", e.height));
        int dpi = Math.max(80, Math.min(480, b.getInt("dpi", 180)));
        try {
            cancelGesture(e);
            discardPendingSurface(e);
            // A null surface powers down the virtual display. Keep the old producer
            // attached while WindowManager adopts the new size and density.
            e.vd.resize(w, h, dpi);
            e.width = w;
            e.height = h;
            if (newSurface != null && newSurface.isValid()) {
                e.pendingSurface = newSurface;
                LiveDisplayMode target = new LiveDisplayMode(w, h, dpi);
                long deadline = SystemClock.uptimeMillis() + 320L;
                handler.postDelayed(() -> attachResizedSurface(e, newSurface, target, deadline), 24L);
            } else if (newSurface != null) {
                newSurface.release();
            }
        } catch (Throwable t) {
            if (newSurface != null) newSurface.release();
            e.pendingSurface = null;
            System.err.println(TAG + " resize failed: " + t);
            sendEvent(e.replyTo, EV_ERROR, pkg, e.displayId, "Could not resize the Live display.");
        }
    }

    private static void discardPendingSurface(Entry e) {
        if (e.pendingSurface != null) {
            e.pendingSurface.release();
            e.pendingSurface = null;
        }
    }

    @SuppressWarnings("deprecation")
    private void attachResizedSurface(Entry e, Surface next, LiveDisplayMode target, long deadline) {
        // An Eco toggle, another quality change or a session restart can supersede this resize.
        if (entries.get(e.pkg) != e || e.pendingSurface != next) return;
        if (SystemClock.uptimeMillis() < deadline) {
            try {
                Display display = e.vd.getDisplay();
                android.graphics.Point viewport = new android.graphics.Point();
                display.getRealSize(viewport);
                if (!target.matchesViewport(display.getRotation(), viewport.x, viewport.y)) {
                    handler.postDelayed(() -> attachResizedSurface(e, next, target, deadline), 24L);
                    return;
                }
            } catch (RuntimeException ignored) {
                // Some hosts don't expose real metrics. Still attach the prepared surface.
            }
        }
        try {
            e.vd.setSurface(next);
            Surface previous = e.surface;
            e.surface = next;
            e.pendingSurface = null;
            if (previous != null && previous != next) previous.release();
        } catch (RuntimeException failure) {
            discardPendingSurface(e);
            sendEvent(e.replyTo, EV_ERROR, e.pkg, e.displayId, "Could not attach the Live display.");
        }
    }

    private void cancelGesture(Entry e) {
        if (e.pointers.isEmpty()) return;
        injectMotion(e, MotionEvent.ACTION_CANCEL, null);
        e.pointers.clear();
    }

    // A package can be relaunched onto a new display while an old message is queued.
    // Never send a stale event to a replacement display or to the phone itself.
    private Entry inputTarget(String pkg, Bundle b) {
        Entry e = entries.get(pkg);
        if (e == null || e.displayId <= 0 || e.displayId != b.getInt("displayId", -1)
                || setDisplayIdMethod == null || inputManager == null || injectMethod == null) return null;
        return e;
    }

    private void handleTouch(String pkg, Bundle b) {
        Entry e = inputTarget(pkg, b);
        if (e == null) return;
        String action = b.getString("action", "");
        int pointer = b.getInt("pointer", -1);
        float nx = b.getFloat("x", Float.NaN);
        float ny = b.getFloat("y", Float.NaN);
        if (pointer < 0 || !Float.isFinite(nx) || !Float.isFinite(ny)) return;
        // Flutter has already straightened the texture inside the touch area.
        // InputManager receives coordinates in the rotated display's logical axes.
        boolean swapped = LiveDisplayMode.swapsAxes(e.rotation);
        int logicalWidth = swapped ? e.height : e.width;
        int logicalHeight = swapped ? e.width : e.height;
        float px = Math.max(0f, Math.min(logicalWidth - 1f, nx * logicalWidth));
        float py = Math.max(0f, Math.min(logicalHeight - 1f, ny * logicalHeight));

        if ("cancel".equals(action)) {
            cancelGesture(e);
            return;
        }

        PointerState ps = e.pointers.get(pointer);
        int evAction;
        if ("down".equals(action)) {
            if (ps != null || e.pointers.size() >= 10) return;
            if (e.pointers.isEmpty()) {
                e.downTime = SystemClock.uptimeMillis();
                e.lastEventTime = e.downTime - 1;
            }
            int used = 0;
            for (PointerState p : e.pointers.values()) used |= 1 << p.props.id;
            ps = new PointerState(Integer.numberOfTrailingZeros(~used));
            ps.lastX = px;
            ps.lastY = py;
            e.pointers.put(pointer, ps);
            evAction = e.pointers.size() == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN;
        } else if (ps == null) {
            return;
        } else if ("move".equals(action)) {
            evAction = MotionEvent.ACTION_MOVE;
            ps.moveCount++;
            ps.lastX = px;
            ps.lastY = py;
        } else if ("up".equals(action)) {
            // If finger moved since last event (fast swipe/flick), synthesize a final ACTION_MOVE
            // before ACTION_UP so Android VelocityTracker / ScrollView never misfires a swipe as a click!
            float dx = Float.isNaN(ps.lastX) ? 0f : (px - ps.lastX);
            float dy = Float.isNaN(ps.lastY) ? 0f : (py - ps.lastY);
            if ((dx * dx + dy * dy) > 16f || (ps.moveCount == 0 && (dx * dx + dy * dy) > 4f)) {
                ps.coords.x = px;
                ps.coords.y = py;
                ps.coords.pressure = 1f;
                injectMotion(e, MotionEvent.ACTION_MOVE, ps);
            }
            evAction = e.pointers.size() == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP;
            ps.coords.pressure = 0f;
        } else {
            return;
        }
        ps.coords.x = px;
        ps.coords.y = py;
        if (!injectMotion(e, evAction, ps)) {
            // Don't leave a ghost finger after a rejected down/up transition.
            if (evAction == MotionEvent.ACTION_DOWN) e.pointers.clear();
            else cancelGesture(e);
            return;
        }
        if ("up".equals(action)) e.pointers.remove(pointer);
    }

    private boolean injectMotion(Entry e, int action, PointerState changed) {
        if (inputManager == null || injectMethod == null || setDisplayIdMethod == null || e.displayId <= 0) return false;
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
        MotionEvent ev = MotionEvent.obtain(
                e.downTime, now, action,
                count, props, coords, 0, 0, 1f, 1f, -1, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
        );
        try {
            setDisplayIdMethod.invoke(ev, e.displayId);
            Object ok = injectMethod.invoke(inputManager, ev, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */);
            if (Boolean.FALSE.equals(ok)) {
                System.err.println(TAG + " injectInputEvent returned false for display=" + e.displayId);
                return false;
            }
            return true;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            System.err.println(TAG + " injectInputEvent failed: " + c.getClass().getSimpleName() + ": " + c.getMessage());
            return false;
        } finally {
            ev.recycle();
        }
    }

    private String handleText(String pkg, Bundle b) {
        Entry e = inputTarget(pkg, b);
        if (e == null) return "unavailable";
        String text = b.getString("text", "");
        boolean accepted = false;
        if (!text.isEmpty()) {
            // Translate the whole draft before sending anything. A partial send must never
            // retry the original text or submit a half-filled field with Enter.
            android.view.KeyEvent[] events;
            try {
                events = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                        .getEvents(text.toCharArray());
            } catch (RuntimeException unavailable) {
                return "unavailable";
            }
            if (events == null || events.length == 0) return "unsupported";
            for (android.view.KeyEvent key : events) {
                if (!injectKeyEvent(e.displayId, key)) return accepted ? "partial" : "unavailable";
                accepted = true;
            }
        }
        if (b.getBoolean("enter", false) && !injectKeyPair(e.displayId, android.view.KeyEvent.KEYCODE_ENTER, 0)) {
            return accepted ? "partial" : "unavailable";
        }
        return "ok";
    }

    private void handleKey(String pkg, Bundle b) {
        Entry e = inputTarget(pkg, b);
        if (e == null || inputManager == null || injectMethod == null) return;
        int keyCode = b.getInt("keyCode", 0);
        int meta = b.getInt("metaState", 0);
        int action = b.getInt("action", -1);
        if (keyCode <= 0) return;
        if (action == android.view.KeyEvent.ACTION_DOWN || action == android.view.KeyEvent.ACTION_UP) {
            long now = SystemClock.uptimeMillis();
            android.view.KeyEvent kev = new android.view.KeyEvent(
                    now, now, action, keyCode, 0, meta,
                    android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                    InputDevice.SOURCE_KEYBOARD);
            injectKeyEvent(e.displayId, kev);
        } else {
            injectKeyPair(e.displayId, keyCode, meta);
        }
    }

    private boolean injectKeyPair(int displayId, int keyCode, int meta) {
        long now = SystemClock.uptimeMillis();
        if (!injectKeyEvent(displayId, new android.view.KeyEvent(
                now, now, android.view.KeyEvent.ACTION_DOWN, keyCode, 0, meta,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD))) return false;
        return injectKeyEvent(displayId, new android.view.KeyEvent(
                now, SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_UP, keyCode, 0, meta,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD));
    }

    private boolean injectKeyEvent(int displayId, android.view.KeyEvent kev) {
        try {
            if (displayId <= 0 || setDisplayIdMethod == null) return false;
            setDisplayIdMethod.invoke(kev, displayId);
            return Boolean.TRUE.equals(injectMethod.invoke(inputManager, kev, 0));
        } catch (Throwable t) {
            // Do not log the user's input.
            return false;
        }
    }

    // One encoder, one queued frame. Reject excess captures before allocating an
    // ImageReader or detaching a display. Only the display handler updates this count.
    private int snapshotsInFlight;
    private final java.util.concurrent.ThreadPoolExecutor snapshotEncoder =
            new java.util.concurrent.ThreadPoolExecutor(
                    1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<Runnable>(1),
                    task -> {
                        Thread thread = new Thread(task, "LiveSnapshotEncoder");
                        thread.setDaemon(true);
                        return thread;
                    });

    private static void closeSnapshotResource(AutoCloseable resource) {
        if (resource != null) {
            try { resource.close(); } catch (Throwable ignored) {}
        }
    }

    // The worker owns the detached bitmap and output descriptor. It never touches
    // a display, Surface, ImageReader, Image or Entry.
    private static boolean encodeSnapshot(android.graphics.Bitmap frame, int w, int h, int rotation,
                                          android.os.ParcelFileDescriptor output) {
        android.graphics.Bitmap cropped = null;
        try (java.io.OutputStream stream = new android.os.ParcelFileDescriptor.AutoCloseOutputStream(output)) {
            // Match the upright preview, including when the natural buffer has
            // row padding. Rotate only this background copy, never live frames.
            android.graphics.Matrix upright = new android.graphics.Matrix();
            upright.setRotate(90f * LiveDisplayMode.textureTurns(rotation));
            cropped = android.graphics.Bitmap.createBitmap(frame, 0, 0, w, h, upright, false);
            boolean ok = cropped.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, stream);
            stream.flush();
            return ok;
        } catch (Throwable t) {
            System.err.println(TAG + " snapshot encode failed: " + t);
            // AutoCloseOutputStream may itself have failed to open.
            closeSnapshotResource(output);
            return false;
        } finally {
            if (cropped != null && cropped != frame) cropped.recycle();
            frame.recycle();
        }
    }

    @SuppressWarnings("deprecation")
    private void handleSnapshot(final String pkg, Bundle b, final Messenger reply) {
        final Entry e = entries.get(pkg);
        final android.os.ParcelFileDescriptor pfd = b.getParcelable("pfd");
        if (e == null || e.vd == null || e.displayId != b.getInt("displayId", -1) ||
                pfd == null || e.width <= 0 || e.height <= 0 || e.capturing ||
                e.pendingSurface != null || e.surface == null || !e.surface.isValid() || snapshotsInFlight >= 2) {
            closeSnapshotResource(pfd);
            sendSnapshotResult(reply, pkg, false, 0, 0);
            return;
        }
        final int w = e.width;
        final int h = e.height;
        final int rotation = e.rotation;
        final android.media.ImageReader reader;
        try {
            reader = android.media.ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 2);
        } catch (Throwable t) {
            closeSnapshotResource(pfd);
            sendSnapshotResult(reply, pkg, false, 0, 0);
            return;
        }

        // Frame delivery and the timeout share this handler and can finish acquisition only once.
        class Capture implements android.media.ImageReader.OnImageAvailableListener, Runnable {
            private boolean reading = true;

            private boolean current() {
                return entries.get(pkg) == e && e.width == w && e.height == h && e.rotation == rotation;
            }

            private void complete(boolean ok) {
                e.capturing = false;
                snapshotsInFlight--;
                boolean swapped = LiveDisplayMode.swapsAxes(rotation);
                sendSnapshotResult(reply, pkg, ok && current(), swapped ? h : w, swapped ? w : h);
            }

            @Override public void run() {
                if (reading) finishRead(null);
            }

            @Override public void onImageAvailable(android.media.ImageReader source) {
                if (!reading) return;
                android.media.Image image;
                try {
                    image = source.acquireLatestImage();
                } catch (Throwable t) {
                    finishRead(null);
                    return;
                }
                if (image != null) finishRead(image);
            }

            private void finishRead(android.media.Image image) {
                reading = false;
                handler.removeCallbacks(this);
                android.graphics.Bitmap frame = null;
                boolean copied = false;
                try {
                    // Restore the current surface immediately, even if acquisition timed out.
                    if (entries.get(pkg) == e && e.surface != null && e.surface.isValid()) {
                        e.vd.setSurface(e.surface);
                        if (image != null && current()) {
                            android.media.Image.Plane plane = image.getPlanes()[0];
                            int paddedWidth = plane.getRowStride() / plane.getPixelStride();
                            frame = android.graphics.Bitmap.createBitmap(
                                    paddedWidth, h, android.graphics.Bitmap.Config.ARGB_8888);
                            frame.copyPixelsFromBuffer(plane.getBuffer());
                            copied = true;
                        }
                    }
                } catch (Throwable t) {
                    System.err.println(TAG + " snapshot read failed: " + t);
                } finally {
                    closeSnapshotResource(image);
                    closeSnapshotResource(reader);
                }

                if (copied) {
                    final android.graphics.Bitmap pixels = frame;
                    try {
                        snapshotEncoder.execute(() -> {
                            final boolean ok = encodeSnapshot(pixels, w, h, rotation, pfd);
                            handler.post(() -> complete(ok));
                        });
                        return;
                    } catch (Throwable t) {
                        System.err.println(TAG + " snapshot queue failed: " + t);
                    }
                }
                closeSnapshotResource(pfd);
                if (frame != null) frame.recycle();
                complete(false);
            }
        }

        Capture capture = new Capture();
        snapshotsInFlight++;
        e.capturing = true;
        try {
            reader.setOnImageAvailableListener(capture, handler);
            e.vd.setSurface(reader.getSurface());
            if (!handler.postDelayed(capture, 400L)) capture.run();
        } catch (Throwable t) {
            capture.run();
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

    private void closeDisplay(String pkg, boolean killApp, boolean notifyHost) {
        Entry e = entries.remove(pkg);
        if (e != null) {
            cancelGesture(e);
            discardPendingSurface(e);
            try { e.vd.release(); } catch (Throwable ignored) {}
            try { if (e.surface != null) e.surface.release(); } catch (Throwable ignored) {}
            if (notifyHost) {
                sendEvent(e.replyTo, EV_CLOSED, pkg, e.displayId, "");
            }
        }
        if (killApp) {
            try {
                Runtime.getRuntime().exec(new String[]{"sh", "-c", "am force-stop '" + pkg.replace("'", "") + "' >/dev/null 2>&1"});
            } catch (Throwable ignored) {}
        }
        removeStaleRecentsForPackage(pkg, killApp);
    }

    /**
     * Removes stopped or default-display Recent Tasks entries belonging to a clone package so
     * clones never linger in Android's Recent Apps overview and never reuse an old non-excluded task.
     */
    private void removeStaleRecentsForPackage(String pkg, boolean removeAllForPkg) {
        if (pkg == null || pkg.isEmpty()) return;
        try {
            Object svc = null;
            try {
                Class<?> atmClass = Class.forName("android.app.ActivityTaskManager");
                svc = atmClass.getMethod("getService").invoke(null);
            } catch (Throwable ignored) {}
            if (svc == null) {
                svc = getActivityManager();
            }
            if (svc == null) return;

            Method getRecent = null;
            Method removeTask = null;
            for (Method m : svc.getClass().getMethods()) {
                String n = m.getName();
                if ("getRecentTasks".equals(n) && m.getParameterTypes().length == 3) {
                    getRecent = m;
                } else if ("removeTask".equals(n) && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == int.class) {
                    removeTask = m;
                }
            }
            if (getRecent == null || removeTask == null) return;

            // ActivityManager.RECENT_WITH_EXCLUDED = 0x0001
            Object slice = getRecent.invoke(svc, 64, 0x0001, 0);
            if (slice == null) return;
            java.util.List<?> list = null;
            if (slice instanceof java.util.List) {
                list = (java.util.List<?>) slice;
            } else {
                try {
                    Object res = slice.getClass().getMethod("getList").invoke(slice);
                    if (res instanceof java.util.List) list = (java.util.List<?>) res;
                } catch (Throwable ignored) {}
            }
            if (list == null) return;

            for (Object item : list) {
                if (!(item instanceof android.app.ActivityManager.RecentTaskInfo)) continue;
                android.app.ActivityManager.RecentTaskInfo info =
                        (android.app.ActivityManager.RecentTaskInfo) item;
                String taskPkg = null;
                if (info.baseIntent != null) {
                    if (info.baseIntent.getComponent() != null) {
                        taskPkg = info.baseIntent.getComponent().getPackageName();
                    }
                    if ((taskPkg == null || taskPkg.isEmpty()) && info.baseIntent.getPackage() != null) {
                        taskPkg = info.baseIntent.getPackage();
                    }
                }
                if (!pkg.equals(taskPkg)) continue;

                int taskId = info.persistentId > 0 ? info.persistentId : info.id;
                if (taskId <= 0) continue;

                if (!removeAllForPkg) {
                    boolean stopped = info.id < 0;
                    int taskDisplayId = -1;
                    try {
                        java.lang.reflect.Field f = info.getClass().getField("displayId");
                        taskDisplayId = f.getInt(info);
                    } catch (Throwable ignored) {}
                    if (!stopped && taskDisplayId != Display.DEFAULT_DISPLAY) continue;
                }
                try {
                    removeTask.invoke(svc, taskId);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private Object clipboardService;

    private Object getClipboardService() {
        if (clipboardService != null) return clipboardService;
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) smClass.getMethod("getService", String.class).invoke(null, "clipboard");
            if (binder != null) {
                Class<?> stubClass = Class.forName("android.content.IClipboard$Stub");
                clipboardService = stubClass.getMethod("asInterface", IBinder.class).invoke(null, binder);
            }
        } catch (Throwable t) {
            System.err.println(TAG + " IClipboard lookup failed: " + t);
        }
        return clipboardService;
    }

    private String readSystemClipboard() {
        Object svc = getClipboardService();
        if (svc == null) return "";
        int myUid = android.os.Process.myUid();
        String[] pkgs = (myUid == 2000)
                ? new String[]{"com.android.shell", "android"}
                : new String[]{"android", "com.android.shell"};
        for (Method m : svc.getClass().getMethods()) {
            if (!"getPrimaryClip".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            for (String callingPkg : pkgs) {
                try {
                    Object res = null;
                    if (pt.length == 1 && pt[0] == String.class) {
                        res = m.invoke(svc, callingPkg);
                    } else if (pt.length == 2 && pt[0] == String.class && pt[1] == int.class) {
                        res = m.invoke(svc, callingPkg, 0);
                    } else if (pt.length == 3 && pt[0] == String.class && pt[1] == String.class && pt[2] == int.class) {
                        res = m.invoke(svc, callingPkg, null, 0);
                    } else if (pt.length == 4 && pt[0] == String.class && pt[1] == String.class && pt[2] == int.class && pt[3] == int.class) {
                        res = m.invoke(svc, callingPkg, null, 0, 0);
                    } else if (pt.length == 5 && pt[0] == String.class && pt[1] == String.class && pt[2] == int.class && pt[3] == int.class) {
                        Object[] args = new Object[5];
                        args[0] = callingPkg;
                        args[1] = null;
                        args[2] = 0;
                        args[3] = 0;
                        args[4] = pt[4] == boolean.class ? Boolean.FALSE : (pt[4] == int.class ? 0 : null);
                        res = m.invoke(svc, args);
                    } else {
                        continue;
                    }
                    String text = extractClipText(res);
                    if (!text.isEmpty()) return text;
                } catch (Throwable ignored) {
                }
            }
        }
        return "";
    }

    private String extractClipText(Object clipObj) {
        if (!(clipObj instanceof android.content.ClipData)) return "";
        android.content.ClipData clip = (android.content.ClipData) clipObj;
        int count = clip.getItemCount();
        for (int i = 0; i < count; i++) {
            android.content.ClipData.Item item = clip.getItemAt(i);
            if (item == null) continue;
            CharSequence cs = item.getText();
            if (cs != null && cs.length() > 0) return cs.toString().trim();
            android.net.Uri uri = item.getUri();
            if (uri != null && !uri.toString().isEmpty()) return uri.toString().trim();
            String html = item.getHtmlText();
            if (html != null && !html.isEmpty()) return html.trim();
        }
        return "";
    }

    private void clearSystemClipboard() {
        Object svc = getClipboardService();
        if (svc == null) return;
        int myUid = android.os.Process.myUid();
        String[] pkgs = (myUid == 2000)
                ? new String[]{"com.android.shell", "android"}
                : new String[]{"android", "com.android.shell"};
        for (Method m : svc.getClass().getMethods()) {
            if (!"clearPrimaryClip".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            for (String callingPkg : pkgs) {
                try {
                    if (pt.length == 1 && pt[0] == String.class) {
                        m.invoke(svc, callingPkg);
                        return;
                    } else if (pt.length == 2 && pt[0] == String.class && pt[1] == int.class) {
                        m.invoke(svc, callingPkg, 0);
                        return;
                    } else if (pt.length == 3 && pt[0] == String.class && pt[1] == String.class && pt[2] == int.class) {
                        m.invoke(svc, callingPkg, null, 0);
                        return;
                    } else if (pt.length == 4 && pt[0] == String.class && pt[1] == String.class && pt[2] == int.class && pt[3] == int.class) {
                        m.invoke(svc, callingPkg, null, 0, 0);
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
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
