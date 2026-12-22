package cn.eado1027.track;

import static cn.eado1027.track.DriveInstruments.*;

public final class DriveInstrumentsTest {
    private static final DriveInstruments input=new DriveInstruments();
    private static final DriveInstruments.Reading out=new DriveInstruments.Reading();
    static void require(boolean ok,String why) { if (!ok) throw new AssertionError(why); }
    static void feed(int id,float n,long ms) { input.accept(id,n,0,ms*1000000L,ms,false); }
    static void speed(long t,float gps,int expected,int src) {
        input.read(t,gps,out);
        require(out.kmh==expected && out.source==src,t+" got "+out.kmh+"/"+out.source);
    }
    public static void main(String[] argv) {
        input.begin(1000);
        speed(1000,-1,-1,NONE);
        feed(BUS,-10,1010); speed(1010,74,36,BUS);
        feed(DISPLAY,12.5f,1020); speed(1020,74,45,DISPLAY);
        feed(CLUSTER,49,1030); speed(1030,74,49,CLUSTER);
        feed(VALID,1,1040); speed(1040,74,49,CLUSTER);
        feed(VALID,0,1050); speed(1050,74,74,GPS);
        feed(VALID,1,1060); speed(1060,-1,-1,NONE);
        feed(CLUSTER,0,1070); speed(1070,24,0,CLUSTER);
        require(out.motion==JadeSignal.STOPPED,"stationary");
        feed(CLUSTER,1,1080); speed(1080,0,1,CLUSTER);
        require(out.motion==JadeSignal.STOPPED,"hysteresis");
        feed(ENGINE,1860,1090); feed(CLUSTER,50,1100); feed(LEFT,2,1100);
        feed(RIGHT,1,1100); feed(GEAR,8,1100); feed(HAZARD,0,1100);
        speed(1100,0,50,CLUSTER);
        require(out.rpm==1860 && out.motion==JadeSignal.MOVING && out.left && !out.right
                && !out.hazard && "D".equals(out.gear),"combined state");
        feed(BUS,10,2400); speed(2701,22,36,BUS);
        require(out.left==null && out.gear==null && out.rpm==-1,"separate expiry");
        speed(4001,22,22,GPS); speed(4001,Float.NaN,-1,NONE);
        feed(CLUSTER,310,4010); feed(BUS,Float.POSITIVE_INFINITY,4020);
        feed(DISPLAY,Float.NaN,4025); feed(RPM,-2,4030);
        speed(4030,-1,-1,NONE); require(out.rpm==-1,"bad rpm");
        input.accept(BUS,4,0,4041000000L,4040,false);
        input.accept(CLUSTER,77,0,4040000000L,6100,false);
        speed(6100,-1,-1,NONE);
        String line="I/Ps-Ver@230625(282): onPropertyChange: CarValue{PropId=0x11600207, AreaId=0x0, Value=12.5, Status=0, Timestamp=6101000000}";
        input.log(line,-1,6101); input.log(line,2000,6101);
        input.log(line.replace("0x0,","0x1,"),0,6101);
        input.log(line.replace("Ps-Ver","other"),0,6101);
        speed(6101,-1,-1,NONE);
        input.log(line,0,6101); speed(6101,50,45,BUS);
        require(out.logged,"log");
        input.accept(BUS,15,0,6101000000L,6110,false); speed(6110,50,45,BUS);
        input.accept(BUS,15,1,6120000000L,6120,false); speed(6120,55,55,GPS);
        input.stop(); feed(BUS,3,6130); input.begin(6140);
        input.log(line,0,6140); speed(6140,-1,-1,NONE);
        JadeSignal gps=new JadeSignal();
        gps.sample(10,2,7000,7000);
        require(gps.gpsKmh(7000)==36 && gps.gpsKmh(11501)<0,"GPS expires");
        JadeWheelMotion slow=new JadeWheelMotion(), fast=new JadeWheelMotion();
        slow.speed(8); fast.speed(55);
        for(int i=0;i<=1000;i+=20) { slow.step(i,JadeSignal.MOVING); fast.step(i,JadeSignal.MOVING); }
        require(slow.angle()>0 && fast.angle()>slow.angle(),"wheel speed");
        System.out.println("Drive instruments: priority, units, validity, expiry, callbacks, log and GPS fallback passed");
    }
}
