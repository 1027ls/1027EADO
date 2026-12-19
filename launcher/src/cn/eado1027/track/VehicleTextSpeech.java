package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

import java.util.UUID;

import cn.eado1027.track.VoiceQueuePolicy.Result;

/** Client for the factory-installed iFlytek voice session on supported head units. */
final class VehicleTextSpeech {
    interface Listener {
        boolean canStart();
        void onStarted();
        void onFinished(Result result, boolean started);
    }

    private static final ComponentName COMPONENT = new ComponentName(
            "com.iflytek.cutefly.speechclient.hmi",
            "com.iflytek.autofly.voicecoreservice.tts.TtsService");
    private static final String SERVICE = "com.iflytek.autofly.voicecore.aidl.ITtsSvc";
    private static final String CALLBACK = "com.iflytek.autofly.voicecore.aidl.ITtsStateListener";
    private static final int CREATE = 1, START = 3, STOP = 5, DESTROY = 7;
    private static final int BEGIN = 1, COMPLETE = 2, INTERRUPTED = 3, PROGRESS = 4;
    private static final int MEDIA_STREAM = 3;
    private static final long BIND_TIMEOUT_MS = 900L, START_TIMEOUT_MS = 600L, PLAY_TIMEOUT_MS = 10000L;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread workerThread = new HandlerThread("EadoVehicleTextSpeech");
    private Handler worker;
    private IBinder service;
    private Request current;
    private boolean bound, released;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!released && bound && COMPONENT.equals(name)) {
                service = binder;
                if (current != null) begin(current, binder);
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            loseBinding();
        }

        @Override public void onBindingDied(ComponentName name) { loseBinding(); }
        @Override public void onNullBinding(ComponentName name) { loseBinding(); }
    };

    VehicleTextSpeech(Context context) {
        Context application = context.getApplicationContext();
        app = application == null ? context : application;
    }

    boolean speak(String text, int volume, Listener listener) {
        if (Looper.myLooper() != Looper.getMainLooper() || released
                || current != null || listener == null || text == null) return false;
        String phrase = text.trim().replace('[', '［').replace(']', '］');
        if (phrase.isEmpty() || phrase.length() > 120) return false;
        if (!bound && !isAvailable()) return false;

        // The factory service applies its default parameters before the phrase.
        // Scope volume to this phrase instead of changing the shared music stream.
        String tagged = "[v" + Math.max(1, Math.min(5, volume)) + "]" + phrase;
        Request request = new Request(tagged, listener);
        current = request;
        if (!bound) {
            try {
                bound = app.bindService(new Intent("com.iflytek.autofly.TtsService").setComponent(COMPONENT),
                        connection, Context.BIND_AUTO_CREATE);
            } catch (RuntimeException unavailable) {
                bound = false;
            }
            if (!bound) {
                current = null;
                return false;
            }
        }
        main.postDelayed(request.timeout, service == null ? BIND_TIMEOUT_MS : START_TIMEOUT_MS);
        if (service != null) begin(request, service);
        return true;
    }

    private boolean isAvailable() {
        try {
            ServiceInfo info = app.getPackageManager().getServiceInfo(COMPONENT, 0);
            ApplicationInfo owner = info.applicationInfo;
            return owner != null && (owner.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                    && owner.enabled && info.enabled && info.exported
                    && (info.permission == null
                    || app.checkCallingOrSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    private void begin(Request request, IBinder binder) {
        if (request.submitted || released) return;
        request.submitted = true;
        if (worker == null) {
            workerThread.start();
            worker = new Handler(workerThread.getLooper());
        }
        // CREATE, cancellation and destruction run in order on the same worker.
        // A replacement never needs to wait for a separate retry while the old call unwinds.
        worker.post(() -> {
            try {
                if (request.cancelled || !SERVICE.equals(binder.getInterfaceDescriptor())) {
                    main.post(() -> finish(request, Result.FAILED));
                    return;
                }
                if (call(binder, CREATE, request) != 0) {
                    main.post(() -> finish(request, Result.FAILED));
                    return;
                }
                request.session = binder;
                // Binding can outlast a short-lived alert. Recheck at the last possible point.
                if (request.cancelled) return;
                if (!request.listener.canStart()) {
                    main.post(() -> finish(request, Result.STALE));
                } else if (!request.cancelled && call(binder, START, request) != 0) {
                    main.post(() -> finish(request, Result.FAILED));
                }
            } catch (RemoteException | RuntimeException unavailable) {
                main.post(() -> finish(request, Result.FAILED));
            }
        });
    }

    private static int call(IBinder binder, int method, Request request) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE);
            data.writeInt(1);
            data.writeString(request.id);
            if (method == CREATE) {
                data.writeInt(MEDIA_STREAM);
                data.writeStrongBinder(request.callback);
            } else if (method == START) {
                data.writeString(request.text);
            }
            if (!binder.transact(method, data, reply, 0)) return -1;
            reply.readException();
            return reply.readInt();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void started(Request request) {
        if (current != request || released || request.started) return;
        request.started = true;
        main.removeCallbacks(request.timeout);
        main.postDelayed(request.timeout, PLAY_TIMEOUT_MS);
        request.listener.onStarted();
    }

    private void finish(Request request, Result result) {
        if (current != request || released) return;
        current = null;
        dispose(request, result != Result.COMPLETE && result != Result.INTERRUPTED);
        if (result == Result.TIMEOUT && service == null) unbind();
        request.listener.onFinished(result, request.started);
    }

    /** Superseded by a newer event. Do not send a failure callback or initiate a retry. */
    void cancelCurrent() {
        if (current == null) return;
        Request old = current;
        current = null;
        dispose(old, true);
    }

    private void dispose(Request request, boolean stop) {
        request.cancelled = true;
        main.removeCallbacks(request.timeout);
        if (!request.submitted || worker == null) return;
        worker.post(() -> {
            IBinder binder = request.session;
            if (binder == null) return;
            if (stop) {
                try { call(binder, STOP, request); }
                catch (RemoteException | RuntimeException ignored) { }
            }
            try { call(binder, DESTROY, request); }
            catch (RemoteException | RuntimeException ignored) { }
        });
    }

    private void loseBinding() {
        unbind();
        if (current != null) finish(current, Result.DISCONNECTED);
    }

    private void unbind() {
        service = null;
        if (!bound) return;
        bound = false;
        try { app.unbindService(connection); }
        catch (RuntimeException ignored) { }
    }

    void release() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::release);
            return;
        }
        if (released) return;
        released = true;
        if (current != null) {
            dispose(current, true);
            current = null;
        }
        unbind();
        if (worker != null) worker.post(workerThread::quit);
    }

    private final class Request {
        final String id = app.getPackageName() + ":" + UUID.randomUUID();
        final String text;
        final Listener listener;
        final Runnable timeout = () -> finish(this, Result.TIMEOUT);
        final IBinder callback = new Binder() {
            @Override protected boolean onTransact(int method, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (method == INTERFACE_TRANSACTION) {
                    if (reply != null) reply.writeString(CALLBACK);
                    return true;
                }
                if (method < BEGIN || method > PROGRESS) return super.onTransact(method, data, reply, flags);
                data.enforceInterface(CALLBACK);
                if (method == PROGRESS) {
                    data.readInt();
                    data.readInt();
                } else if (method == BEGIN) {
                    main.post(() -> started(Request.this));
                } else {
                    Result result = method == COMPLETE ? Result.COMPLETE : Result.INTERRUPTED;
                    main.post(() -> finish(Request.this, result));
                }
                if (reply != null) reply.writeNoException();
                return true;
            }
        };
        boolean submitted, started;
        volatile boolean cancelled;
        IBinder session;

        Request(String text, Listener listener) {
            this.text = text;
            this.listener = listener;
        }
    }
}
