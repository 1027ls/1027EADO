package cn.eado1027.phone.checks;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import cn.eado1027.phone.CloudVehicleActivity;
import cn.eado1027.phone.CloudVehicleClient;
import cn.eado1027.phone.MainActivity;
import java.util.ArrayList;
import java.util.List;

/** Real activity routing with empty credentials in the offline test package only. */
public final class StartupFlowChecks {
    private int checks;
    public static String run(Instrumentation instrumentation) throws Exception {
        Context context = instrumentation.getTargetContext();
        if (!"cn.eado1027.phone.offlinechecks".equals(context.getPackageName()))
            throw new AssertionError("isolated startup checks required");
        CloudVehicleClient.getInstance(context).logout();
        StartupFlowChecks suite = new StartupFlowChecks();
        suite.launch(instrumentation, false);
        suite.launch(instrumentation, true);
        return suite.checks + " startup flow checks passed";
    }

    private void launch(Instrumentation instrumentation, boolean deepLink) throws Exception {
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(CloudVehicleActivity.class.getName(), null, false);
        Activity home = null, login = null;
        try {
            Intent intent = new Intent(instrumentation.getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            if (deepLink) intent.setAction(Intent.ACTION_VIEW).setData(Uri.parse("eado-track://192.168.43.1:8723"));
            home = instrumentation.startActivitySync(intent);
            login = monitor.waitForActivityWithTimeout(10_000);
            check(login != null, "missing session opens login, including deep links");
            check(login.getIntent().getBooleanExtra(CloudVehicleActivity.EXTRA_LOGIN_ONLY, false), "startup login mode selected");
            final Activity mainView = home, loginView = login;
            List<String> mainText = new ArrayList<>(), loginText = new ArrayList<>();
            boolean[] plainCode = {false};
            instrumentation.runOnMainSync(() -> {
                collect(mainView.getWindow().getDecorView(), mainText, null);
                collect(loginView.getWindow().getDecorView(), loginText, plainCode);
            });
            check(!mainText.contains("设置") && !mainText.contains("记录") && !mainText.contains("查看爱车"), "main content remains behind the session gate");
            check(loginText.contains("欢迎登录") && loginText.contains("1027EADO") && loginText.contains("短信登录") && !loginText.contains("返回"), "dedicated login page has no home bypass");
            check(plainCode[0], "SMS code uses visible numeric input");
            instrumentation.runOnMainSync(loginView::onBackPressed);
            long deadline = SystemClock.uptimeMillis() + 5000;
            while (!mainView.isFinishing() && !mainView.isDestroyed() && SystemClock.uptimeMillis() < deadline)
                SystemClock.sleep(50);
            check(mainView.isFinishing() || mainView.isDestroyed(), "cancelled login finishes main instead of showing home");
        } finally {
            final Activity a = home, b = login;
            instrumentation.runOnMainSync(() -> {
                if (b != null && !b.isFinishing()) b.finish();
                if (a != null && !a.isFinishing()) a.finish();
            });
            instrumentation.removeMonitor(monitor);
        }
    }

    private static void collect(View view, List<String> text, boolean[] plainCode) {
        if (view instanceof TextView) text.add(((TextView) view).getText().toString());
        if (plainCode != null && view instanceof EditText) {
            EditText input = (EditText) view;
            if ("短信验证码".contentEquals(input.getHint() == null ? "" : input.getHint()))
                plainCode[0] = input.getTransformationMethod() == null
                        && (input.getInputType() & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
                        && (input.getInputType() & InputType.TYPE_MASK_VARIATION) != InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), text, plainCode);
        }
    }

    private void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
}
