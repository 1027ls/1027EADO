package cn.eado1027.track;

import java.nio.charset.Charset;
import java.util.Arrays;

public final class MusicDataTest {
    private static int checks;
    public static void main(String[] args) {
        require(position(1000, 10000, 1000, 1, true, 2000) == 2000, "normal projection");
        require(position(1000, 10000, 1000, 2, true, 2000) == 3000, "speed multiplier");
        require(position(1000, 10000, 1000, 0, true, 9999) == 1000, "pause freezes");
        require(position(1000, 10000, 0, 0, true, 9999) == 1000, "pause without update timestamp");
        require(position(1000, 10000, 1000, -1, true, 1500) == 500, "rewind");
        require(position(1000, 10000, 1000, -1, true, 3000) == 0, "rewind lower bound");
        require(position(9000, 10000, 1000, 1, true, 9999) == 10000, "duration upper bound");
        require(position(12000, 10000, 1000, -1, true, 2000) == 9000, "bad anchor clamped before rewind");
        require(position(1000, -1, 1000, 1, false, 2000) == -1, "unknown position");
        require(position(-1, -1, 1000, 1, true, 2000) == -1, "player position unknown");
        require(position(0, -1, 0, 1, true, 2000) == -1, "moving without anchor time");
        require(position(0, -1, 1000, Float.NaN, true, 2000) == -1, "NaN speed");
        require(position(0, -1, 1000, Float.POSITIVE_INFINITY, true, 2000) == -1, "infinite speed");
        require(position(0, -1, 5000, 1, true, 1000) == -1, "clock rollback");
        require(position(0, -1, 1000, 1, true, 1001 + PlaybackTimeline.MAX_ANCHOR_AGE_MS) == -1, "stale anchor");
        require(position(Long.MAX_VALUE - 1, -1, 1000, 64, true, 9999) == Long.MAX_VALUE, "saturating long boundary");
        PlaybackTimeline.TrackGuard guard = new PlaybackTimeline.TrackGuard();
        require(guard.accept("old", 80000, 1000, 2000), "initial attach");
        require(!guard.accept("new", 80000, 1000, 2100), "new track rejects old position");
        require(!guard.accept("new", 80000, 1000, 2200), "old position remains rejected");
        require(guard.accept("new", 20000, 2300, 2400), "fresh new-track position");
        require(guard.accept("next", 0, 2300, 2500), "playback-before-metadata near-zero reset");
        guard.reset(); require(guard.accept("third", 9000, 1000, 3000), "session reset");

        LrcParser.Result lrc = LrcParser.parse("[ti:歌名]\n[ar:歌手]\n[00:02.34][00:01.2]同一句\n[00:03.456]第三句");
        require(lrc.timed && lrc.lines.size() == 3, "multiple timestamps");
        require(lrc.lines.get(0).timeMs == 1200 && lrc.lines.get(1).timeMs == 2340 && lrc.lines.get(2).timeMs == 3456, "fraction precision and sort");
        require(!lrc.plainText.contains("歌名") && lrc.plainText.contains("第三句"), "metadata omitted");
        require(lrc.currentIndex(1199) == -1 && lrc.currentIndex(1200) == 0 && lrc.currentIndex(9999) == 2, "current line bounds");
        require(LrcParser.parse("[01:02:03.004]小时").lines.get(0).timeMs == 3723004, "hour timestamp");
        require(LrcParser.parse("[00:02:34]百分秒").lines.get(0).timeMs == 2340, "colon fractional LRC timestamp");
        require(LrcParser.parse("[00:01.000]句\n[offset:+250]").lines.get(0).timeMs == 1250, "global positive offset");
        require(LrcParser.parse("[offset:-1500]\n[00:01.000]句").lines.get(0).timeMs == 0, "negative offset lower bound");
        require(!LrcParser.parse("[00:99]错误\n纯文本").timed, "invalid seconds not timed");
        require(!LrcParser.parse("纯文本歌词").timed && LrcParser.parse("纯文本歌词").plainText.equals("纯文本歌词"), "plain lyrics");
        LrcParser.Result bilingual = LrcParser.parse("[00:01]原文\n[00:01]翻译\n[00:02]next");
        require(bilingual.currentIndex(1000) == 0 && bilingual.lines.get(1).text.equals("翻译"), "same-time group stable order");
        require(LrcParser.parse(null).lines.isEmpty(), "null lyrics");
        char[] huge = new char[LrcParser.MAX_CHARACTERS + 1]; Arrays.fill(huge, 'x');
        require(!LrcParser.parse(new String(huge)).error.isEmpty(), "oversized text bounded");
        require(LrcParser.parse(LrcParser.decode("\uFEFF[00:01]中文".getBytes(Charset.forName("UTF-8")))).lines.get(0).text.equals("中文"), "UTF8 BOM");
        byte[] utf16 = "[00:01]中文".getBytes(Charset.forName("UTF-16LE"));
        byte[] utf16Bom = new byte[utf16.length + 2]; utf16Bom[0] = (byte)255; utf16Bom[1] = (byte)254;
        System.arraycopy(utf16, 0, utf16Bom, 2, utf16.length);
        require(LrcParser.parse(LrcParser.decode(utf16Bom)).lines.get(0).text.equals("中文"), "UTF16 BOM");
        require(LrcParser.decode("中文歌词".getBytes(Charset.forName("GB18030"))).equals("中文歌词"), "legacy Chinese text encoding");
        require(LrcFileMatcher.score("歌手 - 歌曲.LRC", "歌曲", "歌手") == 2, "artist-title filename");
        require(LrcFileMatcher.score("歌曲 - 歌手.lrc", "歌曲", "歌手") == 2, "title-artist filename");
        require(LrcFileMatcher.score("歌曲.lrc", "歌曲", "歌手") == 1, "bare title fallback");
        require(LrcFileMatcher.score("相似歌曲.lrc", "歌曲", "歌手") == 0, "no fuzzy track guessing");
        require(LrcFileMatcher.score("歌曲.mp3", "歌曲", "歌手") == 0, "only LRC");
        require(LrcFileMatcher.score("anything.lrc", "", "歌手") == 0, "unknown title never chooses arbitrary file");
        System.out.println("MusicDataTest: " + checks + " progress, track transition, LRC and filename checks passed");
    }
    private static long position(long p, long d, long t, float speed, boolean known, long now) {
        return PlaybackTimeline.positionAt(p, d, t, speed, known, now);
    }
    private static void require(boolean okay, String message) { checks++; if (!okay) throw new AssertionError(message); }
}
