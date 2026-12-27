package cn.eado1027.track;

public final class FrontBeltsTest {
    private static void check(boolean v) { if (!v) throw new AssertionError(); }
    private static RearAssist.Report read(String line) {
        return RearAssist.Report.parse("1798342499.768 I/" + line, 1798342499768L);
    }
    private static RearAssist.Report power(String status) {
        return read("DefHal#2.4.0801( root: 443): R: Current_PowerStatus:" + status);
    }
    private static RearAssist.Report front(int area, int value) {
        return read("VehPropStore#2.4.0801( root:  443): R: prop: 0x29403429,Value new:0x"
            +value+"("+value+"), old:0x0(0), aredId:0x"+area+"("+area+")");
    }
    private static RearAssist.Report callback(int area, int value, int status) {
        return read("Ps-Ver@230625( 1000: 2895): onPropertyChange: CarValue{PropId=0x29403429, AreaId=0x"
            +area+", Value="+value+", Status="+status+", Timestamp=239113948211553}");
    }
    public static void main(String[] args) {
        FrontBelts b = new FrontBelts();
        check(b.observe(front(0,1),100));
        check(b.delay(1000)<0);
        b.observe(power("ON"),1000);
        check("belt_driver".equals(b.take(1000)));
        check(!b.observe(callback(0,1,0),1010));
        check(!b.observe(front(2,1),1050) && !b.observe(callback(4,1,0),1100));
        check(!b.observe(callback(1,1,1),1100) && !b.accept(1,2,1100));
        check(b.observe(front(1,1),1200));
        check(b.take(3999)==null && "belt_both".equals(b.take(4000)));
        b.observe(front(0,0),4100);
        check(!b.accept(0,1,4050));
        check("belt_passenger".equals(b.current(4101)));
        check(b.take(6999)==null && "belt_passenger".equals(b.take(7000)));
        check(b.observe(callback(1,0,0),7100));
        check(b.current(7100)==null && b.delay(7100)<0);
        b.observe(power("ON"),8000);
        b.observe(front(1,1),9000);
        b.observe(front(1,0),9442);
        check(b.take(10000)==null);
        b.observe(front(1,1),11000);
        check(b.take(11849)==null && "belt_passenger".equals(b.take(11850)));
        b.observe(power("ACC"),12000);
        check(b.delay(12000)<0 && b.current(12000)==null);
        b.observe(power("ON"),13000);
        check(b.take(13000)==null);
        b.observe(front(0,1),13100);
        check(b.take(13450)!=null);
        check(b.take(22000)==null);
        b.observe(power("ON"),22000);
        check(b.take(22000)==null);
        b.observe(front(0,1),22100);
        b.observe(power("OFF"),22200);
        check(b.delay(22700)<0);
        b.observe(power("ON"),23000);
        b.observe(front(0,1),23000);
        b.observe(front(1,1),23030);
        check(b.take(23350)==null && "belt_both".equals(b.take(23880)));
        b.clear();
        FrontBelts old = new FrontBelts();
        old.history(power("ON"),24000);
        old.history(front(1,1),25000);
        b.observe(power("ON"),26000);
        check(b.seed(old,26000) && "belt_passenger".equals(b.take(26000)));
        b.observe(front(1,0),26100);
        check(!b.seed(old,26200));
        b.clear();
        check(!b.seed(old,40000));
        old.history(power("OFF"),27000);
        check(!b.seed(old,27001));
        for (String key : new String[]{"belt_driver","belt_passenger","belt_both"}) {
            Events.Event e=Events.get(key);
            check(EventCaption.caution(e) && EventCaption.mark(e)==EventCaption.Mark.BELT);
            check(VoiceQueuePolicy.interrupt(Events.get("rear_close"),e));
            check(!VoiceQueuePolicy.interrupt(e,Events.get("gear_r")));
            check(VoiceQueuePolicy.replaces(e,Events.get("belt_driver")));
        }
        System.out.println("FrontBeltsTest passed: front only, duplicate, 3s, combined, stop, stale, priority");
    }
}
