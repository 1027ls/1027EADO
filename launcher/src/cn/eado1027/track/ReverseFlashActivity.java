package cn.eado1027.track;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;

/** A phone may sign in. Only an adapted head unit may enroll an automatic flash. */
public final class ReverseFlashActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Runnable> palette = new ArrayList<>();
    private ReverseFlashController controller;
    private ReverseFlashController.State shown;
    private LinearLayout about, loginForm, accountForm, choices;
    private TextView status, message, formTitle, vehicle, latestShift;
    private EditText phone, code, pin;
    private Button send, login, enable, disable, reload, logout;
    private boolean night, phoneMode;
    private ReverseFlashSwitch toggle;
    private int selected = -1, seconds = -1;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(DesktopFullscreen.vehicleTypography(base));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT < 24) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        // Keep the window resizable on Android 9 when the landscape keyboard appears.
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        controller = ReverseFlashController.get(this);
        phoneMode = !DesktopStartupController.vehicleProfile() && !DesktopFullscreen.hasVehicleBar()
                && !getPackageManager().hasSystemFeature("android.hardware.type.automotive");
        night = isNight();
        LinearLayout page = layout(false);
        page.setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= 26)
            page.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        int width = getResources().getConfiguration().screenWidthDp;
        int gutter = dp(Math.max(18, (width - 1420) / 2));
        page.setPadding(gutter, dp(12), gutter, 0);
        palette.add(() -> page.setBackground(CockpitTheme.background(night)));

        LinearLayout bar = layout(true);
        bar.addView(button("‹  返回", false, this::finish));
        TextView heading = label(phoneMode ? "车机登录" : "倒挡自动闪灯", 24, true);
        heading.setPadding(dp(20), 0, dp(6), 0);
        bar.addView(heading, weight(1));
        logout = button("退出登录", false, () -> { clearInputs(); controller.logout(); render(); });
        bar.addView(logout);
        page.addView(bar);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        boolean wide = width >= (phoneMode ? 620 : 820);
        LinearLayout body = layout(wide);
        body.setGravity(Gravity.CENTER);
        body.setPadding(0, dp(16), 0, dp(20));
        about = card();
        LinearLayout form = card();
        if (wide || !phoneMode) body.addView(about, wide ? weight(43) : row(0));
        LinearLayout.LayoutParams formParams = wide ? weight(57) : row(14);
        if (wide) formParams.leftMargin = dp(20);
        body.addView(form, formParams);
        if (!wide && phoneMode) body.addView(about, row(12));
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        if (DesktopStartupController.vehicleProfile()) {
            toggle = new ReverseFlashSwitch(this);
            palette.add(() -> toggle.setTextColor(CockpitTheme.foreground(night)));
            about.addView(toggle, row(0));
        }
        status = label("", 20, true);
        about.addView(status);
        if (phoneMode) {
            about.addView(label("请在车机上首次授权。以后挂入 R 挡时，车机自动请求闪灯。", 17, false), row(12));
        } else {
            latestShift = label("", 17, false);
            about.addView(latestShift, row(10));
            about.addView(label("每次挂入 R 挡只请求一次短闪，快速过挡也会触发。两次请求至少间隔 "
                    + ReverseFlashGate.COOLDOWN_SECONDS + " 秒，间隔内跳过，不补发。", 17, false), row(16));
            about.addView(label("关闭开关保留本机授权。清除授权或退出登录会删除控车码。", 17, false), row(12));
            about.addView(label("网络可能延迟。已发出的闪灯请求无法撤回，退出倒挡后也可能执行。", 17, false), row(12));
        }
        formTitle = label("", 22, true);
        form.addView(formTitle);
        message = label("", 16, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(message, row(8));
        loginForm = layout(false);
        phone = field("长安账号手机号", 11, false);
        code = field("短信验证码", 8, true);
        loginForm.addView(phone, row(16));
        LinearLayout codeRow = layout(true);
        codeRow.addView(code, weight(1));
        send = button("获取验证码", false, () -> {
            String mobile = phone.getText().toString();
            if (!mobile.matches("1[0-9]{10}")) { warn("请输入 11 位手机号"); return; }
            code.setText("");
            controller.sendCode(mobile);
            render();
        });
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(-2, -2);
        sendParams.leftMargin = dp(10);
        codeRow.addView(send, sendParams);
        loginForm.addView(codeRow, row(12));
        login = button("登录", true, this::submitLogin);
        loginForm.addView(login, row(16));
        code.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            if (login.isEnabled()) submitLogin();
            return true;
        });
        form.addView(loginForm);

        accountForm = layout(false);
        vehicle = label("", 19, false);
        accountForm.addView(vehicle, row(12));
        choices = layout(false);
        accountForm.addView(choices);
        reload = button("重新获取车辆", false, () -> { controller.reloadCars(); render(); });
        accountForm.addView(reload, row(12));
        pin = field("首次授权 · 控车码", 12, true);
        accountForm.addView(pin, row(16));
        enable = button("授权并开启自动闪灯", true, this::submitEnable);
        accountForm.addView(enable, row(14));
        disable = button("清除闪灯授权", false, () -> { pin.setText(""); controller.disable(); render(); });
        accountForm.addView(disable, row(16));
        form.addView(accountForm);
        setContentView(page);
        page.requestFocus();
        palette.forEach(Runnable::run);
        render();
    }

    private void submitLogin() {
        String mobile = phone.getText().toString(), sms = code.getText().toString();
        if (!mobile.matches("1[0-9]{10}")) { warn("请输入 11 位手机号"); return; }
        if (!sms.matches("[0-9]{4,8}")) { warn("请输入正确的短信验证码"); return; }
        hideKeyboard();
        code.setText("");
        controller.login(mobile, sms);
        render();
    }

    private void submitEnable() {
        ReverseFlashController.State current = controller.state();
        if (current != shown || current.busy || current.authorized || !current.signedIn
                || selected < 0 || selected >= current.vehicles.length) { render(); return; }
        String value = pin.getText().toString();
        if (!value.matches("[0-9]{4,12}")) { warn("请输入 4 至 12 位数字控车码"); return; }
        hideKeyboard();
        pin.setText("");
        controller.enable(selected, value);
        render();
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() { render(); main.postDelayed(this, 400L); }
    };

    @Override protected void onResume() {
        super.onResume();
        if (controller == null) return;
        DesktopFullscreen.setVehicleBarHidden(this, true);
        poll.run();
    }

    @Override protected void onPause() {
        main.removeCallbacks(poll);
        if (controller != null) {
            pin.setText("");
            code.setText("");
            DesktopFullscreen.setVehicleBarHidden(this, false);
        }
        super.onPause();
    }

    private void render() {
        if (latestShift != null) {
            String detail = Engine.get(this).reverseStatus();
            if (!detail.contentEquals(latestShift.getText())) latestShift.setText(detail);
        }
        ReverseFlashController.State s = controller.state();
        boolean nextNight = isNight(), recolor = night != nextNight;
        if (recolor) { night = nextNight; palette.forEach(Runnable::run); }
        int remaining = controller.smsSeconds();
        if (remaining != seconds || s != shown) {
            seconds = remaining;
            send.setText(seconds > 0 ? seconds + " 秒后重发" : "获取验证码");
            active(send, !s.busy && seconds <= 0);
        }
        if (s == shown && !recolor) return;
        boolean different = shown == null || shown.signedIn != s.signedIn
                || !java.util.Objects.equals(shown.account, s.account)
                || !Arrays.equals(shown.vehicles, s.vehicles);
        if (different && (s.signedIn || shown == null || shown.signedIn || s.needsClear)) {
            clearInputs();
            selected = s.vehicles.length == 1 ? 0 : -1;
        }
        if (s.authorized) selected = s.selected;
        else if (shown != null && shown.authorized) selected = s.vehicles.length == 1 ? 0 : -1;
        shown = s;
        boolean signedIn = s.ready && s.signedIn && !s.needsClear;
        boolean canChoose = signedIn && !s.authorized && s.vehicles.length > 0
                && DesktopStartupController.vehicleProfile();
        visible(about, s.ready || s.busy || s.needsClear);
        status.setText(phoneMode ? "倒挡自动闪灯" :
                !DesktopStartupController.vehicleProfile() ? "当前设备不支持自动触发" :
                s.enabled ? "联动已开启" : s.servicePaused ? "服务拒绝 · 联动已暂停" :
                s.authorized ? "联动已关闭 · 保留授权" : "请先完成首次授权");
        status.setTextColor(CockpitTheme.accent(night));
        logout.setText(s.needsClear ? "清除登录信息" : "退出登录");
        visible(logout, s.signedIn || s.needsClear);
        formTitle.setText(s.needsClear ? "登录信息异常" : signedIn ? "长安账号  " + s.account : "长安账号");
        visible(loginForm, s.ready && !s.signedIn && !s.needsClear);
        visible(accountForm, signedIn);
        active(phone, !s.busy);
        active(code, !s.busy);
        active(login, !s.busy);
        active(reload, !s.busy);
        visible(reload, signedIn && !s.authorized && s.vehicles.length == 0);
        visible(disable, s.authorized);
        if (toggle != null) toggle.refresh();
        visible(pin, canChoose);
        visible(enable, canChoose);
        boolean multiple = canChoose && s.vehicles.length > 1;
        vehicle.setText(multiple ? "请选择本车" : phoneMode && s.vehicles.length > 1 ? "已绑定 " + s.vehicles.length + " 辆车" : selected >= 0 && selected < s.vehicles.length
                ? s.vehicles[selected] : s.busy ? "正在获取车辆…" : "暂无可选车辆");
        choices.removeAllViews();
        if (multiple) for (int i = 0; i < s.vehicles.length; i++) {
            final int index = i;
            Button choice = newButton("", () -> {
                if (controller.state() != shown || shown.busy) return;
                if (selected != index) pin.setText("");
                selected = index;
                renderChoices();
            });
            active(choice, !s.busy);
            choices.addView(choice, row(8));
        }
        renderChoices();
        warn(s.message == null || s.message.isEmpty() ? (s.busy ? "正在处理…" : "") : s.message);
    }

    private void renderChoices() {
        for (int i = 0; i < choices.getChildCount(); i++) {
            Button choice = (Button) choices.getChildAt(i);
            choice.setText((selected == i ? "✓  " : "") + shown.vehicles[i]);
            style(choice, selected == i);
        }
        active(pin, !shown.busy && selected >= 0);
        active(enable, !shown.busy && selected >= 0);
    }

    private void warn(String value) { message.setText(value); visible(message, !value.isEmpty()); }
    private void clearInputs() { phone.setText(""); code.setText(""); pin.setText(""); }
    private void hideKeyboard() {
        InputMethodManager ime = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (ime != null) ime.hideSoftInputFromWindow(phone.getWindowToken(), 0);
    }
    private boolean isNight() { return LauncherPreferences.prefs(this).getBoolean("ui-night", false); }
    private void active(View v, boolean on) { v.setEnabled(on); v.setAlpha(on ? 1f : .55f); }
    private void visible(View v, boolean on) { v.setVisibility(on ? View.VISIBLE : View.GONE); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams weight(int value) { return new LinearLayout.LayoutParams(0, -2, value); }
    private LinearLayout.LayoutParams row(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }
    private LinearLayout layout(boolean horizontal) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }
    private LinearLayout card() {
        LinearLayout box = layout(false);
        box.setPadding(dp(24), dp(22), dp(24), dp(22));
        palette.add(() -> box.setBackground(CockpitTheme.card(this, night, 24)));
        return box;
    }
    private TextView label(String text, int size, boolean strong) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        if (strong) label.setTypeface(Typeface.DEFAULT_BOLD);
        palette.add(() -> label.setTextColor(strong ? CockpitTheme.foreground(night) : CockpitTheme.secondary(night)));
        return label;
    }
    private EditText field(String hint, int limit, boolean secret) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | (secret ? InputType.TYPE_NUMBER_VARIATION_PASSWORD : 0));
        field.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | (secret ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT));
        field.setSaveEnabled(false);
        field.setSaveFromParentEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        field.setTextSize(19);
        field.setMinHeight(dp(58));
        field.setPadding(dp(16), dp(10), dp(16), dp(10));
        palette.add(() -> {
            field.setTextColor(CockpitTheme.foreground(night));
            field.setHintTextColor(CockpitTheme.secondary(night));
            field.setBackground(round(night ? 0xff192f40 : 0xfaffffff));
        });
        return field;
    }
    private Button button(String title, boolean primary, Runnable action) {
        Button button = newButton(title, action);
        palette.add(() -> style(button, primary));
        return button;
    }
    private Button newButton(String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinHeight(dp(56));
        button.setPadding(dp(20), dp(8), dp(20), dp(8));
        button.setTextSize(18);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setOnClickListener(v -> action.run());
        return button;
    }
    private void style(Button b, boolean primary) {
        b.setTextColor(primary ? (night ? 0xff153b31 : 0xffffffff) : CockpitTheme.accent(night));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, round(primary
                ? (night ? 0xffb2eddb : 0xff185143) : (night ? 0xff426073 : 0xffc9e5df)));
        states.addState(new int[]{}, round(primary ? CockpitTheme.accent(night) : night ? 0xff243b4d : 0xeaffffff));
        b.setBackground(states);
    }
    private GradientDrawable round(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(16));
        drawable.setColor(color);
        return drawable;
    }
}
