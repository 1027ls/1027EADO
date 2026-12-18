package cn.eado1027.track;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

/** Re-registers protected wake events whenever Android legitimately creates our process.
 * No activity is opened here, including package-replacement/component startup.
 */
public final class DesktopApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        if (!DesktopStartupController.vehicleProfile()) return;
        // Load the local opt-in before the first shift. No network access on startup.
        ReverseFlashController.get(this);
        final DesktopStartupController startup = DesktopStartupController.get(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityDestroyed(Activity activity) {
                if (activity.getClass().getName().equals(getPackageName() + ".LauncherActivity")
                        && activity.isFinishing() && !activity.isChangingConfigurations())
                    startup.onIntentionalExit();
            }
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityResumed(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
        });
    }
}
