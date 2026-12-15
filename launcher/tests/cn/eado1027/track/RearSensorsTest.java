package cn.eado1027.track;

import java.util.regex.Pattern;

public final class RearSensorsTest {
    private static final String FRAME = "I/EvsService(  123): EvsCameraManager::postDoneWithFrame(598): "
            + "user:[0x00010000|CAMERA_USER_BUILTIN_AVM] frameNumber:[50] totalTime:[2000000us] fps:[25.1]";
    private static final String CONFIG = "I/EvsService(  123): EvsConfig::checkIsSupportRadarOpenAvm(1084): "
            + "This Car RadarType[5][EVS_RADAR_REAR_THREE]";
    private static final String REPORT = "I/Ps-Ver@230625( 4567): onPropertyChange: CarValue{PropId=0x21703406, "
            + "AreaId=0x0, Value=[-1, -1, 127, 127, 127, 127, -1, -1], Status=0, Timestamp=1000000}";

    public static void main(String[] args) {
        logFilter();
        heartbeat();
        strictSources();
        radarChanges();
        badReports();
        lastReverse();
        idleOnly();
        reset();
        System.out.println("RearSensors: 8 replay groups passed");
    }

    private static void logFilter() {
        Pattern filter = Pattern.compile(RearSensors.LOG_REGEX);
        for (String line : new String[] { FRAME, CONFIG, REPORT }) {
            String message = line.substring(line.indexOf("): ") + 3);
            check(filter.matcher(message).find(), "logcat message match");
        }
        for (String line : new String[] { FRAME.replace("BUILTIN_AVM", "BUILTIN_DVR"),
                CONFIG.replace("REAR_THREE", "FRONT_TWO"), REPORT.replace("21703406", "21703405"),
                REPORT.replace("AreaId=0x0", "AreaId=0x2"), "I/EvsService(  123): ready" }) {
            check(!filter.matcher(line).find(), "unrelated message");
        }
    }

    private static void heartbeat() {
        RearSensors s = new RearSensors();
        check(!s.avmActive(0), "unknown at startup");
        s.observe(100, FRAME);
        check(s.avmActive(2100) && s.summary(2100).contains("帧活跃"), "two-second heartbeat");
        s.observe(2150, FRAME.replace("25.1", "24.9"));
        s.observe(2149, FRAME);
        check(!s.avmActive(2149) && s.avmActive(5650), "monotonic bounds");
        check(!s.avmActive(5651) && s.summary(5651).contains("近期无帧"), "heartbeat expired");
        check(s.summary(5651).contains("24.9") && !s.summary(5651).contains("关闭"), "last rate only");
    }

    private static void strictSources() {
        RearSensors s = new RearSensors();
        String initial = s.summary(0);
        for (String bad : new String[] { null, "", "I/Other(  111): " + FRAME,
                FRAME.replace("EvsService", "EvsServiceFake"), FRAME.replace("I/", "V/"),
                FRAME.replace("0x00010000", "0x00020000"), FRAME.replace("BUILTIN_AVM", "DVR"),
                FRAME.replace("25.1", "0.0"), FRAME.replace("25.1", "NaN"),
                CONFIG.replace("EvsService", "Other"), CONFIG.replace("[5]", "[4]"),
                REPORT.replace("@230625", "@230626") }) s.observe(100, bad);
        check(initial.equals(s.summary(100)), "unexpected source or malformed frame");
        s.observe(100, CONFIG);
        check(s.summary(100).contains("后 3 探头配置") && !s.avmActive(100), "configuration only");
        check(s.summary(100).contains("暂未收到原值上报"), "configuration has no measurement");
    }

    private static void radarChanges() {
        RearSensors s = new RearSensors();
        s.observe(100, REPORT);
        String first = s.summary(100);
        check(first.contains("配置未确认") && !s.avmActive(100), "property alone");
        check(first.contains("[-1,-1,127,127,127,127,-1,-1]"), "eight raw values");
        check(first.matches("(?s).*最近上报 [0-9]{2}:[0-9]{2}:[0-9]{2} .*"), "local receipt time");
        s.observe(200, REPORT.replace("-1, -1, 127, 127", "-1, 49, 72, 84")
                .replace("1000000", "1000001"));
        check(s.summary(200).contains("[-1,49,72,84,127,127,-1,-1]"), "first changed sample");
        s.observe(300, REPORT.replace("-1, -1, 127, 127", "-1, -1, 73, 85")
                .replace("1000000", "1000002"));
        s.observe(400, REPORT);
        String changed = s.summary(400);
        check(changed.contains("[-1,-1,73,85,127,127,-1,-1]"), "latest sample wins");
        check(changed.contains("待标定") && changed.contains("暂无有效距离"), "no calibrated distance");
        check(!changed.matches("(?s).*[米左右警].*") && changed.split("\n").length == 3, "raw only");
    }

    private static void badReports() {
        RearSensors s = new RearSensors();
        String initial = s.summary(0);
        for (String bad : new String[] { REPORT.replace("AreaId=0x0", "AreaId=0x1"),
                REPORT.replace("Status=0", "Status=1"), REPORT.replace("0x21703406", "0x21703407"),
                REPORT.replace("[-1, ", "["), REPORT.replace("[-1, ", "[-1, -1, "),
                REPORT.replace("127", "128"), REPORT.replace("-1", "-129"),
                REPORT.replace("1000000", "9223372036854775808") }) s.observe(100, bad);
        check(initial.equals(s.summary(100)), "bad status, length, signed byte or timestamp");
    }

    private static String sample(int offset, String raw) {
        return REPORT.replace("-1, -1, 127, 127, 127, 127, -1, -1", raw)
                .replace("1000000", Long.toString(1000000L + offset));
    }

    private static void lastReverse() {
        String first = "-1,49,72,84,127,127,-1,-1";
        String second = "-1,-1,73,85,127,127,-1,-1";
        String idle = "-1,-1,127,127,127,127,-1,-1";
        RearSensors s = new RearSensors();
        s.observe(0, sample(0, first));
        s.setReverse(true);
        s.observe(10, sample(0, first));
        check(!s.summary(10).contains(first), "pre-shift report cannot enter reverse");
        s.observe(20, sample(1, first));
        s.setReverse(true);
        check(s.summary(20).contains(first), "gear heartbeat keeps live data");
        s.observe(30, sample(2, second));
        s.observe(40, sample(3, idle));
        check(s.summary(40).contains(idle) && !s.summary(40).contains("上次倒车"), "live idle frame");
        s.setReverse(false);
        String previous = s.summary(50);
        check(previous.contains("上次倒车") && previous.contains(second)
                && !previous.contains(first) && !previous.contains(idle), "last non-idle frame only");
        s.observe(60, sample(4, idle));
        s.setReverse(false);
        String[] lines = s.summary(60).split("\n");
        check(lines.length == 3 && lines[1].contains("最近上报") && lines[1].contains(idle)
                && lines[2].contains("上次倒车") && lines[2].contains(second), "separate recap and live data");
        s.observe(70, sample(5, first));
        check(s.summary(70).contains(second), "outside reverse cannot overwrite recap");
        s.setReverse(true);
        s.observe(80, sample(5, first));
        check(!s.summary(80).contains(first) && !s.summary(80).contains(second)
                && !s.summary(80).contains("上次倒车"), "new reverse clears both views");
        s.observe(90, sample(6, first));
        s.setReverse(false);
        check(s.summary(100).contains(first) && !s.summary(100).contains(second), "independent next shift");
        s.reset();
        check(!s.summary(110).contains(first) && !s.summary(110).contains("上次倒车"), "reset forgets recap");
    }

    private static void idleOnly() {
        RearSensors s = new RearSensors();
        for (String raw : new String[] { "0,0,0,0,0,0,0,0", "-1,-1,127,127,127,127,-1,-1",
                "0,-1,127,0,-1,127,0,0" }) {
            s.setReverse(true);
            s.observe(10, sample(1, raw));
            check(s.summary(10).contains(raw), "standby frame visible while reversing");
            s.setReverse(false);
            check(!s.summary(20).contains("上次倒车"), "standby frame not archived");
            s.reset();
        }
    }

    private static void reset() {
        RearSensors s = new RearSensors();
        String initial = s.summary(0);
        s.observe(100, FRAME);
        s.observe(110, CONFIG);
        s.observe(120, REPORT);
        s.resetRadar();
        s.observe(130, REPORT);
        check(s.summary(130).contains("暂未收到原值上报"), "duplicates cannot restore old data");
        check(s.avmActive(130) && s.summary(130).contains("后 3 探头配置"), "only radar data cleared");
        s.reset();
        check(initial.equals(s.summary(140)), "new session");
        s.observe(150, REPORT);
        check(s.summary(150).contains("最近上报"), "timestamp can restart in a new session");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
