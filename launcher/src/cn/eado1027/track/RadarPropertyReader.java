package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Optional Android 9 car API. Car.createCar's default handler delivers events on the main thread. */
final class RadarPropertyReader {
    interface Listener {
        void onSectors(long timestampNs, int[] values);
    }

    private static final int SECTORS = 0x21410fd1;
    private static final String MANAGER = "android.car.hardware.property.CarPropertyManager";
    private final Context context;
    private final Listener listener;
    private Connection active;

    RadarPropertyReader(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void start() {
        if (active != null) return;
        try {
            if (!context.getPackageManager().hasSystemFeature("android.hardware.type.automotive")) return;
            Class<?> type = Class.forName("android.car.Car");
            Connection connection = new Connection();
            active = connection;
            connection.car = type.getMethod("createCar", Context.class, ServiceConnection.class)
                    .invoke(null, context, connection);
            if (connection.car == null) {
                active = null;
                return;
            }
            type.getMethod("connect").invoke(connection.car);
        } catch (Exception | LinkageError unavailable) {
            stop();
        }
    }

    boolean registered() {
        return active != null && active.callback != null;
    }

    void stop() {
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
        Object car, manager, callback;
        Method unregister;

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (active != this) return;
            unsubscribe();
            try {
                manager = car.getClass().getMethod("getCarManager", String.class).invoke(car, "property");
                Class<?> type = Class.forName(MANAGER);
                Class<?> event = Class.forName(MANAGER + "$CarPropertyEventListener");
                Method register = type.getMethod("registerListener", event, int.class, float.class);
                unregister = type.getMethod("unregisterListener", event, int.class);
                callback = Proxy.newProxyInstance(event.getClassLoader(), new Class<?>[]{event}, this::invoke);
                if (!Boolean.TRUE.equals(register.invoke(manager, callback, SECTORS, 0f))) stop();
            } catch (Exception | LinkageError unavailable) {
                stop();
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            unsubscribe();
        }

        void unsubscribe() {
            Object old = callback;
            callback = null;
            try {
                if (old != null) unregister.invoke(manager, old, SECTORS);
            } catch (Exception | LinkageError ignored) { }
            manager = unregister = null;
        }

        private Object invoke(Object self, Method method, Object[] args) {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(self);
                case "equals": return self == args[0];
                case "toString": return "RadarPropertyReader";
                case "onChangeEvent":
                    if (active != this || self != callback || args == null || args.length != 1) break;
                    try {
                        forward(args[0]);
                    } catch (Exception | LinkageError ignored) { }
                    break;
            }
            return null;
        }
    }

    private void forward(Object property) throws Exception {
        Class<?> type = property.getClass();
        if ((Integer) type.getMethod("getPropertyId").invoke(property) != SECTORS
                || (Integer) type.getMethod("getAreaId").invoke(property) != 0
                || (Integer) type.getMethod("getStatus").invoke(property) != 0) return;
        long timestamp = (Long) type.getMethod("getTimestamp").invoke(property);
        Object raw = type.getMethod("getValue").invoke(property);
        if (timestamp <= 0 || !(raw instanceof int[] || raw instanceof Integer[])
                || Array.getLength(raw) != 16) return;
        int[] values = new int[16];
        for (int i = 0; i < values.length; i++) values[i] = (Integer) Array.get(raw, i);
        // Preserve the HAL timestamp even for an immediate, possibly cached initial event.
        listener.onSectors(timestamp, values);
    }
}
