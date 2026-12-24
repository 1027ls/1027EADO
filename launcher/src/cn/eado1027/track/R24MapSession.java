package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Client for the UCAR Float API v1.2 overlay. Only the visible map card holds a lease. */
final class R24MapSession {
    static final String PACKAGE = "com.autonavi.minimap";
    static final String AUTH = "com.diandian.mapwindow.HostAuthorizationActivity342";
    private static final String TAG = "EadoR24";
    private static final ComponentName SERVICE = new ComponentName(PACKAGE, "com.marcus.amapphone.UcarFloatProvider33");
    private static final String INTERFACE_PREFIX = "com.marcus.deepalcockpit.floatapi.v1.IFloat";
    private static final ExecutorService IPC = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Rect bounds = new Rect();
    private final Runnable ready;
    interface Status { void change(String code); }
    private final Status status;
    private Link link;
    private boolean night, wanted;
    private boolean scaled;
    // PCT-AL10's per-app compatibility mode can give R24 a 1540x720 display
    // while the launcher keeps 2310x1080. Never infer this from density alone.
    private boolean compatibilityDisplay() {
        if (!"PCT-AL10".equals(android.os.Build.MODEL)) return false;
        android.view.WindowManager wm = (android.view.WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return false;
        android.graphics.Point size = new android.graphics.Point();
        wm.getDefaultDisplay().getRealSize(size);
        return size.x == 2310 && size.y == 1080;
    }
    private int retries;

    static boolean supported(Context c, String pkg) {
        if (!PACKAGE.equals(pkg)) return false;
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(pkg, 0);
            ServiceInfo service = c.getPackageManager().getServiceInfo(SERVICE, 0);
            return p.versionCode == 170623 && "17.05.0.2005-UCAR60-F60-R24".equals(p.versionName)
                    && p.applicationInfo.enabled && service.enabled && service.exported;
        } catch (Exception e) { return false; }
    }

    R24MapSession(Context c, Runnable ready, Status status) {
        context = c.getApplicationContext();
        this.ready = ready;
        this.status = status;
    }

    void show(Rect area) {
        boolean changed = !area.equals(bounds);
        bounds.set(area);
        if (scaled && !compatibilityDisplay()) scaled = false;
        if (!wanted) {
            wanted = true;
            retries = 0;
            connect();
        } else if (changed && link != null) link.apply();
    }

    void theme(boolean dark) {
        if (night == dark) return;
        night = dark;
        if (link != null) link.apply();
    }

    void close() {
        wanted = false;
        ui.removeCallbacks(reconnect);
        disconnect();
    }

    private final Runnable reconnect = this::connect;
    private void connect() {
        if (!wanted || link != null) return;
        status.change("connecting");
        Link next = new Link();
        link = next;
        try {
            next.bound = context.bindService(new Intent().setComponent(SERVICE), next, Context.BIND_AUTO_CREATE);
        } catch (RuntimeException e) { Log.w(TAG, "bind rejected", e); }
        if (!next.bound) next.fail("BIND_FAILED");
        else ui.postDelayed(next.timeout, 12500);
    }

    private void disconnect() {
        Link old = link;
        link = null;
        if (old == null) return;
        ui.removeCallbacks(old.timeout);
        ui.removeCallbacks(old.keepAlive);
        if (old.session != null) transmit(old.session, old.command("close"));
        if (old.bound) {
            try { context.unbindService(old); } catch (IllegalArgumentException ignored) {}
        }
    }

    private final class Link implements ServiceConnection {
        final String id = UUID.randomUUID().toString();
        long seq, generation;
        boolean bound, visible;
        IBinder session;
        final Runnable timeout = () -> fail("TIMEOUT");
        final Runnable keepAlive = new Runnable() {
            @Override public void run() {
                if (link != Link.this || !send(command("heartbeat"))) return;
                ui.postDelayed(this, 1000); // The provider expires inactive hosts after 3 s.
            }
        };

        @Override public void onServiceConnected(ComponentName name, IBinder provider) {
            if (link != this) return;
            final Binder host = new Binder() {
                @Override protected boolean onTransact(int code, Parcel in, Parcel reply, int flags) throws RemoteException {
                    if (code == INTERFACE_TRANSACTION) { reply.writeString(INTERFACE_PREFIX + "Host"); return true; }
                    if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, in, reply, flags);
                    in.enforceInterface(INTERFACE_PREFIX + "Host");
                    if (in.dataAvail() > 65536 || in.readInt() == 0) return false;
                    Bundle event = Bundle.CREATOR.createFromParcel(in);
                    if (id.equals(event.getString("sessionId"))) ui.post(() -> receive(event));
                    return true;
                }
            };
            Bundle request = new Bundle();
            request.putString("hostPackage", context.getPackageName());
            request.putString("sessionId", id);
            request.putInt("major", 1);
            request.putInt("minor", 2);
            IPC.execute(() -> {
                try {
                    IBinder opened = open(provider, request, host);
                    ui.post(() -> {
                        if (opened == null) {
                            // A declined open sends the reason asynchronously to the host.
                            if (link == this) ui.postDelayed(timeout, 1800);
                        } else if (link != this) {
                            transmit(opened, command("close"));
                        } else {
                            session = opened;
                            apply();
                            if (link == this) ui.postDelayed(keepAlive, 1000);
                        }
                    });
                } catch (RemoteException | RuntimeException e) {
                    String reason = e.getMessage();
                    String code = reason != null && reason.startsWith("FLOAT_OPEN:")
                            ? reason.substring("FLOAT_OPEN:".length()) : "OPEN_FAILED";
                    ui.post(() -> fail(code));
                }
            });
        }

        @Override public void onServiceDisconnected(ComponentName name) { fail("DISCONNECTED"); }
        @Override public void onNullBinding(ComponentName name) { fail("BIND_FAILED"); }
        @Override public void onBindingDied(ComponentName name) { fail("DISCONNECTED"); }

        void receive(Bundle event) {
            if (link != this) return;
            String state = event.getString("state", "");
            String code = event.getString("code", "");
            if ("error".equals(event.getString("event")) || "closed".equals(state)) {
                if ("INVALID_BOUNDS".equals(code) && !scaled && session != null && compatibilityDisplay()) {
                    // A rejected rectangle does not consume a session. Retry once, in provider pixels.
                    scaled = true;
                    apply();
                    return;
                }
                fail(code.isEmpty() ? "CLOSED" : code);
            } else if ("visible".equals(state) && event.getLong("generation") == generation
                    && event.getBoolean("frameReady")) {
                ui.removeCallbacks(timeout);
                if (!visible) {
                    visible = true;
                    Log.i(TAG, "frame ready " + bounds.toShortString() + " interactive=" + event.getBoolean("interactive"));
                    status.change("visible");
                    ready.run();
                }
            }
        }
        void fail(String code) {
            if (link != this) return;
            Log.w(TAG, "map session " + code);
            disconnect();
            if (wanted && ("BUSY".equals(code) || "DISCONNECTED".equals(code)
                    || "SESSION_EXPIRED".equals(code)) && retries++ < 2) {
                ui.postDelayed(reconnect, 500L * retries);
            } else status.change(code);
        }
        Bundle command(String op) {
            Bundle msg = new Bundle();
            msg.putString("sessionId", id);
            msg.putLong("seq", ++seq);
            msg.putString("op", op);
            return msg;
        }
        boolean send(Bundle msg) {
            if (session != null && transmit(session, msg)) return true;
            fail("DISCONNECTED");
            return false;
        }
        void apply() {
            if (session == null) return;
            Bundle msg = command("apply");
            msg.putLong("generation", ++generation);
            // 'w' and 'h' are absolute right/bottom coordinates on the default display.
            float factor = scaled ? 2f / 3f : 1f;
            msg.putInt("x", Math.round(bounds.left * factor));
            msg.putInt("y", Math.round(bounds.top * factor));
            msg.putInt("w", Math.round(bounds.right * factor));
            msg.putInt("h", Math.round(bounds.bottom * factor));
            Log.i(TAG, "apply " + bounds.toShortString() + " scale=" + factor);
            msg.putInt("displayId", 0);
            msg.putFloat("r", 0f);
            msg.putBoolean("visible", true);
            msg.putBoolean("interactive", true);
            msg.putString("presentation", "card");
            msg.putString("interactionMode", "normal");
            msg.putString("reason", "normal");
            msg.putString("theme", night ? "dark" : "light");
            msg.putBoolean("chromeVisible", false);
            msg.putInt("targetFps", 0);
            send(msg);
        }
    }

    private static IBinder open(IBinder remote, Bundle msg, Binder host) throws RemoteException {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeInterfaceToken(INTERFACE_PREFIX + "Provider");
            in.writeInt(1);
            msg.writeToParcel(in, 0);
            in.writeStrongBinder(host);
            if (!remote.transact(IBinder.FIRST_CALL_TRANSACTION + 1, in, out, 0)) throw new RemoteException();
            out.readException();
            return out.readStrongBinder();
        } finally { out.recycle(); in.recycle(); }
    }
    private static boolean transmit(IBinder remote, Bundle msg) {
        Parcel in = Parcel.obtain();
        try {
            in.writeInterfaceToken(INTERFACE_PREFIX + "Session");
            in.writeInt(1);
            msg.writeToParcel(in, 0);
            return remote.transact(IBinder.FIRST_CALL_TRANSACTION, in, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException e) { return false; }
        finally { in.recycle(); }
    }
}
