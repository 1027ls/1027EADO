package cn.eado1027.track;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/** Observed boot/ACCON + protected system shutdown only. No guessed ACC-OFF or screen-off. */
public final class IgnitionController {
    public interface Listener {
        void onPowerUp();
        void onSystemShutdown();
    }
    public static final String FYT_ACC_ON = IgnitionPolicy.FYT_ACC_ON;
    private static final String TAG = "EADOTrackLifecycle";
    private final Context context;
    private final Listener listener;
    private final IgnitionPolicy policy = new IgnitionPolicy();
    private boolean registered;
    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (registered && intent != null) receive(intent.getAction());
        }
    };

    public IgnitionController(Context context, Listener listener) {
        Context app = context.getApplicationContext();
        this.context = app == null ? context : app;
        this.listener = listener;
    }

    public void start() {
        if (registered) return;
        IntentFilter filter = new IntentFilter(Intent.ACTION_BOOT_COMPLETED);
        filter.addAction(FYT_ACC_ON);
        filter.addAction(Intent.ACTION_SHUTDOWN);
        // ACCON may originate from a separate OEM package. It can only prioritize
        // GPS in an already-authorized desktop session, never enable recording.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(events, filter, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(events, filter);
        registered = true;
    }

    public void stop() {
        if (!registered) return;
        registered = false;
        try { context.unregisterReceiver(events); } catch (RuntimeException ignored) { }
    }

    /** An explicit app-owned service command forwarded by the manifest boot receiver. */
    public void onPowerUpRequested() { if (registered) receive(IgnitionPolicy.BOOT_COMPLETED); }

    private void receive(String action) {
        // Never delay protected shutdown archival on preference/permission queries.
        boolean shutdown = IgnitionPolicy.SHUTDOWN.equals(action);
        IgnitionPolicy.Action event = policy.onSignal(action,
                !shutdown && Settings.prefs(context).getBoolean(Settings.ENABLED, false),
                !shutdown && DesktopSession.isActive(), !shutdown && Settings.fine(context),
                SystemClock.elapsedRealtime());
        if (event == IgnitionPolicy.Action.ARCHIVE) listener.onSystemShutdown();
        else if (event == IgnitionPolicy.Action.WAKE) listener.onPowerUp();
    }

    /** No boot broadcast is allowed to turn on a disabled recorder or outlive Home. */
    public static boolean resumeEnabledSession(Context context) {
        if (!IgnitionPolicy.mayResume(Settings.prefs(context).getBoolean(Settings.ENABLED, false),
                DesktopSession.isActive(), Settings.fine(context))) return false;
        Intent intent = new Intent(context, TrackService.class).setAction(TrackService.ACTION_POWER_UP);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
            return true;
        } catch (RuntimeException blocked) {
            Log.w(TAG, "power-up recording resume unavailable", blocked);
            return false;
        }
    }
}
