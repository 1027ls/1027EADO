package cn.eado1027.track;

import static cn.eado1027.track.VoiceQueuePolicy.*;
import static cn.eado1027.track.Events.get;

public final class VoiceQueuePolicyTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        // 15:33:28.440 fan, 28.775 fan, 28.876 off. Neither fan can follow AC off.
        CarState car = new CarState();
        car.apply(property("15400505", "2"));
        CarState.Snapshot first = car.apply(property("15400514", "6")).after;
        CarState.Snapshot second = car.apply(property("15400514", "5")).after;
        check(matches(get("ac_fan"), second, second, 25), "current value dropped");
        check(!matches(get("ac_fan"), first, second, 335), "stale value repeated");
        CarState.Snapshot fanOnly = car.apply(property("15400505", "1")).after;
        check(matches(get("ac_fan"), second, fanOnly, 101), "compressor stop cancelled valid fan");
        check(!matches(get("ac_off"), fanOnly, fanOnly, 20), "compressor stop mistaken for HVAC off");
        CarState.Snapshot off = car.apply(property("15400510", "3")).after;
        check(matches(get("ac_off"), off, off, 20), "off state missed");
        check(!matches(get("ac_fan"), second, off, 101), "stale fan after off");
        check(replaces(get("ac_off"), get("ac_fan")), "queued fan survives off");
        check(replaces(get("ac_off"), get("ac_temp")), "queued temperature survives off");
        check(interrupt(get("ac_off"), get("ac_fan")), "active fan stalls off");
        check(interrupt(get("gear_d"), get("ac_temp")), "temperature stalls gear");
        check(priority(get("turn_left_on")) > priority(get("ac_fan")), "priority");
        check(!replaces(get("door_front_left_open"), get("door_front_right_open")), "lost another door");
        check(!replaces(get("ac_temp"), get("ac_fan")), "different adjustments merged");
        check(lifetimeMs(get("ac_fan")) < 3242, "excessively delayed fan");
        check(matches(get("engine_start"), null, off, 0), "preview blocked");

        car.apply("gear=R");
        CarState.Snapshot d = car.apply("gear=D").after;
        check(matches(get("gear_d"), d, d, 455), "valid D shift lost");
        check(!matches(get("gear_d"), d, car.apply("gear=P").after, 460), "obsolete D replayed");
        check(replaces(get("gear_p"), get("gear_d")), "old gear not removed");

        CarState.Snapshot left = car.apply(property("21400a36", "2")).after;
        CarState.Snapshot released = car.apply(property("21400a36", "1")).after;
        check(matches(get("turn_left_on"), left, released, 100), "short tap lost");
        check(!matches(get("turn_left_on"), left, released, 500), "old turn repeated");
        CarState.Snapshot right = car.apply(property("21400a38", "2")).after;
        check(!matches(get("turn_left_on"), left, right, 100), "opposite turn lost");
        check(matches(get("turn_right_on"), right, right, 200), "current turn lost");

        for (Result outcome : Result.values()) {
            check(!mayRetry(outcome, true, false), "repeated started phrase " + outcome);
            check(!mayRetry(outcome, false, true), "more than one retry " + outcome);
            check(mayRetry(outcome, false, false) == (outcome != Result.COMPLETE && outcome != Result.STALE),
                    "bad retry decision " + outcome);
        }
        System.out.println("VoiceQueuePolicyTest passed");
    }

    private static String property(String id, String value) {
        return "onPropertyChange: CarValue{PropId=0x" + id + ", AreaId=0xf, Value=" + value + ", Status=0}";
    }
}
