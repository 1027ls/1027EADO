package cn.eado1027.track;

import static cn.eado1027.track.DriveInstruments.*;

public final class DriveInstrumentsTest {
    private static final DriveInstruments input=new DriveInstruments();
    private static final DriveInstruments.Reading out=new DriveInstruments.Reading();
    static void require(boolean ok,String why) { if (!ok) throw new AssertionError(why); }
    static void feed(int id,float n,long ms) { input.accept(id,n,0,ms*1000000L,ms,false); }
    static void speed(long t,float gps,int expected,int src) {
        input.read(t,gps,t,out);
        require(out.kmh==expected && out.source==src,t+" got "+out.kmh+"/"+out.source);
    }
    private static void checkChanganBus() {
        DriveInstruments car=new DriveInstruments(true);
        Reading display=new Reading();
        car.begin(1000);
        car.log("I/Ps-Ver@230625(1389): onPropertyChange: CarValue{PropId=0x11600207, AreaId=0x0, Value=58.1625, Status=0, Timestamp=1010000000}",0,1010);
        car.read(1010,59,1000,display);
        require(display.kmh==58 && display.source==BUS && display.logged
                && Math.abs(display.wheelKmh-58.1625f)<0.001f,"FYT bus log is km/h");
        car.accept(BUS,60.69375f,0,1020000000L,1020,false);
        car.read(1020,60,1020,display);
        require(display.kmh==61 && !display.logged,"FYT bus callback is km/h");
        car.accept(BUS,0,0,1030000000L,1030,false);
        car.read(1030,30,1020,display);
        require(display.kmh==0 && display.motion==JadeSignal.STOPPED,"FYT stop");
        car.accept(DISPLAY,10,0,1040000000L,1040,false);
        car.read(1040,0,1040,display);
        require(display.kmh==36 && display.source==DISPLAY,"standard display still m/s");
        car.read(3000,42,2950,display);
        require(display.kmh==42 && display.source==GPS,"FYT GPS fallback is km/h");
    }
    private static void checkBrakeInput() {
        DriveInstruments normal = new DriveInstruments(), car = new DriveInstruments(true);
        normal.begin(1000); car.begin(1000);
        String log = "I/Ps-Ver@230625(282): onPropertyChange: CarValue{PropId=0x11200402, AreaId=0x0, Value=true, Status=0, Timestamp=1100000000}";
        normal.log(log,0,1100);
        normal.read(1100,60,1100,out);
        require(!out.braking && out.brakeSource==NONE, "standard parking brake is not a pedal");
        car.accept(CLUSTER,72,0,1050000000L,1050,false);
        car.read(1050,-1,-1,out);
        car.accept(CLUSTER,36,0,1090000000L,1090,false);
        car.read(1090,-1,-1,out);
        require(!out.braking && out.motion==JadeSignal.MOVING && !JadeSignal.brakeLights(out.motion),
                "coasting must not light the brake lamps");
        car.log(log,0,1100);
        car.read(1100,-1,-1,out);
        require(out.braking && out.brakeSource==FYT_BRAKE && out.motion==JadeSignal.MOVING
                && out.wheelKmh==36, "switch and rolling at the same time");
        car.read(3300,25,3290,out);
        require(out.braking, "held switch is not a speed sample");
        car.log(log.replace("true","false").replace("1100000000","3350000000"),0,3350);
        car.read(3350,20,3350,out);
        require(!out.braking, "switch release");
        car.accept(FYT_BRAKE,1,0,3500000000L,3500,false);
        car.accept(PEDAL,0,0,3510000000L,3510,false);
        car.read(3520,19,3520,out);
        require(!out.braking && out.brakeSource==PEDAL,"standard pedal takes priority");
        car.accept(PEDAL,7.5f,0,3600000000L,3600,false);
        car.read(3600,18,3600,out);
        require(out.braking && out.motion==JadeSignal.MOVING,"pressed pedal");
        car.read(5300,17,5300,out);
        require(!out.braking && out.brakeSource==NONE,"stale switch must not replace expired pedal");
        car.accept(PEDAL,101,0,5310000000L,5310,false);
        car.read(5310,16,5310,out);
        require(!out.braking,"invalid percentage");
        car.accept(FYT_BRAKE,1,0,5500000000L,5500,false);
        car.read(17501,10,17501,out);
        require(!out.braking,"missed release bounded");
        car.stop(); car.begin(20000);
        car.log(log,0,20000);
        car.read(20000,0,20000,out);
        require(!out.braking && JadeSignal.brakeLights(out.motion),"parked visual retained");
        int both=JadeSignal.compose(JadeSignal.MOVING,"R",false,false,true)|JadeSignal.BRAKING;
        require((both & JadeSignal.REVERSE)!=0 && (both & JadeSignal.BOTH)==JadeSignal.BOTH
                && JadeSignal.brakeLights(both),"independent brake, reverse and hazard");
        System.out.println("Pedal and switch: rolling, coasting, release, expiry and parking passed");
    }

    public static void main(String[] argv) {
        checkChanganBus();
        checkBrakeInput();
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
        input.begin(7100);
        feed(CLUSTER,0,7150); feed(ENGINE,760,7150);
        input.read(7200,gps.gpsKmh(7200),gps.gpsAt(),out);
        require(out.motion==JadeSignal.STOPPED && out.rpmSource==ENGINE && out.rpmAge==50,"idle does not move wheels");
        require(input.recentCallback(CLUSTER,7200),"live callback");
        input.read(8900,gps.gpsKmh(8900),gps.gpsAt(),out);
        require(out.kmh<0 && out.motion==0 && out.rpm<0 && out.rpmAge<0,"no old GPS after stop");
        input.stop(); input.begin(9000);
        input.read(9010,gps.gpsKmh(9010),gps.gpsAt(),out);
        require(out.kmh<0 && !input.recentCallback(CLUSTER,9010),"no old GPS on page switch");
        gps.sample(5,3,9020,9020);
        input.read(9040,gps.gpsKmh(9040),gps.gpsAt(),out);
        require(out.source==GPS && out.speedAge==20 && out.motion==JadeSignal.MOVING,"newer GPS resumes");
        feed(RPM,1300,9050); feed(GEAR,2,9050); feed(HAZARD,1,9050);
        input.read(9060,gps.gpsKmh(9060),gps.gpsAt(),out);
        int flags=JadeSignal.compose(out.motion,out.gear,out.left,out.right,out.hazard);
        require(out.rpmSource==RPM && out.rpm==1300 && !out.rpmLogged,"standard rpm");
        require(flags==(JadeSignal.REVERSE|JadeSignal.BOTH|JadeSignal.MOVING),"reverse while moving");
        feed(GEAR,4,9070);
        input.read(9080,gps.gpsKmh(9080),gps.gpsAt(),out);
        require(JadeSignal.compose(out.motion,out.gear,null,null,null)==JadeSignal.STOPPED,"P always stops wheels");
        JadeWheelMotion slow=new JadeWheelMotion(), fast=new JadeWheelMotion();
        slow.speed(8); fast.speed(55);
        for(int i=0;i<=1000;i+=20) { slow.step(i,JadeSignal.MOVING); fast.step(i,JadeSignal.MOVING); }
        require(slow.angle()>0 && fast.angle()>slow.angle(),"wheel speed");
        for(int ms:new int[]{16,33,50}) {
            JadeWheelMotion wheel=new JadeWheelMotion();
            wheel.speed(80);
            int t=0;
            for(; t<1000; t+=ms) wheel.step(t,JadeSignal.MOVING);
            for(int stop=t; t<stop+200; t+=ms) wheel.step(t,JadeSignal.STOPPED);
            require(!wheel.needsFrame(JadeSignal.STOPPED),"brake ramp within 200 ms");
        }
        feed(VALID,0,9081); feed(CLUSTER,45,9082);
        input.read(9090,gps.gpsKmh(9090),gps.gpsAt(),out);
        require(out.source==GPS,"invalid speed must not mask GPS");
        System.out.println("Drive instruments: priority, units, validity, expiry, callbacks, log and GPS fallback passed");
    }
}
