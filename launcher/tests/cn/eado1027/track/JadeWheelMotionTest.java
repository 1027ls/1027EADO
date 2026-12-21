package cn.eado1027.track;

public final class JadeWheelMotionTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        for (int ms : new int[]{16,17,33,34,50}) {
            JadeWheelMotion m = new JadeWheelMotion();
            int forward=JadeSignal.MOVING, reverse=forward|JadeSignal.REVERSE|JadeSignal.BOTH;
            long t=100;
            m.step(t,forward);
            check(m.needsFrame(forward) && m.angle()==0);
            m.step(t+=ms,forward);
            float first=m.angle();
            m.step(t+=ms,forward);
            check(first>0 && m.angle()>first*2);
            for (int i=0; i<650; i+=ms) m.step(t+=ms,forward);
            float atSpeed=m.angle();
            m.step(t+=ms,forward);
            check(Math.abs(m.angle()-atSpeed-.214f*ms)<.001f);
            float moving=m.angle();
            m.step(t+=ms,JadeSignal.STOPPED);
            check(m.needsFrame(0) && m.angle()>moving);
            for (int i=0; i<650; i+=ms) m.step(t+=ms,JadeSignal.STOPPED);
            float parked=m.angle();
            check(!m.needsFrame(JadeSignal.BOTH));
            m.step(t+=8000,JadeSignal.STOPPED);
            check(m.angle()==parked);
            for (int i=0; i<400; i+=ms) m.step(t+=ms,reverse);
            check(m.angle()<parked);
            float old=m.angle();
            m.step(t+=5000,reverse);
            check(Math.abs(old-m.angle()-.126f*70)<.001f);
            m.pause();
            float stopped=m.angle();
            m.step(t+=100000,forward);
            check(m.angle()==stopped);
        }
        System.out.println("Wheel motion: acceleration, stopping, reverse, idle and resume passed");
    }
}
