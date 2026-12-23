package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Optional, read-only Android 9 car API. Car.createCar delivers callbacks on the main thread. */
final class RadarPropertyReader {
    interface Listener {
        void onSectors(long timestampNs, int[] values);
    }

    private static final String TAG = "EadoRadar";
    private static final int SECTORS = 0x21410fd1;
    private static final String SENSOR = "android.car.hardware.CarSensorManager";
    private static final String PROPERTY = "android.car.hardware.property.CarPropertyManager";
    private static final long CONNECT_MS = 8000L, FIRST_RETRY_MS = 4000L, MAX_RETRY_MS = 60000L;
    private static final long FIRST_FRAME_MS = 20000L;
    private final Context context;
    private final Listener listener;
    private final RadarSignals.Recorder recorder;
    private Connection active;
    private String lastFailure;
    private long nextAttempt, retryMs = FIRST_RETRY_MS;

    RadarPropertyReader(Context context, Listener listener, RadarSignals.Recorder recorder) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.recorder = recorder;
    }

    private void trace(String kind, long value) {
        if (recorder != null) recorder.record(kind, 0L, Long.toString(value));
    }

    // Called by Engine's existing D-gear refresh. No detached reconnect task can outlive D.
    void start() {
        long now = SystemClock.elapsedRealtime();
        if (active != null) {
            if (!active.registered && now - active.startedAt >= CONNECT_MS) fail("TIMEOUT", null);
            else if (active.registered && !active.received && now - active.startedAt >= FIRST_FRAME_MS)
                fail("NO_FRAME", null);
            return;
        }
        if (now < nextAttempt) return;
        try {
            if (!context.getPackageManager().hasSystemFeature("android.hardware.type.automotive")) {
                nextAttempt = Long.MAX_VALUE;
                lastFailure = "NO_FEATURE";
                trace("D_SUB_NO_FEATURE", 0);
                return;
            }
            Class<?> type = Class.forName("android.car.Car");
            Connection connection = new Connection();
            active = connection;
            trace("D_SUB_CONNECT", 0);
            connection.car = type.getMethod("createCar", Context.class, ServiceConnection.class)
                    .invoke(null, context, connection);
            if (connection.car == null) {
                fail("CREATE", null);
                return;
            }
            type.getMethod("connect").invoke(connection.car);
        } catch (Exception | LinkageError unavailable) {
            fail("BIND", unavailable);
        }
    }

    boolean registered() {
        // The service can return success without starting a listener. This firmware
        // sends an initial (often cached) frame when a readable subscription is live.
        return active != null && active.registered && active.received;
    }

    String status() {
        if (registered()) return "16 区已订阅";
        if (active != null) return active.registered ? "16 区等候首帧" : "16 区连接中";
        if ("DENIED".equals(lastFailure)) return "系统未授权读取 16 区";
        if ("API".equals(lastFailure) || "NO_FEATURE".equals(lastFailure)) return "未提供 16 区接口";
        if (lastFailure != null) return "16 区等待重连";
        return "16 区未连接";
    }

    private void fail(String stage, Throwable error) {
        if (error instanceof InvocationTargetException) error = error.getCause();
        // A policy denial or absent framework is not a transient service outage.
        if (error instanceof SecurityException) stage = "DENIED";
        else if (error instanceof ClassNotFoundException || error instanceof NoSuchMethodException
                || error instanceof LinkageError) stage = "API";
        lastFailure = stage;
        boolean blocked = "DENIED".equals(stage) || "API".equals(stage);
        nextAttempt = blocked ? Long.MAX_VALUE : SystemClock.elapsedRealtime() + retryMs;
        trace("D_SUB_" + stage, blocked ? 0 : retryMs);
        Log.w(TAG, "16-zone " + stage + (error == null ? "" : " " + error.getClass().getSimpleName()));
        retryMs = Math.min(MAX_RETRY_MS, retryMs * 2);
        disconnect();
    }

    // A shift out of D is not a change of vehicle permissions. Keep a confirmed
    // denial until Engine.stop(), but never retain a connection outside D.
    void pause() {
        if ("DENIED".equals(lastFailure)) disconnect();
        else stop();
    }

    void stop() {
        lastFailure = null;
        nextAttempt = 0L;
        retryMs = FIRST_RETRY_MS;
        disconnect();
    }

    private void disconnect() {
        Connection old = active;
        active = null;
        if (old == null) return;
        old.unsubscribe();
        if (old.car == null) return;
        try {
            old.car.getClass().getMethod("disconnect").invoke(old.car);
        } catch (Exception | LinkageError ignored) { }
    }

    private final class Connection implements ServiceConnection {
        final long startedAt = SystemClock.elapsedRealtime();
        Object car, manager, callback;
        Method unregister;
        boolean registered, received;

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (active != this) return;
            unsubscribe();
            try {
                // This head unit exposes the radar vector as a named CarSensorManager
                // sensor. Only fall back on devices lacking that API, never on denial.
                Method get = car.getClass().getMethod("getCarManager", String.class);
                if (hasRadarSensor()) manager = get.invoke(car, "sensor");
                boolean sensor = manager != null;
                if (!sensor) manager = get.invoke(car, "property");
                if (manager == null || !subscribe(sensor)) {
                    fail("REJECTED", null);
                    return;
                }
                registered = true;
                trace(sensor ? "D_SUB_SENSOR" : "D_SUB_PROPERTY", 1);
            } catch (Exception | LinkageError unavailable) {
                fail("REGISTER", unavailable);
            }
        }

        private boolean hasRadarSensor() throws IllegalAccessException {
            try {
                return Class.forName(SENSOR).getField("SENSOR_DRIVE_RADAR_OBSTACLE_DISTANCE_INFO")
                        .getInt(null) == SECTORS;
            } catch (ClassNotFoundException | NoSuchFieldException missing) {
                return false;
            }
        }

        private boolean subscribe(boolean sensor) throws Exception {
            Class<?> type = manager.getClass();
            Class<?> event = Class.forName(sensor ? SENSOR + "$OnSensorChangedListener"
                    : PROPERTY + "$CarPropertyEventListener");
            Method register = type.getMethod("registerListener", event, int.class, sensor ? int.class : float.class);
            unregister = type.getMethod("unregisterListener", event, int.class);
            callback = Proxy.newProxyInstance(event.getClassLoader(), new Class<?>[]{event}, this::invoke);
            if (sensor) {
                int uiRate = type.getField("SENSOR_RATE_UI").getInt(null);
                return Boolean.TRUE.equals(register.invoke(manager, callback, SECTORS, uiRate));
            }
            return Boolean.TRUE.equals(register.invoke(manager, callback, SECTORS, 0f));
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            if (active == this) fail("DISCONNECTED", null);
        }

        void unsubscribe() {
            Object old = callback;
            callback = null;
            if (registered && old != null) {
                try { unregister.invoke(manager, old, SECTORS); }
                catch (Exception | LinkageError ignored) { }
            }
            registered = received = false;
            manager = unregister = null;
        }

        private Object invoke(Object self, Method method, Object[] args) {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(self);
                case "equals": return self == args[0];
                case "toString": return "RadarPropertyReader";
                case "onErrorEvent":
                    if (active == this && self == callback) fail("EVENT_ERROR", null);
                    break;
                case "onSensorChanged":
                case "onChangeEvent":
                    if (active != this || self != callback || args == null || args.length != 1 || args[0] == null) break;
                    try {
                        if (forward(args[0], "onSensorChanged".equals(method.getName())) && !received) {
                            received = true;
                            retryMs = FIRST_RETRY_MS;
                            trace("D_SUB_FIRST_FRAME", 1);
                        }
                    } catch (Exception | LinkageError invalid) {
                        fail("CALLBACK", invalid);
                    }
                    break;
            }
            return null;
        }
    }

    private boolean forward(Object event, boolean sensor) throws Exception {
        Class<?> type = event.getClass();
        long timestamp;
        Object raw;
        if (sensor) {
            if (type.getField("sensorType").getInt(event) != SECTORS || type.getField("areaId").getInt(event) != 0)
                return false;
            timestamp = type.getField("timestamp").getLong(event);
            raw = type.getField("intValues").get(event);
        } else {
            if ((Integer) type.getMethod("getPropertyId").invoke(event) != SECTORS
                    || (Integer) type.getMethod("getAreaId").invoke(event) != 0
                    || (Integer) type.getMethod("getStatus").invoke(event) != 0) return false;
            timestamp = (Long) type.getMethod("getTimestamp").invoke(event);
            raw = type.getMethod("getValue").invoke(event);
        }
        if (timestamp <= 0) return false;
        int[] values;
        if (raw instanceof int[]) {
            values = (int[]) raw;
            if (values.length != 16) return false;
        } else if (raw instanceof Object[] && ((Object[]) raw).length == 16) {
            values = new int[16];
            for (int i = 0; i < values.length; i++) {
                Object value = ((Object[]) raw)[i];
                if (!(value instanceof Integer)) return false;
                values[i] = (Integer) value;
            }
        } else return false;
        // An initial event may be cached. Only RadarSignals can decide whether it is fresh.
        listener.onSectors(timestamp, values);
        return true;
    }
}
