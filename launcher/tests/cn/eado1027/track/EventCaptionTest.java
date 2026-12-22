package cn.eado1027.track;

public final class EventCaptionTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        for (Events.Event e : Events.ALL) {
            check(EventCaption.mark(e) != EventCaption.Mark.VOICE);
            if (Events.G_CLOSURE.equals(e.group)) check(EventCaption.caution(e));
            if (Events.G_GEAR.equals(e.group)) check(EventCaption.mark(e) == EventCaption.Mark.GEAR);
        }
        int doors = 0;
        for (Events.Event e : Events.ALL) {
            check(EventCaption.doorNotice(e) == e.key.startsWith("door_"));
            if (EventCaption.doorNotice(e)) doors++;
        }
        check(doors == 4 && !EventCaption.doorNotice(null));
        check(EventCaption.noticeMapLeft(984,1920,1920)==1440);
        check(EventCaption.noticeMapLeft(1188,2310,2310)==1733);
        check(EventCaption.noticeMapLeft(0,1080,1920)==0);
        check(EventCaption.noticeMapLeft(1550,1920,1920)==1550);
        check(EventCaption.noticeMapLeft(960,1450,1920)==960);
        check(EventCaption.mark(Events.get("turn_left_on")) == EventCaption.Mark.LEFT);
        check(EventCaption.mark(Events.get("turn_right_on")) == EventCaption.Mark.RIGHT);
        check(EventCaption.mark(Events.get("ac_temp")) == EventCaption.Mark.TEMPERATURE);
        check(EventCaption.caution(Events.get("rear_close")));
        check(!EventCaption.caution(Events.get("radar_drive")));
        check(!EventCaption.caution(Events.get("headlight_on")));
        check(EventCaption.duration(4)==2000 && EventCaption.duration(20)==3000
                && EventCaption.duration(200)==4000);
        check(EventCaption.font(1920,720,1)==44);
        check(EventCaption.font(2310,1080,1)==66);
        check(EventCaption.font(800,480,1.5f)<=38);
        System.out.println("Event captions: " + Events.ALL.size() + " events, sizing and timing passed");
    }
}
