package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

/** Owns only the selected Kuwo engine's temporary gain, never a system stream volume.
 * Main-thread callers supply a confirmed content type and a real navigation speech signal.
 * 1.0 restores Kuwo's native default L/R gain; its public API cannot read a custom old gain.
 */
public final class KuwoDuckingGain {
    private static final String TAG = "EadoDucking";
    private static final String PACKAGE = "cn.etouch.ecalendar.chancar";
    private static final String DESCRIPTOR = "cn.kuwo.service.remote.AIDLPlayContentInterface";
    private static final float DUCK_RATE = .35f, NORMAL_RATE = 1f;
    private static final long BIND_TIMEOUT_MS = 4000L, RETRY_MS = 1000L, MAX_DUCK_MS = 12000L;
    // Only the audio worker touches these flags. A rebind to the same engine
    // must complete an outstanding restore, including a lost transaction reply.
    // Kuwo accepts a gain synchronously and can apply the same change again
    // on a handler. Confirm a quiet restore once after that queue settles.
    private static final long SETTLE_MS = 850L;
    private final boolean[] pendingRestore = new boolean[5];
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread engine = new HandlerThread("EADO-Kuwo-gain");
    private final Handler work;
    private volatile Connection current;
    private volatile int target;
    private volatile boolean ducked, released;
    private volatile long revision, gainRevision;
    private long lastSpeechAt, retryRevision;
    private int attempts;
    private boolean retryScheduled;

    private final Runnable expiry = new Runnable() {
        @Override public void run() {
            if (released || !ducked) return;
            long remaining = MAX_DUCK_MS - (SystemClock.elapsedRealtime() - lastSpeechAt);
            if (remaining > 0) { main.postDelayed(this, remaining); return; }
            Log.w(TAG, "speech lease expired; restoring default gain");
            setDucked(false);
        }
    };
    private final Runnable retry = new Runnable() {
        @Override public void run() {
            retryScheduled = false;
            if (!released && target != 0 && revision == retryRevision) ensureConnection();
        }
    };

    public KuwoDuckingGain(Context context) {
        requireMain();
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
        engine.start(); work = new Handler(engine.getLooper());
    }

    /** 1=verified music, 4=verified chapter, 0/unknown=no target. */
    public void setTarget(int type) {
        requireMain();
        if (released) return;
        int next = type == 1 || type == 4 ? type : 0;
        if (target == next) return;
        revision++; gainRevision++; target = next; attempts = 0; cancelRetry();
        Connection old = current; current = null; retire(old);
        ensureConnection();
    }

    /** Repeated true renews the bounded speech lease without repeating a volume write. */
    public void setDucked(boolean value) {
        requireMain();
        if (released) return;
        if (value) {
            lastSpeechAt = SystemClock.elapsedRealtime();
            main.removeCallbacks(expiry); main.postDelayed(expiry, MAX_DUCK_MS);
            if (!ducked) {
                ducked = true; gainRevision++;
                if (!retryScheduled && current == null) attempts = 0;
                queueLower(current);
            }
            ensureConnection();
        } else {
            main.removeCallbacks(expiry);
            if (!ducked) return;
            ducked = false; gainRevision++;
            final Connection connection = current;
            final long request = gainRevision;
            if (connection != null) work.post(new Runnable() {
                @Override public void run() {
                    if (isCurrent(connection) && !ducked && gainRevision == request) restore(connection);
                }
            });
        }
    }

    public void release() {
        requireMain();
        if (released) return;
        released = true; ducked = false; target = 0; revision++; gainRevision++;
        main.removeCallbacks(expiry); cancelRetry();
        Connection old = current; current = null; retire(old);
        // Restore jobs already queued remain ahead of shutdown; there is no main-thread join.
        work.post(new Runnable() {
            @Override public void run() {
                if (Build.VERSION.SDK_INT >= 18) engine.quitSafely(); else engine.quit();
            }
        });
    }

    private void ensureConnection() {
        if (released || target == 0 || current != null || retryScheduled || attempts >= 2) return;
        final Connection connection = new Connection(target, revision);
        current = connection; attempts++;
        try {
            ServiceInfo info = app.getPackageManager().getServiceInfo(connection.component, 0);
            if (!info.enabled || !info.applicationInfo.enabled || !info.exported
                    || (info.permission != null && !info.permission.isEmpty()
                    && app.checkCallingOrSelfPermission(info.permission) != PackageManager.PERMISSION_GRANTED)) {
                failed(connection, "endpoint unavailable"); return;
            }
            connection.bound = app.bindService(new android.content.Intent().setComponent(connection.component),
                    connection, Context.BIND_AUTO_CREATE);
            if (!connection.bound) { failed(connection, "bind rejected"); return; }
            main.postDelayed(connection.timeout, BIND_TIMEOUT_MS);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            failed(connection, "bind failed");
        }
    }

    private boolean isCurrent(Connection connection) {
        return !released && current == connection && !connection.retired
                && target == connection.type && revision == connection.owner;
    }

    private void queueLower(final Connection connection) {
        if (connection == null || connection.binder == null || !isCurrent(connection) || !ducked) return;
        final IBinder binder = connection.binder;
        final long request = gainRevision;
        if (!work.post(new Runnable() {
            @Override public void run() { lower(connection, binder, request); }
        })) failed(connection, "gain worker unavailable");
    }

    private void lower(final Connection connection, final IBinder binder, long request) {
        if (!isCurrent(connection) || !ducked || gainRevision != request) return;
        try {
            if (!binder.isBinderAlive() || !DESCRIPTOR.equals(binder.getInterfaceDescriptor()))
                throw new IllegalStateException("Unexpected endpoint");
            if (!isCurrent(connection) || !ducked || gainRevision != request) return;
            // Mark before transact: a failed reply does not prove the write was not applied.
            pendingRestore[connection.type] = true;
            rate(binder, connection.type, DUCK_RATE);
            Log.i(TAG, "gain request acknowledged type=" + connection.type + " rate=0.35");
        } catch (Exception unavailable) {
            restore(connection);
            main.post(new Runnable() {
                @Override public void run() { failed(connection, "gain request failed"); }
            });
        }
    }

    private void failed(Connection connection, String reason) {
        requireMain();
        if (current != connection) { retire(connection); return; }
        current = null; retire(connection);
        Log.w(TAG, reason + " type=" + connection.type);
        if (!released && target == connection.type && attempts < 2) {
            retryRevision = revision; retryScheduled = true;
            main.removeCallbacks(retry); main.postDelayed(retry, RETRY_MS);
        }
    }

    private void retire(final Connection connection) {
        if (connection == null || connection.retired) return;
        connection.retired = true; main.removeCallbacks(connection.timeout);
        if (!work.post(new Runnable() {
            @Override public void run() {
                restore(connection);
                main.post(new Runnable() {
                    @Override public void run() { unbind(connection); }
                });
            }
        })) unbind(connection);
    }

    private void restore(Connection connection) {
        restore(connection, gainRevision, 0);
    }

    /** Only retry on the same quiet engine. Never lift a later announcement. */
    private void restore(final Connection connection, final long request, final int attempt) {
        if (!pendingRestore[connection.type]) return;
        IBinder binder = connection.binder;
        if (binder == null) return;
        try {
            if (!binder.isBinderAlive() || !DESCRIPTOR.equals(binder.getInterfaceDescriptor()))
                throw new IllegalStateException("Unexpected endpoint");
            rate(binder, connection.type, NORMAL_RATE);
            pendingRestore[connection.type] = false;
            Log.i(TAG, "default gain request acknowledged type=" + connection.type + " rate=1.0");
            if (isCurrent(connection) && !ducked && request == gainRevision) {
                work.postDelayed(() -> {
                    if (!isCurrent(connection) || ducked || request != gainRevision
                            || connection.binder != binder || pendingRestore[connection.type]) return;
                    try {
                        if (binder.isBinderAlive() && DESCRIPTOR.equals(binder.getInterfaceDescriptor())) {
                            rate(binder, connection.type, NORMAL_RATE);
                            Log.i(TAG, "settled gain type=" + connection.type + " rate=1.0");
                        }
                    } catch (Exception lost) {
                        Log.w(TAG, "settled gain unavailable type=" + connection.type);
                    }
                }, SETTLE_MS);
            }
        } catch (Exception unavailable) {
            Log.w(TAG, "restore unavailable type=" + connection.type + " attempt=" + (attempt + 1));
            if (attempt < 3 && isCurrent(connection) && !ducked && request == gainRevision) {
                work.postDelayed(() -> {
                    if (isCurrent(connection) && !ducked && request == gainRevision)
                        restore(connection, request, attempt + 1);
                }, 200L << attempt);
            }
        }
    }

    private static void rate(IBinder binder, int type, float value) throws Exception {
        Parcel request = Parcel.obtain(), reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(DESCRIPTOR);
            request.writeInt(type); request.writeFloat(value);
            if (!binder.transact(23, request, reply, 0)) throw new IllegalStateException("Gain setter unavailable");
            reply.readException();
        } finally { request.recycle(); reply.recycle(); }
    }

    private void unbind(Connection connection) {
        requireMain();
        if (!connection.bound) return;
        connection.bound = false;
        try { app.unbindService(connection); } catch (RuntimeException ignored) { }
    }
    private void cancelRetry() {
        retryScheduled = false; main.removeCallbacks(retry);
    }
    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Use the UI thread");
    }

    private final class Connection implements ServiceConnection {
        final int type;
        final long owner;
        final ComponentName component;
        volatile IBinder binder;
        volatile boolean retired;
        boolean bound;
        final Runnable timeout = new Runnable() {
            @Override public void run() { if (current == Connection.this && binder == null)
                failed(Connection.this, "bind timeout"); }
        };
        Connection(int type, long owner) {
            this.type = type; this.owner = owner;
            component = new ComponentName(PACKAGE, type == 4
                    ? "cn.kuwo.changtingkit.service.RemoteService" : "cn.kuwo.service.remote.RemoteService");
        }
        @Override public void onServiceConnected(ComponentName name, final IBinder service) {
            binder = service; main.removeCallbacks(timeout);
            if (!isCurrent(this) || service == null) { failed(this, "late or null connection"); return; }
            if (ducked) queueLower(this);
            else {
                final long request = gainRevision;
                work.post(() -> {
                    if (isCurrent(this) && !ducked && request == gainRevision) restore(this);
                });
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) { failed(this, "endpoint disconnected"); }
        @Override public void onBindingDied(ComponentName name) { failed(this, "endpoint died"); }
        @Override public void onNullBinding(ComponentName name) { failed(this, "endpoint returned no binder"); }
    }
}
