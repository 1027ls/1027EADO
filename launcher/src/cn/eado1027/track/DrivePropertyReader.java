package cn.eado1027.track;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import static cn.eado1027.track.DriveInstruments.*;

/** One read-only connection while the home panel is visible. No binder polling or car writes. */
final class DrivePropertyReader {
    private final Context app;
    private final DriveInstruments sink;
    private volatile Session active;
    private HandlerThread worker;
    private Handler io;
    private long nextTry;
    private volatile String status="等待车辆";
    private boolean enabled;
    DrivePropertyReader(Context context,DriveInstruments instruments) {
        app=context.getApplicationContext();
        sink=instruments;
    }
    String status() { return status; }
    void start() {
        if (enabled) return;
        enabled=true;
        sink.begin(SystemClock.elapsedRealtime());
        nextTry=0;
        connect();
    }
    void connect() {
        if (!enabled) return;
        long now=SystemClock.elapsedRealtime();
        Session old=active;
        if (old!=null) {
            if (!old.ready && now-old.at>8000) disconnected(old);
            else if (old.ready) old.checkStreams(now);
            return;
        }
        if (now<nextTry) return;
        try {
            Class<?> type=Class.forName("android.car.Car");
            if (worker==null) {
                worker=new HandlerThread("EADO-instruments");
                worker.start();
                io=new Handler(worker.getLooper());
            }
            Session s=new Session(io);
            active=s;
            status="连接车辆中";
            io.post(() -> s.open(type));
        } catch (ClassNotFoundException | LinkageError unavailable) {
            nextTry=Long.MAX_VALUE;
            status="无车辆接口";
        }
    }
    private void disconnected(Session s) {
        if (active!=s) return;
        active=null;
        sink.begin(SystemClock.elapsedRealtime());
        nextTry=SystemClock.elapsedRealtime()+15000;
        status="车辆服务未连接";
        s.queue.post(s::close);
    }
    void stop() {
        if (!enabled) return;
        enabled=false;
        Session s=active;
        active=null;
        if (s!=null) s.queue.post(s::close);
        if (worker!=null) {
            if (android.os.Build.VERSION.SDK_INT>=18) worker.quitSafely();
            else { HandlerThread old=worker; io.post(old::quit); }
        }
        worker=null;
        io=null;
        sink.stop();
    }
    void refreshBelts() {
        Session s = active;
        if (s != null) s.queue.post(() -> s.readBelts(s.backup));
    }
    private final class Session implements ServiceConnection {
        final Handler queue;
        final Handler main=new Handler(android.os.Looper.getMainLooper());
        final long at=SystemClock.elapsedRealtime();
        final ArrayList<Runnable> cleanup=new ArrayList<>();
        Object car;
        volatile boolean ready;
        // A few vendor cabin managers report success even for unsupported IDs.
        // Try the standard manager once per silent stream, keeping the original
        // listener available in case the vendor starts reporting later.
        private final int[] continuous={CLUSTER,DISPLAY,BUS,ENGINE,RPM,PEDAL};
        private final long[] silentSince=new long[continuous.length];
        private Object backup;
        void checkStreams(long now) {
            if (backup==null) return;
            for (int i=0;i<continuous.length;i++) {
                if (silentSince[i]<0) continue;
                final int id=continuous[i];
                if (sink.recentCallback(id,now)) silentSince[i]=now;
                else if (now-silentSince[i]>=3000) {
                    silentSince[i]=-1;
                    queue.post(() -> {
                        if (active==this) register(backup,false,id);
                    });
                }
            }
        }
        Session(Handler queue) { this.queue=queue; }
        void open(Class<?> type) {
            if (active!=this) return;
            try {
                car=type.getMethod("createCar",Context.class,ServiceConnection.class).invoke(null,app,this);
                if (car==null) throw new IllegalStateException();
                type.getMethod("connect").invoke(car);
            } catch (Exception | LinkageError ignored) { main.post(() -> disconnected(this)); }
        }
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (active==this) queue.post(this::subscribe);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            main.post(() -> disconnected(this));
        }
        private Object manager(String name) {
            try { return car.getClass().getMethod("getCarManager",String.class).invoke(car,name); }
            catch (Exception | LinkageError ignored) { return null; }
        }
        private void subscribe() {
            if (active!=this || ready) return;
            Object cabin=manager("cabin"), property=manager("property");
            boolean speed=false, rpm=false;
            backup=property;
            java.util.Arrays.fill(silentSince,-1);
            for (int id:new int[]{CLUSTER,DISPLAY,BUS,VALID,ENGINE,RPM,GEAR,LEFT,RIGHT,HAZARD,PEDAL,FYT_BRAKE}) {
                if (id==FYT_BRAKE && !sink.useFytBrake) continue;
                if (active!=this) return;
                // Each unsupported vendor ID must fail independently of all other signals.
                boolean primary=register(cabin,true,id);
                boolean ok=primary || register(property,false,id);
                if (primary) {
                    for (int i=0;i<continuous.length;i++)
                        if (continuous[i]==id) silentSince[i]=SystemClock.elapsedRealtime();
                }
                if (id==CLUSTER || id==DISPLAY || id==BUS) speed|=ok;
                if (id==ENGINE || id==RPM) rpm|=ok;
            }
            readBelts(property);
            if (active==this) {
                ready=true;
                status=(speed?"车速已订阅":"车速未订阅")+" · "+(rpm?"转速已订阅":"转速未订阅");
            }
        }
        private void readBelts(Object property) {
            if (active==this && property!=null && DesktopStartupController.vehicleProfile()
                    && Engine.get(app).beltDetectionEnabled()) {
                for (int seat=0; seat<2 && active==this; seat++) {
                    long at=SystemClock.elapsedRealtime();
                    try {
                        Object sample=property.getClass().getMethod("getProperty",Class.class,int.class,int.class)
                                .invoke(property,Integer.class,FrontBelts.PROPERTY,seat);
                        if (sample==null || active!=this) continue;
                        Class<?> type=sample.getClass();
                        if ((Integer)type.getMethod("getStatus").invoke(sample)!=0
                                || (Integer)type.getMethod("getPropertyId").invoke(sample)!=FrontBelts.PROPERTY
                                || (Integer)type.getMethod("getAreaId").invoke(sample)!=seat) continue;
                        Object value=type.getMethod("getValue").invoke(sample);
                        if (value instanceof Integer) Engine.get(app).initialBelt(seat,(Integer)value,at);
                    } catch (Exception | LinkageError ignored) { /* OEM logs remain authoritative. */ }
                }
            }
        }
        private boolean register(Object manager,boolean cabin,int id) {
            if (manager==null) return false;
            try {
                Class<?> type=manager.getClass();
                ClassLoader loader=type.getClassLoader();
                if (loader==null) loader=app.getClassLoader();
                Class<?> callback;
                Method add;
                Object[] params;
                if (cabin) {
                    callback=Class.forName("android.car.hardware.cabin.CarCabinManager$CarCabinEventCallback",false,loader);
                    add=type.getMethod("registerCallback",callback,int[].class);
                    params=new Object[]{null,new int[]{id}};
                } else {
                    String base="android.car.hardware.property.CarPropertyManager$";
                    try {
                        callback=Class.forName(base+"CarPropertyEventCallback",false,loader);
                        add=type.getMethod("registerCallback",callback,int.class,float.class);
                    } catch (ClassNotFoundException | NoSuchMethodException old) {
                        callback=Class.forName(base+"CarPropertyEventListener",false,loader);
                        add=type.getMethod("registerListener",callback,int.class,float.class);
                    }
                    float rate=id==PEDAL ? 10f : (id==BUS || id==DISPLAY || id==RPM || id==CLUSTER || id==ENGINE) ? 5f : 0f;
                    params=new Object[]{null,id,rate};
                }
                String remove=add.getName().equals("registerListener")?"unregisterListener":"unregisterCallback";
                Method release;
                try { release=type.getMethod(remove,callback); }
                catch (NoSuchMethodException missing) {
                    release=type.getMethod(remove,callback,cabin?int[].class:int.class);
                }
                Method unregister=release;
                Object proxy=Proxy.newProxyInstance(loader,new Class<?>[]{callback},(self,m,args) -> {
                    switch (m.getName()) {
                        case "equals": return self==args[0];
                        case "hashCode": return System.identityHashCode(self);
                        case "toString": return "DashboardListener";
                        case "onChangeEvent":
                            if (active==this && args!=null && args.length>0 && args[0]!=null)
                                receive(id,args[0]);
                            break;
                    }
                    return null;
                });
                params[0]=proxy;
                if (Boolean.FALSE.equals(add.invoke(manager,params))) return false;
                cleanup.add(() -> {
                    try {
                        if (unregister.getParameterTypes().length==1) unregister.invoke(manager,proxy);
                        else unregister.invoke(manager,proxy,params[1]);
                    } catch (Exception | LinkageError ignored) { }
                });
                return true;
            } catch (Exception | LinkageError ignored) { return false; }
        }
        private void receive(int expected,Object event) {
            try {
                Class<?> t=event.getClass();
                if ((Integer)t.getMethod("getPropertyId").invoke(event)!=expected
                        || (Integer)t.getMethod("getAreaId").invoke(event)!=0) return;
                long ns=(Long)t.getMethod("getTimestamp").invoke(event);
                int state=(Integer)t.getMethod("getStatus").invoke(event);
                Object value=t.getMethod("getValue").invoke(event);
                float number=value instanceof Number?((Number)value).floatValue():Float.NaN;
                if ((expected==VALID || expected==HAZARD || expected==FYT_BRAKE) && value instanceof Boolean)
                    number=Boolean.TRUE.equals(value) ? 1f : 0f;
                synchronized (sink) {
                    if (active==this) {
                        sink.accept(expected,number,state,ns,SystemClock.elapsedRealtime(),false);
                        if (expected==BUS && DesktopStartupController.vehicleProfile())
                            Engine.get(app).beltSpeed(number,state,ns);
                    }
                }
            } catch (Exception | LinkageError ignored) { }
        }
        private void close() {
            for (Runnable release:cleanup) release.run();
            cleanup.clear();
            if (car!=null) {
                try { car.getClass().getMethod("disconnect").invoke(car); }
                catch (Exception | LinkageError ignored) { }
                car=null;
            }
        }
    }
}
