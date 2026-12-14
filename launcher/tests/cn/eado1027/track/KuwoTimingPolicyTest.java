package cn.eado1027.track;

public final class KuwoTimingPolicyTest {
    private static int count;
    public static void main(String[] args) {
        KuwoTimingPolicy.Identity chapter = id("selected.kuwo", "638289", "叫卖图", "鸿达以太", "相声");
        check(KuwoTimingPolicy.same(chapter, id("selected.kuwo", "638289", "叫卖图", "鸿达以太", "相声")), "exact chapter target");
        check(!KuwoTimingPolicy.same(chapter, id("other.player", "638289", "叫卖图", "鸿达以太", "相声")), "other app rejected");
        check(!KuwoTimingPolicy.same(chapter, id("selected.kuwo", "638290", "叫卖图", "鸿达以太", "相声")), "new chapter rejected");
        check(!KuwoTimingPolicy.same(chapter, id("selected.kuwo", "638289", "同数字音乐", "鸿达以太", "相声")), "colliding music number rejected");
        check(!KuwoTimingPolicy.same(chapter, id("selected.kuwo", "638289", "叫卖图", "别人", "相声")), "artist changed");
        check(!KuwoTimingPolicy.same(chapter, id("selected.kuwo", "638289", "叫卖图", "鸿达以太", "其他书")), "album changed");
        check(!KuwoTimingPolicy.same(chapter, null), "missing target snapshot rejected");
        check(KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", true, true, 686020, 1013000, 10000, 10500), "actual 16m53 chapter clock accepted");
        check(KuwoTimingPolicy.usableClock(1, "MUSIC_RID", true, true, 10000, 320000, 10000, 10500), "real music clock accepted");
        check(!KuwoTimingPolicy.usableClock(4, "TEXT_TUPLE", true, true, 10, 1013000, 10000, 10500), "text tuple is not chapter RID proof");
        check(!KuwoTimingPolicy.usableClock(4, "MUSIC_RID", true, true, 10, 1013000, 10000, 10500), "mismatched source rejected");
        check(!KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", true, false, 10, 1013000, 10000, 10500), "unverified source rejected");
        check(!KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", false, true, 10, 1013000, 10000, 10500), "unavailable clock rejected");
        check(!KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", true, true, 10, 1013000, 10000, 12501), "expired chapter clock does not resurrect music duration");
        check(!KuwoTimingPolicy.fresh(10000, 9999) && !KuwoTimingPolicy.fresh(0, 10000), "invalid clocks rejected");
        check(!KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", true, true, -1, 1013000, 10000, 10500), "unknown position rejected");
        check(!KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", true, true, 10, -1, 10000, 10500), "unknown duration rejected");
        check(!KuwoTimingPolicy.usableClock(4, "CHAPTER_RID", true, true, 1013001, 1013000, 10000, 10500), "out of range position rejected");
        check(!KuwoTimingPolicy.onlineMusic(4) && !KuwoTimingPolicy.onlineMusic(-1), "chapter and unknown never query music lyrics or SSR");
        check(KuwoTimingPolicy.onlineMusic(1), "verified music may query music APIs");
        System.out.println("KuwoTimingPolicyTest: " + count + " checks passed");
    }
    private static KuwoTimingPolicy.Identity id(String p, String i, String t, String a, String b) { return new KuwoTimingPolicy.Identity(p, i, t, a, b); }
    private static void check(boolean value, String message) { count++; if (!value) throw new AssertionError(message); }
}
