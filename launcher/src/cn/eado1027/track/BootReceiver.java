package cn.eado1027.track;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (IgnitionController.FYT_ACC_ON.equals(action)) {
            DesktopStartupController.get(context).onVehiclePowerUp(true);
            IgnitionController.resumeEnabledSession(context);
            return;
        }
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (Intent.ACTION_BOOT_COMPLETED.equals(action))
            DesktopStartupController.get(context).onBootCompleted();
        // Recording starts only from the desktop's own session, not this receiver.
    }
}
