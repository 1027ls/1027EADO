package cn.eado1027.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import java.util.HashSet;
import java.util.Set;
import java.util.Arrays;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native account and vehicle screens. Requests run only on the single worker. */
public final class CloudVehicleActivity extends Activity {
    public static final String EXTRA_LOGIN_ONLY = "cn.eado1027.phone.extra.LOGIN_ONLY";
    public static final String EXTRA_SECTION = "cn.eado1027.phone.extra.SECTION";
    public static final String EXTRA_QUICK_COMMAND = "cn.eado1027.phone.extra.QUICK_COMMAND";
    public static final String EXTRA_AIR_TARGET_TEMPERATURE = "cn.eado1027.phone.extra.AIR_TARGET_TEMPERATURE";
    public static final String EXTRA_AIR_DRAFT_SCOPE = "cn.eado1027.phone.extra.AIR_DRAFT_SCOPE";
    private static final int AIR_MIN_TARGET = 16, AIR_MAX_TARGET = 32, AIR_DEFAULT_TARGET = 24;
    static final String[] COMMANDS = {"LockDoor", "UnLockDoor", "CloseWindow", "OpenWindow",
            "WindowSlit", "CloseDormer", "OpenDormer", "SkyWindowLiftUp", "FlashLight",
            "RemoteSearchCar", "OpenEngine", "CloseEngine"};
    static final String[] COMMAND_NAMES = {"锁车", "解锁", "关窗", "开窗", "车窗留缝", "关天窗",
            "开天窗", "天窗翘起", "闪灯", "寻车", "启动发动机", "关闭发动机"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<View> interactive = new ArrayList<>();
    private CloudVehicleClient client;
    private JSONArray cars = new JSONArray();
    private JSONObject vehicleStatus, vehicleLocation;
    private LinearLayout body;
    private TextView progress, smsButton, airTargetChooser, airTemperatureAction;
    private EditText phoneInput, codeInput;
    private String phone = "", message = "", statusError = "", locationError = "";
    private String taskId = "", commandMessage = "";
    private final Poll normal = new Poll(), air = new Poll(), camera = new Poll(), stow = new Poll();
    private String pendingNotice = "";
    private final class Poll implements Runnable {
        String label="", trace="";
        int attempts;
        Runnable query;
        void start(String action, Runnable check) {
            stop(); label=action; trace=DiagnosticJournal.newTrace(); attempts=0; query=check;
        }
        void stop() { main.removeCallbacks(this); query=null; }
        void next() {
            if (query==null) return;
            if (attempts>=6) {
                finish(this,label+"：已受理，尚未匹配到最终回执，请稍后查询。","待确认");
                return;
            }
            main.removeCallbacks(this);
            main.postDelayed(this,attempts<2 ? 1500 : 3500);
        }
        @Override public void run() {
            if (query==null || destroyed || !foreground) return;
            if (busy) { main.postDelayed(this,600); return; }
            query.run();
        }
    }

    private void showResult(String notice) {
        if (destroyed || isFinishing() || notice.isEmpty()) return;
        if (!foreground) {pendingNotice=notice; return;}
        new AlertDialog.Builder(this).setTitle("操作结果").setMessage(notice)
                .setPositiveButton("好",null).show();
    }

    private void finish(Poll poll,String notice,String status) {
        poll.stop();
        DiagnosticJournal.begin(poll.trace);
        try { DiagnosticJournal.record(DiagnosticJournal.CONTROL,status,notice); }
        finally { DiagnosticJournal.end(); }
        showResult(notice);
    }

    private void terminal(Poll poll,String notice,boolean ok) {
        finish(poll,notice,ok?"成功":notice.contains("执行超时")?"超时":notice.contains("车辆离线")?"离线":"失败");
    }

    private static String refusal(Exception error) {
        if (error instanceof CloudVehicleClient.SessionExpiredException) return "登录已失效，请重新登录";
        String value=error.getMessage();
        String detail = value==null ? "" : DiagnosticJournal.safe(value.replaceFirst("（(?:HTTP )?-?[0-9]+）$",""));
        if (detail.isEmpty()) return "请求未完成，请通过操作记录核对结果";
        return detail;
    }
    private List<VehicleOperations> operations;
    private String operationScope = "";
    private void loadOperations() {
        if (!hasVehicle()) { setMessage("请先选择车辆"); return; }
        String expected = airPreferenceScope(client.sessionInfo());
        long identity = client.sessionGeneration();
        run("正在读取操作记录…", () -> {
            requireSnapshotCurrent(identity, expected);
            return client.operations();
        }, rows -> {
            if (!snapshotStillCurrent(identity, expected)) return;
            operations = rows; operationScope = expected;
            message = ""; render();
        });
    }

    private void showOperations() {
        if (!hasVehicle()) { add(body, action("选择车辆", this::chooseVehicle, true), 10); return; }
        LinearLayout summary = card();
        title(summary,"近半年 · 最近 20 条",R.drawable.ui_history);
        add(summary,action("刷新操作记录",this::loadOperations,false),8);
        add(body,summary,6);
        if (operations == null || !operationScope.equals(airPreferenceScope(client.sessionInfo()))) return;
        if (operations.isEmpty()) add(summary,text("暂无查询或控制记录",14,muted,false),12);
        for (VehicleOperations item : operations) {
            LinearLayout box = card(), head = row();
            head.addView(text(item.title,16,ink,true),new LinearLayout.LayoutParams(0,-2,1));
            int color = "成功".equals(item.status) ? (night ? 0xff70e3ba : 0xff007655)
                    : "执行中".equals(item.status) ? accent : "未知".equals(item.status) ? muted
                    : (night ? 0xffffa28d : 0xffba432f);
            head.addView(text(item.status,14,color,true));
            box.addView(head);
            add(box,text(item.time,13,muted,false),5);
            if (!item.detail.isEmpty()) add(box,text(item.detail,14,ink,false),6);
            add(body,box,9);
        }
    }
    private String airReceiptHandle = "", airCommandMessage = "";
    private String airDraftScope = "";
    private int airTargetTemperature = AIR_DEFAULT_TARGET;
    private int section;
    private String pendingQuickCommand = "";
    private boolean busy, destroyed, night, overviewLoaded, loginOnly;
    private volatile boolean foreground;
    private long statusFetchedAt;
    private String statusScope = "";
    private volatile boolean closeCancelled, closeRunning;
    private String closeSummary = "", closeTaskId = "", closeScope = "";
    private TextView closeProgress;
    private JSONArray photoGroups = new JSONArray();
    private String cameraMessage = "", cameraTaskId = "";
    private boolean cameraLoaded;
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final Set<String> loadingImages = new HashSet<>();
    private final java.util.Map<String, ImageView> cameraThumbnails = new java.util.HashMap<>();
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private long requestGeneration, observedSmsSequence;
    private int background, surface, ink, muted, accent, soft, border;
    private final Runnable countdown = new Runnable() {
        @Override public void run() {
            updateSmsButton();
            CloudVehicleClient.SmsState sms = client.smsState();
            if (!destroyed && (sms.sending || sms.retryAfterMillis > 0)) main.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        loginOnly = getIntent().getBooleanExtra(EXTRA_LOGIN_ONLY, false);
        setResult(RESULT_CANCELED);
        int appearance = getSharedPreferences("display", MODE_PRIVATE).getInt("appearance", 0);
        night = appearance == 2 || appearance == 0 && (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        background = night ? 0xff101923 : 0xfff0f5fa;
        surface = night ? 0xff192838 : Color.WHITE;
        ink = night ? 0xfff3f7fb : 0xff152d41;
        muted = night ? 0xffadc1d2 : 0xff536a7d;
        accent = night ? 0xff83c8ff : 0xff2454d6;
        soft = night ? 0xff20384d : 0xffe7f0fe;
        border = night ? 0xff2c4255 : 0xffdbe7ef;
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(background);
        if (!night) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        // Account codes and command PINs are never captured in app-switcher screenshots.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        section = validSection(getIntent().getIntExtra(EXTRA_SECTION, 0));
        pendingQuickCommand = getIntent().getStringExtra(EXTRA_QUICK_COMMAND);
        if (pendingQuickCommand == null) pendingQuickCommand = "";
        if (saved != null) {
            pendingQuickCommand = saved.getString("pendingQuickCommand", "");
            section = validSection(saved.getInt("section", 0));
            phone = saved.getString("phone", "");
            closeSummary = saved.getString("closeSummary", "");
            closeTaskId = saved.getString("closeTaskId", "");
            closeScope = saved.getString("closeScope", "");
            if (!closeSummary.isEmpty() && saved.getBoolean("closeRunning", false))
                closeSummary += "\n页面已重建，剩余步骤已停止，请核对已发送步骤的结果。";
            airDraftScope = saved.getString("airDraftScope", "");
            airTargetTemperature = validAirTarget(saved.getInt("airTargetTemperature", AIR_DEFAULT_TARGET));
        }
        client = CloudVehicleClient.getInstance(this);
        if (!closeScope.equals(airPreferenceScope(client.sessionInfo()))) { closeSummary = closeTaskId = closeScope = ""; }
        if (!loginOnly && !client.isLoggedIn()) { returnToLoginGate(); return; }
        CloudVehicleClient.SmsState sms = client.smsState();
        observedSmsSequence = sms.requestSequence;
        if (phone.isEmpty() && !client.isLoggedIn()) phone = sms.phone;
        if (!loginOnly) hydrateCachedStatus();
        render();
        main.post(countdown);
        if (loginOnly && client.isLoggedIn()) completeLogin();
        else if (!loginOnly && client.isLoggedIn()) loadVehicles(true);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("section", section);
        out.putString("pendingQuickCommand", pendingQuickCommand);
        out.putString("phone", phone);
        out.putString("closeSummary", closeSummary);
        out.putString("closeTaskId", closeTaskId);
        out.putString("closeScope", closeScope);
        out.putBoolean("closeRunning", closeRunning);
        out.putString("airDraftScope", airDraftScope);
        out.putInt("airTargetTemperature", airTargetTemperature);
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (!loginOnly && client != null && !client.isLoggedIn()) { returnToLoginGate(); return; }
        if (!loginOnly && client != null && !busy) {
            if ((!statusScope.isEmpty() && !statusScope.equals(airPreferenceScope(client.sessionInfo())))
                    || (!operationScope.isEmpty() && !operationScope.equals(airPreferenceScope(client.sessionInfo())))) {
                clearVehicleData(); cars = new JSONArray();
            }
            hydrateCachedStatus();
            message = "";
            render();
        }
        main.removeCallbacks(countdown);
        main.post(countdown);
        if (!pendingNotice.isEmpty()) {String notice=pendingNotice; pendingNotice=""; showResult(notice);}
        if (!busy) for (Poll poll : new Poll[]{normal,air,camera}) poll.next();
    }

    @Override protected void onPause() {
        foreground = false;
        if (closeRunning) closeCancelled = true;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        main.removeCallbacks(countdown);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        requestGeneration++;
        main.removeCallbacksAndMessages(null);
        closeCancelled = true;
        worker.shutdownNow();
        images.shutdownNow();
        thumbnails.evictAll();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (closeRunning) {
            new AlertDialog.Builder(this).setTitle("停止剩余收车操作？")
                    .setMessage("已发出的操作可能仍在执行。返回后不会继续发送下一步。")
                    .setNegativeButton("继续等待", null).setPositiveButton("停止并返回", (d, which) -> {
                        closeCancelled = true; finish();
                    }).show();
        } else if (loginOnly) { setResult(RESULT_CANCELED); finish(); }
        else if (!client.isLoggedIn()) returnToLoginGate();
        else super.onBackPressed();
    }

    private static int validSection(int value) { return value == 2 || value == 3 || value == 4 || value == 5 ? value : 0; }

    private void render() {
        if (destroyed) return;
        interactive.clear();
        cameraThumbnails.clear();
        smsButton = null;
        airTargetChooser = airTemperatureAction = null;
        closeProgress = null;
        phoneInput = codeInput = null;
        LinearLayout root = column();
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{night ? background : 0xffdbeaff, background, background}));
        LinearLayout header = row();
        header.setPadding(dp(18), dp(7), dp(18), dp(7));
        if (!loginOnly) {
            LinearLayout.LayoutParams backSize = new LinearLayout.LayoutParams(dp(40), dp(40));
            backSize.rightMargin = dp(10);
            header.addView(iconButton(R.drawable.ui_back, "返回", this::onBackPressed), backSize);
        }
        LinearLayout heading = column();
        heading.addView(text(loginOnly ? "1027EADO" : vehicleName(), 11, muted, false));
        heading.addView(text(loginOnly ? "欢迎登录" : section == 3 ? "空调"
                : section == 2 ? "车辆控制" : section == 4 ? "拍照历史" : section == 5 ? "操作记录" : "车辆详情", 22, ink, true));
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (!loginOnly) header.addView(iconButton(R.drawable.ui_more, "车辆选项", this::showVehicleMenu),
                new LinearLayout.LayoutParams(dp(40), dp(40)));
        root.addView(header);
        if (!loginOnly) {
            LinearLayout categories = row();
            categories.setPadding(dp(4), dp(4), dp(4), dp(4));
            categories.setBackground(shape(night ? 0xff203247 : 0xffe0e9f6, 16));
            String[] names = {"车况", "空调", "车控", "影像", "记录"};
            int[] pages = {0, 3, 2, 4, 5};
            for (int i = 0; i < names.length; i++) {
                final int target = pages[i];
                TextView item = text(names[i], 14, section == target ? accent : muted, section == target);
                item.setGravity(Gravity.CENTER); item.setMinHeight(dp(40));
                if (section == target) item.setBackground(shape(surface, 12));
                item.setOnClickListener(v -> switchSection(target));
                interactive.add(item);
                categories.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
            }
            LinearLayout.LayoutParams categorySize = new LinearLayout.LayoutParams(-1, -2);
            categorySize.setMargins(dp(18), dp(4), dp(18), dp(9));
            root.addView(categories, categorySize);
        }
        progress = text(message, 12, muted, false);
        progress.setPadding(dp(20), dp(2), dp(20), dp(8));
        progress.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        root.addView(progress);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = column();
        body.setPadding(dp(18), dp(2), dp(18), dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        if (loginOnly || !client.isLoggedIn()) showLogin();
        else if (section == 0) showOverview();
        else if (section == 5) showOperations();
        else if (section == 4) showCamera();
        else if (section == 3) showAirPage();
        else showControls();
        updateEnabled();
    }

    private String vehicleName() {
        String name = first(client.sessionInfo(), "carName");
        return name.isEmpty() ? "1027EADO · 选择车辆" : name;
    }

    private void showVehicleMenu() {
        if (busy) return;
        new AlertDialog.Builder(this).setTitle(vehicleName())
                .setItems(new String[]{"切换车辆", "刷新当前页面", "退出登录"}, (d, index) -> {
                    if (index == 0) chooseVehicle();
                    else if (index == 2) confirmLogout();
                    else if (section == 5) loadOperations();
                    else if (section == 4) loadCameraPhotos();
                    else if (section == 3) loadAirStatus();
                    else loadOverview();
                }).setNegativeButton("取消", null).show();
    }

    /** A home shortcut only opens the normal confirmation; it never sends a command. */
    private boolean showPendingQuickCommand() {
        String command = pendingQuickCommand;
        int airTarget = getIntent().getIntExtra(EXTRA_AIR_TARGET_TEMPERATURE, -1);
        boolean hasAirTarget = getIntent().hasExtra(EXTRA_AIR_TARGET_TEMPERATURE);
        String expectedAirScope = getIntent().getStringExtra(EXTRA_AIR_DRAFT_SCOPE);
        pendingQuickCommand = "";
        getIntent().removeExtra(EXTRA_QUICK_COMMAND);
        getIntent().removeExtra(EXTRA_AIR_TARGET_TEMPERATURE);
        getIntent().removeExtra(EXTRA_AIR_DRAFT_SCOPE);
        if (!hasVehicle()) return false;
        if ("AirOn".equals(command) || "AirOff".equals(command)) {
            String currentScope = airPreferenceScope(client.sessionInfo());
            if (currentScope.isEmpty() || !currentScope.equals(expectedAirScope)) {
                setMessage("账号或车辆已变化，请重新选择空调操作。"); return false;
            }
            if ("AirOn".equals(command) && (!hasAirTarget || airTarget < AIR_MIN_TARGET || airTarget > AIR_MAX_TARGET)
                    || "AirOff".equals(command) && hasAirTarget) {
                setMessage("空调操作参数无效，请重新选择目标温度。"); return false;
            }
            if (section != 3) { section = 3; render(); }
            confirmAir("AirOn".equals(command), "AirOn".equals(command) ? airTarget : null);
            return true;
        }
        if ("CloseAndLock".equals(command)) { confirmCloseAndLock(); return true; }
        for (int i = 0; i < COMMANDS.length; i++) {
            if (COMMANDS[i].equals(command)) { confirmCommand(i); return true; }
        }
        return false;
    }

    private void showLogin() {
        LinearLayout card = card();
        card.addView(text("短信登录", 22, ink, true));
        add(card, text("使用已绑定车辆的长安账号手机号。", 14, muted, false), 6);
        phoneInput = input("手机号", false);
        phoneInput.setInputType(InputType.TYPE_CLASS_PHONE);
        phoneInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(11)});
        phoneInput.setText(phone);
        phoneInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String next = s.toString();
                if (!next.equals(phone) && codeInput != null) {
                    codeInput.setText("");
                    codeInput.setError(null);
                }
                phone = next;
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        add(card, phoneInput, 14);
        codeInput = input("短信验证码", true);
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setTransformationMethod(null);
        codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        add(card, codeInput, 9);
        smsButton = action("获取验证码", this::sendCode, false);
        add(card, smsButton, 12);
        add(card, action("登录", this::login, true), 9);
        add(body, card, 0);
        updateSmsButton();
    }

    private void sendCode() {
        String mobile = phone.trim();
        if (!mobile.matches("1[0-9]{10}")) { phoneInput.setError("请输入 11 位手机号"); return; }
        CloudVehicleClient.SmsState sms = client.smsState();
        if (busy || sms.sending || sms.retryAfterMillis > 0) return;
        if (codeInput != null) codeInput.setText("");
        run("正在发送验证码…", () -> { client.sendCode(mobile); return true; }, result -> {
            if (codeInput != null) { codeInput.setText(""); codeInput.requestFocus(); }
            setMessage("验证码已发送，请输入本次收到的最新验证码。");
            main.removeCallbacks(countdown);
            main.post(countdown);
        });
        main.postDelayed(countdown, 250);
    }

    private void login() {
        String mobile = phone.trim();
        String code = codeInput == null ? "" : codeInput.getText().toString().trim();
        if (!mobile.matches("1[0-9]{10}")) { phoneInput.setError("请输入 11 位手机号"); return; }
        CloudVehicleClient.SmsState sms = client.smsState();
        if (sms.sending) { setMessage("验证码正在发送，请稍候。"); return; }
        if (!sms.phone.isEmpty() && !sms.phone.equals(mobile)) {
            codeInput.setError("手机号已更改，请重新获取验证码");
            return;
        }
        if (!code.matches("[0-9]{4,8}")) { codeInput.setError("请输入短信验证码"); return; }
        run("正在登录…", () -> client.authenticateSms(mobile, code), session -> {
            if (codeInput != null) codeInput.setText("");
            if (loginOnly) { completeLogin(); return; }
            message = "登录成功，正在读取车辆。";
            render();
            loadVehicles(true);
        });
    }

    private void completeLogin() {
        setResult(RESULT_OK);
        finish();
    }

    private void returnToLoginGate() {
        if (destroyed || isFinishing()) return;
        setResult(RESULT_CANCELED);
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }

    private void showVehicle() {
        JSONObject session = client.sessionInfo();
        LinearLayout card = card();
        card.addView(text(first(session, "carName").isEmpty() ? "尚未选择车辆" : first(session, "carName"), 20, ink, true));
        String mobile = first(session, "phone");
        if (mobile.length() == 11) mobile = mobile.substring(0, 3) + "****" + mobile.substring(7);
        if (!mobile.isEmpty()) add(card, text(mobile, 13, muted, false), 5);
        add(card, actions(action("切换车辆", this::chooseVehicle, false),
                action("退出登录", this::confirmLogout, false)), 11);
        add(body, card, 0);
    }

    private void loadVehicles(boolean overview) {
        run("正在读取车辆…", () -> {
            JSONArray values = client.vehicles();
            if (first(client.sessionInfo(), "carId").isEmpty() && values.length() > 0) {
                JSONObject firstCar = values.optJSONObject(0);
                if (firstCar != null) client.selectVehicle(firstCar);
            }
            return values;
        }, values -> {
            cars = values;
            message = values.length() == 0 ? "当前账号没有已绑定车辆。" : "";
            render();
            if (values.length() > 0 && showPendingQuickCommand()) return;
            if (overview && values.length() > 0) {
                if (section == 0) loadOverview(false);
                else if (section == 3) loadAirStatus(false);
                else if (section == 5) loadOperations();
                else if (section == 4) loadCameraPhotos();
            }
        });
    }

    private void chooseVehicle() {
        if (busy) return;
        if (cars.length() == 0) { loadVehicles(false); return; }
        String[] names = new String[cars.length()];
        for (int i = 0; i < names.length; i++) {
            JSONObject car = cars.optJSONObject(i);
            names[i] = first(car, "carName", "seriesName");
            if (names[i].isEmpty()) names[i] = "车辆 " + (i + 1);
            String id = first(car, "carId");
            if (id.length() > 4) names[i] += " · " + id.substring(id.length() - 4);
        }
        new AlertDialog.Builder(this).setTitle("选择车辆").setItems(names, (dialog, index) -> {
            JSONObject chosen = cars.optJSONObject(index);
            if (chosen == null) return;
            run("正在切换车辆…", () -> { client.selectVehicle(chosen); return true; }, result -> {
                clearVehicleData();
                message = "";
                render();
                if (section == 0) loadOverview(false);
                else if (section == 5) loadOperations();
                else if (section == 4) loadCameraPhotos();
                else if (section == 3) loadAirStatus(false);
            });
        }).setNegativeButton("取消", null).setNeutralButton("刷新列表", (d, which) -> loadVehicles(false)).show();
    }

    private void clearVehicleData() {
        normal.stop(); air.stop(); stow.stop(); camera.stop(); pendingNotice="";
        vehicleStatus = vehicleLocation = null;
        operations = null; operationScope = "";
        statusError = locationError = taskId = commandMessage = "";
        closeCancelled = true;
        closeSummary = closeTaskId = closeScope = "";
        photoGroups = new JSONArray(); cameraMessage = cameraTaskId = ""; cameraLoaded = false;
        thumbnails.evictAll(); loadingImages.clear();
        airReceiptHandle = airCommandMessage = "";
        airDraftScope = "";
        airTargetTemperature = AIR_DEFAULT_TARGET;
        overviewLoaded = false;
        statusFetchedAt = 0; statusScope = "";
    }

    private void confirmLogout() {
        if (busy) return;
        new AlertDialog.Builder(this).setTitle("退出长安账号？")
                .setMessage("退出后需重新通过短信登录。")
                .setNegativeButton("取消", null).setPositiveButton("退出", (dialog, which) ->
                        run("正在退出…", () -> { client.logout(); return true; }, result -> {
                            clearVehicleData();
                            cars = new JSONArray();
                            returnToLoginGate();
                        })).show();
    }

    private void switchSection(int destination) {
        if (busy || section == destination) return;
        section = destination;
        message = "";
        render();
        if (section == 0 && !overviewLoaded && hasVehicle()) loadOverview(false);
        else if (section == 5 && hasVehicle()) loadOperations();
        else if (section == 4 && !cameraLoaded && hasVehicle()) loadCameraPhotos();
        else if (section == 3 && vehicleStatus == null && hasVehicle()) loadAirStatus(false);
    }

    private boolean hasVehicle() { return !first(client.sessionInfo(), "carId").isEmpty(); }

    private static final class Overview {
        JSONObject status, location;
        String statusError = "", locationError = "";
    }

    private boolean autoVehicleWakeEnabled() {
        return getSharedPreferences("display", MODE_PRIVATE).getBoolean("autoVehicleWake", false)
                && !VehicleWatch.low(this,airPreferenceScope(client.sessionInfo()),client.cachedStatus());
    }

    /** Automatic page navigation is a cache read when the user has not opted in. */
    private void hydrateCachedStatus() {
        String scope = airPreferenceScope(client.sessionInfo());
        long identity = client.sessionGeneration();
        JSONObject cached = client.cachedStatus();
        long fetched = client.cachedStatusFetchedAt();
        if (identity != client.sessionGeneration() || !scope.equals(airPreferenceScope(client.sessionInfo()))) return;
        if (!scope.equals(statusScope)) {
            vehicleLocation = null;
            locationError = "点击刷新可读取车辆位置。";
        }
        statusScope = scope;
        vehicleStatus = cached;
        statusFetchedAt = cached == null ? 0 : fetched;
        statusError = cached == null ? "暂无已保存车况，点击刷新获取车辆上报。"
                : !autoVehicleWakeEnabled() ? "自动唤醒已关闭，当前显示已保存的车辆上报。" : "";
        overviewLoaded = true;
    }

    private boolean snapshotStillCurrent(long identity, String scope) {
        return !destroyed && !isFinishing() && foreground && identity == client.sessionGeneration()
                && scope.equals(airPreferenceScope(client.sessionInfo()));
    }

    private void requireSnapshotCurrent(long identity, String scope) throws IOException {
        if (!snapshotStillCurrent(identity, scope)) throw new IOException("页面、账号或车辆已变化，请重新刷新车况。");
    }

    private void loadOverview() { loadOverview(true); }

    private void loadOverview(boolean explicit) {
        if (!hasVehicle()) { setMessage("请先选择已绑定车辆。"); return; }
        if (!explicit && !autoVehicleWakeEnabled()) { hydrateCachedStatus(); message = ""; render(); return; }
        final long identity = client.sessionGeneration();
        final String scope = airPreferenceScope(client.sessionInfo());
        run(explicit ? "正在刷新车况与位置…" : "正在刷新车辆上报…", () -> {
            requireSnapshotCurrent(identity, scope);
            Overview result = new Overview();
            try { result.status = !explicit && !autoVehicleWakeEnabled() ? client.cachedStatus() : client.status(); }
            catch (CloudVehicleClient.SessionExpiredException expired) { throw expired; }
            catch (IOException error) { result.statusError = readable(error); }
            if (explicit) {
                requireSnapshotCurrent(identity, scope);
                try { result.location = client.location(); }
                catch (CloudVehicleClient.SessionExpiredException expired) { throw expired; }
                catch (IOException error) { result.locationError = readable(error); }
            }
            return result;
        }, result -> {
            if (!snapshotStillCurrent(identity, scope)) return;
            hydrateCachedStatus();
            if (result.status != null) vehicleStatus = result.status;
            if (explicit) vehicleLocation = result.location;
            if (!result.statusError.isEmpty() || explicit || autoVehicleWakeEnabled()) statusError = result.statusError;
            if (explicit) locationError = result.locationError;
            overviewLoaded = true;
            message = "";
            render();
        });
    }

    private void showOverview() {
        LinearLayout summary = card();
        title(summary, "能耗与里程", R.drawable.ui_fuel);
        LinearLayout metrics = row();
        metric(metrics, "剩余油量", reading("%", 0, 100, "remainingFuel"));
        metric(metrics, "剩余续航", reading(" km", 0, 10000, "remainedOilMile"));
        add(summary, metrics, 15);
        requiredNumber(summary, vehicleStatus, "总里程", " km", 0, 10000000, "totalOdometer");
        requiredNumber(summary, vehicleStatus, "百公里油耗", " L/100 km", 0, 100, "fuelConsumption100km");
        requiredNumber(summary, vehicleStatus, "电瓶电压", " V", .01, 30, "batteryVoltage", "voltage");
        String reportedAt = first(vehicleStatus, "terminalTime");
        add(summary, text("车辆上报：" + (reportedAt.isEmpty() ? "—" : reportedAt), 11, muted, false), 12);
        add(summary, text(statusFetchDescription(), 11, muted, false), 4);
        if (!statusError.isEmpty()) add(summary, text(statusError, 13, muted, false), 7);
        add(body, summary, 7);

        LinearLayout temperatures = card();
        title(temperatures, "车内与车外", R.drawable.ui_temperature);
        LinearLayout temperatureRow = row();
        metric(temperatureRow, "车内温度", reading("℃", -80, 100, "vehicleTemperature"));
        metric(temperatureRow, "车外温度", reading("℃", -80, 100, "environmentalTemp"));
        add(temperatures, temperatureRow, 12);
        add(temperatures, action("空调与设定温度", () -> switchSection(3), false), 13);
        add(body, temperatures, 10);

        LinearLayout doors = card();
        title(doors, "车门与车锁", R.drawable.ui_lock);
        lockValue(doors, "驾驶位门锁", "driverDoorLock");
        lockValue(doors, "副驾驶门锁", "passengerDoorLock");
        lockValue(doors, "左后门锁", "leftRearDoorLock");
        lockValue(doors, "右后门锁", "rightRearDoorLock");
        value(doors, vehicleStatus, "左前门", "leftFrontDoor");
        value(doors, vehicleStatus, "右前门", "rightFrontDoor");
        value(doors, vehicleStatus, "左后门", "leftRearDoor");
        value(doors, vehicleStatus, "右后门", "rightRearDoor");
        value(doors, vehicleStatus, "后备厢", "trunk");
        add(body, doors, 10);

        LinearLayout windows = card();
        title(windows, "车窗与天窗", R.drawable.ui_window);
        int windowFields = 0;
        windowFields += value(windows, vehicleStatus, "驾驶位车窗", "diverWindow");
        windowFields += value(windows, vehicleStatus, "副驾驶车窗", "passengerWindow");
        windowFields += value(windows, vehicleStatus, "左后车窗", "leftRearWindow");
        windowFields += value(windows, vehicleStatus, "右后车窗", "rightRearWindow");
        windowFields += value(windows, vehicleStatus, "天窗", "sunroof");
        if (windowFields == 0) add(windows, text("暂无车辆上报", 13, muted, false), 10);
        add(body, windows, 10);

        LinearLayout tyres = card();
        title(tyres, "轮胎", R.drawable.ui_tire);
        requiredNumber(tyres, vehicleStatus, "左前胎压", " kPa", 10, 600, "lfTyrePressure", "leftFrontTyrePressure");
        requiredNumber(tyres, vehicleStatus, "右前胎压", " kPa", 10, 600, "rfTyrePressure", "rightFrontTyrePressure");
        requiredNumber(tyres, vehicleStatus, "左后胎压", " kPa", 10, 600, "lrTyrePressure", "leftRearTyrePressure");
        requiredNumber(tyres, vehicleStatus, "右后胎压", " kPa", 10, 600, "rrTyrePressure", "rightRearTyrePressure");
        add(body, tyres, 10);

        LinearLayout location = card();
        title(location, "停车位置", R.drawable.ui_parking);
        double[] point = locationPoint(vehicleLocation);
        String address = first(vehicleLocation, "address", "locationAddress", "formattedAddress");
        if (!address.isEmpty()) add(location, text(address, 15, ink, false), 8);
        if (point != null) {
            add(location, text(String.format(Locale.US, "%.6f, %.6f", point[0], point[1]), 12, muted, false), 7);
            String when = first(vehicleLocation, "terminalTime", "gpsTime", "checkTime", "time");
            if (!when.isEmpty()) add(location, text("位置上报：" + when, 11, muted, false), 5);
            add(location, action("在地图中查看", () -> openMap(point[0], point[1], "车辆位置"), false), 11);
        } else add(location, text(locationError.isEmpty() ? "车辆尚未提供有效位置。" : locationError, 13, muted, false), 8);
        add(body, location, 10);

        LinearLayout other = card();
        title(other, "连接与运行", R.drawable.ui_sync);
        Boolean online = VehicleSceneState.online(vehicleStatus);
        detail(other, "在线状态", online == null ? "未上报" : online ? "在线" : "离线");
        value(other, vehicleStatus, "发动机状态", "engineStatus");
        add(other, action("刷新车况与位置", this::loadOverview, false), 12);
        add(body, other, 10);
    }

    private String reading(String unit, double minimum, double maximum, String... keys) {
        Double value = numeric(vehicleStatus, keys);
        return value == null || value < minimum || value > maximum ? "—" : compact(value) + unit;
    }

    private void metric(LinearLayout parent, String label, String value) {
        LinearLayout item = column();
        item.addView(text(value, 24, ink, true));
        add(item, text(label, 12, muted, false), 4);
        parent.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private int value(LinearLayout parent, JSONObject object, String title, String key) {
        String raw = first(object, key);
        if (raw.isEmpty()) return 0;
        String display = raw;
        if ("online".equals(key)) {
            Boolean bool = explicitBoolean(object.opt(key));
            if (bool != null) display = bool ? "在线" : "离线";
        } else if ("engineStatus".equals(key)) display = "状态码 " + raw;
        else display = "上报值 " + raw;
        detail(parent, title, display);
        return 1;
    }

    private void lockValue(LinearLayout parent, String title, String key) {
        Double raw = numeric(vehicleStatus, key);
        detail(parent, title, raw != null && raw == 0 ? "已锁"
                : raw != null && raw == 1 ? "未锁" : "—");
    }

    private int number(LinearLayout parent, JSONObject object, String title, String unit,
                       double minimum, double maximum, String... keys) {
        Double value = numeric(object, keys);
        if (value == null || value < minimum || value > maximum) return 0;
        detail(parent, title, compact(value) + unit);
        return 1;
    }

    private int requiredNumber(LinearLayout parent, JSONObject object, String title, String unit,
                               double minimum, double maximum, String... keys) {
        int count = number(parent, object, title, unit, minimum, maximum, keys);
        if (count == 0) detail(parent, title, "—");
        return count;
    }

    private void showCloseCard() {
        LinearLayout panel = card();
        LinearLayout entry = row();
        entry.addView(controlIcon(R.drawable.ui_car_lock, accent), new LinearLayout.LayoutParams(dp(33), dp(33)));
        LinearLayout labels = column();
        labels.addView(text("一键收车", 17, ink, true));
        add(labels, text("关车窗 → 关天窗 → 锁车", 12, muted, false), 4);
        LinearLayout.LayoutParams labelSize = new LinearLayout.LayoutParams(0, -2, 1); labelSize.leftMargin = dp(11);
        entry.addView(labels, labelSize);
        entry.addView(icon(R.drawable.ui_chevron, accent), new LinearLayout.LayoutParams(dp(22), dp(22)));
        entry.setPadding(0, dp(3), 0, dp(3)); entry.setMinimumHeight(dp(52));
        entry.setFocusable(true); entry.setContentDescription("一键收车，确认关车窗、关天窗和锁车");
        entry.setOnClickListener(v -> { if (!busy) confirmCloseAndLock(); }); interactive.add(entry);
        panel.addView(entry);
        add(panel, text("停车后使用，先确认车窗和天窗附近无人。", 11, muted, false), 8);
        closeProgress = text(closeSummary, 13, ink, false);
        if (!closeSummary.isEmpty()) add(panel, closeProgress, 11);
        if (!closeTaskId.isEmpty() && !closeRunning) add(panel, action("查询未确认步骤回执", this::readCloseReceipt, false), 10);
        add(body, panel, 7);
    }

    private void confirmCloseAndLock() {
        if (busy || !hasVehicle()) return;
        final JSONObject session = client.sessionInfo();
        final String car = first(session, "carId"), account = first(session, "phone");
        final long identity = client.sessionGeneration();
        LinearLayout form = column(); form.setPadding(dp(24), 0, dp(24), 0);
        form.addView(text("车辆：" + vehicleName(), 16, ink, true));
        add(form, text("依次执行：关车窗 → 关天窗 → 锁车。\n每一步收到完成回执后才继续；失败或未确认会停止后续操作。\n请确认车窗和天窗附近无人。", 14, muted, false), 9);
        EditText pin = input("车辆控制 PIN", true);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)}); add(form, pin, 12);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("确认一键收车")
                .setView(form).setNegativeButton("取消", null).setPositiveButton("确认收车", null).create();
        ControlPin.attach(this,form,pin,dialog,"一键收车");
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            char[] value = pin.getText().toString().trim().toCharArray();
            boolean valid = value.length >= 4 && value.length <= 12;
            for (char digit : value) valid &= digit >= '0' && digit <= '9';
            if (!valid) { Arrays.fill(value, '\0'); pin.setError("请输入车辆控制 PIN"); return; }
            pin.setText(""); dialog.dismiss();
            closeCancelled = false; closeRunning = true;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            closeScope = airPreferenceScope(session); closeTaskId = "";
            closeSummary = "准备依次关车窗、关天窗、锁车…";
            final VehicleCloseSequence sequence = new VehicleCloseSequence();
            stow.start("一键收车",null);
            run(stow,false,"正在执行一键收车…", () -> {
                try {
                    return sequence.run(new VehicleCloseSequence.Port() {
                        @Override public void requireCurrent() throws IOException {
                            JSONObject current = client.sessionInfo();
                            if (closeCancelled || Thread.currentThread().isInterrupted()) throw VehicleCloseSequence.cancelled();
                            if (identity != client.sessionGeneration() || !car.equals(first(current, "carId"))
                                    || !account.equals(first(current, "phone")))
                                throw new IOException("账号或车辆已变化，请重新确认。");
                        }
                        @Override public String send(String command, char[] secret) throws IOException {
                            requireCurrent();
                            DiagnosticJournal.record(DiagnosticJournal.CONTROL,"开始",VehicleOperations.label(command));
                            JSONObject accepted;
                            try { accepted = client.executeCommand(command, new String(secret)); }
                            catch (CloudVehicleClient.SessionExpiredException e) {throw e;}
                            catch (CloudVehicleClient.ApiException e) {throw new VehicleCloseSequence.Rejected(refusal(e));}
                            return VehicleOperations.task(accepted);
                        }
                        @Override public String receipt(String task) throws IOException {
                            requireCurrent();
                            JSONObject response = client.controlReceipt(task), data = response.optJSONObject("data");
                            if (data == null) throw new IOException("服务未返回本次操作的有效回执。");
                            String returnedTask = first(data, "taskId", "task_id"), returnedCar = first(data, "carId");
                            if (!returnedTask.isEmpty() && !task.equals(returnedTask)
                                    || !returnedCar.isEmpty() && !car.equals(returnedCar))
                                throw new IOException("回执与本次车辆任务不符。");
                            if ("Failed".equals(first(data,"handleStatus")))
                                throw new VehicleCloseSequence.Rejected(first(data,"notice"));
                            return first(data, "handleStatus");
                        }
                        @Override public long now() { return android.os.SystemClock.elapsedRealtime(); }
                        @Override public void pause(long millis) throws IOException {
                            try { Thread.sleep(millis); }
                            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw VehicleCloseSequence.cancelled(); }
                        }
                    }, value, snapshot -> main.post(() -> {
                        if (destroyed || !closeScope.equals(airPreferenceScope(client.sessionInfo()))) return;
                        closeSummary = snapshot.display(); closeTaskId = snapshot.taskId;
                        if (closeProgress != null) {
                            closeProgress.setText(closeSummary);
                            if (closeProgress.getParent() == null && body != null) render();
                        }
                    }));
                } catch (CloudVehicleClient.SessionExpiredException expired) { throw expired; }
                catch (IOException stopped) { return sequence.snapshot(); }
                finally {
                    Arrays.fill(value, '\0'); closeRunning = false;
                    main.post(() -> { if (!destroyed) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); });
                }
            }, outcome -> {
                if (!snapshotStillCurrent(identity, airPreferenceScope(session))) return;
                closeSummary = outcome.display(); closeTaskId = outcome.taskId;
                message = ""; render();
                if (outcome.complete()) {
                    finish(stow,"一键收车完成","成功"); refreshAfterConfirmedControl();
                } else {
                    String step=outcome.step<0?"准备":VehicleCloseSequence.LABELS[outcome.step];
                    String why=DiagnosticJournal.safe(outcome.reason);
                    String info="一键收车在「"+step+"」停止。"+(why.isEmpty()?"结果未确认，请核对车况":why);
                    finish(stow,info,"failed".equals(outcome.state)?"失败":"中断");
                }
            });
        }));
        dialog.setOnDismissListener(v -> pin.setText("")); dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void readCloseReceipt() {
        if (closeTaskId.isEmpty() || !closeScope.equals(airPreferenceScope(client.sessionInfo()))) return;
        final String requestedTask = closeTaskId;
        run(stow,true,"正在核对收车步骤…", () -> client.controlReceipt(requestedTask), result -> {
            JSONObject data = result.optJSONObject("data");
            String state = first(data, "handleStatus");
            if ("Completed".equals(state)) {
                closeSummary += "\n补查回执：该步已完成，其余步骤未自动继续。"; closeTaskId = "";
                finish(stow,"一键收车补查 · "+first(data,"notice")+"，其余步骤未自动继续","中断");
            } else if ("Failed".equals(state)) {
                closeSummary += "\n补查回执："+first(data,"notice")+"。其余步骤未发送。"; closeTaskId = "";
                finish(stow,"一键收车补查 · "+first(data,"notice"),"失败");
            } else closeSummary += "\n补查回执：仍未取得最终结果。";
            message = ""; render();
        });
    }

    private void showCamera() {
        if (!hasVehicle()) {
            add(body, action("选择车辆", this::chooseVehicle, true), 10); return;
        }
        LinearLayout capture = card();
        title(capture, "360照片历史", R.drawable.ui_camera360);
        add(capture, text("按拍摄时间查看已上传的前、左、后、右环视照片。拍摄新照片需车辆支持远程拍照，并确认车辆与 PIN。", 13, muted, false), 9);
        View shutter = controlTile("360 拍照", R.drawable.ui_camera360, 0xff009ab8, this::confirmCapture360);
        LinearLayout.LayoutParams shutterSize = new LinearLayout.LayoutParams(-1, dp(76)); shutterSize.topMargin = dp(13);
        capture.addView(shutter, shutterSize);
        add(capture, action("刷新照片", this::loadCameraPhotos, false), 10);
        if (!cameraMessage.isEmpty()) add(capture, text(cameraMessage, 13, ink, false), 10);
        if (!cameraTaskId.isEmpty()) add(capture, action("查询拍照进度", this::readCameraReceipt, true), 10);
        add(body, capture, 7);
        if (!cameraLoaded && photoGroups.length() == 0) {
            add(body, text("正在等待读取已上传的环视照片。", 13, muted, false), 14); return;
        }
        if (photoGroups.length() == 0) add(body, text("暂无已上传的环视照片", 14, muted, false), 16);
        int count = Math.min(photoGroups.length(), 10), downloadable = 0;
        String scope = airPreferenceScope(client.sessionInfo());
        for (int i = 0; i < count; i++) {
            JSONObject group = photoGroups.optJSONObject(i);
            if (group == null) continue;
            LinearLayout gallery = card();
            String when = first(group, "time"), task = first(group, "taskId");
            boolean current = !cameraTaskId.isEmpty() && cameraTaskId.equals(task);
            title(gallery, (current ? "本次拍照" : i == 0 ? "最近一次" : "历史照片")
                    + (CameraPhotoGroups.time(when) >= 0 ? " · " + when : " · 拍摄时间未提供"), R.drawable.ui_camera);
            JSONArray items = group.optJSONArray("items");
            if (items == null || items.length() == 0) add(gallery, text("该组照片尚未上传完成。", 12, muted, false), 9);
            else for (int itemIndex = 0; itemIndex < Math.min(items.length(), 8); itemIndex += 2) {
                LinearLayout pair = row();
                for (int side = 0; side < 2 && itemIndex + side < Math.min(items.length(), 8); side++) {
                    JSONObject item = items.optJSONObject(itemIndex + side);
                    if (item == null) continue;
                    String direction = first(item, "directionLabel");
                    if (direction.isEmpty()) direction = cameraDirection(first(item, "dir"));
                    final String label = direction, handle = first(item, "mediaHandle");
                    LinearLayout cell = column();
                    ImageView thumbnail = icon(R.drawable.ui_camera, 0xff009ab8);
                    thumbnail.setPadding(dp(27), dp(27), dp(27), dp(27));
                    thumbnail.setBackground(shape(soft, 13));
                    cell.addView(thumbnail, new LinearLayout.LayoutParams(-1, dp(110)));
                    TextView caption = text(label, 12, ink, true); caption.setGravity(Gravity.CENTER);
                    add(cell, caption, 5);
                    boolean available = !handle.isEmpty() && item.optBoolean("imageAvailable", false);
                    if (available) {
                        cell.setOnClickListener(v -> { if (!busy) openCameraImage(handle, label); });
                        cell.setFocusable(true); cell.setContentDescription(label + "，查看环视照片"); interactive.add(cell);
                        String cacheKey = scope + ":" + handle;
                        Bitmap cached = thumbnails.get(cacheKey);
                        if (cached != null) applyThumbnail(thumbnail, cached);
                        else if (downloadable++ < 12) loadThumbnail(handle, scope, thumbnail);
                    } else add(cell, text("照片暂不可读", 11, muted, false), 3);
                    LinearLayout.LayoutParams cellSize = new LinearLayout.LayoutParams(0, -2, 1);
                    if (side == 0) cellSize.rightMargin = dp(8); pair.addView(cell, cellSize);
                }
                add(gallery, pair, 12);
            }
            add(body, gallery, 10);
        }
        if (photoGroups.length() > count) add(body, text("当前显示最近 " + count + " 组环视照片。", 12, muted, false), 10);
    }

    private static String cameraDirection(String code) {
        if ("F".equals(code)) return "前方";
        if ("D".equals(code)) return "左侧";
        if ("R".equals(code)) return "后方";
        if ("P".equals(code)) return "右侧";
        return "其他视角";
    }

    private void loadCameraPhotos() {
        if (!hasVehicle()) { setMessage("请先选择已绑定车辆。"); return; }
        final String expectedScope = airPreferenceScope(client.sessionInfo());
        final long identity = client.sessionGeneration();
        run("正在读取已上传的环视照片…", () -> CameraPhotoGroups.read(client,
                () -> requireSnapshotCurrent(identity, expectedScope)), groups -> {
            if (identity != client.sessionGeneration() || !expectedScope.equals(airPreferenceScope(client.sessionInfo()))) return;
            photoGroups = CameraPhotoGroups.sorted(groups); cameraLoaded = true;
            if (!cameraTaskId.isEmpty()) {
                int newPhotos = 0;
                for (int i = 0; i < groups.length(); i++) {
                    JSONObject group = groups.optJSONObject(i);
                    if (group != null && cameraTaskId.equals(first(group, "taskId"))) {
                        JSONArray items = group.optJSONArray("items"); newPhotos += items == null ? 0 : items.length();
                    }
                }
                if (newPhotos > 0) cameraMessage = "已收到本次拍照的 " + newPhotos + " 张照片。";
                else cameraMessage = "本次照片尚未上传，当前显示已上传的历史照片。";
            }
            message = ""; render();
        });
    }

    private void confirmCapture360() {
        if (busy || !hasVehicle()) return;
        final String car = first(client.sessionInfo(), "carId"), account = first(client.sessionInfo(), "phone");
        final long identity = client.sessionGeneration();
        LinearLayout form = column(); form.setPadding(dp(24), 0, dp(24), 0);
        form.addView(text("车辆：" + vehicleName(), 16, ink, true));
        add(form, text("确认后请求车辆拍摄并上传周围环视照片。", 14, muted, false), 9);
        EditText pin = input("车辆控制 PIN", true);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)}); add(form, pin, 12);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("确认 360 拍照")
                .setView(form).setNegativeButton("取消", null).setPositiveButton("确认拍照", null).create();
        ControlPin.attach(this,form,pin,dialog,"360 拍照");
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String value = pin.getText().toString().trim();
            if (!value.matches("[0-9]{4,12}")) { pin.setError("请输入车辆控制 PIN"); return; }
            pin.setText(""); dialog.dismiss();
            camera.start("车外拍照",this::readCameraReceipt);
            cameraTaskId="";
            run(camera,false,"正在请求车辆拍照…", () -> {
                JSONObject current = client.sessionInfo();
                if (identity != client.sessionGeneration() || !car.equals(first(current, "carId"))
                        || !account.equals(first(current, "phone"))) throw new IOException("账号或车辆已变化，请重新确认拍照。");
                return client.capture360(value);
            }, result -> {
                cameraTaskId = VehicleOperations.task(result);
                if (cameraTaskId.isEmpty()) finish(camera,"车外拍照：已受理，缺少任务编号，请核对照片。","待确认");
                else camera.next();
                cameraMessage = cameraTaskId.isEmpty() ? "拍照请求已受理，服务未返回任务编号，请按照片时间手动核对结果。"
                        : "拍照请求已受理，等待车辆回执和照片上传。";
                message = ""; render();
            });
        }));
        dialog.setOnDismissListener(v -> pin.setText("")); dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void readCameraReceipt() {
        if (cameraTaskId.isEmpty()) return;
        final String requestedTask = cameraTaskId;
        run(camera,true,"正在查询本次拍照进度…", () -> client.controlReceipt(requestedTask), result -> {
            JSONObject data = result.optJSONObject("data");
            String state = first(data, "handleStatus"), returnedTask = first(data, "taskId", "task_id");
            if (!returnedTask.isEmpty() && !requestedTask.equals(returnedTask)) {
                cameraMessage = "回执与本次拍照任务不符，请稍后重新查询。"; message = ""; render(); return;
            }
            if ("Completed".equals(state)) {
                cameraTaskId = "";
                terminal(camera,first(data,"notice"),true);
                cameraMessage = "车辆回执：拍照指令已完成，等待本次照片上传。"; message = ""; render(); loadCameraPhotos();
            } else {
                cameraMessage = "Failed".equals(state) ? first(data,"notice") : "拍照仍待确认，可稍后查询进度或刷新照片。";
                if ("Failed".equals(state)) {cameraTaskId = "";terminal(camera,cameraMessage,false);}
                else camera.next();
                message = ""; render();
            }
        });
    }

    private void applyThumbnail(ImageView view, Bitmap bitmap) {
        view.setColorFilter(null); view.setPadding(0, 0, 0, 0);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP); view.setCropToPadding(true);
        view.setImageBitmap(bitmap);
    }
    private void loadThumbnail(String handle, String scope, ImageView target) {
        final String key = scope + ":" + handle;
        cameraThumbnails.put(key, target);
        if (loadingImages.contains(key) || destroyed) return;
        loadingImages.add(key);
        images.execute(() -> {
            Bitmap bitmap = null;
            try { bitmap = decodeCameraImage(client.cameraImage(handle, true), 640); } catch (IOException ignored) { }
            final Bitmap ready = bitmap;
            main.post(() -> {
                loadingImages.remove(key);
                if (destroyed || !scope.equals(airPreferenceScope(client.sessionInfo())) || ready == null) return;
                thumbnails.put(key, ready);
                ImageView current = cameraThumbnails.get(key);
                if (current != null && current.isAttachedToWindow()) applyThumbnail(current, ready);
            });
        });
    }
    private void openCameraImage(String handle, String label) {
        run("正在读取" + label + "照片…", () -> decodeCameraImage(client.cameraImage(handle, false), 2048), bitmap -> {
            ImageView photo = new ImageView(this); photo.setImageBitmap(bitmap);
            photo.setScaleType(ImageView.ScaleType.FIT_CENTER); photo.setAdjustViewBounds(true);
            photo.setPadding(dp(8), dp(8), dp(8), dp(8));
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(label + " · 环视照片")
                    .setView(photo).setPositiveButton("关闭", null).create();
            dialog.show();
            if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        });
    }
    private static Bitmap decodeCameraImage(byte[] data, int maximum) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth > 16000 || options.outHeight > 16000)
            throw new IOException("照片格式无法读取。");
        options.inJustDecodeBounds = false; options.inSampleSize = 1; options.inPreferredConfig = Bitmap.Config.RGB_565;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > maximum) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (bitmap == null) throw new IOException("照片无法读取，请刷新列表后重试。");
        return bitmap;
    }

    private void showControls() {
        if (!hasVehicle()) {
            LinearLayout empty = card();
            title(empty, "选择车辆", R.drawable.ui_car);
            add(empty, text("选择已绑定车辆后使用车控。", 14, muted, false), 9);
            add(empty, action("选择车辆", this::chooseVehicle, true), 12);
            add(body, empty, 7); return;
        }
        if (!commandMessage.isEmpty() || !taskId.isEmpty()) {
            LinearLayout receipt = card();
            title(receipt, "操作回执", R.drawable.ui_history);
            if (!commandMessage.isEmpty()) add(receipt, text(commandMessage, 14, ink, false), 9);
            if (!taskId.isEmpty()) add(receipt, action("查询执行回执", this::readReceipt, true), 10);
            add(body, receipt, 10);
        }
        showCloseCard();
        add(body, text("选择操作后确认车辆与 PIN，执行结果以车辆回执为准。", 12, muted, false), 10);
        controlGroup("车门", R.drawable.ui_lock, new int[]{0, 1});
        controlGroup("车窗", R.drawable.ui_window, new int[]{3, 4, 2});
        controlGroup("天窗", R.drawable.ui_roof, new int[]{6, 7, 5});
        controlGroup("寻车", R.drawable.ui_search, new int[]{9, 8});
        controlGroup("发动机", R.drawable.ui_engine, new int[]{10, 11});
        LinearLayout air = card();
        title(air, "空调", R.drawable.ui_air);
        add(air, action("空调开关与设定温度", () -> switchSection(3), false), 10);
        add(body, air, 10);

    }

    private void controlGroup(String heading, int resource, int[] commands) {
        LinearLayout panel = card();
        title(panel, heading, resource);
        LinearLayout tiles = row();
        for (int i = 0; i < commands.length; i++) {
            final int command = commands[i];
            View tile = controlTile(COMMAND_NAMES[command], commandIcon(command), commandColor(command),
                    () -> confirmCommand(command));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(72), 1);
            if (i < commands.length - 1) size.rightMargin = dp(8);
            tiles.addView(tile, size);
        }
        add(panel, tiles, 12); add(body, panel, 10);
    }

    static int commandIcon(int command) {
        if (command == 0) return R.drawable.ui_car_lock;
        if (command == 1) return R.drawable.ui_car_unlock;
        if (command == 2) return R.drawable.ui_window_closed;
        if (command == 3) return R.drawable.ui_window_open;
        if (command == 4) return R.drawable.ui_window_slit;
        if (command == 5) return R.drawable.ui_roof_closed;
        if (command == 6) return R.drawable.ui_roof_open;
        if (command == 7) return R.drawable.ui_roof_tilt;
        if (command == 8) return R.drawable.ui_flash;
        if (command == 9) return R.drawable.ui_search;
        return command == 10 ? R.drawable.ui_engine_on : R.drawable.ui_engine_off;
    }
    private int commandColor(int command) {
        if (command <= 1) return accent;
        if (command <= 4) return 0xff009ab8;
        if (command <= 7) return 0xff6255d9;
        if (command <= 9) return 0xffb27716;
        return 0xffc35951;
    }
    private ImageView controlIcon(int resource, int color) {
        ImageView image = icon(resource, color);
        image.setPadding(dp(7), dp(7), dp(7), dp(7));
        image.setBackground(shape(night ? 0xff314563 : Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)), 11));
        return image;
    }
    private View controlTile(String label, int resource, int color, Runnable operation) {
        LinearLayout tile = column();
        tile.setGravity(Gravity.CENTER); tile.setPadding(dp(3), dp(6), dp(3), dp(6));
        tile.setBackground(shape(night ? 0xff203244 : 0xfff4f7fb, 13));
        tile.addView(controlIcon(resource, color), new LinearLayout.LayoutParams(dp(33), dp(33)));
        TextView caption = text(label, 11, ink, true); caption.setGravity(Gravity.CENTER);
        add(tile, caption, 5);
        tile.setOnClickListener(v -> { if (!busy) operation.run(); });
        tile.setContentDescription(label + "，打开确认页"); tile.setFocusable(true);
        interactive.add(tile); return tile;
    }

    private void showAirPage() {
        if (!hasVehicle()) {
            add(body, action("选择车辆", this::chooseVehicle, true), 10); return;
        }
        showAirControls(body);
    }

    private void showAirControls(LinearLayout parent) {
        loadAirDraft();
        LinearLayout reported = card();
        title(reported, "车辆上报", R.drawable.ui_temperature);
        reportedAirNumber(reported, "上报设定温度", "airConditioningSetTemperature");
        reportedAirNumber(reported, "车内实测温度", "vehicleTemperature");
        String when = first(vehicleStatus, "terminalTime");
        add(reported, text("车辆上报时间：" + (when.isEmpty() ? "—" : when), 11, muted, false), 12);
        add(reported, text(statusFetchDescription(), 11, muted, false), 4);
        if (!statusError.isEmpty()) add(reported, text(statusError, 13, muted, false), 5);
        add(reported, action("刷新车辆上报", this::loadAirStatus, false), 12);
        add(parent, reported, 7);

        LinearLayout air = card();
        title(air, "设定温度", R.drawable.ui_air);
        airTargetChooser = action("目标温度 " + airTargetTemperature + "℃ · 选择", this::chooseAirTarget, false);
        airTargetChooser.setTextSize(22); airTargetChooser.setMinHeight(dp(82));
        add(air, airTargetChooser, 14);
        add(air, text("待发送，确认开启时才应用目标温度。", 12, muted, false), 8);
        airTemperatureAction = action("开启并设为 " + airTargetTemperature + "℃",
                () -> confirmAir(true, airTargetTemperature), true);
        add(air, airTemperatureAction, 14);
        View airOn = controlTile("开启空调", R.drawable.ui_air, 0xff009ab8, () -> confirmAir(true));
        View airOff = controlTile("关闭空调", R.drawable.ui_air_off, 0xff6255d9, () -> confirmAir(false));
        LinearLayout airSwitches = actions(airOn, airOff); airSwitches.setMinimumHeight(dp(72));
        add(air, airSwitches, 9);
        add(parent, air, 10);
        if (!airCommandMessage.isEmpty() || !airReceiptHandle.isEmpty()) {
            LinearLayout receipt = card();
            title(receipt, "空调回执", R.drawable.ui_history);
            if (!airCommandMessage.isEmpty()) add(receipt, text(airCommandMessage, 14, ink, false), 10);
            if (!airReceiptHandle.isEmpty()) add(receipt, action("查询空调执行回执", this::readAirReceipt, true), 10);
            add(parent, receipt, 10);
        }
    }

    private void reportedAirNumber(LinearLayout parent, String title, String key) {
        Double value = numeric(vehicleStatus, key);
        detail(parent, title, value != null && value >= -80 && value <= 100 ? compact(value) + "℃" : "—");
    }

    private String statusFetchDescription() {
        if (statusFetchedAt <= 0) return "读取时间：—";
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        format.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        return "读取时间：" + format.format(new java.util.Date(statusFetchedAt));
    }

    private void loadAirStatus() { loadAirStatus(true); }

    private void loadAirStatus(boolean explicit) {
        if (!hasVehicle()) { setMessage("请先选择已绑定车辆。"); return; }
        if (!explicit && !autoVehicleWakeEnabled()) { hydrateCachedStatus(); message = ""; render(); return; }
        final long generation = client.sessionGeneration();
        final String scope = airPreferenceScope(client.sessionInfo());
        run("正在读取车辆上报的空调状态…", () -> {
            requireSnapshotCurrent(generation, scope);
            return !explicit && !autoVehicleWakeEnabled() ? client.cachedStatus() : client.status();
        }, result -> {
            if (!snapshotStillCurrent(generation, scope)) return;
            hydrateCachedStatus();
            if (result != null) vehicleStatus = result;
            if (explicit || autoVehicleWakeEnabled()) statusError = "";
            message = "";
            render();
        });
    }

    /** A completed explicit control authorizes one observation, never another control. */
    private void refreshAfterConfirmedControl() {
        if (!foreground || destroyed || isFinishing() || busy || !hasVehicle()) return;
        final long generation = client.sessionGeneration();
        final String scope = airPreferenceScope(client.sessionInfo());
        run("操作已完成，正在读取车辆最新上报…", () -> {
            requireSnapshotCurrent(generation, scope);
            return client.status();
        }, result -> {
            if (!snapshotStillCurrent(generation, scope)) return;
            hydrateCachedStatus();
            vehicleStatus = result;
            statusError = "";
            message = "";
            render();
        });
    }

    private void loadAirDraft() {
        String scope = airPreferenceScope(client.sessionInfo());
        if (scope.equals(airDraftScope)) return;
        airDraftScope = scope;
        airTargetTemperature = AirTargetStore.load(this, client.sessionInfo());
    }

    private void chooseAirTarget() {
        if (busy || !hasVehicle()) return;
        loadAirDraft();
        final String expectedScope = airDraftScope;
        String[] choices = new String[AIR_MAX_TARGET - AIR_MIN_TARGET + 1];
        for (int i = 0; i < choices.length; i++) choices[i] = (AIR_MIN_TARGET + i) + "℃";
        new AlertDialog.Builder(this).setTitle("选择目标温度")
                .setSingleChoiceItems(choices, airTargetTemperature - AIR_MIN_TARGET, (dialog, index) -> {
                    dialog.dismiss();
                    if (expectedScope.isEmpty() || !expectedScope.equals(airPreferenceScope(client.sessionInfo()))) {
                        setMessage("账号或车辆已变化，请重新选择温度。");
                        return;
                    }
                    int selected = AIR_MIN_TARGET + index;
                    if (!AirTargetStore.save(this, client.sessionInfo(), expectedScope, selected)) {
                        setMessage("账号或车辆已变化，请重新选择温度。"); return;
                    }
                    airTargetTemperature = selected;
                    if (airTargetChooser != null) airTargetChooser.setText("目标温度 " + airTargetTemperature + "℃ · 选择");
                    if (airTemperatureAction != null) airTemperatureAction.setText("开启并设为 " + airTargetTemperature + "℃");
                }).setNegativeButton("取消", null).show();
    }

    private static int validAirTarget(int value) {
        return value >= AIR_MIN_TARGET && value <= AIR_MAX_TARGET ? value : AIR_DEFAULT_TARGET;
    }

    private static String airPreferenceScope(JSONObject session) { return AirTargetStore.scope(session); }

    private void confirmAir(boolean on) {
        confirmAir(on, null);
    }

    private void confirmAir(boolean on, Integer temperature) {
        if (busy || !hasVehicle()) return;
        if (temperature != null && (!on || temperature < AIR_MIN_TARGET || temperature > AIR_MAX_TARGET)) {
            setMessage("请选择 16–32℃ 的整数目标温度。");
            return;
        }
        JSONObject session = client.sessionInfo();
        String expectedCar = first(session, "carId"), name = first(session, "carName");
        String expectedAccount = first(session, "phone");
        long expectedGeneration = client.sessionGeneration();
        String operation = temperature == null ? on ? "开启空调" : "关闭空调" : "开启并设为 " + temperature + "℃";
        String suffix = expectedCar.length() > 6 ? expectedCar.substring(expectedCar.length() - 6) : expectedCar;
        new AlertDialog.Builder(this).setTitle("确认" + operation)
                .setMessage("车辆：" + name + (suffix.isEmpty() ? "" : "（" + suffix + "）")
                        + "\n操作：" + operation + (temperature == null ? "\n确认后向这辆车发送指令。"
                        : "\n此操作会开启空调，并请求设置目标温度。"))
                .setNegativeButton("取消", null).setPositiveButton("确认发送", (dialog, which) ->
                        {
                        air.start(on?"开启空调":"关闭空调",this::readAirReceipt);
                        airReceiptHandle="";
                        run(air,false,"正在提交「" + operation + "」…", () -> {
                            JSONObject current = client.sessionInfo();
                            if (expectedGeneration != client.sessionGeneration()
                                    || !expectedCar.equals(first(current, "carId"))
                                    || !expectedAccount.equals(first(current, "phone")))
                                throw new IOException("账号或车辆已变化，请重新确认操作。");
                            return temperature == null ? client.executeAir(on) : client.executeAir(on, temperature);
                        }, result -> {
                            if (expectedGeneration != client.sessionGeneration()) {
                                clearVehicleData();
                                message = "账号或车辆已变化，请重新读取状态。";
                                render();
                                return;
                            }
                            if (!first(result,"notice").isEmpty()) {
                                displayAir(result); return;
                            }
                            airReceiptHandle = first(result, "receiptHandle");
                            if (airReceiptHandle.isEmpty()) finish(air,operation+"：已受理，暂时无法查询结果","待确认");
                            else air.next();
                            airCommandMessage = operation + "请求已受理，尚未确认车辆执行完成。";
                            if (temperature != null) airCommandMessage += "\n目标温度是本次请求值，实际设定以车辆新上报为准。";
                            if (airReceiptHandle.isEmpty()) airCommandMessage += "\n暂时无法查询执行结果。";
                            message = "";
                            render();
                        }); }).show();
    }

    private void readAirReceipt() {
        if (airReceiptHandle.isEmpty()) return;
        final String requestedHandle = airReceiptHandle;
        final long identity = client.sessionGeneration();
        final String scope = airPreferenceScope(client.sessionInfo());
        run(air,true,"正在查询空调执行回执…", () -> {
            requireSnapshotCurrent(identity, scope);
            return client.airControlReceipt(requestedHandle);
        }, result -> {
            if (!snapshotStillCurrent(identity, scope)) return;
            displayAir(result);
        });
    }

    private void displayAir(JSONObject result) {
        String notice=first(result,"notice");
        boolean done="completed".equals(first(result,"state"));
        if (!notice.isEmpty()) {
            airReceiptHandle=""; airCommandMessage=notice;
            terminal(air,notice,done);
        } else {
            airCommandMessage="空调指令已受理，尚未匹配到最终回执。";
            air.next();
        }
        message=""; render();
        if (done) refreshAfterConfirmedControl();
    }

    private void confirmCommand(int index) {
        if (busy || !hasVehicle()) return;
        JSONObject session = client.sessionInfo();
        String expectedCar = first(session, "carId"), name = first(session, "carName"), expectedAccount = first(session, "phone");
        long expectedIdentity = client.sessionGeneration();
        LinearLayout form = column();
        form.setPadding(dp(24), 0, dp(24), 0);
        form.addView(text("车辆：" + name + "\n操作：" + COMMAND_NAMES[index], 16, ink, true));
        EditText pin = input("车辆控制 PIN", true);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        add(form, pin, 12);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("确认发送车控指令")
                .setView(form).setNegativeButton("取消", null).setPositiveButton("确认发送", null).create();
        ControlPin.attach(this,form,pin,dialog,COMMAND_NAMES[index]);
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = pin.getText().toString().trim();
            if (!value.matches("[0-9]{4,12}")) { pin.setError("请输入车辆控制 PIN"); return; }
            pin.setText("");
            dialog.dismiss();
            normal.start(COMMAND_NAMES[index],this::readReceipt);
            taskId="";
            run(normal,false,"正在发送「" + COMMAND_NAMES[index] + "」…", () -> {
                JSONObject current = client.sessionInfo();
                if (expectedIdentity != client.sessionGeneration() || !expectedCar.equals(first(current, "carId"))
                        || !expectedAccount.equals(first(current, "phone"))) throw new IOException("账号或车辆已变化，请重新确认操作。");
                return client.executeCommand(COMMANDS[index], value);
            }, result -> {
                taskId = VehicleOperations.task(result);
                commandMessage = "指令请求已受理，尚未确认车辆执行完成。";
                if (taskId.isEmpty()) finish(normal,normal.label+"：已受理，缺少任务编号，请核对车况。","待确认");
                else normal.next();
                if (taskId.isEmpty()) commandMessage += "\n服务未返回任务编号，无法查询执行回执。";
                message = "";
                render();
            });
        }));
        dialog.setOnDismissListener(unused -> pin.setText(""));
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void readReceipt() {
        if (taskId.isEmpty()) return;
        final String requestedTask = taskId;
        final long identity = client.sessionGeneration();
        final JSONObject session = client.sessionInfo();
        final String scope = airPreferenceScope(session), car = first(session, "carId");
        run(normal,true,"正在查询车辆执行回执…", () -> {
            requireSnapshotCurrent(identity, scope);
            JSONObject response = client.controlReceipt(requestedTask), data = response.optJSONObject("data");
            if (data == null) throw new IOException("服务未返回本次操作的有效回执。");
            String returnedTask = first(data, "taskId", "task_id"), returnedCar = first(data, "carId");
            if (!returnedTask.isEmpty() && !requestedTask.equals(returnedTask)
                    || !returnedCar.isEmpty() && !car.equals(returnedCar))
                throw new IOException("回执与本次车辆任务不符。");
            return response;
        }, result -> {
            if (!snapshotStillCurrent(identity, scope)) return;
            JSONObject data = result.optJSONObject("data");
            String status = first(data, "handleStatus");
            String notice=first(data,"notice");
            if (!notice.isEmpty()) {
                commandMessage=notice; taskId="";
                terminal(normal,notice,!"Failed".equals(status));
            } else {
                commandMessage=normal.attempts<6?"正在等待车辆回执…":"尚未取得最终执行回执，可稍后再次查询。";
                normal.next();
            }
            message = "";
            render();
            if ("Completed".equals(status)) refreshAfterConfirmedControl();
        });
    }

    private void openMap(double latitude, double longitude, String name) {
        Uri app = new Uri.Builder().scheme("androidamap").authority("viewMap")
                .appendQueryParameter("sourceApplication", "1027EADO")
                .appendQueryParameter("poiname", name).appendQueryParameter("lat", String.valueOf(latitude))
                .appendQueryParameter("lon", String.valueOf(longitude)).appendQueryParameter("dev", "0").build();
        try { startActivity(new Intent(Intent.ACTION_VIEW, app)); }
        catch (ActivityNotFoundException unavailable) {
            Uri web = new Uri.Builder().scheme("https").authority("uri.amap.com").path("/marker")
                    .appendQueryParameter("position", longitude + "," + latitude).appendQueryParameter("name", name)
                    .appendQueryParameter("coordinate", "gaode").appendQueryParameter("src", "1027EADO")
                    .appendQueryParameter("callnative", "0").build();
            try { startActivity(new Intent(Intent.ACTION_VIEW, web)); }
            catch (ActivityNotFoundException noBrowser) { Toast.makeText(this, "未找到可打开地图的应用", Toast.LENGTH_SHORT).show(); }
        }
    }

    private interface Work<T> { T execute() throws Exception; }
    private interface Success<T> { void accept(T value); }

    private <T> void run(String title, Work<T> work, Success<T> success) {
        run(null,false,title,work,success);
    }

    private <T> void run(Poll control,boolean query,String title,Work<T> work,Success<T> success) {
        if (busy || destroyed) return;
        if (control!=null && query) {
            main.removeCallbacks(control);
            control.attempts++;
        }
        busy = true;
        long generation = ++requestGeneration;
        setMessage(title);
        updateEnabled();
        final boolean startedLoggedIn = client.isLoggedIn();
        final long startedSessionGeneration = client.sessionGeneration();
        worker.execute(() -> {
            try {
                if (control!=null) {
                    DiagnosticJournal.begin(control.trace);
                    DiagnosticJournal.record(DiagnosticJournal.CONTROL,query?"查询":"开始",
                        control.label+(query?" · 第 "+control.attempts+" 次回执查询":""));
                }
                T value = work.execute();
                main.post(() -> {
                    if (destroyed || generation != requestGeneration) return;
                    busy = false;
                    updateEnabled();
                    success.accept(value);
                });
            } catch (Exception error) {
                if (error instanceof CloudVehicleClient.SessionExpiredException) {
                    if (control!=null) DiagnosticJournal.record(DiagnosticJournal.CONTROL,"授权失效",control.label+"：登录已失效，请重新登录");
                    try { client.logoutIfGeneration(startedSessionGeneration); } catch (IOException ignored) {}
                }
                main.post(() -> {
                    if (destroyed || generation != requestGeneration) return;
                    busy = false;
                    if (error instanceof CloudVehicleClient.SessionExpiredException) {
                        clearVehicleData();
                        cars = new JSONArray();
                        if (!loginOnly) { returnToLoginGate(); return; }
                        message = "登录已过期，请重新获取短信验证码登录。";
                        render();
                    } else {
                        if (!loginOnly && !client.isLoggedIn()) { returnToLoginGate(); return; }
                        if (control!=null) {
                            if (startedSessionGeneration != client.sessionGeneration()) {
                                clearVehicleData(); render(); updateEnabled(); return;
                            }
                            String reason=refusal(error);
                            if (query) {
                                setMessage("回执查询未完成，"+reason);
                                if (control.query!=null) control.next();
                                else finish(control,control.label+"：回执查询未完成，"+reason,"待确认");
                            } else {
                                String notice=control.label+"："+reason;
                                setMessage(notice);
                                finish(control,notice,error instanceof CloudVehicleClient.ApiException ||
                                    error instanceof CloudAirProtocol.ProtocolException ? "失败":"异常");
                            }
                        } else setMessage(readable(error));
                        if (startedLoggedIn != client.isLoggedIn()) render();
                        updateEnabled();
                    }
                });
            } finally { if (control!=null) DiagnosticJournal.end(); }
        });
    }

    private void updateEnabled() {
        for (View view : interactive) { view.setEnabled(!busy); view.setAlpha(busy ? .55f : 1f); }
        updateSmsButton();
    }

    private void updateSmsButton() {
        if (smsButton == null) return;
        CloudVehicleClient.SmsState sms = client.smsState();
        if (observedSmsSequence != sms.requestSequence) {
            observedSmsSequence = sms.requestSequence;
            if (codeInput != null) codeInput.setText("");
        }
        long seconds = Math.max(0, (sms.retryAfterMillis + 999) / 1000);
        smsButton.setText(sms.sending ? "正在发送…" : seconds > 0 ? seconds + " 秒后可重发" : "获取验证码");
        smsButton.setEnabled(!busy && !sms.sending && seconds == 0);
        smsButton.setAlpha(smsButton.isEnabled() ? 1f : .55f);
    }

    private void setMessage(String value) {
        message = value == null ? "" : value;
        if (progress != null) { progress.setText(message); progress.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE); }
    }

    private static String readable(Exception error) {
        String value = error.getMessage();
        return value == null || value.trim().isEmpty() ? "请求未完成，请检查网络后重试。" : value;
    }

    private static String first(JSONObject object, String... keys) {
        if (object == null) return "";
        for (String key : keys) {
            Object value = object.opt(key);
            if (value == null || value == JSONObject.NULL || value instanceof JSONObject || value instanceof JSONArray) continue;
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !"null".equalsIgnoreCase(text) && !"--".equals(text)) return text;
        }
        return "";
    }

    private static Double numeric(JSONObject object, String... keys) {
        if (object == null) return null;
        for (String key : keys) {
            Object raw = object.opt(key);
            if (raw instanceof Boolean || raw == null || raw == JSONObject.NULL) continue;
            try { double value = Double.parseDouble(String.valueOf(raw).trim()); if (Double.isFinite(value)) return value; }
            catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private static Boolean explicitBoolean(Object raw) {
        if (raw instanceof Boolean) return (Boolean) raw;
        String value = String.valueOf(raw).toLowerCase(Locale.ROOT);
        if ("1".equals(value) || "true".equals(value)) return true;
        if ("0".equals(value) || "false".equals(value)) return false;
        return null;
    }

    private static double[] locationPoint(JSONObject object) {
        Double lat = numeric(object, "latitude", "lat", "gcj02Lat");
        Double lon = numeric(object, "longitude", "lng", "gcj02Lng");
        if (lat == null || lon == null || lat < -90 || lat > 90 || lon < -180 || lon > 180 || lat == 0 && lon == 0) return null;
        return new double[]{lat, lon};
    }

    private void detailIfPresent(LinearLayout parent, JSONObject object, String title, String... keys) {
        String value = first(object, keys);
        if (!value.isEmpty()) detail(parent, title, value);
    }

    private void detail(LinearLayout parent, String title, String value) {
        LinearLayout row = row();
        TextView label = text(title, 14, muted, false);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        TextView reading = text(value, 15, ink, false);
        reading.setGravity(Gravity.END);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1.6f);
        size.leftMargin = dp(8);
        row.addView(reading, size);
        add(parent, row, 10);
    }

    private EditText input(String hint, boolean sensitive) {
        EditText view = new EditText(this);
        view.setSingleLine(true);
        view.setTextColor(ink);
        view.setHintTextColor(muted);
        view.setTextSize(16);
        view.setHint(hint);
        view.setMinHeight(dp(52));
        view.setPadding(dp(14), dp(9), dp(14), dp(9));
        view.setBackground(shape(soft, 14));
        view.setSaveEnabled(!sensitive);
        if (sensitive) view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        interactive.add(view);
        return view;
    }

    private TextView action(String label, Runnable operation, boolean filled) {
        TextView view = text(label, 15, filled ? night ? Color.BLACK : Color.WHITE : accent, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), dp(9), dp(8), dp(9));
        view.setMinHeight(dp(48));
        view.setBackground(shape(filled ? accent : soft, 14));
        view.setFocusable(true);
        view.setOnClickListener(unused -> { if (!busy) operation.run(); });
        interactive.add(view);
        return view;
    }

    private LinearLayout actions(View... children) {
        LinearLayout row = row();
        for (int i = 0; i < children.length; i++) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
            if (i + 1 < children.length) size.rightMargin = dp(8);
            row.addView(children[i], size);
        }
        return row;
    }

    private ImageView icon(int resource, int color) {
        ImageView view = new ImageView(this);
        view.setImageResource(resource); view.setColorFilter(color);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER); return view;
    }
    private View iconButton(int resource, String label, Runnable operation) {
        ImageView view = icon(resource, ink);
        view.setPadding(dp(10), dp(10), dp(10), dp(10));
        view.setBackground(shape(surface, 20)); view.setContentDescription(label);
        view.setFocusable(true); view.setOnClickListener(v -> { if (!busy) operation.run(); });
        interactive.add(view); return view;
    }
    private void title(LinearLayout parent, String label, int resource) {
        LinearLayout heading = row();
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(21), dp(21));
        size.rightMargin = dp(8); heading.addView(icon(resource, accent), size);
        heading.addView(text(label, 17, ink, true)); parent.addView(heading);
    }
    private LinearLayout column() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout row() { LinearLayout view = new LinearLayout(this); view.setGravity(Gravity.CENTER_VERTICAL); return view; }
    private LinearLayout card() {
        LinearLayout view = column();
        view.setPadding(dp(16), dp(15), dp(16), dp(16));
        GradientDrawable panel = shape(surface, 22);
        panel.setStroke(dp(1), border);
        view.setBackground(panel);
        return view;
    }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }
    private GradientDrawable shape(int fill, int radius) { GradientDrawable view = new GradientDrawable(); view.setColor(fill); view.setCornerRadius(dp(radius)); return view; }
    private void add(LinearLayout parent, View child, int margin) { LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2); size.topMargin = dp(margin); parent.addView(child, size); }
    private int dp(float value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    private static String compact(double value) { return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString(); }
}
