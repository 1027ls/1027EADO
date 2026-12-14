package cn.eado1027.track;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CharacterCodingException;

/** Bounded, pure Java LRC parser. Offset is added to timestamps in milliseconds. */
public final class LrcParser {
    public static final int MAX_CHARACTERS = 1024 * 1024, MAX_TIMED_LINES = 20000;
    // Hour form has a dot fraction; otherwise a third colon field is the
    // common LRC centisecond/millisecond fraction, e.g. [00:02:34] = 2.34s.
    private static final Pattern TIME = Pattern.compile("\\[(?:(\\d{1,6}):(\\d{1,2}):(\\d{1,2})\\.(\\d{1,3})|(\\d{1,6}):(\\d{1,2})(?:[.:](\\d{1,3}))?)\\]");
    private static final Pattern OFFSET = Pattern.compile("(?im)\\[offset:([+-]?\\d+)\\]");
    private static final Pattern META = Pattern.compile("(?:\\[[A-Za-z]+:[^\\]]*\\]\\s*)+");
    public static final class Line {
        public final long timeMs;
        public final String text;
        Line(long timeMs, String text) { this.timeMs = timeMs; this.text = text; }
    }
    public static final class Result {
        public final List<Line> lines;
        public final boolean timed;
        public final String plainText, error;
        Result(List<Line> lines, String text, String error) {
            this.lines = Collections.unmodifiableList(lines); timed = !lines.isEmpty();
            plainText = text; this.error = error;
        }
        public int currentIndex(long positionMs) {
            int low = 0, high = lines.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (lines.get(middle).timeMs <= positionMs) low = middle + 1; else high = middle;
            }
            int found = low - 1;
            while (found > 0 && lines.get(found - 1).timeMs == lines.get(found).timeMs) found--;
            return found;
        }
    }
    private LrcParser() { }
    public static String decode(byte[] bytes) {
        if (bytes == null) return "";
        if (bytes.length > MAX_CHARACTERS) return "";
        if (bytes.length >= 2 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 254)
            return new String(bytes, 2, bytes.length - 2, Charset.forName("UTF-16LE"));
        if (bytes.length >= 2 && (bytes[0] & 255) == 254 && (bytes[1] & 255) == 255)
            return new String(bytes, 2, bytes.length - 2, Charset.forName("UTF-16BE"));
        try {
            return Charset.forName("UTF-8").newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalidUtf8) {
            return new String(bytes, Charset.forName("GB18030"));
        }
    }
    public static Result parse(String input) {
        if (input == null) input = "";
        if (input.length() > MAX_CHARACTERS) return empty("歌词文件超过 1 MB");
        input = input.replace("\uFEFF", "").replace("\u0000", "");
        long offset = 0;
        Matcher offsets = OFFSET.matcher(input);
        while (offsets.find()) try { offset = Long.parseLong(offsets.group(1)); }
        catch (NumberFormatException ignored) { }
        ArrayList<Line> lines = new ArrayList<Line>();
        StringBuilder plain = new StringBuilder();
        for (String raw : input.split("\\r?\\n|\\r", -1)) {
            String row = raw.trim();
            if (row.isEmpty() || META.matcher(row).matches()) continue;
            Matcher times = TIME.matcher(row);
            ArrayList<Long> stamps = new ArrayList<Long>();
            int end = 0;
            while (times.find() && row.substring(end, times.start()).trim().isEmpty()) {
                long value = timestamp(times);
                if (value >= 0) stamps.add(value);
                end = times.end();
            }
            String text = row.substring(end).trim();
            if (plain.length() > 0) plain.append('\n');
            plain.append(text);
            for (Long time : stamps) {
                if (lines.size() >= MAX_TIMED_LINES) return empty("歌词时间行过多");
                long value;
                if (offset > 0 && time > Long.MAX_VALUE - offset) value = Long.MAX_VALUE;
                else if (offset < 0 && offset < -time) value = 0;
                else value = time + offset;
                lines.add(new Line(value, text));
            }
        }
        Collections.sort(lines, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) { return a.timeMs < b.timeMs ? -1 : a.timeMs == b.timeMs ? 0 : 1; }
        });
        return new Result(lines, plain.toString(), "");
    }
    private static long timestamp(Matcher match) {
        try {
            boolean hours = match.group(1) != null;
            long first = Long.parseLong(match.group(hours ? 1 : 5));
            int second = Integer.parseInt(match.group(hours ? 2 : 6));
            String third = hours ? match.group(3) : null, fraction = match.group(hours ? 4 : 7);
            if (second >= 60 || (third != null && Integer.parseInt(third) >= 60)) return -1;
            long seconds = third == null ? first * 60 + second : first * 3600 + second * 60 + Integer.parseInt(third);
            int millis = fraction == null ? 0 : Integer.parseInt(fraction) * (fraction.length() == 1 ? 100 : fraction.length() == 2 ? 10 : 1);
            return seconds * 1000 + millis;
        } catch (NumberFormatException invalid) { return -1; }
    }
    private static Result empty(String error) { return new Result(new ArrayList<Line>(), "", error); }
}
