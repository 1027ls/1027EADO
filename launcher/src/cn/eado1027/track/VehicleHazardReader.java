package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only Android 9 car property client. android.car is absent on phones. */
final class VehicleHazardReader {
    interface Callback { void done(Boolean on); }
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Link link;

    private final class Link implements ServiceConnection {
        Object car;
        volatile boolean connected, readable;
        volatile int generation;

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            if (link != this) return;
            generation++;
            connected = true;
            // Verify the read path only. Never use a connection sample to authorize a shift.
            read(null);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            connected = readable = false;
            generation++;
        }
    }

    void start(Context app) {
        if (link != null || !DesktopStartupController.vehicleProfile()) return;
        Link next = new Link();
        try {
            Class<?> type = Class.forName("android.car.Car");
            next.car = type.getMethod("createCar", Context.class, ServiceConnection.class)
                    .invoke(null, app, next);
            if (next.car == null) return;
            link = next;
            type.getMethod("connect").invoke(next.car);
        } catch (Exception | LinkageError unavailable) {
            stop();
            Log.i("EadoReverse", "车身服务连接不可用");
        }
    }

    void stop() {
        Link old = link;
        link = null;
        if (old == null) return;
        try { old.car.getClass().getMethod("disconnect").invoke(old.car); }
        catch (Exception | LinkageError ignored) { }
    }

    boolean available(boolean unknown) {
        Link current = link;
        return current != null && current.connected && (current.readable || unknown);
    }

    void read(Callback callback) {
        Link request = link;
        int version = request == null ? 0 : request.generation;
        worker.execute(() -> {
            Boolean on = null;
            if (request != null && request == link && request.connected && request.generation == version) {
                try {
                    Object car = request.car;
                    Object manager = car.getClass().getMethod("getCarManager", String.class)
                            .invoke(car, "property");
                    Object sample = manager.getClass().getMethod("getProperty", Class.class, int.class, int.class)
                            .invoke(manager, Integer.class, RearAssist.BODY_LIGHT_STATUS, 0);
                    if (sample != null) {
                        Class<?> type = sample.getClass();
                        on = RearAssist.switchValue((Integer) type.getMethod("getPropertyId").invoke(sample),
                                (Integer) type.getMethod("getAreaId").invoke(sample),
                                (Integer) type.getMethod("getStatus").invoke(sample),
                                type.getMethod("getValue").invoke(sample),
                                (Long) type.getMethod("getTimestamp").invoke(sample),
                                SystemClock.elapsedRealtimeNanos());
                    }
                } catch (Exception | LinkageError failure) {
                    Throwable cause = failure.getCause();
                    Log.i("EadoReverse", "灯态读取失败 " +
                            (cause == null ? failure : cause).getClass().getSimpleName());
                }
                if (request != link || !request.connected || request.generation != version) on = null;
                else if (on != null) request.readable = true;
            }
            Log.i("EadoReverse", (callback == null ? "连接检查" : "倒挡复核")
                    + " 双闪=" + (on == null ? "未知" : on ? "开" : "关"));
            if (callback != null) callback.done(on);
        });
    }
}
