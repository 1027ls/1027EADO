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
import java.util.concurrent.atomic.AtomicBoolean;

/** The phone has an explicit one-shot action. Only the head unit can enable automation. */
public final class ReverseFlashActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Runnable> palette = new ArrayList<>();
    private ReverseFlashController controller;
    private ReverseFlashController.State shown;
    private LinearLayout about, loginForm, accountForm, choices;
    private TextView status, message, formTitle, vehicle;
    private EditText phone, code, pin;
    private Button send, login, enable, disable, reload, logout;
    private boolean night, phoneMode;
    private Button simulate;
    private int cooldown = -1;
    private android.app.AlertDialog confirmation;
    private AtomicBoolean foreground;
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
        TextView heading = label(phoneMode ? "倒挡闪灯测试" : "倒挡自动闪灯", 24, true);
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

        status = label("", 23, true);
        about.addView(status);
        if (phoneMode) {
            about.addView(label("只模拟挂挡动作，确认后会向实车发送一次闪灯请求。", 17, false), row(12));
            about.addView(label("请在车辆停稳、处于 P 挡且双闪关闭时测试。手机不保存控车码。", 16, false), row(10));
        } else {
            about.addView(label("挂入 R 挡且确认双闪已关时，自动请求闪灯一次。两次请求至少间隔 30 秒。", 17, false), row(16));
            about.addView(label("首次开启时输入控车码，本机加密保存。之后自动调用，关闭或退出登录时清除。", 17, false), row(12));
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
        simulate = button("模拟倒挡 · 实车闪灯", true, this::confirmTest);
        simulate.setFilterTouchesWhenObscured(true);
        accountForm.addView(simulate, row(14));
        pin = field("控车 PIN（4 至 12 位数字）", 12, true);
        accountForm.addView(pin, row(16));
        enable = button("保存 PIN 并开启", true, this::submitEnable);
        accountForm.addView(enable, row(14));
        disable = button("关闭并清除 PIN", true, () -> { pin.setText(""); controller.disable(); render(); });
        accountForm.addView(disable, row(16));
        form.addView(accountForm);
        setContentView(page);
        page.requestFocus();
        palette.forEach(Runnable::run);
        render();
    }

    private void confirmTest() {
        final ReverseFlashController.State current = controller.state();
        final int choice = selected;
        final AtomicBoolean session = foreground;
        if (!phoneMode || session == null || !session.get() || confirmation != null
                || current != shown || current.busy || !current.signedIn || current.enabled
                || choice < 0 || choice >= current.vehicles.length || controller.flashSeconds() > 0) return;
        final EditText once = new EditText(this);
        once.setHint("本次控车码");
        once.setSingleLine(true);
        once.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        once.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        once.setSaveEnabled(false);
        once.setSaveFromParentEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) once.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        once.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        once.setFilterTouchesWhenObscured(true);
        LinearLayout box = layout(false);
        box.setPadding(dp(22), dp(4), dp(22), 0);
        box.addView(once, row(0));
        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this,
                night ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("确认让实车闪灯一次？")
                .setMessage(current.vehicles[choice] + "\n请确认车辆已停好，处于 P 挡且双闪已关。")
                .setView(box).setNegativeButton("取消", null).setPositiveButton("确认实车闪灯", null).create();
        confirmation = dialog;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> {
            once.setText("");
            if (confirmation == dialog) confirmation = null;
        });
        dialog.setOnShowListener(d -> {
            Button submit = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
            submit.setFilterTouchesWhenObscured(true);
            submit.setOnClickListener(v -> {
                if (!session.get() || current != controller.state() || selected != choice
                        || dialog != confirmation) { dialog.dismiss(); return; }
                String value = once.getText().toString();
                if (!value.matches("[0-9]{4,12}")) { once.setError("请输入 4 至 12 位数字控车码"); return; }
                submit.setEnabled(false);
                once.setText("");
                dialog.dismiss();
                controller.testFlash(current, choice, value, session::get);
                render();
            });
        });
        dialog.show();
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
        if (current != shown || current.busy || current.enabled || !current.signedIn
                || selected < 0 || selected >= current.vehicles.length) { render(); return; }
        String value = pin.getText().toString();
        if (!value.matches("[0-9]{4,12}")) { warn("请输入 4 至 12 位数字控车 PIN"); return; }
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
        foreground = new AtomicBoolean(true);
        DesktopFullscreen.setVehicleBarHidden(this, true);
        poll.run();
    }

    @Override protected void onPause() {
        if (foreground != null) foreground.set(false);
        if (confirmation != null) confirmation.dismiss();
        main.removeCallbacks(poll);
        if (controller != null) {
            pin.setText("");
            code.setText("");
            DesktopFullscreen.setVehicleBarHidden(this, false);
        }
        super.onPause();
    }

    private void render() {
        ReverseFlashController.State s = controller.state();
        boolean nextNight = isNight(), recolor = night != nextNight;
        if (recolor) { night = nextNight; palette.forEach(Runnable::run); }
        int remaining = controller.smsSeconds();
        if (remaining != seconds || s != shown) {
            seconds = remaining;
            send.setText(seconds > 0 ? seconds + " 秒后重发" : "获取验证码");
            active(send, !s.busy && seconds <= 0);
        }
        int left = phoneMode ? controller.flashSeconds() : 0;
        if (cooldown != left || s != shown) {
            cooldown = left;
            simulate.setText(left > 0 ? left + " 秒后可再次测试" : "模拟倒挡 · 实车闪灯");
            active(simulate, !s.busy && selected >= 0 && cooldown == 0);
        }
        if (s == shown && !recolor) return;
        boolean different = shown == null || shown.signedIn != s.signedIn
                || !java.util.Objects.equals(shown.account, s.account)
                || !Arrays.equals(shown.vehicles, s.vehicles);
        if (different && (s.signedIn || shown == null || shown.signedIn || s.needsClear)) {
            clearInputs();
            selected = s.vehicles.length == 1 ? 0 : -1;
        }
        if (s.enabled) selected = s.selected;
        else if (shown != null && shown.enabled) selected = s.vehicles.length == 1 ? 0 : -1;
        shown = s;
        boolean signedIn = s.ready && s.signedIn && !s.needsClear;
        boolean canChoose = signedIn && !s.enabled && s.vehicles.length > 0
                && (DesktopStartupController.vehicleProfile() || phoneMode);
        visible(about, s.ready || s.busy || s.needsClear);
        status.setText(phoneMode ? "手机单次测试" :
                !DesktopStartupController.vehicleProfile() ? "当前设备不支持自动触发" :
                s.enabled ? "已开启" : "未开启");
        status.setTextColor(CockpitTheme.accent(night));
        logout.setText(s.needsClear ? "清除登录信息" : "退出登录");
        visible(logout, s.signedIn || s.needsClear);
        formTitle.setText(s.needsClear ? "登录信息异常" : signedIn ? "长安账号  " + s.account : "长安账号");
        visible(loginForm, s.ready && !s.signedIn && !s.needsClear);
        visible(accountForm, signedIn || s.enabled);
        active(phone, !s.busy);
        active(code, !s.busy);
        active(login, !s.busy);
        active(reload, !s.busy);
        visible(reload, signedIn && !s.enabled && s.vehicles.length == 0);
        visible(disable, s.enabled);
        visible(simulate, phoneMode && canChoose);
        visible(pin, !phoneMode && canChoose);
        visible(enable, !phoneMode && canChoose);
        boolean multiple = canChoose && s.vehicles.length > 1;
        vehicle.setText(multiple ? "请选择本车" : selected >= 0 && selected < s.vehicles.length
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
        active(simulate, !shown.busy && selected >= 0 && cooldown == 0);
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
