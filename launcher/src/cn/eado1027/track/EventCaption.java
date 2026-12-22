package cn.eado1027.track;

/** Presentation only. Always use the event captured with the speech callback. */
final class EventCaption {
    enum Mark { POWER, GEAR, LEFT, RIGHT, LIGHT, HAZARD, FAN, TEMPERATURE, WINDOW, DOOR, SPEED, RADAR, VOICE }

    static Mark mark(Events.Event event) {
        if (event == null) return Mark.VOICE;
        switch (event.key) {
            case "turn_left_on": return Mark.LEFT;
            case "turn_right_on": return Mark.RIGHT;
            case "hazard_on": return Mark.HAZARD;
            case "ac_temp": return Mark.TEMPERATURE;
            case "sunroof_open":
            case "window_open": return Mark.WINDOW;
        }
        switch (event.group) {
            case Events.G_ENGINE: return Mark.POWER;
            case Events.G_GEAR: return Mark.GEAR;
            case Events.G_LIGHT: return Mark.LIGHT;
            case Events.G_AC: return Mark.FAN;
            case Events.G_CLOSURE: return Mark.DOOR;
            case Events.G_SPEED: return Mark.SPEED;
            case Events.G_REAR: return Mark.RADAR;
            default: return Mark.VOICE;
        }
    }

    static boolean caution(Events.Event event) {
        return event != null && (Events.G_CLOSURE.equals(event.group)
                || Events.G_SPEED.equals(event.group) || "rear_close".equals(event.key)
                || "hazard_on".equals(event.key));
    }

    // The factory door toast does not have to take focus. Keep the middle half
    // free for a short interval, independently of the spoken caption's lifetime.
    static final int DOOR_NOTICE_MS = 4000;

    static boolean doorNotice(Events.Event event) {
        return event != null && mark(event) == Mark.DOOR;
    }

    static int noticeMapLeft(int left, int right, int screenWidth) {
        int edge = screenWidth - screenWidth / 4;
        // Only the right-hand panel can yield. Never expand or create a sliver.
        if (left < screenWidth / 3 || left >= edge || right - edge < screenWidth / 8) return left;
        return edge;
    }

    static int duration(int characters) {
        return 2000 + Math.min(20, Math.max(0,characters-10))*100;
    }

    static int font(int width,int height,float fontScale) {
        int side = Math.min(width,height);
        float size = Math.min(side*.078f, Math.min(width*.048f, height*.061f)
                * Math.max(1f,Math.min(1.25f,fontScale)));
        return Math.max(1, Math.round(size));
    }
}
