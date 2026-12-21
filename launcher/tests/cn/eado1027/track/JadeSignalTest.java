package cn.eado1027.track;

public final class JadeSignalTest {
    static void eq(int a,int b) { if (a!=b) throw new AssertionError(a+" != "+b); }
    public static void main(String[] args) {
        JadeSignal s=new JadeSignal();
        eq(0,s.flags(0,"D",null,null,null));
        s.sample(8,5,1000,1000);
        eq(JadeSignal.MOVING,s.flags(1000,"D",false,false,false));
        eq(JadeSignal.STOPPED,s.flags(1000,"P",false,false,false));
        eq(JadeSignal.MOVING|JadeSignal.LEFT,s.flags(1010,"D",true,false,false));
        eq(JadeSignal.MOVING|JadeSignal.RIGHT,s.flags(1010,"D",false,true,false));
        eq(JadeSignal.MOVING|JadeSignal.REVERSE,s.flags(1010,"R",false,false,false));
        eq(JadeSignal.MOVING|JadeSignal.REVERSE|JadeSignal.BOTH,s.flags(1010,"R",false,false,true));
        s.sample(.5f,6,2000,2000);
        eq(JadeSignal.MOVING,s.flags(2000,"D",false,false,false));
        s.sample(.1f,6,3000,3000);
        s.sample(20,80,4000,4000);
        eq(JadeSignal.STOPPED,s.flags(4000,"D",false,false,false));
        eq(0,s.flags(8000,"D",null,null,null));
        s.sample(15,6,5000,12000);
        eq(0,s.flags(12000,null,null,null,null));
        eq(4,JadeSignal.wallpaperSample(4096,3072));
        eq(1,JadeSignal.wallpaperSample(1024,540));
        System.out.println("Jade signals: speed, stop, gears, lamp combinations, expiry and wallpaper budget passed");
    }
}
