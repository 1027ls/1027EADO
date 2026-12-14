package cn.eado1027.track;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.util.List;

/**
 * app_process entry point, run explicitly by adb shell. Its Binder is usable only
 * by the installed desktop UID or shell; operations cannot run arbitrary commands.
 */
public final class NavigationShellMain {
    public static void main(String[] args) throws Exception {
        if (android.os.Process.myUid() != 2000) throw new SecurityException("Run from adb shell");
        if (Build.VERSION.SDK_INT < 26) throw new UnsupportedOperationException("Android 8.0 or newer required by display bridge");
        if (Looper.myLooper() == null) Looper.prepareMainLooper();
        Class<?> threadClass = Class.forName("android.app.ActivityThread");
        Object thread = threadClass.getMethod("systemMain").invoke(null);
        Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
        final Context shell = system.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY);
        System.out.println("Navigation helper context: package=" + shell.getPackageName()
                + ", base=" + contextIdentity(shell, "getBasePackageName")
                + ", op=" + contextIdentity(shell, "getOpPackageName"));
        try {
            Object displayManager = shell.getSystemService(Context.DISPLAY_SERVICE);
            java.lang.reflect.Field displayContext = DisplayManager.class.getDeclaredField("mContext");
            displayContext.setAccessible(true);
            Context displayCaller = (Context) displayContext.get(displayManager);
            System.out.println("Navigation helper display package: " + displayCaller.getPackageName());
        } catch (Exception unavailable) { diagnostic("display attribution probe", unavailable); }
        System.out.println("Navigation helper handoff: existing MainMapActivity tasks only");
        final Handler handler = new Handler(Looper.getMainLooper());
        final int appUid = shell.getPackageManager().getApplicationInfo(NavigationBridgeProtocol.PACKAGE, 0).uid;
        final Bridge service = new Bridge(shell, appUid);
        final Runnable registration = new Runnable() {
            boolean first = true;
            @Override public void run() {
                if (!service.registered && (first || hostRunning(shell, appUid))) {
                    first = false;
                    try {
                        Bundle extras = new Bundle();
                        extras.putBinder("bridge", service);
                        Bundle response = registerBridge(extras);
                        IBinder host = response == null ? null : response.getBinder("host");
                        if (host == null) throw new IllegalStateException("Host did not acknowledge registration");
                        synchronized (service) { service.hostLifetime = host; }
                        host.linkToDeath(new IBinder.DeathRecipient() {
                            @Override public void binderDied() {
                                synchronized (service) {
                                    if (service.hostLifetime != host) return;
                                    service.hostLifetime = null;
                                    service.registered = false;
                                    service.clear();
                                }
                            }
                        }, 0);
                        synchronized (service) {
                            if (service.hostLifetime != host || !host.isBinderAlive())
                                throw new IllegalStateException("Host stopped during registration");
                            service.registered = true;
                        }
                        System.out.println("1027EADO navigation helper ready");
                    } catch (Exception e) {
                        diagnostic("registration", e);
                    }
                }
                handler.postDelayed(this, 5000);
            }
        };
        handler.post(registration);
        Looper.loop();
    }

    /** Use Android's shell-content route, not an unregistered ApplicationThread.
     * On some ROMs systemMain's resolver keeps the package "android", which
     * cannot be attributed to this process's real shell UID (2000).
     */
    private static Bundle registerBridge(Bundle extras) throws Exception {
        Class<?> activityManager = Class.forName("android.app.IActivityManager");
        Object manager = ActivityManager.class.getMethod("getService").invoke(null);
        IBinder lifetime = new Binder();
        int user = android.os.Process.myUid() / 100000;
        Object holder;
        try {
            holder = activityManager.getMethod("getContentProviderExternal", String.class,
                    int.class, IBinder.class, String.class).invoke(manager,
                    NavigationBridgeProtocol.AUTHORITY, user, lifetime, "1027EADO.navigation");
        } catch (NoSuchMethodException older) {
            holder = activityManager.getMethod("getContentProviderExternal", String.class,
                    int.class, IBinder.class).invoke(manager,
                    NavigationBridgeProtocol.AUTHORITY, user, lifetime);
        }
        if (holder == null) throw new IllegalStateException("Desktop provider unavailable");
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            if (provider == null) throw new IllegalStateException("Desktop provider not connected");
            return callProviderAsShell(provider, extras);
        } finally {
            try {
                try {
                    activityManager.getMethod("removeContentProviderExternalAsUser", String.class,
                            IBinder.class, int.class).invoke(manager,
                            NavigationBridgeProtocol.AUTHORITY, lifetime, user);
                } catch (NoSuchMethodException older) {
                    activityManager.getMethod("removeContentProviderExternal", String.class,
                            IBinder.class).invoke(manager, NavigationBridgeProtocol.AUTHORITY, lifetime);
                }
            } catch (Exception cleanupFailure) { diagnostic("provider release", cleanupFailure); }
        }
    }

    private static Bundle callProviderAsShell(Object provider, Bundle extras) throws Exception {
        Class<?> type = Class.forName("android.content.IContentProvider");
        final String pkg = "com.android.shell", authority = NavigationBridgeProtocol.AUTHORITY;
        // API31+: an explicit, truthful shell attribution source.
        if (Build.VERSION.SDK_INT >= 31) {
            Class<?> sourceType = Class.forName("android.content.AttributionSource");
            Class<?> builderType = Class.forName("android.content.AttributionSource$Builder");
            Object builder = builderType.getConstructor(int.class).newInstance(android.os.Process.myUid());
            builderType.getMethod("setPackageName", String.class).invoke(builder, pkg);
            Object source = builderType.getMethod("build").invoke(builder);
            return (Bundle) type.getMethod("call", sourceType, String.class, String.class,
                    String.class, Bundle.class).invoke(provider, source, authority, "register", null, extras);
        }
        // API30 adds an optional attribution tag before the authority.
        try {
            return (Bundle) type.getMethod("call", String.class, String.class, String.class,
                    String.class, String.class, Bundle.class).invoke(provider,
                    pkg, null, authority, "register", null, extras);
        } catch (NoSuchMethodException before30) {
            try {
                // API29 adds the authority to the provider call.
                return (Bundle) type.getMethod("call", String.class, String.class, String.class,
                        String.class, Bundle.class).invoke(provider,
                        pkg, authority, "register", null, extras);
            } catch (NoSuchMethodException before29) {
                return (Bundle) type.getMethod("call", String.class, String.class,
                        String.class, Bundle.class).invoke(provider, pkg, "register", null, extras);
            }
        }
    }

    private static void diagnostic(String stage, Throwable failure) {
        while (failure instanceof InvocationTargetException && failure.getCause() != null)
            failure = failure.getCause();
        System.err.println("Navigation helper " + stage + ": " + failure.getClass().getSimpleName()
                + ": " + failure.getMessage());
        failure.printStackTrace(System.err);
    }

    private static String contextIdentity(Context context, String method) {
        try { return String.valueOf(Context.class.getMethod(method).invoke(context)); }
        catch (Exception unavailable) { return "unavailable"; }
    }

    private static Method startAsUserMethod() throws Exception {
        Class<?> manager = Class.forName(Build.VERSION.SDK_INT >= 29
                ? "android.app.IActivityTaskManager" : "android.app.IActivityManager");
        Class<?> caller = Class.forName("android.app.IApplicationThread");
        Class<?> profiler = Class.forName("android.app.ProfilerInfo");
        try {
            return manager.getMethod("startActivityAsUser", caller, String.class, String.class,
                    Intent.class, String.class, IBinder.class, String.class, int.class,
                    int.class, profiler, Bundle.class, int.class);
        } catch (NoSuchMethodException before30) {
            return manager.getMethod("startActivityAsUser", caller, String.class,
                    Intent.class, String.class, IBinder.class, String.class, int.class,
                    int.class, profiler, Bundle.class, int.class);
        }
    }

    /** Same real UID/package attribution as `am start`; never use systemMain's
     * base-package "android" or its unregistered ApplicationThread as a caller.
     * The caller has already constrained this Intent to its configured Amap app.
     */
    private static void startNavigationAsShell(Intent launch, Bundle options) throws Exception {
        String serviceClass = Build.VERSION.SDK_INT >= 29
                ? "android.app.ActivityTaskManager" : "android.app.ActivityManager";
        Object manager = Class.forName(serviceClass).getMethod("getService").invoke(null);
        Method start = startAsUserMethod();
        int user = android.os.Process.myUid() / 100000;
        Object result = start.getParameterTypes().length == 12
                ? start.invoke(manager, null, "com.android.shell", null, launch, launch.getType(),
                        null, null, -1, 0, null, options, user)
                : start.invoke(manager, null, "com.android.shell", launch, launch.getType(),
                        null, null, -1, 0, null, options, user);
        int code = ((Integer) result).intValue();
        System.out.println("Navigation helper launch result: " + code);
        if (code < 0 || code >= 100) throw new IllegalStateException("Navigation launch rejected: " + code);
    }

    private static boolean hostRunning(Context c, int uid) {
        try {
            ActivityManager manager = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
            if (processes != null) for (ActivityManager.RunningAppProcessInfo p : processes)
                if (p.uid == uid && NavigationBridgeProtocol.PACKAGE.equals(p.processName)) return true;
        } catch (RuntimeException ignored) { }
        return false;
    }

    private static final class Bridge extends Binder {
        private final Context context;
        private final int appUid;
        volatile boolean registered;
        private IBinder hostLifetime;
        private VirtualDisplay display;
        private Surface surface;
        private String navigationPackage;
        private int width, height, densityDpi;
        private long lease, leaseSequence = System.nanoTime();
        private final Handler bootstrapHandler = new Handler(Looper.getMainLooper());
        private Runnable bootstrapWork;
        private boolean bootstrapAttempted, bootstrapPending;
        private long bootstrapEpoch;
        private Object inputManager, inputForwarder;
        private Method forwardEvent, injectEvent, setDisplayId;

        Bridge(Context context, int appUid) {
            this.context = context;
            this.appUid = appUid;
            attachInterface(null, NavigationBridgeProtocol.DESCRIPTOR);
        }

        @Override protected synchronized boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) { reply.writeString(NavigationBridgeProtocol.DESCRIPTOR); return true; }
            int caller = Binder.getCallingUid();
            if (caller != appUid && caller != 2000) throw new SecurityException("Desktop owner only");
            data.enforceInterface(NavigationBridgeProtocol.DESCRIPTOR);
            switch (code) {
                case NavigationBridgeProtocol.PING:
                    reply.writeNoException(); reply.writeInt(NavigationBridgeProtocol.VERSION); return true;
                case NavigationBridgeProtocol.CREATE: {
                    Surface supplied = Surface.CREATOR.createFromParcel(data);
                    int w = data.readInt(), h = data.readInt(), density = data.readInt();
                    String pkg = data.readString();
                    boolean surfaceChanged = false;
                    try {
                        validateSize(w, h, density);
                        validatePackage(pkg);
                        if (!supplied.isValid()) throw new IllegalArgumentException("Invalid display surface");
                        boolean reuse = display != null && display.getDisplay().isValid() && pkg.equals(navigationPackage);
                        if (!reuse) clear();
                        // Creation and launches must use the helper's shell identity, not
                        // the app UID inherited through this incoming Binder transaction.
                        long token = Binder.clearCallingIdentity();
                        try {
                            surfaceChanged = true;
                            if (reuse) {
                                display.setSurface(supplied);
                                if (width != w || height != h || densityDpi != density) display.resize(w, h, density);
                                if (surface != null) surface.release();
                            } else {
                                DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
                                int inputFlag = DesktopFullscreen.hasVehicleBar() ? 0 : 64;
                                display = manager.createVirtualDisplay("1027EADO navigation", w, h, density, supplied,
                                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                                                | inputFlag | 256 /* true release destroys content */);
                                if (display == null) throw new IllegalStateException("Display creation refused");
                                prepareInput(display.getDisplay().getDisplayId());
                            }
                            surface = supplied;
                            navigationPackage = pkg;
                            width = w; height = h; densityDpi = density;
                            lease = ++leaseSequence;
                        } finally { Binder.restoreCallingIdentity(token); }
                        reply.writeNoException(); reply.writeInt(display.getDisplay().getDisplayId()); reply.writeLong(lease); return true;
                    } catch (RuntimeException e) {
                        diagnostic("display create", e);
                        supplied.release();
                        // A failed replacement must not intentionally kill the old map task.
                        if (surfaceChanged) detachSurface();
                        throw e;
                    }
                }
                case NavigationBridgeProtocol.START: {
                    requireLease(data.readLong());
                    if (display == null) throw new IllegalStateException("Display unavailable");
                    long token = Binder.clearCallingIdentity();
                    try {
                        ActivityManager.RunningTaskInfo task = readyNavigationTask();
                        if (task == null) {
                            reply.writeNoException(); reply.writeInt(0); return true;
                        }
                        int targetDisplay = display.getDisplay().getDisplayId();
                        if (taskDisplayId(task) != targetDisplay) moveReadyTask(task, targetDisplay);
                        cancelBootstrap();
                        reply.writeNoException(); reply.writeInt(1); return true;
                    } catch (RuntimeException failure) {
                        diagnostic("navigation launch", failure); throw failure;
                    } catch (Exception failure) {
                        diagnostic("navigation launch", failure);
                        throw new IllegalStateException("Shell navigation launch failed", failure);
                    } finally { Binder.restoreCallingIdentity(token); }
                }
                case NavigationBridgeProtocol.RESIZE: {
                    requireLease(data.readLong());
                    int w = data.readInt(), h = data.readInt(), density = data.readInt();
                    validateSize(w, h, density);
                    if (display == null) throw new IllegalStateException("Display unavailable");
                    long token = Binder.clearCallingIdentity();
                    try {
                        if (width != w || height != h || densityDpi != density) display.resize(w, h, density);
                        width = w; height = h; densityDpi = density;
                    }
                    finally { Binder.restoreCallingIdentity(token); }
                    reply.writeNoException(); return true;
                }
                case NavigationBridgeProtocol.INPUT: {
                    long attachment = data.readLong();
                    MotionEvent event = MotionEvent.CREATOR.createFromParcel(data);
                    boolean accepted = false;
                    try {
                        validateMotion(event);
                        if (attachment == lease && display != null && surface != null && surface.isValid()) {
                            long token = Binder.clearCallingIdentity();
                            try {
                                if (forwardEvent != null) accepted = Boolean.TRUE.equals(forwardEvent.invoke(inputForwarder, event));
                                else if (injectEvent != null && setDisplayId != null) {
                                    setDisplayId.invoke(event, display.getDisplay().getDisplayId());
                                    accepted = Boolean.TRUE.equals(injectEvent.invoke(inputManager, event, 0));
                                }
                            } catch (Exception ignored) { }
                            finally { Binder.restoreCallingIdentity(token); }
                        }
                    } finally { event.recycle(); }
                    reply.writeNoException(); reply.writeInt(accepted ? 1 : 0); return true;
                }
                case NavigationBridgeProtocol.RELEASE: {
                    long attachment = data.readLong();
                    if (attachment == lease || (attachment == 0 && surface == null)) clear();
                    reply.writeNoException(); return true;
                }
                case NavigationBridgeProtocol.DETACH:
                    if (data.readLong() == lease) detachSurface();
                    reply.writeNoException(); return true;
                case NavigationBridgeProtocol.BOOTSTRAP: {
                    requireLease(data.readLong());
                    long token = Binder.clearCallingIdentity();
                    try {
                        boolean accepted = bootstrapNavigationOnce();
                        reply.writeNoException(); reply.writeInt(accepted ? 1 : 0); return true;
                    } catch (Exception failure) { throw new IllegalStateException("Navigation preparation unavailable", failure); }
                    finally { Binder.restoreCallingIdentity(token); }
                }
                case NavigationBridgeProtocol.CANCEL_BOOTSTRAP: {
                    long attachment = data.readLong();
                    boolean ready = false;
                    if (attachment == lease || (attachment == 0 && surface == null)) {
                        cancelBootstrap();
                        long token = Binder.clearCallingIdentity();
                        try {
                            ActivityManager.RunningTaskInfo task = readyNavigationTask();
                            ready = task != null && taskDisplayId(task) == display.getDisplay().getDisplayId();
                        } finally { Binder.restoreCallingIdentity(token); }
                    }
                    reply.writeNoException(); reply.writeInt(ready ? 1 : 0); return true;
                }
                default: return super.onTransact(code, data, reply, flags);
            }
        }

        private void requireLease(long value) {
            if (value == 0 || value != lease) throw new IllegalStateException("Navigation surface was replaced");
        }

        @SuppressWarnings("deprecation")
        private ActivityManager.RunningTaskInfo readyNavigationTask() {
            if (display == null) return null;
            try {
                ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                List<ActivityManager.RunningTaskInfo> tasks = manager.getRunningTasks(100);
                ActivityManager.RunningTaskInfo otherDisplay = null;
                if (tasks != null) for (ActivityManager.RunningTaskInfo task : tasks) {
                    // UsbFill/Splash tasks are trampolines: their later self-start
                    // of MainMapActivity may discard launchDisplayId. Never move
                    // or relaunch those as if they were a ready navigation screen.
                    if (task.topActivity == null || !navigationPackage.equals(task.topActivity.getPackageName())
                            || !task.topActivity.getClassName().endsWith(".MainMapActivity")) continue;
                    if (task.baseActivity != null && !navigationPackage.equals(task.baseActivity.getPackageName())) continue;
                    if (taskDisplayId(task) == display.getDisplay().getDisplayId()) return task;
                    if (otherDisplay == null) otherDisplay = task;
                }
                return otherDisplay;
            } catch (Exception ignored) { }
            return null;
        }

        private static int taskDisplayId(ActivityManager.RunningTaskInfo task) {
            try { return task.getClass().getField("displayId").getInt(task); }
            catch (Exception unavailable) {
                try {
                    String service = Build.VERSION.SDK_INT >= 29 ? "android.app.ActivityTaskManager" : "android.app.ActivityManager";
                    Class<?> api = Class.forName(Build.VERSION.SDK_INT >= 29 ? "android.app.IActivityTaskManager" : "android.app.IActivityManager");
                    Object manager = Class.forName(service).getMethod("getService").invoke(null);
                    Object result = api.getMethod("getAllStackInfos").invoke(manager);
                    if (result instanceof List) for (Object stack : (List<?>) result) {
                        int[] ids = (int[]) stack.getClass().getField("taskIds").get(stack);
                        if (ids != null) for (int id : ids) if (id == taskId(task))
                            return stack.getClass().getField("displayId").getInt(stack);
                    }
                } catch (Exception ignored) { }
                return -1;
            }
        }

        private static int taskId(ActivityManager.RunningTaskInfo task) {
            try { return task.getClass().getField("taskId").getInt(task); }
            catch (Exception unavailable) { return task.id; }
        }

        private void moveReadyTask(ActivityManager.RunningTaskInfo task, int targetDisplay) throws Exception {
            String service = Build.VERSION.SDK_INT >= 29 ? "android.app.ActivityTaskManager" : "android.app.ActivityManager";
            Class<?> api = Class.forName(Build.VERSION.SDK_INT >= 29
                    ? "android.app.IActivityTaskManager" : "android.app.IActivityManager");
            Object manager = Class.forName(service).getMethod("getService").invoke(null);
            int id = taskId(task);
            if (id <= 0) throw new IllegalStateException("Navigation task ID unavailable");
            boolean movedStack = false;
            try {
                // This exact Android10 shell operation was confirmed on the phone.
                // Only move a stack when its complete task-id list contains solely
                // the already validated MainMapActivity task; never move neighbours.
                Object result = api.getMethod("getAllStackInfos").invoke(manager);
                if (result instanceof List) for (Object stack : (List<?>) result) {
                    int[] ids = (int[]) stack.getClass().getField("taskIds").get(stack);
                    if (ids == null || ids.length != 1 || ids[0] != id) continue;
                    int stackId = stack.getClass().getField("stackId").getInt(stack);
                    api.getMethod("moveStackToDisplay", int.class, int.class).invoke(manager, stackId, targetDisplay);
                    movedStack = true; break;
                }
            } catch (NoSuchMethodException | NoSuchFieldException unsupported) { }
            if (!movedStack) {
                // Newer systems or shared stacks: move only this verified task.
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(targetDisplay);
                Object result = api.getMethod("startActivityFromRecents", int.class, Bundle.class)
                        .invoke(manager, id, options.toBundle());
                if (result instanceof Integer && ((Integer) result).intValue() < 0)
                    throw new IllegalStateException("Navigation task handoff rejected");
            }
            ActivityManager.RunningTaskInfo confirmed = readyNavigationTask();
            if (confirmed == null || taskId(confirmed) != id || taskDisplayId(confirmed) != targetDisplay)
                throw new IllegalStateException("Navigation task did not enter its display");
            System.out.println("Navigation helper moved existing task " + id + " to display " + targetDisplay);
        }

        @SuppressWarnings("deprecation")
        private boolean bootstrapNavigationOnce() throws Exception {
            if (bootstrapPending) return true;
            if (bootstrapAttempted || display == null || !bootstrapForegroundAllowed()) return false;
            ActivityManager.RunningTaskInfo ready = readyNavigationTask();
            if (ready != null) {
                if (taskDisplayId(ready) != display.getDisplay().getDisplayId())
                    moveReadyTask(ready, display.getDisplay().getDisplayId());
                return true;
            }
            bootstrapAttempted = true;
            boolean alreadyStarting = false;
            ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningTaskInfo> tasks = manager.getRunningTasks(100);
            if (tasks != null) for (ActivityManager.RunningTaskInfo task : tasks)
                if ((task.topActivity != null && navigationPackage.equals(task.topActivity.getPackageName()))
                        || (task.baseActivity != null && navigationPackage.equals(task.baseActivity.getPackageName()))) alreadyStarting = true;
            if (!alreadyStarting) {
                Intent launch = context.getPackageManager().getLaunchIntentForPackage(navigationPackage);
                if (launch == null || launch.getComponent() == null || !navigationPackage.equals(launch.getComponent().getPackageName()))
                    return false;
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(0);
                // Cold trampolines run only on the default display; never in the
                // embedded display where their later self-start may drop displayId.
                startNavigationAsShell(launch, options.toBundle());
            }
            final VirtualDisplay owner = display;
            final String pkg = navigationPackage;
            final long epoch = ++bootstrapEpoch;
            final long deadline = SystemClock.uptimeMillis() + 10000;
            bootstrapPending = true;
            bootstrapWork = new Runnable() {
                @Override public void run() {
                    synchronized (Bridge.this) {
                        if (!bootstrapPending || epoch != bootstrapEpoch || display != owner || !pkg.equals(navigationPackage)) return;
                        long token = Binder.clearCallingIdentity();
                        try {
                            if (SystemClock.uptimeMillis() >= deadline || !bootstrapForegroundAllowed()) { cancelBootstrap(); return; }
                            ActivityManager.RunningTaskInfo task = readyNavigationTask();
                            if (task != null) {
                                if (taskDisplayId(task) != owner.getDisplay().getDisplayId()) moveReadyTask(task, owner.getDisplay().getDisplayId());
                                cancelBootstrap(); return;
                            }
                            bootstrapHandler.postDelayed(this, 150);
                        } catch (Exception failure) { diagnostic("cold task handoff", failure); cancelBootstrap(); }
                        finally { Binder.restoreCallingIdentity(token); }
                    }
                }
            };
            bootstrapHandler.postDelayed(bootstrapWork, 150);
            return true;
        }

        @SuppressWarnings("deprecation")
        private boolean bootstrapForegroundAllowed() {
            try {
                PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                KeyguardManager lock = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
                if (power == null || !power.isInteractive() || (lock != null && lock.isKeyguardLocked())) return false;
                ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                List<ActivityManager.RunningTaskInfo> tasks = manager.getRunningTasks(100);
                if (tasks != null) for (ActivityManager.RunningTaskInfo task : tasks) {
                    if (taskDisplayId(task) != 0 || task.topActivity == null) continue;
                    String pkg = task.topActivity.getPackageName();
                    return NavigationBridgeProtocol.PACKAGE.equals(pkg) || navigationPackage.equals(pkg);
                }
            } catch (Exception ignored) { }
            return false;
        }

        private void cancelBootstrap() {
            bootstrapEpoch++;
            bootstrapPending = false;
            if (bootstrapWork != null) bootstrapHandler.removeCallbacks(bootstrapWork);
            bootstrapWork = null;
        }

        private void detachSurface() {
            long token = Binder.clearCallingIdentity();
            try { if (display != null) display.setSurface(null); }
            catch (RuntimeException failure) { diagnostic("surface detach", failure); }
            finally {
                if (surface != null) surface.release();
                surface = null;
                Binder.restoreCallingIdentity(token);
            }
        }

        private void validatePackage(String pkg) {
            if (pkg == null || !pkg.matches("com\\.autonavi\\.[A-Za-z0-9_.]+"))
                throw new SecurityException("Only configured Amap navigation packages are supported");
            try { context.getPackageManager().getApplicationInfo(pkg, 0); }
            catch (PackageManager.NameNotFoundException e) { throw new IllegalArgumentException("Navigation not installed"); }
        }

        private void validateSize(int w, int h, int dpi) {
            if (w < 64 || h < 64 || w > 4096 || h > 4096 || (long) w * h > 8388608L || dpi < 80 || dpi > 640)
                throw new IllegalArgumentException("Display size out of range");
        }

        private void validateMotion(MotionEvent event) {
            int action = event.getActionMasked();
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_MOVE
                    && action != MotionEvent.ACTION_CANCEL && action != MotionEvent.ACTION_POINTER_DOWN
                    && action != MotionEvent.ACTION_POINTER_UP) throw new IllegalArgumentException("Unsupported input action");
            if (event.getPointerCount() < 1 || event.getPointerCount() > 10) throw new IllegalArgumentException("Too many pointers");
            for (int i = 0; i < event.getPointerCount(); i++) {
                float x = event.getX(i), y = event.getY(i);
                if (Float.isNaN(x) || Float.isInfinite(x) || Float.isNaN(y) || Float.isInfinite(y)
                        || x < -width || x > width * 2 || y < -height || y > height * 2)
                    throw new IllegalArgumentException("Invalid navigation coordinates");
            }
        }

        private void prepareInput(int id) {
            inputManager = inputForwarder = null; forwardEvent = injectEvent = setDisplayId = null;
            try {
                Class<?> im = Class.forName("android.hardware.input.InputManager");
                inputManager = im.getMethod("getInstance").invoke(null);
                try {
                    Method create = im.getMethod("createInputForwarder", int.class);
                    inputForwarder = create.invoke(inputManager, id);
                    forwardEvent = create.getReturnType().getMethod("forwardEvent", InputEvent.class);
                    return;
                } catch (ReflectiveOperationException ignored) { }
                setDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
                injectEvent = im.getMethod("injectInputEvent", InputEvent.class, int.class);
            } catch (Exception ignored) { }
        }

        synchronized void clear() {
            cancelBootstrap();
            bootstrapAttempted = false;
            long token = Binder.clearCallingIdentity();
            try { if (display != null) display.release(); }
            catch (RuntimeException ignored) { }
            finally {
                display = null;
                if (surface != null) surface.release();
                surface = null;
                navigationPackage = null;
                lease = 0;
                width = height = densityDpi = 0;
                inputManager = inputForwarder = null; forwardEvent = injectEvent = setDisplayId = null;
                Binder.restoreCallingIdentity(token);
            }
        }
    }
    private NavigationShellMain() { }
}
