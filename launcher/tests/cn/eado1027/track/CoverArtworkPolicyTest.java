package cn.eado1027.track;

public final class CoverArtworkPolicyTest {
    private static int count;
    public static void main(String[] args) {
        CoverArtworkPolicy.Track verified = track("music.player", "RID1", "我知道", "BY2", "专辑");
        yes(verified, track("music.player", "RID1", "我知道", "BY2", "专辑"), true, "play/pause same track");
        yes(verified, track("music.player", "", "我知道", "BY2", "专辑"), true, "temporary missing ID");
        yes(verified, track("music.player", "RID1", "我知道", "BY2", ""), true, "same ID temporary missing album");
        yes(verified, track("music.player", "RID2", "我知道", "BY2", "专辑"), false, "explicit ID conflict");
        yes(verified, track("other.player", "RID1", "我知道", "BY2", "专辑"), false, "other package");
        yes(verified, track("music.player", "RID1", "另一首", "BY2", "专辑"), false, "different title");
        yes(verified, track("music.player", "RID1", "我知道", "其他歌手", "专辑"), false, "different artist");
        yes(verified, track("music.player", "RID1", "我知道", "BY2", "另一专辑"), false, "explicit album conflict");
        yes(verified, track("music.player", "", "我知道", "BY2", ""), false, "ambiguous missing ID and album");
        yes(verified, track("music.player", "RID1", "", "BY2", "专辑"), false, "unknown title");
        yes(verified, track("music.player", "RID1", "我知道", "", "专辑"), false, "unknown artist");
        yes(verified, track("", "RID1", "我知道", "BY2", "专辑"), false, "unknown package");
        yes(null, verified, false, "no verified identity");
        yes(verified, null, false, "no current metadata");
        yes(track("music.player", "", "我知道", "BY2", ""),
                track("music.player", "", "我知道", "BY2", ""), true, "exact text identity without IDs");
        yes(verified, track("music.player", "rid1", "我知道", "BY2", "专辑"), false, "IDs are case sensitive");
        yes(verified, track(" music.player ", " RID1 ", " 我知道 ", " BY2 ", " 专辑 "), true, "same trimmed metadata");
        // Retaining a partial update must not erase the original known ID.
        yes(verified, track("music.player", "RID2", "我知道", "BY2", "专辑"), false, "verified ID remains authoritative");
        CoverArtworkPolicy.Track partial = CoverArtworkPolicy.retainKnownFields(verified,
                track("music.player", "", "我知道", "BY2", "专辑"));
        require("RID1".equals(partial.mediaId), "partial metadata cannot erase verified ID");
        yes(partial, track("music.player", "RID2", "我知道", "BY2", "专辑"), false,
                "conflicting later ID cannot inherit prior image");
        CoverArtworkPolicy.Track noAlbum = CoverArtworkPolicy.retainKnownFields(verified,
                track("music.player", "RID1", "我知道", "BY2", ""));
        require("专辑".equals(noAlbum.album), "retain known album in verification guard");
        CoverArtworkPolicy.Track changed = CoverArtworkPolicy.retainKnownFields(verified,
                track("music.player", "RID2", "另一首", "BY2", "新专辑"));
        require("RID2".equals(changed.mediaId) && "新专辑".equals(changed.album), "new track is not merged with previous identity");
        require(CoverArtworkPolicy.matchesLookup(verified, "music.player", "RID1", "我知道", "BY2"), "remote exact identity");
        require(!CoverArtworkPolicy.matchesLookup(verified, "other.player", "RID1", "我知道", "BY2"), "remote wrong package");
        require(!CoverArtworkPolicy.matchesLookup(verified, "music.player", "RID2", "我知道", "BY2"), "remote wrong ID");
        require(!CoverArtworkPolicy.matchesLookup(verified, "music.player", "", "我知道", "BY2"), "remote missing ID");
        require(!CoverArtworkPolicy.matchesLookup(verified, "music.player", "RID1", "另一首", "BY2"), "remote wrong title");
        require(!CoverArtworkPolicy.matchesLookup(verified, "music.player", "RID1", "我知道", "其他人"), "remote wrong artist");
        require(!CoverArtworkPolicy.matchesLookup(track("music.player", "", "我知道", "BY2", "专辑"),
                "music.player", "RID1", "我知道", "BY2"), "remote cannot borrow missing current ID");
        CoverArtworkPolicy.RetryBudget retry = new CoverArtworkPolicy.RetryBudget();
        require(retry.nextDelay() < 0, "idle artwork has no timer");
        retry.bind("package/rid/track-a"); long token = retry.token();
        require(retry.nextDelay() == 2000L && retry.claim("package/rid/track-a", token), "first retry waits two seconds");
        retry.bind("package/rid/track-a");
        require(retry.nextDelay() == 5000L && retry.claim("package/rid/track-a", token), "same-track refresh does not replenish budget");
        require(retry.nextDelay() < 0 && !retry.claim("package/rid/track-a", token), "offline does not loop after three rounds");
        retry.bind("package/rid/track-b");
        require(!retry.current("package/rid/track-a", token), "late old-track timer cannot claim new request");
        require(retry.nextDelay() == 2000L, "new selected track has its own bounded budget");
        long nextToken = retry.token(); retry.cancel();
        require(!retry.claim("package/rid/track-b", nextToken), "success/stop/chapter cancels pending retry");
        System.out.println("CoverArtworkPolicyTest: " + count + " checks passed");
    }
    private static CoverArtworkPolicy.Track track(String pkg, String id, String title, String artist, String album) {
        return new CoverArtworkPolicy.Track(pkg, id, title, artist, album);
    }
    private static void yes(CoverArtworkPolicy.Track first, CoverArtworkPolicy.Track next, boolean expected, String message) {
        require(CoverArtworkPolicy.sameTrack(first, next) == expected, message);
    }
    private static void require(boolean condition, String message) {
        count++; if (!condition) throw new AssertionError(message);
    }
}
