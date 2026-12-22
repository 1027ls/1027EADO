package cn.eado1027.track;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Display only. Never publishes into the command, speech, radar or trip pipelines. */
final class DriveInstruments {
    static final int CLUSTER=0x2160f381, DISPLAY=0x11600208, BUS=0x11600207, VALID=0x2140f270;
    static final int ENGINE=0x2160f315, RPM=0x11600305;
    static final int GEAR=0x11400400, LEFT=0x21400a36, RIGHT=0x21400a38, HAZARD=0x11400e03;
    // The legacy FYT mapping is specific to the EADO head unit. On standard
    // AAOS, 0x11200402 is the parking brake and must not be used as a pedal.
    static final int PEDAL=0x11600310, FYT_BRAKE=0x11200402;
    final boolean useFytBrake;
    private final boolean busInKmh;
    DriveInstruments() { this(false); }
    DriveInstruments(boolean fyt) { useFytBrake=fyt; busInKmh=fyt; }
    static final String SHOW="drive-instruments";
    static final int NONE=0, GPS=1;
    private static final int[] IDS={CLUSTER,DISPLAY,BUS,VALID,ENGINE,RPM,GEAR,LEFT,RIGHT,HAZARD,PEDAL,FYT_BRAKE};
    private static final long LIVE=1600;
    private static final Pattern LOG=Pattern.compile(
            "^I/Ps-Ver@230625\\( *[1-9][0-9]*\\): onPropertyChange: CarValue\\{PropId=0x"
            + "(2160[fF]381|1160020[78]|2140[fF]270|2160[fF]315|11600305|11600310|11200402), AreaId=0x0, Value="
            + "(true|false|-?[0-9]{1,6}(?:\\.[0-9]{1,9})?), Status=([0-9]), Timestamp=([1-9][0-9]{0,18})\\}$");
    private final long[] stamp=new long[IDS.length];
    private final float[] data=new float[IDS.length];
    private final boolean[] fromLog=new boolean[IDS.length];
    private volatile boolean active;
    private long started, validFrom;
    // Keep a lower bound across a brief page switch so that an older fix
    // cannot restart the wheels after a confirmed stop.
    private long lastSpeedMs=-1;
    private int motion;
    private long motionAt=-1;

    synchronized void begin(long now) {
        stop();
        started=now;
        active=true;
    }
    synchronized void stop() {
        active=false;
        motion=0;
        motionAt=-1;
        validFrom=0;
        java.util.Arrays.fill(stamp,0);
        java.util.Arrays.fill(data,Float.NaN);
    }
    private static int slot(int id) {
        for (int i=0;i<IDS.length;i++) if (IDS[i]==id) return i;
        return -1;
    }
    void log(String line,long age,long now) {
        if (!active || age<0 || age>LIVE || !line.startsWith("I/Ps-Ver@230625(")
                || line.length()>260 || !line.contains("PropId=0x")) return;
        Matcher m=LOG.matcher(line);
        if (!m.matches()) return;
        try {
            int id=Integer.parseInt(m.group(1),16);
            String raw=m.group(2);
            float value=id==FYT_BRAKE && "true".equals(raw) ? 1 :
                    id==FYT_BRAKE && "false".equals(raw) ? 0 : Float.parseFloat(raw);
            accept(id,value,Integer.parseInt(m.group(3)),Long.parseLong(m.group(4)),now,true);
        } catch (NumberFormatException ignored) { }
    }
    synchronized void accept(int id,float value,int status,long ns,long now,boolean log) {
        int i=slot(id);
        long ms=ns/1000000L;
        if (id==FYT_BRAKE && !useFytBrake) return;
        if (!active || i<0 || ns<=stamp[i] || ms<started || ms>now || now-ms>LIVE) return;
        stamp[i]=ns;
        fromLog[i]=log;
        boolean valid=status==0;
        switch (id) {
            case BUS:
            case DISPLAY:
                // On the Changan spm8666p1 Android 9 profile, 0x11600207 is
                // already in km/h in the HAL and in the property log. Other
                // profiles and the standard DISPLAY property still use m/s.
                value=Math.abs(value);
                if (id != BUS || !busInKmh) value*=3.6f;
                // fall through
            case CLUSTER: valid &= value>=0 && value<=300; break;
            case PEDAL: valid &= value>=0 && value<=100; break;
            case RPM:
            case ENGINE: valid &= value>=0 && value<=9000; break;
            case LEFT:
            case RIGHT: valid &= value==1 || value==2; break;
            case GEAR: valid &= value==1 || value==2 || value==4 || value==8; break;
            default: valid &= value==1 || value==0;
        }
        if (id==VALID && (!valid || value!=1 || (validFrom>0 && data[i]!=1))) validFrom=ns;
        data[i]=valid ? value : Float.NaN;
        if (valid && i<3 && (stamp[slot(VALID)]==0 || data[slot(VALID)]==1) && ns>=validFrom)
            lastSpeedMs=Math.max(lastSpeedMs,ms);
    }
    private float get(int id,long now) {
        int i=slot(id);
        long age=now-stamp[i]/1000000L;
        return stamp[i]>0 && age>=0 && age<=LIVE ? data[i] : Float.NaN;
    }
    static final class Reading {
        int kmh=-1, rpm=-1, source, motion;
        String gear;
        Boolean left,right,hazard;
        boolean logged, rpmLogged;
        float wheelKmh;
        int brakeSource;
        boolean braking;
        String brakeStatus() {
            if (brakeSource==NONE) return "等待信号";
            return (braking ? "踩下" : "松开") + (brakeSource==PEDAL ? " · 踏板" : " · 车机开关");
        }
        int rpmSource;
        long speedAge, rpmAge;
        String revOrigin() {
            if (rpmSource==NONE) return "等待转速";
            return (rpmSource==ENGINE ? "发动机" : "标准转速")+(rpmLogged ? " · 日志" : " · 回调");
        }
        String origin() {
            if (source==NONE) return "等待车速";
            if (source==GPS) return "GPS";
            String name=source==CLUSTER ? "仪表" : source==DISPLAY ? "显示车速" : "车辆总线";
            return name+(logged ? " · 日志" : " · 回调");
        }
    }
    // The connection checks this from the dashboard timer, never by reading the bus.
    synchronized boolean recentCallback(int id,long now) {
        int i=slot(id);
        return i>=0 && !fromLog[i] && !Float.isNaN(get(id,now));
    }
    synchronized void read(long now,float gpsKmh,long gpsAt,Reading out) {
        int source=NONE;
        float speed=Float.NaN;
        // A validity flag may only be emitted on edges. Never revive invalid values by timeout.
        int v=slot(VALID);
        if (stamp[v]==0 || data[v]==1) {
            for(int i=0;i<3;i++) {
                int id=IDS[i];
                speed=get(id,now);
                if (!Float.isNaN(speed) && stamp[i]>=validFrom) { source=id; break; }
            }
        }
        if (source==NONE && gpsAt>lastSpeedMs && gpsAt<=now && now-gpsAt<=JadeSignal.GPS_LIVE) {
            speed=gpsKmh;
            if (speed>=0 && speed<=300) source=GPS;
        }
        out.source=source;
        out.logged=source!=NONE && source!=GPS && fromLog[slot(source)];
        out.kmh=source==NONE ? -1 : Math.round(speed);
        out.speedAge=source==NONE ? -1 : now-(source==GPS ? gpsAt : stamp[slot(source)]/1000000L);
        int revID=Float.isNaN(get(ENGINE,now)) ? RPM : ENGINE;
        float rpm=get(revID,now);
        out.rpmSource=Float.isNaN(rpm) ? NONE : revID;
        out.rpmLogged=out.rpmSource!=NONE && fromLog[slot(revID)];
        out.rpmAge=out.rpmSource==NONE ? -1 : now-stamp[slot(revID)]/1000000L;
        out.rpm=Float.isNaN(rpm) ? -1 : Math.round(rpm);
        float gear=get(GEAR,now);
        out.gear=gear==4 ? "P" : gear==2 ? "R" : gear==1 ? "N" : gear==8 ? "D" : null;
        out.left=flag(get(LEFT,now),2);
        out.right=flag(get(RIGHT,now),2);
        out.hazard=flag(get(HAZARD,now),1);
        if (now-motionAt>LIVE) motion=0;
        if (source==NONE) motion=0;
        else if (source==GPS) motion=JadeSignal.gpsMotion(speed,motion);
        else if (speed>=1.5f) motion=JadeSignal.MOVING;
        else if (speed<=.5f) motion=JadeSignal.STOPPED;
        out.wheelKmh=source==NONE ? 0 : speed;
        // Do not derive pedal state from speed, deceleration, gear or engine rpm.
        float pedal=get(PEDAL,now);
        int legacy=slot(FYT_BRAKE);
        // This switch reports changes only. Bound a missed release and discard
        // the entire latch on pause, service disconnect or invalid status.
        long age=now-stamp[legacy]/1000000L;
        boolean hasSwitch=useFytBrake && stamp[legacy]>0 && age>=0 && age<=12000
                && !Float.isNaN(data[legacy]);
        if (!Float.isNaN(pedal)) {
            out.brakeSource=PEDAL;
            out.braking=pedal>0;
        } else if (hasSwitch && stamp[legacy]>stamp[slot(PEDAL)]) {
            out.brakeSource=FYT_BRAKE;
            out.braking=data[legacy]==1;
        } else {
            out.brakeSource=NONE;
            out.braking=false;
        }
        out.motion=motion;
        motionAt=now;
    }
    private static Boolean flag(float value,int on) {
        if (Float.isNaN(value)) return null;
        return value==on;
    }
}
