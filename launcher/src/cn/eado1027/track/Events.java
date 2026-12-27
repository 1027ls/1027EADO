package cn.eado1027.track;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Event catalogue shared by the vehicle-log parser, voice and screen prompt.
 */
public final class Events {
    public static final String G_ENGINE = "engine";
    public static final String G_GEAR = "gear";
    public static final String G_LIGHT = "light";
    public static final String G_AC = "ac";
    public static final String G_SPEED = "speed";
    public static final String G_REAR = "rear";
    public static final String G_BELT = "front_belt";
    public static final String G_CLOSURE = "closure";

    public static final class Event {
        public final String key;
        public final String group;
        public final String label;
        public final String offlineText;
        final String previousDefault;

        Event(String key, String group, String label, String offlineText, String previousDefault) {
            this.key = key;
            this.group = group;
            this.label = label;
            this.offlineText = offlineText;
            this.previousDefault = previousDefault;
        }

        @Override public String toString() { return label; }
    }

    private static final Map<String, Event> BY_KEY = new LinkedHashMap<String, Event>();
    public static final List<Event> ALL;

    static {
        add("engine_start", G_ENGINE, "已点火", "已点火。", "车辆已点火，祝你一路顺风。");
        add("engine_stop", G_ENGINE, "已熄火", "已熄火。", "车辆已熄火，辛苦啦。");
        add("gear_p", G_GEAR, "P 挡", "驻车挡。", "已挂入驻车挡。");
        add("gear_r", G_GEAR, "R 挡", "倒车挡。", "已挂入倒车挡。");
        add("gear_n", G_GEAR, "N 挡", "空挡。", "已挂入空挡。");
        add("gear_d", G_GEAR, "D 挡", "前进挡。", "已挂入前进挡。");
        add("headlight_on", G_LIGHT, "大灯开启", "大灯已开。", "大灯打开了。");
        add("headlight_off", G_LIGHT, "大灯关闭", "大灯已关。", "大灯已经关闭。");
        add("turn_left_on", G_LIGHT, "左转灯开启", "左转灯已开。", "左转灯已打开。");
        add("turn_right_on", G_LIGHT, "右转灯开启", "右转灯已开。", "右转灯已打开。");
        add("hazard_on", G_LIGHT, "双闪开启", "双闪已开。", "双闪已开启。");
        add("ac_on", G_AC, "空调开启", "空调已开。", "空调打开了。");
        add("ac_off", G_AC, "空调关闭", "空调已关。", "空调已经关闭。");
        add("ac_temp", G_AC, "空调温度已更新", "温度已调。", "空调温度已经调整。");
        add("ac_fan", G_AC, "空调风量已更新", "风量已调。", "空调风量已经调整。");
        add("speed_warn", G_SPEED, "高德提示超速", "超速，请减速。", "请留意，当前车速偏快。");
        add("rear_close", G_REAR, "后车过近", "后车过近。", "后车过近。");
        add("door_front_left_open", G_CLOSURE, "左前门未关", "左前门未关。", "左前车门还没关好。");
        add("door_front_right_open", G_CLOSURE, "右前门未关", "右前门未关。", "右前车门还没关好。");
        add("door_rear_left_open", G_CLOSURE, "左后门未关", "左后门未关。", "左后车门还没关好。");
        add("door_rear_right_open", G_CLOSURE, "右后门未关", "右后门未关。", "右后车门还没关好。");
        add("door_multiple_open", G_CLOSURE, "多扇车门未关", "多扇车门未关。", "");
        add("belt_driver", G_BELT, "主驾安全带未系", "主驾请系好安全带。", "");
        add("belt_passenger", G_BELT, "副驾安全带未系", "副驾请系好安全带。", "");
        add("belt_both", G_BELT, "主副驾安全带未系", "主副驾请系好安全带。", "");
        add("window_open", G_CLOSURE, "车窗未关", "车窗未关。", "车窗还没关好。");
        add("sunroof_open", G_CLOSURE, "天窗未关", "天窗未关。", "天窗还没关好。");
        add("radar_drive", G_REAR, "D 挡雷达变化", "雷达信号有变化。", "雷达信号有变化。");
        ALL = Collections.unmodifiableList(Arrays.asList(BY_KEY.values().toArray(new Event[BY_KEY.size()])));
    }

    private static void add(String key, String group, String label, String offlineText, String previousDefault) {
        BY_KEY.put(key, new Event(key, group, label, offlineText, previousDefault));
    }

    public static Event get(String key) { return key == null ? null : BY_KEY.get(key); }

    public static String groupName(String group) {
        if (G_ENGINE.equals(group)) return "发动机";
        if (G_GEAR.equals(group)) return "挡位";
        if (G_LIGHT.equals(group)) return "灯光";
        if (G_AC.equals(group)) return "空调";
        if (G_SPEED.equals(group)) return "导航";
        if (G_REAR.equals(group)) return "后车监测";
        if (G_BELT.equals(group)) return "前排安全带";
        if (G_CLOSURE.equals(group)) return "车门与车窗";
        return group == null ? "车辆" : group;
    }

    private Events() { }
}
