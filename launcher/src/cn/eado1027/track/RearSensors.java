package cn.eado1027.track;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Session-local evidence only. No distance conversion or target classification. */
final class RearSensors {
    // logcat filters the message. Validate the brief-format source tag separately below.
    private static final String AVM = "EvsCameraManager::postDoneWithFrame\\([0-9]+\\):\\s*"
            + "user:\\[0x00010000\\|CAMERA_USER_BUILTIN_AVM\\]";
    private static final String CONFIG = "EvsConfig::checkIsSupportRadarOpenAvm\\([0-9]+\\):\\s*"
            + "This Car RadarType\\[5\\]\\[EVS_RADAR_REAR_THREE\\]";
    private static final String PROPERTY = "onPropertyChange:\\s*CarValue\\{PropId=0x21703406,\\s*AreaId=0x0,";
    static final String LOG_REGEX = "(" + AVM + "|" + CONFIG + "|" + PROPERTY + ")";

    private static final String EVS_TAG = "I/EvsService\\(\\s*[0-9]+\\):\\s*";
    private static final Pattern FRAME = Pattern.compile(EVS_TAG + AVM
            + "\\s+frameNumber:\\[[0-9]+\\]\\s+totalTime:\\[[0-9]+us\\]"
            + "\\s+fps:\\[([0-9]{1,3}(?:\\.[0-9]{1,3})?)\\]\\s*");
    private static final Pattern REAR_THREE = Pattern.compile(EVS_TAG + CONFIG + "\\s*");
    private static final String BYTE = "-?[0-9]{1,3}";
    private static final Pattern REPORT = Pattern.compile("I/Ps-Ver@230625\\(\\s*[0-9]+\\):\\s*"
            + PROPERTY + "\\s*Value=\\[(" + BYTE + "(?:,\\s*" + BYTE + "){7})\\],\\s*"
            + "Status=0,\\s*Timestamp=([0-9]{1,19})\\}\\s*");
    // The built-in AVM reports approximately every two seconds. Missing reports cannot prove shutdown.
    private static final long FRAME_FRESH_MS = 3500L;

    private long frameAt = -1L, sampleTimestamp = -1L, receivedWallMs, reverseWallMs;
    private String fps, raw, reverseRaw;
    private boolean threeSensors, reversing;

    synchronized void observe(long nowMs, String line) {
        if (line == null || nowMs < 0) return;
        if (line.startsWith("I/EvsService(")) {
            if (line.contains("CAMERA_USER_BUILTIN_AVM") && nowMs >= frameAt) {
                Matcher m = FRAME.matcher(line);
                if (m.matches() && Double.parseDouble(m.group(1)) > 0) {
                    fps = m.group(1);
                    frameAt = nowMs;
                }
            } else if (!threeSensors && line.contains("EVS_RADAR_REAR_THREE")) {
                threeSensors = REAR_THREE.matcher(line).matches();
            }
            return;
        }
        if (!line.startsWith("I/Ps-Ver@230625(") || !line.contains("0x21703406")) return;
        Matcher m = REPORT.matcher(line);
        if (!m.matches()) return;
        try {
            long timestamp = Long.parseLong(m.group(2));
            if (timestamp <= sampleTimestamp) return;
            StringBuilder values = new StringBuilder();
            boolean nonIdle = false;
            for (String token : m.group(1).split(",")) {
                byte value = Byte.parseByte(token.trim());
                // Exclude observed idle codes from the recap only. Keep every byte in the live view.
                if (value != 0 && value != -1 && value != 127) nonIdle = true;
                if (values.length() > 0) values.append(',');
                values.append(value);
            }
            raw = values.toString();
            sampleTimestamp = timestamp;
            // The vehicle property timestamp is not wall time. Show local receipt time only.
            receivedWallMs = System.currentTimeMillis();
            if (reversing && nonIdle) {
                reverseRaw = raw;
                reverseWallMs = receivedWallMs;
            }
        } catch (NumberFormatException invalid) {
            // Keep the previous complete sample on malformed or out-of-range data.
        }
    }

    synchronized boolean avmActive(long nowMs) {
        return frameAt >= 0 && nowMs >= frameAt && nowMs - frameAt <= FRAME_FRESH_MS;
    }

    synchronized void setReverse(boolean active) {
        if (reversing == active) return;
        reversing = active;
        resetRadar();
        if (active) {
            reverseRaw = null;
            reverseWallMs = 0L;
        }
    }

    synchronized String summary(long nowMs) {
        String camera = fps == null ? "未收到帧上报"
                : (avmActive(nowMs) ? "帧活跃  " : "近期无帧  上次 ") + fps + " 帧/秒";
        String config = threeSensors ? "后 3 探头配置" : "后雷达配置未确认";
        String radar = config + " · 待标定，暂无有效距离";
        String report = raw == null ? "暂未收到原值上报" : "最近上报 " + sample(receivedWallMs, raw);
        if (!reversing && reverseRaw != null) {
            String previous = "上次倒车 " + sample(reverseWallMs, reverseRaw);
            if (raw == null) return "360°  " + camera + "\n" + radar + "\n" + previous;
            return "360°  " + camera + " · " + radar + "\n" + report + "\n" + previous;
        }
        return "360°  " + camera + "\n" + radar + "\n" + report;
    }

    private static String sample(long wallMs, String values) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(wallMs)) + "  [" + values + "]";
    }

    synchronized void resetRadar() {
        // Retain the timestamp within this session so duplicates cannot restore an old sample.
        receivedWallMs = 0L;
        raw = null;
    }

    synchronized void reset() {
        resetRadar();
        reversing = false;
        reverseRaw = null;
        reverseWallMs = 0L;
        frameAt = sampleTimestamp = -1L;
        fps = null;
        threeSensors = false;
    }
}
