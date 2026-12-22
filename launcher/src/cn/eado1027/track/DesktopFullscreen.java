package cn.eado1027.track;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/** Edge-to-edge cockpit; bars remain available through the platform's edge gesture. */
final class DesktopFullscreen {
    private DesktopFullscreen() { }

    static boolean hasVehicleBar() {
        return "changan_car".equals(Build.PRODUCT) || Build.DEVICE.startsWith("spm8666p1");
    }

    static Context vehicleTypography(Context base) {
        if (!hasVehicleBar()) return base;
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        if (configuration.fontScale >= 1.24f) return base;
        configuration.fontScale = 1.24f;
        return base.createConfigurationContext(configuration);
    }

    // The FYT HVAC strip belongs to SystemUI. Some firmware supplies no insets
    // for it, while other builds already size the activity above the strip.
    static void showVehicleBar(Activity activity) {
        if (!hasVehicleBar()) return;
        activity.sendBroadcast(new Intent("com.incall.action.AirBottomView.Show")
                .setPackage("com.android.systemui").addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES));
    }

    static void fitVehicleBar(Activity activity) {
        if (!hasVehicleBar()) return;
        View content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        int base = content.getPaddingBottom();
        int[] xy = new int[2];
        android.graphics.Point panel = new android.graphics.Point();
        content.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob) -> {
            activity.getWindowManager().getDefaultDisplay().getRealSize(panel);
            view.getLocationOnScreen(xy);
            int pad = WidgetLayoutPolicy.bottomPadding(panel.y, xy[1]+view.getHeight());
            if (view.getPaddingBottom()!=base+pad)
                view.setPadding(view.getPaddingLeft(),view.getPaddingTop(),view.getPaddingRight(),base+pad);
        });
    }
    static void apply(Activity activity) {
        Window window = activity.getWindow();
        if (hasVehicleBar()) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN);
            return;
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) Api28.allowShortEdges(window);
        if (Build.VERSION.SDK_INT >= 30) { Api30.hideBars(window); return; }
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        if (Build.VERSION.SDK_INT >= 19) flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility() | flags);
    }
    private static final class Api28 {
        static void allowShortEdges(Window window) {
            WindowManager.LayoutParams attributes = window.getAttributes();
            if (attributes.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(attributes);
            }
        }
    }
    private static final class Api30 {
        static void hideBars(Window window) {
            window.setDecorFitsSystemWindows(false);
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(android.view.WindowInsets.Type.systemBars());
            }
        }
    }
}
