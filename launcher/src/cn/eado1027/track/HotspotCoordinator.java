package cn.eado1027.track;

import android.content.Context;
import android.os.Build;

/** API17-safe facade. The existing authenticated sync implementation is API21+.
 * Old systems keep local GPS recording/export and never instantiate its network
 * callback or cryptography; no protocol or remembered-key storage is downgraded.
 */
final class HotspotCoordinator {
    interface Backend {
        void serviceActive(boolean active);
        void startManual();
        void stopManual();
        boolean isManual();
        TrackHotspotServer server();
        boolean isAdvertised();
        boolean hasRemembered();
        String problem();
        boolean approve(TrackHotspotServer.Pairing visible);
        void forget();
    }
    private static HotspotCoordinator instance;
    private final Backend modern;

    static HotspotCoordinator get(Context context) {
        if (instance == null) instance = new HotspotCoordinator(context.getApplicationContext());
        return instance;
    }
    private HotspotCoordinator(Context context) {
        modern = Build.VERSION.SDK_INT >= 21 ? Api21.create(context) : null;
    }
    boolean isSupported() { return modern != null; }
    void serviceActive(boolean active) { if (modern != null) modern.serviceActive(active); }
    void startManual() { if (modern != null) modern.startManual(); }
    void stopManual() { if (modern != null) modern.stopManual(); }
    boolean isManual() { return modern != null && modern.isManual(); }
    TrackHotspotServer server() { return modern == null ? null : modern.server(); }
    boolean isAdvertised() { return modern != null && modern.isAdvertised(); }
    boolean hasRemembered() { return modern != null && modern.hasRemembered(); }
    String problem() { return modern == null ? "热点同步需要 Android 5.0 或更新系统；本机 GPS 记录与 GPX 导出仍可使用。" : modern.problem(); }
    boolean approve(TrackHotspotServer.Pairing visible) { return modern != null && modern.approve(visible); }
    void forget() { if (modern != null) modern.forget(); }
    private static final class Api21 {
        static Backend create(Context context) { return ModernHotspotCoordinator.get(context); }
    }
}
