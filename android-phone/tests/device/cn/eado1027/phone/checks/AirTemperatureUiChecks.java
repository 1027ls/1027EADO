package cn.eado1027.phone.checks;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.view.inspector.WindowInspector;
import android.webkit.WebView;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.SeekBar;
import cn.eado1027.phone.CloudVehicleActivity;
import cn.eado1027.phone.CloudVehicleClient;
import cn.eado1027.phone.MainActivity;
import cn.eado1027.phone.TripStore;
import cn.eado1027.phone.VehiclePreview;
import cn.eado1027.phone.ColorPickerView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Constructor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Locale;
import java.util.TimeZone;
import java.text.SimpleDateFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.json.JSONArray;

/** Synthetic account and view checks in the test UID with no Internet permission. */
public final class AirTemperatureUiChecks {
    private int checks;
    private final Instrumentation instrumentation;
    private Activity activity;
    private File captureDirectory;
    private int captured;
    private boolean tireDomChecked;
    private String nativeEntryEvidence = "";
    private WebView geometryObservedWeb;
    private boolean geometryReadyObserved;
    private int geometryEvaluationCount;
    private String lastGeometryState = "not evaluated";
    private long maxPreReadyEvaluationMillis, maxReadyEvaluationMillis;
    private AirTemperatureUiChecks(Instrumentation instrumentation) { this.instrumentation = instrumentation; }

    public static String run(Instrumentation instrumentation) throws Exception {
        return run(instrumentation, "current");
    }

    /** Same interaction checks, with named before/after image output in the test UID. */
    public static String run(Instrumentation instrumentation, String stage) throws Exception {
        Context context = instrumentation.getTargetContext();
        requireSandbox(context);
        AirTemperatureUiChecks suite = new AirTemperatureUiChecks(instrumentation);
        suite.execute(context, stage);
        return suite.checks + " temperature UI checks passed; " + suite.captured
                + " synthetic View.draw captures: " + suite.captureDirectory.getAbsolutePath()
                + (suite.tireDomChecked ? "; Android WebView tyre DOM geometry verified" : "")
                + (suite.nativeEntryEvidence.isEmpty() ? "" : "; " + suite.nativeEntryEvidence);
    }

    /** Capture-only entry for a runner that keeps the test APK installed until files are pulled. */
    public static String captures(Instrumentation instrumentation, String stage) throws Exception {
        Context context = instrumentation.getTargetContext();
        requireSandbox(context);
        AirTemperatureUiChecks suite = new AirTemperatureUiChecks(instrumentation);
        CloudVehicleClient client = CloudVehicleClient.getInstance(context);
        try {
            field(CloudVehicleClient.class, "session").set(client, session("13800000000", "offline-car-A"));
            suite.launch(context);
            suite.capturePages(context, stage);
            return suite.captured + " synthetic View.draw captures; " + suite.checks + " navigation checks passed: "
                    + suite.captureDirectory.getAbsolutePath();
        } finally {
            if (suite.activity != null) instrumentation.runOnMainSync(suite.activity::finish);
            client.logout();
        }
    }

    private static void requireSandbox(Context context) {
        if (!"cn.eado1027.phone.offlinechecks".equals(context.getPackageName())
                || context.checkSelfPermission(android.Manifest.permission.INTERNET) != PackageManager.PERMISSION_DENIED)
            throw new AssertionError("isolated temperature test package without Internet required");
    }

    private void execute(Context context, String stage) throws Exception {
        context.getSharedPreferences("cloud-air-target-v1", Context.MODE_PRIVATE).edit().clear().commit();
        CloudVehicleClient client = CloudVehicleClient.getInstance(context);
        JSONObject first = session("13800000000", "offline-car-A");
        field(CloudVehicleClient.class, "session").set(client, first);
        try {
            launch(context);
            JSONObject reported = new JSONObject().put("airConditioningSetTemperature", 19)
                    .put("vehicleTemperature", 27).put("terminalTime", "2026-12-08 10:00:00")
                    .put("air", new JSONObject().put("temperature", 31));
            onMain(() -> {
                field(CloudVehicleActivity.class, "vehicleStatus").set(activity, reported);
                field(CloudVehicleActivity.class, "section").setInt(activity, 3);
                render();
            });
            List<String> before = texts();
            check(before.contains("19℃") && before.contains("27℃"), "reported target and cabin readings stay distinct");
            check(!before.contains("31℃"), "ambiguous outlet field is not used as the vehicle target");
            check(before.contains("开启并设为 24℃"), "default draft is explicitly separate from vehicle report");
            choose(0);
            check(texts().contains("开启并设为 16℃"), "lower selectable temperature");
            choose(16);
            check(texts().contains("开启并设为 32℃"), "upper selectable temperature");
            check(texts().contains("19℃") && texts().contains("27℃"), "draft changes never overwrite reported values");
            onMain(() -> findText(activity.getWindow().getDecorView(), "开启并设为 32℃").performClick());
            List<String> windows = windowTexts();
            check(windows.stream().anyMatch(t -> t.contains("开启空调") && t.contains("目标温度")), "confirmation states that setting also turns air on");
            onMain(() -> clickWindowText("取消"));
            check(texts().stream().noneMatch(t -> t.startsWith("正在提交")), "cancelled confirmation submits nothing");
            onMain(() -> {
                field(CloudVehicleClient.class, "session").set(client, session("13900000000", "offline-car-B"));
                render();
            });
            check(texts().contains("开启并设为 24℃"), "another account and car do not inherit the draft");
            onMain(() -> { field(CloudVehicleClient.class, "session").set(client, first); render(); });
            check(texts().contains("开启并设为 32℃"), "returning to the original scope restores its saved draft");
            onMain(() -> {
                field(CloudVehicleActivity.class, "vehicleStatus").set(activity, null);
                render();
            });
            check(!texts().contains("19℃") && !texts().contains("27℃") && texts().contains("—"), "missing vehicle readings do not fall back to the selected target");
            capturePages(context, stage);
        } finally {
            if (activity != null) instrumentation.runOnMainSync(activity::finish);
            client.logout();
        }
    }

    private void launch(Context context) throws Exception {
        activity = instrumentation.startActivitySync(new Intent(context, CloudVehicleActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        // No Internet permission in this UID. Its ordinary list callback must
        // finish before injecting a complete, clearly synthetic layout fixture.
        long deadline = SystemClock.uptimeMillis() + 8000;
        boolean[] busy = {true};
        do {
            onMain(() -> busy[0] = field(CloudVehicleActivity.class, "busy").getBoolean(activity));
            if (busy[0]) SystemClock.sleep(50);
        } while (busy[0] && SystemClock.uptimeMillis() < deadline);
        check(!busy[0], "offline request completes without dispatching control");
    }

    @SuppressWarnings("unchecked")
    private void capturePages(Context context, String stage) throws Exception {
        if (stage == null || !stage.matches("[A-Za-z0-9_-]{1,24}")) throw new IllegalArgumentException("capture stage");
        File external = context.getExternalFilesDir("ui-captures");
        if (external == null) throw new IOException("test external files directory unavailable");
        captureDirectory = new File(external, stage);
        if (!captureDirectory.isDirectory() && !captureDirectory.mkdirs()) throw new IOException("cannot create capture directory");
        CloudVehicleClient client = CloudVehicleClient.getInstance(context);
        JSONObject reported = new JSONObject().put("remainingFuel", 67).put("remainedOilMile", 410)
                .put("totalOdometer", 23861.6).put("batteryVoltage", 12.6).put("fuelConsumption100km", 6.8)
                .put("vehicleTemperature", 27).put("environmentalTemp", 21).put("airConditioningSetTemperature", 19)
                .put("terminalTime", "2026-12-08 10:00:00").put("online", true).put("engineStatus", 0)
                .put("leftFrontDoor", 0).put("rightFrontDoor", 0).put("leftRearDoor", 0).put("rightRearDoor", 0)
                .put("diverWindow", 0).put("passengerWindow", 0).put("leftRearWindow", 0).put("rightRearWindow", 0)
                .put("sunroof", 0).put("trunk", 0).put("driverDoorLock", 0).put("passengerDoorLock", 0)
                .put("leftRearDoorLock", 0).put("rightRearDoorLock", 0).put("lfTyrePressure", 240)
                .put("rfTyrePressure", 242).put("lrTyrePressure", 239).put("rrTyrePressure", 241);
        JSONArray historicalItems = new JSONArray();
        String[] directionCodes = {"F", "D", "R", "P"};
        String[] directionLabels = {"前方", "左侧", "后方", "右侧"};
        for (int i = 0; i < directionCodes.length; i++) {
            historicalItems.put(new JSONObject().put("id", "offline-photo-" + directionCodes[i])
                    .put("taskId", "offline-photo-task").put("name", "offline_camera_image_" + directionCodes[i] + "_1.jpg")
                    .put("dir", directionCodes[i]).put("directionLabel", directionLabels[i])
                    .put("mediaHandle", "").put("imageAvailable", false));
        }
        JSONArray historicalPhotos = new JSONArray().put(new JSONObject().put("time", "2026-12-08 09:35:00")
                .put("taskId", "offline-photo-task").put("groupId", "offline-photo-group")
                .put("items", historicalItems));
        onMain(() -> {
            field(CloudVehicleClient.class, "session").set(client, session("13800000000", "offline-car-A"));
            field(CloudVehicleActivity.class, "cars").set(activity, new JSONArray().put(new JSONObject()
                    .put("carId", "offline-car-A").put("carName", "离线测试车辆").put("seriesName", "逸动 PLUS")));
            field(CloudVehicleActivity.class, "vehicleStatus").set(activity, reported);
            field(CloudVehicleActivity.class, "vehicleLocation").set(activity, new JSONObject()
                    .put("latitude", 31.2304).put("longitude", 121.4737)
                    .put("address", "离线示例位置 · 非真实车辆数据").put("terminalTime", "2026-12-08 10:00:00"));
            field(CloudVehicleActivity.class, "overviewLoaded").setBoolean(activity, true);
            field(CloudVehicleActivity.class, "cameraLoaded").setBoolean(activity, true);
            field(CloudVehicleActivity.class, "photoGroups").set(activity, historicalPhotos);
            field(CloudVehicleActivity.class, "message").set(activity, "");
            field(CloudVehicleActivity.class, "statusError").set(activity, "");
            field(CloudVehicleActivity.class, "locationError").set(activity, "");
            field(CloudVehicleActivity.class, "section").setInt(activity, 0);
            render();
        });
        scroll(false);
        capture("01-overview-top");
        scroll(true);
        capture("02-overview-bottom");
        scroll(false);
        check(!texts().contains("行程") && !texts().contains("云端行程"), "cloud navigation no longer exposes cloud journeys");
        navigate("影像", 4);
        check(texts().contains("360 拍照"), "camera navigation uses its own section");
        check(texts().stream().anyMatch(t -> t.contains("2026-12-08 09:35")), "camera history renders synthetic photo metadata without a download URL");
        checkCameraConfirmation();
        capture("03-camera-top");
        scroll(true);
        checkHistoryDirections();
        capture("04-camera-bottom");
        scroll(false);
        navigate("车控", 2);
        capture("05-controls-top");
        scroll(true);
        capture("06-controls-bottom");
        navigate("空调", 3);
        scroll(false);
        check(texts().contains("19℃") && texts().contains("27℃"), "air category preserves synthetic vehicle readings");
        check(!texts().contains("锁车") && texts().contains("上报设定温度"), "air page is separate from grouped door controls");
        capture("07-air-top");
        scroll(true);
        capture("08-air-bottom");
        scroll(false);
        navigate("车况", 0);
        check(texts().contains("能耗与里程"), "return navigation restores overview");
        boolean[] busy = {true};
        onMain(() -> busy[0] = field(CloudVehicleActivity.class, "busy").getBoolean(activity));
        check(!busy[0], "navigation never starts a control request");
        checkQuickConfirmation();
        if (!"before".equals(stage)) captureMainPages(context, reported);
    }

    private void checkQuickConfirmation() throws Exception {
        checkQuickConfirmation("LockDoor", "确认发送车控指令", "操作：锁车");
        checkQuickConfirmation("CloseAndLock", "确认一键收车", "关车窗 → 关天窗 → 锁车");
        Method scopeMethod = CloudVehicleActivity.class.getDeclaredMethod("airPreferenceScope", JSONObject.class);
        scopeMethod.setAccessible(true);
        String scope = (String) scopeMethod.invoke(null, CloudVehicleClient.getInstance(instrumentation.getTargetContext()).sessionInfo());
        checkAirShortcut("AirOn", 16, scope, true);
        checkAirShortcut("AirOn", 32, scope, true);
        checkAirShortcut("AirOff", null, scope, true);
        checkAirShortcut("AirOn", 24, "another-account-and-car", false);
        checkAirShortcut("AirOff", null, "another-account-and-car", false);
        checkAirShortcut("AirOn", 15, scope, false);
        checkAirShortcut("AirOn", 33, scope, false);
        checkAirShortcut("AirOn", null, scope, false);
        checkAirShortcut("AirOff", 24, scope, false);
    }

    private void checkAirShortcut(String command, Integer target, String scope, boolean expectedConfirmation) throws Exception {
        CloudVehicleClient client = CloudVehicleClient.getInstance(instrumentation.getTargetContext());
        long pendingBefore = field(CloudVehicleClient.class, "pendingControlUntil").getLong(client);
        boolean[] handled = {false};
        onMain(() -> {
            field(CloudVehicleActivity.class, "section").setInt(activity, 0);
            field(CloudVehicleActivity.class, "pendingQuickCommand").set(activity, command);
            Intent intent = activity.getIntent();
            intent.putExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND, command);
            intent.putExtra(CloudVehicleActivity.EXTRA_AIR_DRAFT_SCOPE, scope);
            intent.removeExtra(CloudVehicleActivity.EXTRA_AIR_TARGET_TEMPERATURE);
            if (target != null) intent.putExtra(CloudVehicleActivity.EXTRA_AIR_TARGET_TEMPERATURE, target);
            render();
            Method route = CloudVehicleActivity.class.getDeclaredMethod("showPendingQuickCommand");
            route.setAccessible(true); handled[0] = Boolean.TRUE.equals(route.invoke(activity));
        });
        List<String> windows = windowTexts();
        check(handled[0] == expectedConfirmation, command + " validates the draft scope and target before opening confirmation");
        if (expectedConfirmation) {
            String title = "AirOn".equals(command) ? "确认开启并设为 " + target + "℃" : "确认关闭空调";
            check(windows.contains(title) && windows.contains("确认发送"), command + " opens only its exact air confirmation");
            check(field(CloudVehicleActivity.class, "section").getInt(activity) == 3, "air shortcut routes to the dedicated air section");
            onMain(() -> clickWindowText("取消"));
        } else check(!windows.contains("确认发送"), "invalid air shortcut never opens a confirmation");
        check(!field(CloudVehicleActivity.class, "busy").getBoolean(activity)
                && pendingBefore == field(CloudVehicleClient.class, "pendingControlUntil").getLong(client),
                "cancelled or rejected air shortcut never starts a control request");
        check(((String) field(CloudVehicleActivity.class, "pendingQuickCommand").get(activity)).isEmpty()
                && !activity.getIntent().hasExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND)
                && !activity.getIntent().hasExtra(CloudVehicleActivity.EXTRA_AIR_TARGET_TEMPERATURE)
                && !activity.getIntent().hasExtra(CloudVehicleActivity.EXTRA_AIR_DRAFT_SCOPE),
                "air shortcut consumes command, target and scope extras exactly once");
    }

    private void checkCameraConfirmation() throws Exception {
        CloudVehicleClient client = CloudVehicleClient.getInstance(instrumentation.getTargetContext());
        long pendingBefore = field(CloudVehicleClient.class, "pendingControlUntil").getLong(client);
        onMain(() -> {
            View capture = findTextAction(activity.getWindow().getDecorView(), "360 拍照");
            if (capture == null) throw new AssertionError("camera capture action missing");
            capture.performClick();
        });
        check(windowTexts().contains("确认 360 拍照") && windowTexts().contains("确认拍照"),
                "camera button opens a PIN confirmation before any capture request");
        onMain(() -> clickWindowText("取消"));
        boolean[] idle = {false};
        onMain(() -> idle[0] = !field(CloudVehicleActivity.class, "busy").getBoolean(activity)
                && ((String) field(CloudVehicleActivity.class, "cameraTaskId").get(activity)).isEmpty());
        check(idle[0] && pendingBefore == field(CloudVehicleClient.class, "pendingControlUntil").getLong(client),
                "cancelled camera confirmation submits no capture and creates no task");
    }

    private void checkHistoryDirections() throws Exception {
        onMain(() -> {
            for (String direction : new String[]{"前方", "左侧", "后方", "右侧"}) {
                View label = findText(activity.getWindow().getDecorView(), direction);
                Rect visible = new Rect();
                if (label == null || !label.isShown() || !label.getGlobalVisibleRect(visible)
                        || visible.height() < label.getHeight() - 1)
                    throw new AssertionError("camera history direction must be fully visible: " + direction);
            }
        });
        check(true, "all four direction captions are visible in the 2x2 historical photo layout");
    }

    private void checkQuickConfirmation(String command, String title, String detail) throws Exception {
        long pendingBefore = field(CloudVehicleClient.class, "pendingControlUntil").getLong(
                CloudVehicleClient.getInstance(instrumentation.getTargetContext()));
        onMain(() -> {
            field(CloudVehicleActivity.class, "section").setInt(activity, 2);
            field(CloudVehicleActivity.class, "pendingQuickCommand").set(activity, command);
            activity.getIntent().putExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND, command);
            render();
            Method method = CloudVehicleActivity.class.getDeclaredMethod("showPendingQuickCommand");
            method.setAccessible(true);
            if (!Boolean.TRUE.equals(method.invoke(activity))) throw new AssertionError("valid shortcut must open confirmation");
        });
        check(windowTexts().contains(title) && windowTexts().stream().anyMatch(t -> t.contains(detail)),
                command + " shortcut opens only its explicit PIN confirmation");
        onMain(() -> clickWindowText("取消"));
        boolean[] idle = {false};
        onMain(() -> idle[0] = !field(CloudVehicleActivity.class, "busy").getBoolean(activity)
                && ((String) field(CloudVehicleActivity.class, "pendingQuickCommand").get(activity)).isEmpty()
                && !activity.getIntent().hasExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND));
        check(idle[0] && pendingBefore == field(CloudVehicleClient.class, "pendingControlUntil").getLong(
                CloudVehicleClient.getInstance(instrumentation.getTargetContext())), "cancelled shortcut consumes its intent and never submits control");
        if ("CloseAndLock".equals(command))
            check(!field(CloudVehicleActivity.class, "closeRunning").getBoolean(activity), "cancelled stow confirmation never starts its sequence");
    }

    private void captureMainPages(Context context, JSONObject reported) throws Exception {
        Method scopeMethod = CloudVehicleActivity.class.getDeclaredMethod("airPreferenceScope", JSONObject.class);
        scopeMethod.setAccessible(true);
        String fixtureAirScope = (String) scopeMethod.invoke(null, session("13800000000", "offline-car-A"));
        context.getSharedPreferences("cloud-air-target-v1", Context.MODE_PRIVATE).edit()
                .putInt("target." + fixtureAirScope, 24).commit();
        final Activity cloud = activity;
        onMain(cloud::finish);
        instrumentation.waitForIdleSync();
        context.getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("autoAddress", false)
                .putBoolean("autoSync", false).putBoolean("streetMap", false)
                .putString("vehiclePaint", "#FFFFFF").remove("modelAppearanceVersion").commit();
        CloudVehicleClient client = CloudVehicleClient.getInstance(context);
        client.logout(); // MISSING is local: a valid synthetic token must not start a real auth read.
        Instrumentation.ActivityMonitor loginMonitor = instrumentation.addMonitor(CloudVehicleActivity.class.getName(), null, false);
        try {
            activity = instrumentation.startActivitySync(new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            final Activity login = loginMonitor.waitForActivityWithTimeout(8000);
            check(login != null && login.getIntent().getBooleanExtra(CloudVehicleActivity.EXTRA_LOGIN_ONLY, false),
                    "isolated main uses the local missing-session branch before synthetic view injection");
            onMain(() -> {
                // The main activity is already paused behind login. Block its
                // resume check while returning from this synthetic RESULT_OK.
                field(MainActivity.class, "sessionChecking").setBoolean(activity, true);
                field(MainActivity.class, "sessionAttempt").setLong(activity, field(MainActivity.class, "sessionAttempt").getLong(activity) + 1);
                login.setResult(Activity.RESULT_OK);
                login.finish();
            });
            settle();
        } finally { instrumentation.removeMonitor(loginMonitor); }
        check("#7B8784".equals(context.getSharedPreferences("display", Context.MODE_PRIVATE).getString("vehiclePaint", ""))
                && context.getSharedPreferences("display", Context.MODE_PRIVATE).getInt("modelAppearanceVersion", 0) == 1,
                "first model migration changes old white paint to reference gray and marks its version");
        onMain(() -> {
            context.getSharedPreferences("display", Context.MODE_PRIVATE).edit().putString("vehiclePaint", "#FFFFFF").commit();
            Method migration = MainActivity.class.getDeclaredMethod("migrateModelAppearance");
            migration.setAccessible(true); migration.invoke(activity);
        });
        check("#FFFFFF".equals(context.getSharedPreferences("display", Context.MODE_PRIVATE).getString("vehiclePaint", "")),
                "versioned migration preserves a later user-selected white paint");
        context.getSharedPreferences("display", Context.MODE_PRIVATE).edit().putString("vehiclePaint", "#7B8784").commit();
        Bitmap backdrop;
        try (InputStream input = context.getAssets().open("backdrops/AmberDunes.jpg")) { backdrop = BitmapFactory.decodeStream(input); }
        check(backdrop != null, "test APK includes the same local backdrop assets");
        List<TripStore.Trip> fixtureTrips = new ArrayList<>();
        fixtureTrips.add(syntheticTrip(1, "2026-12-08 09:10:00", "2026-12-08 09:35:00", TripStore.SOURCE_CAR));
        fixtureTrips.add(syntheticTrip(2, "2026-12-08 08:10:00", "2026-12-08 08:26:00", TripStore.SOURCE_CAR));
        fixtureTrips.add(syntheticTrip(3, "2026-12-07 18:10:00", "2026-12-07 18:38:00", TripStore.SOURCE_CAR));
        fixtureTrips.add(syntheticTrip(4, "2026-12-07 16:10:00", "2026-12-07 16:22:00", TripStore.SOURCE_PHONE));
        JSONArray recentItems = new JSONArray();
        String[] recentDirections = {"F", "D", "R", "P"}, recentLabels = {"前方", "左侧", "后方", "右侧"};
        for (int index = 0; index < recentDirections.length; index++) recentItems.put(new JSONObject()
                .put("dir", recentDirections[index]).put("directionLabel", recentLabels[index])
                .put("mediaHandle", "").put("imageAvailable", false));
        JSONObject recentPhotos = new JSONObject().put("time", "2026-12-08 12:00:00").put("items", recentItems);
        onMain(() -> {
            field(CloudVehicleClient.class, "session").set(client, session("13800000000", "offline-car-A"));
            field(MainActivity.class, "sessionAttempt").setLong(activity, field(MainActivity.class, "sessionAttempt").getLong(activity) + 1);
            field(MainActivity.class, "sessionReady").setBoolean(activity, true);
            field(MainActivity.class, "visible").setBoolean(activity, true);
            field(MainActivity.class, "sessionChecking").setBoolean(activity, false);
            field(MainActivity.class, "waitingForLogin").setBoolean(activity, false);
            // No system Geocoder IPC, even though address lookup is always enabled in production.
            field(MainActivity.class, "addressesAvailable").setBoolean(activity, false);
            field(MainActivity.class, "backdropRequested").setBoolean(activity, true);
            field(MainActivity.class, "backdrop").set(activity, backdrop);
            field(MainActivity.class, "dashboardData").set(activity, reported);
            field(MainActivity.class, "dashboardScope").set(activity, "13800000000:offline-car-A");
            field(MainActivity.class, "dashboardRequested").setBoolean(activity, true);
            field(MainActivity.class, "dashboardLoading").setBoolean(activity, false);
            field(MainActivity.class, "dashboardMessage").set(activity, "");
            field(MainActivity.class, "trips").set(activity, Collections.unmodifiableList(fixtureTrips));
            field(MainActivity.class, "tripsLoaded").setBoolean(activity, true);
            field(MainActivity.class, "tab").setInt(activity, 0);
            field(MainActivity.class, "mediaRecords").setBoolean(activity, false);
            field(MainActivity.class, "allTrips").setBoolean(activity, false);
            field(MainActivity.class, "syncPage").setBoolean(activity, false);
            field(MainActivity.class, "openedTripId").set(activity, null);
            // Synthetic metadata only. Empty handles never authorize a download.
            field(MainActivity.class, "recentCameraGroup").set(activity, recentPhotos);
            field(MainActivity.class, "recentCameraScope").set(activity, fixtureAirScope);
            field(MainActivity.class, "recentCameraGeneration").setLong(activity, client.sessionGeneration());
            field(MainActivity.class, "recentCameraRequested").setBoolean(activity, true);
            field(MainActivity.class, "recentCameraLoading").setBoolean(activity, false);
            field(MainActivity.class, "recentCameraError").set(activity, "");
            render();
        });
        checkNativeEntryAnimation();
        checkAndroidTireOverlayGeometry();
        checkDefaultViewBehavior(context);
        scroll(false);
        checkFullPageBackdrop();
        check(texts().contains("我的爱车") && texts().contains("67%") && texts().contains("410 km"), "vehicle home renders synthetic report metrics");
        checkBottomNavigation();
        checkMainAirCard();
        capture("09-main-vehicle-top");
        onMain(() -> {
            ScrollView scroll = findScroll(activity.getWindow().getDecorView());
            ViewGroup air = panelForTitle("空调控制");
            scroll.scrollTo(0, Math.max(0, air.getTop() - Math.round(8 * activity.getResources().getDisplayMetrics().density)));
        });
        capture("16-home-air-controls");
        scroll(true);
        capture("10-main-vehicle-bottom");
        navigateMain("记录", 1);
        scroll(false);
        check(texts().contains("车辆记录") && texts().contains("手机轨迹"), "record navigation shows the record summary and phone tracks");
        checkFullPageBackdrop();
        capture("11-main-records-top");
        scroll(true);
        capture("12-main-records-bottom");
        checkRemovedGpxImport(context);
        navigateMain("设置", 2);
        scroll(false);
        check(texts().contains("显示与体验") && texts().contains("同步与数据"), "settings navigation shows grouped settings");
        checkFullPageBackdrop();
        checkAutoWakeSettings(context);
        capture("13-main-settings-top");
        scroll(true);
        capture("14-main-settings-bottom");
        checkAppearancePage(context);
        navigateMain("车辆", 0);
        checkBottomNavigation();
        check(field(MainActivity.class, "dashboardRequested").getBoolean(activity)
                && !field(MainActivity.class, "dashboardLoading").getBoolean(activity), "home navigation preserves fixture report without a network reload");
        onMain(() -> {
            long previous = field(MainActivity.class, "dashboardAttempt").getLong(activity);
            Method refresh = MainActivity.class.getDeclaredMethod("requestDashboard", boolean.class);
            refresh.setAccessible(true); refresh.invoke(activity, false);
            check(field(MainActivity.class, "dashboardAttempt").getLong(activity) == previous
                    && !field(MainActivity.class, "dashboardLoading").getBoolean(activity),
                    "automatic wake disabled never starts a vehicle request on home");
        });
        checkQueuedAutoWakeCancellation(context);
        final View[] shortcutActions = new View[5];
        onMain(() -> {
            shortcutActions[0] = findTextAction(activity.getWindow().getDecorView(), "开启并设为 32℃");
            shortcutActions[1] = findTextAction(activity.getWindow().getDecorView(), "关闭空调");
            shortcutActions[2] = findDescription(activity.getWindow().getDecorView(), "锁车，打开确认页");
            shortcutActions[3] = findTextAction(activity.getWindow().getDecorView(), "一键收车");
            if (shortcutActions[0] == null || shortcutActions[1] == null || shortcutActions[2] == null || shortcutActions[3] == null)
                throw new AssertionError("visible home control entries required before intent monitoring");
        });
        navigateMain("记录", 1);
        onMain(() -> {
            View media = findClickableText(activity.getWindow().getDecorView(), "车辆影像");
            if (media == null) throw new AssertionError("main media section missing");
            media.performClick();
        });
        check(texts().contains("最近360照片") && texts().contains("查看拍照历史") && texts().contains("行车记录仪"),
                "main media section separates recent camera photos, history and dashcam");
        capture("15-main-media");
        onMain(() -> {
            shortcutActions[4] = findTextAction(activity.getWindow().getDecorView(), "查看拍照历史");
            if (shortcutActions[4] == null) throw new AssertionError("visible main camera entry required before intent monitoring");
        });
        // All actual navigation, layout checks and captures precede these
        // intercepted starts: their synthetic result can pause Main and clear
        // sessionReady, exactly as the production session gate requires.
        checkMainShortcutIntent(shortcutActions);
    }

    private void checkDefaultViewBehavior(Context context) throws Exception {
        android.content.SharedPreferences display = context.getSharedPreferences("display", Context.MODE_PRIVATE);
        final boolean hadPreset = display.contains("vehicleViewPreset");
        final String originalPreset = display.getString("vehicleViewPreset", "front");
        final VehiclePreview[] preview = {null};
        final WebView[] web = {null};
        final JSONObject report = (JSONObject) field(MainActivity.class, "dashboardData").get(activity);
        final String reportValues = report.toString();
        Method current = MainActivity.class.getDeclaredMethod("currentViewPreset"); current.setAccessible(true);
        try {
            onMain(() -> {
                preview[0] = (VehiclePreview) field(MainActivity.class, "vehiclePreview").get(activity);
                web[0] = findWebView(preview[0]);
                display.edit().putString("vehicleViewPreset", "top").commit();
                check("front".equals(current.invoke(activity)) && "top".equals(display.getString("vehicleViewPreset", "")),
                        "legacy saved top reads as front without rewriting the saved preference");
                preview[0].setViewPreset("top");
            });
            awaitHomePreviewView(preview[0], web[0], "top", false);
            onMain(this::render);
            awaitHomePreviewView(preview[0], web[0], "top", false);
            check(field(MainActivity.class, "vehiclePreview").get(activity) == preview[0]
                            && "top".equals(field(VehiclePreview.class, "viewPreset").get(preview[0])),
                    "ordinary report rendering preserves the existing preview and manually explored top view");
            navigateMain("车辆", 0);
            awaitHomePreviewView(preview[0], web[0], "front", true);
            check("front".equals(field(VehiclePreview.class, "viewPreset").get(preview[0])),
                    "explicit home entry restores front for a legacy top default");
            onMain(() -> display.edit().putString("vehicleViewPreset", "side").commit());
            navigateMain("车辆", 0);
            awaitHomePreviewView(preview[0], web[0], "side", true);
            check("side".equals(current.invoke(activity))
                            && "side".equals(field(VehiclePreview.class, "viewPreset").get(preview[0])),
                    "explicit home entry restores the selected side default before its local entry animation");
        } finally {
            onMain(() -> {
                android.content.SharedPreferences.Editor restore = display.edit();
                if (hadPreset) restore.putString("vehicleViewPreset", originalPreset); else restore.remove("vehicleViewPreset");
                restore.commit();
                if (preview[0] != null) preview[0].setViewPreset((String) current.invoke(activity));
            });
        }
        awaitHomePreviewView(preview[0], web[0], "side".equals(originalPreset) ? "side" : "front", false);
        check(field(MainActivity.class, "dashboardData").get(activity) == report && reportValues.equals(report.toString())
                        && display.contains("vehicleViewPreset") == hadPreset
                        && originalPreset.equals(display.getString("vehicleViewPreset", "front")),
                "default-view checks restore the original preference and never mutate the vehicle report");
    }

    private void awaitHomePreviewView(VehiclePreview preview, WebView web, String expected, boolean entrySettled) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 5000;
        JSONObject snapshot = null;
        boolean ready = false;
        do {
            snapshot = evaluateTireGeometry(web, "default-view-" + expected);
            boolean[] settled = {false};
            onMain(() -> settled[0] = field(VehiclePreview.class, "entryPlayed").getBoolean(preview)
                    && !field(VehiclePreview.class, "entryAnimating").getBoolean(preview));
            ready = "ready".equals(snapshot.optString("state")) && expected.equals(snapshot.optString("data-view"))
                    && (!entrySettled || settled[0] && nativeEntryBeamsStopped(snapshot)
                    && "idle".equals(snapshot.optString("entryWheels")));
            if (ready) break;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        check(ready, "actual Android preview reaches " + expected
                + (entrySettled ? " after native entry settles" : "") + ": " + snapshot);
    }

    /** Samples actual Android View properties while the real local WebGL page becomes ready. */
    private void checkNativeEntryAnimation() throws Exception {
        final VehiclePreview[] preview = {null};
        final WebView[] web = {null};
        onMain(() -> {
            requireSandbox(activity);
            preview[0] = (VehiclePreview) field(MainActivity.class, "vehiclePreview").get(activity);
            if (preview[0] == null || !preview[0].isAttachedToWindow() || !preview[0].isShown())
                throw new AssertionError("native entry requires the visible newly created Main fixture preview");
            web[0] = findWebView(preview[0]);
            if (web[0] == null) throw new AssertionError("native entry requires the actual local Android WebView");
        });
        long deadline = SystemClock.uptimeMillis() + 30_000, readyAt = 0;
        int intermediateFrames = 0, settledFrames = 0;
        boolean ready = false, reduced = false, lightsRunning = false, lightsOn = false, wheelsRunning = false;
        boolean entryBeamsVisible = false;
        int lightPulses = 0, peakBeamComponents = 0;
        double peakBeamLevel = 0, peakGroundLevel = 0;
        float[] frame = new float[4];
        boolean[] entry = new boolean[2];
        StringBuilder samples = new StringBuilder();
        JSONObject dom = null;
        do {
            dom = evaluateTireGeometry(web[0], "native-entry");
            onMain(() -> {
                frame[0] = web[0].getAlpha(); frame[1] = web[0].getTranslationX();
                frame[2] = web[0].getScaleX(); frame[3] = web[0].getScaleY();
                entry[0] = field(VehiclePreview.class, "entryPlayed").getBoolean(preview[0]);
                entry[1] = field(VehiclePreview.class, "entryAnimating").getBoolean(preview[0]);
            });
            ready = "ready".equals(dom.optString("state")) && "sedan".equals(dom.optString("model"));
            if (ready) {
                if (readyAt == 0) readyAt = SystemClock.uptimeMillis();
                reduced = dom.optBoolean("reduced", false) || !android.animation.ValueAnimator.areAnimatorsEnabled();
                lightsRunning |= "running".equals(dom.optString("entryLights"));
                lightsOn |= "on".equals(dom.optString("entryLightPhase"));
                wheelsRunning |= "running".equals(dom.optString("entryWheels"));
                lightPulses = Math.max(lightPulses, dom.optInt("entryLightPulses", 0));
                boolean middle = frame[0] > .02f && frame[0] < .98f && frame[1] > .5f
                        && frame[2] > .9001f && frame[2] < .9999f && frame[3] > .9001f && frame[3] < .9999f;
                if (middle) intermediateFrames++;
                double beamLevel = dom.optDouble("entryBeamLevel", Double.NaN);
                double groundLevel = dom.optDouble("entryGroundLevel", Double.NaN);
                int beamComponents = dom.optInt("entryBeamComponents", -1);
                if (Double.isFinite(beamLevel)) peakBeamLevel = Math.max(peakBeamLevel, beamLevel);
                if (Double.isFinite(groundLevel)) peakGroundLevel = Math.max(peakGroundLevel, groundLevel);
                peakBeamComponents = Math.max(peakBeamComponents, beamComponents);
                entryBeamsVisible |= middle && entry[1] && "running".equals(dom.optString("entryBeams"))
                        && Double.isFinite(beamLevel) && beamLevel > 0
                        && Double.isFinite(groundLevel) && groundLevel > 0 && beamComponents == 4;
                if (samples.length() < 1800) samples.append(String.format(Locale.ROOT,
                        " [%dms a=%.3f x=%.2f sx=%.3f sy=%.3f running=%s lamps=%s/%s/%d wheels=%s/%.3f beams=%s/%.3f/%.3f/%d eval=%dms]",
                        SystemClock.uptimeMillis() - readyAt, frame[0], frame[1], frame[2], frame[3], entry[1],
                        dom.optString("entryLights"), dom.optString("entryLightPhase"), lightPulses,
                        dom.optString("entryWheels"), dom.optDouble("entryWheelProgress", Double.NaN),
                        dom.optString("entryBeams"), beamLevel, groundLevel, beamComponents,
                        dom.optLong("evaluationMillis", -1)));
                boolean settled = nativeEntrySettled(frame) && entry[0] && !entry[1];
                settledFrames = settled ? settledFrames + 1 : 0;
                boolean lightsStopped = "idle".equals(dom.optString("entryLights"))
                        && "off".equals(dom.optString("entryLightPhase"));
                double wheelProgress = dom.optDouble("entryWheelProgress", Double.NaN);
                boolean wheelsStopped = "idle".equals(dom.optString("entryWheels"))
                        && Double.isFinite(wheelProgress) && Math.abs(wheelProgress) <= .001;
                if (settledFrames >= 2 && (reduced || intermediateFrames > 0)
                        && lightsStopped && wheelsStopped && nativeEntryBeamsStopped(dom)) break;
                // A visible final frame without a single observed middle frame is a
                // real failure when animations are enabled, not a reason to pass.
                if (settledFrames >= 2 && SystemClock.uptimeMillis() - readyAt > 2500) break;
            }
            if ("error".equals(dom.optString("state"))) break;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < deadline);
        String detail = "DOM=" + dom + "; native samples=" + samples;
        check(ready, "native entry waits for the actual ready sedan renderer: " + detail);
        check(reduced || intermediateFrames > 0,
                "native entry has a visible intermediate alpha/translation/scale frame after renderer readiness: " + detail);
        check(settledFrames >= 2 && nativeEntrySettled(frame) && entry[0] && !entry[1],
                "native entry finishes at alpha=1, translationX=0, scaleX/scaleY=1: " + detail);
        check(reduced || lightsRunning && lightsOn && lightPulses > 0,
                "Native entry actually starts the local GLTF lamp API, without test-side play calls: " + detail);
        check("idle".equals(dom.optString("entryLights")) && "off".equals(dom.optString("entryLightPhase")),
                "native entry leaves no local signal lamps stuck on: " + detail);
        check(reduced || wheelsRunning,
                "Native entry actually starts the local wheel API without test-side play calls: " + detail);
        double finalWheelProgress = dom.optDouble("entryWheelProgress", Double.NaN);
        check("idle".equals(dom.optString("entryWheels")) && Double.isFinite(finalWheelProgress)
                        && Math.abs(finalWheelProgress) <= .001,
                "native entry restores the local wheels to idle with finite zero progress: " + detail);
        check(reduced || entryBeamsVisible,
                "Native middle entry frame shows both real beam and ground-light pairs without test-side play calls: " + detail);
        check(nativeEntryBeamsStopped(dom),
                "native entry clears beam and ground opacity and hides all four components at completion: " + detail);
        nativeEntryEvidence = reduced ? "native entry reduced-motion final state verified"
                : "native entry middle/final frames and local lamp/wheel/beam lifecycle verified (" + intermediateFrames
                + " intermediate samples; " + lightPulses + " lamp pulses; " + peakBeamComponents
                + " beam/ground components; peak opacity " + peakBeamLevel + "/" + peakGroundLevel + ")";
        nativeEntryEvidence += "; DOM eval max pre-ready=" + maxPreReadyEvaluationMillis
                + "ms ready=" + maxReadyEvaluationMillis + "ms";
        System.out.println(nativeEntryEvidence + "; " + samples);
    }

    private static boolean nativeEntryBeamsStopped(JSONObject dom) {
        double beam = dom.optDouble("entryBeamLevel", Double.NaN), ground = dom.optDouble("entryGroundLevel", Double.NaN);
        return "idle".equals(dom.optString("entryBeams")) && dom.optInt("entryBeamComponents", -1) == 0
                && Double.isFinite(beam) && Math.abs(beam) <= .001
                && Double.isFinite(ground) && Math.abs(ground) <= .001;
    }

    private static boolean nativeEntrySettled(float[] frame) {
        return Math.abs(frame[0] - 1f) <= .005f && Math.abs(frame[1]) <= .5f
                && Math.abs(frame[2] - 1f) <= .002f && Math.abs(frame[3] - 1f) <= .002f;
    }

    /** Uses the attached Android WebView, not a View.draw/WebGL bitmap approximation. */
    private void checkAndroidTireOverlayGeometry() throws Exception {
        final VehiclePreview[] preview = {null};
        final WebView[] web = {null};
        onMain(() -> {
            requireSandbox(activity);
            preview[0] = (VehiclePreview) field(MainActivity.class, "vehiclePreview").get(activity);
            if (preview[0] == null || !preview[0].isAttachedToWindow() || !preview[0].isShown())
                throw new AssertionError("tyre geometry requires the visible, attached Main fixture preview");
            web[0] = findWebView(preview[0]);
            if (web[0] == null || web[0].getWidth() <= 0 || web[0].getHeight() <= 0)
                throw new AssertionError("tyre geometry requires a laid-out Android WebView");
            preview[0].setViewPreset("top");
        });
        try {
            long deadline = SystemClock.uptimeMillis() + 25_000;
            JSONObject snapshot = null;
            String last = "no DOM response";
            int readyFrames = 0;
            do {
                snapshot = evaluateTireGeometry(web[0], "top-geometry");
                last = snapshot.toString();
                // Let initial model decoding and the entry fade finish before asserting
                // geometry. A permanently misplaced/zero-size layer still reaches this
                // assertion and fails: readiness never depends on the expected bounds.
                boolean ready = "ready".equals(snapshot.optString("state"))
                        && "top".equals(snapshot.optString("data-view"))
                        && snapshot.optDouble("layerOpacity", 0) >= .99;
                readyFrames = ready ? readyFrames + 1 : 0;
                if (readyFrames >= 2) break;
                SystemClock.sleep(100);
            } while (SystemClock.uptimeMillis() < deadline);
            check(readyFrames >= 2, "Android WebView model becomes ready in top view: " + last);
            check(snapshot.getBoolean("layerVisible"), "top-view tyre layer is computed visible: " + last);
            JSONObject viewport = snapshot.getJSONObject("viewport"), layer = snapshot.getJSONObject("layerRect");
            double width = viewport.getDouble("width"), height = viewport.getDouble("height"), tolerance = 1.5;
            check(width > 0 && height > 0, "Android WebView has a nonempty CSS viewport");
            check(Math.abs(layer.getDouble("left")) <= tolerance && Math.abs(layer.getDouble("top")) <= tolerance
                            && Math.abs(layer.getDouble("width") - width) <= tolerance
                            && Math.abs(layer.getDouble("height") - height) <= tolerance,
                    "tyre layer fills viewport from origin; legacy inset-only CSS must fail: " + last);
            JSONArray labels = snapshot.getJSONArray("labelRects");
            check(labels.length() == 4, "top view exposes four tyre label rectangles");
            for (int index = 0; index < labels.length(); index++) {
                JSONObject label = labels.getJSONObject(index);
                check(label.getBoolean("exists") && label.getBoolean("visible"),
                        "Android tyre label exists and is visible: " + label.optString("id") + "; " + last);
                check(label.getDouble("width") > 0 && label.getDouble("height") > 0
                                && label.getDouble("left") >= -tolerance && label.getDouble("top") >= -tolerance
                                && label.getDouble("right") <= width + tolerance
                                && label.getDouble("bottom") <= height + tolerance,
                        "Android tyre label stays inside actual CSS viewport: " + label.optString("id") + "; " + last);
            }
            tireDomChecked = true;
            System.out.println("Android WebView tyre DOM geometry passed: " + last);
        } finally {
            // This changes only the synthetic preview, not display preferences.
            onMain(() -> { if (preview[0] != null) preview[0].setViewPreset("front"); });
            settle();
        }
        long restoreDeadline = SystemClock.uptimeMillis() + 3000;
        JSONObject restored;
        do {
            restored = evaluateTireGeometry(web[0], "front-restore");
            if ("front".equals(restored.optString("data-view")) && !restored.optBoolean("layerVisible", true)) break;
            SystemClock.sleep(80);
        } while (SystemClock.uptimeMillis() < restoreDeadline);
        check("front".equals(restored.optString("data-view")) && !restored.optBoolean("layerVisible", true),
                "Android geometry check restores front view and hides top-only tyre overlay");
    }

    private JSONObject evaluateTireGeometry(WebView web, String phase) throws Exception {
        final String script = "(function(){"
                + "function rect(e){if(!e)return null;var r=e.getBoundingClientRect();return {left:r.left,top:r.top,right:r.right,bottom:r.bottom,width:r.width,height:r.height};}"
                + "function visible(e){if(!e||e.hidden)return false;var s=window.getComputedStyle(e);return s.display!=='none'&&s.visibility!=='hidden'&&parseFloat(s.opacity||'1')>0;}"
                + "var b=document.body,l=document.getElementById('tire-pressure'),s=l?window.getComputedStyle(l):null,ids=['tire-fl','tire-fr','tire-rl','tire-rr'];"
                + "var labels=ids.map(function(id){var e=document.getElementById(id),r=rect(e)||{};r.id=id;r.exists=!!e;r.visible=visible(e);return r;});"
                + "return JSON.stringify({state:b?b.getAttribute('data-state'):'',model:b?b.getAttribute('data-model'):'',"
                + "entryLights:b?b.getAttribute('data-entry-lights'):'',entryLightPhase:b?b.getAttribute('data-entry-light-phase'):'',"
                + "entryLightPulses:b?parseInt(b.getAttribute('data-entry-light-pulses')||'0',10):0,"
                + "entryWheels:b?b.getAttribute('data-entry-wheels'):'',entryWheelProgress:b?parseFloat(b.getAttribute('data-entry-wheel-progress')||'0'):0,"
                + "entryBeams:b?b.getAttribute('data-entry-beams'):'',entryBeamLevel:b?parseFloat(b.getAttribute('data-entry-beam-level')||'NaN'):null,"
                + "entryGroundLevel:b?parseFloat(b.getAttribute('data-entry-ground-level')||'NaN'):null,entryBeamComponents:b?parseInt(b.getAttribute('data-entry-beam-components')||'-1',10):-1,"
                + "reduced:!!(window.matchMedia&&window.matchMedia('(prefers-reduced-motion: reduce)').matches), 'data-view':b?b.getAttribute('data-view'):'',"
                + "layerVisible:visible(l),layerOpacity:s?parseFloat(s.opacity||'1'):0,layerRect:rect(l),"
                + "viewport:{width:document.documentElement.clientWidth,height:document.documentElement.clientHeight},labelRects:labels});})()";
        if (geometryObservedWeb != web) {
            geometryObservedWeb = web; geometryReadyObserved = false; geometryEvaluationCount = 0;
            lastGeometryState = "not evaluated";
        }
        final boolean previouslyReady = geometryReadyObserved;
        final int sequence = ++geometryEvaluationCount;
        final int timeoutSeconds = previouslyReady ? 3 : 10;
        final long started = SystemClock.uptimeMillis();
        final String previousState = lastGeometryState;
        String[] result = {null}, nativeAtDispatch = {"not dispatched"};
        CountDownLatch callback = new CountDownLatch(1);
        onMain(() -> {
            View parent = web;
            while (parent != null && !(parent instanceof VehiclePreview))
                parent = parent.getParent() instanceof View ? (View) parent.getParent() : null;
            String entryFlags = parent instanceof VehiclePreview ? " played="
                    + field(VehiclePreview.class, "entryPlayed").getBoolean(parent)
                    + " animating=" + field(VehiclePreview.class, "entryAnimating").getBoolean(parent) : " no-preview-parent";
            nativeAtDispatch[0] = "progress=" + web.getProgress() + " attached=" + web.isAttachedToWindow()
                    + " shown=" + web.isShown() + " size=" + web.getWidth() + "x" + web.getHeight()
                    + " alpha=" + web.getAlpha() + " x=" + web.getTranslationX() + " scale=" + web.getScaleX() + entryFlags;
            web.evaluateJavascript(script, value -> { result[0] = value; callback.countDown(); });
        });
        // Shader/model warm-up can occupy the old Android renderer before its
        // first ready result. Never carry this allowance into ready animation
        // sampling, and never replay entry or waive a missing middle frame.
        if (!callback.await(timeoutSeconds, TimeUnit.SECONDS)) throw new AssertionError(
                "Android WebView geometry callback timed out: phase=" + phase
                        + (previouslyReady ? "/ready-observed" : "/pre-ready") + " eval=" + sequence
                        + " elapsed=" + (SystemClock.uptimeMillis() - started) + "ms limit=" + timeoutSeconds
                        + "s previousDOM=" + previousState + " nativeAtDispatch={" + nativeAtDispatch[0] + "}");
        JSONObject snapshot;
        try {
            Object decoded = new JSONArray("[" + result[0] + "]").get(0);
            snapshot = decoded instanceof JSONObject ? (JSONObject) decoded : new JSONObject(String.valueOf(decoded));
        } catch (org.json.JSONException notReady) {
            snapshot = new JSONObject().put("state", "dom-not-ready").put("evaluation", String.valueOf(result[0]));
        }
        long elapsed = SystemClock.uptimeMillis() - started;
        if (previouslyReady) maxReadyEvaluationMillis = Math.max(maxReadyEvaluationMillis, elapsed);
        else maxPreReadyEvaluationMillis = Math.max(maxPreReadyEvaluationMillis, elapsed);
        if ("ready".equals(snapshot.optString("state")) && "sedan".equals(snapshot.optString("model"))) geometryReadyObserved = true;
        lastGeometryState = snapshot.optString("state") + "/" + snapshot.optString("model")
                + "/" + snapshot.optString("data-view") + " after=" + elapsed + "ms";
        snapshot.put("evaluationMillis", elapsed).put("evaluationPhase", phase)
                .put("evaluationSequence", sequence);
        if (sequence == 1 || elapsed > 1000) System.out.println("Android WebView DOM phase=" + phase
                + " eval=" + sequence + " elapsed=" + elapsed + "ms state=" + lastGeometryState
                + " nativeAtDispatch={" + nativeAtDispatch[0] + "}");
        return snapshot;
    }

    private static WebView findWebView(View view) {
        if (view instanceof WebView) return (WebView) view;
        if (view instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) view).getChildCount(); index++) {
            WebView found = findWebView(((ViewGroup) view).getChildAt(index));
            if (found != null) return found;
        }
        return null;
    }

    private void checkAppearancePage(Context context) throws Exception {
        final JSONObject originalReport = (JSONObject) field(MainActivity.class, "dashboardData").get(activity);
        String originalData = originalReport.toString();
        android.content.SharedPreferences display = context.getSharedPreferences("display", Context.MODE_PRIVATE);
        String originalPaint = display.getString("vehiclePaint", "#7B8784");
        String originalView = display.getString("vehicleViewPreset", "front");
        String originalBackdrop = display.getString("backdrop", "default");
        scroll(false);
        onMain(() -> {
            View entry = findTextAction(activity.getWindow().getDecorView(), "背景与车模");
            if (entry == null) throw new AssertionError("appearance settings entry missing");
            entry.performClick();
        });
        settle();
        check(field(MainActivity.class, "appearancePage").getBoolean(activity)
                && texts().containsAll(Arrays.asList("背景与车模", "背景", "车漆", "默认视角")),
                "appearance settings opens its own preview and grouped editing page");
        Map<?, ?> viewChoices = (Map<?, ?>) field(MainActivity.class, "appearanceViewTiles").get(activity);
        check(viewChoices.size() == 2 && viewChoices.containsKey("front") && viewChoices.containsKey("side")
                        && texts().containsAll(Arrays.asList("侧前方", "侧面")) && !texts().contains("俯视"),
                "appearance offers only front and side saved defaults while manual top view remains available");
        check(texts().contains("调色板") && texts().contains("自定义颜色")
                        && texts().stream().noneMatch(value -> value.contains("HEX")),
                "appearance exposes a visual palette without a hexadecimal parameter entry");
        onMain(() -> {
            if (findDescription(activity.getWindow().getDecorView(), "车辆") != null
                    || field(MainActivity.class, "appearancePreview").get(activity) == null)
                throw new AssertionError("appearance subpage must have an independent preview and no bottom navigation");
        });
        check(true, "appearance subpage hides the home navigation");
        checkFullPageBackdrop();
        capture("17-appearance-top");
        onMain(() -> {
            View paint = findDescription(activity.getWindow().getDecorView(), "深海蓝车漆");
            View backdrop = findDescription(activity.getWindow().getDecorView(), "雪岭蓝调");
            View side = findClickableText(activity.getWindow().getDecorView(), "侧面");
            if (paint == null || backdrop == null || side == null) throw new AssertionError("appearance presets missing");
            paint.performClick(); backdrop.performClick(); side.performClick();
        });
        check("#286FA5".equals(display.getString("vehiclePaint", ""))
                && "SnowRidge".equals(display.getString("backdrop", ""))
                && "side".equals(display.getString("vehicleViewPreset", "")),
                "paint, bundled backdrop and default-view presets save only their display choices");
        check(field(MainActivity.class, "dashboardData").get(activity) == originalReport
                && originalData.equals(originalReport.toString()), "appearance presets preserve the real vehicle report object and values");
        Map<String, ?> chosen = new HashMap<>(display.getAll());
        onMain(() -> {
            View reset = findTextAction(activity.getWindow().getDecorView(), "回到选定视角");
            if (reset == null) throw new AssertionError("preview reset action missing");
            reset.performClick();
            View restore = findTextAction(activity.getWindow().getDecorView(), "恢复默认");
            if (restore == null) throw new AssertionError("appearance restore action missing");
            restore.performClick();
        });
        check(windowTexts().contains("恢复默认外观") && windowTexts().contains("恢复"), "restoring appearance requires an explicit confirmation");
        onMain(() -> clickWindowText("取消"));
        check(chosen.equals(display.getAll()), "resetting preview and cancelling restore leave all display preferences unchanged");
        scroll(true);
        capture("18-appearance-bottom");
        checkAppearanceTransparency(context);
        checkVisualColorPalette(context);
        checkDarkVisualColorPalette(context);
        check(field(MainActivity.class, "dashboardData").get(activity) == originalReport
                        && originalData.equals(originalReport.toString()),
                "visual palette interaction never changes real vehicle report values");
        display.edit().putString("vehiclePaint", originalPaint).putString("vehicleViewPreset", originalView)
                .putString("backdrop", originalBackdrop).commit();
        onMain(() -> {
            Method reload = MainActivity.class.getDeclaredMethod("loadBackdrop", String.class, boolean.class);
            reload.setAccessible(true); reload.invoke(activity, originalBackdrop, false);
            activity.onBackPressed();
        });
        settle();
        check(!field(MainActivity.class, "appearancePage").getBoolean(activity)
                && field(MainActivity.class, "tab").getInt(activity) == 2 && texts().contains("显示与体验"),
                "Back returns from appearance to the settings page");
        checkBottomNavigation();
    }

    private void checkFullPageBackdrop() throws Exception {
        onMain(() -> {
            ImageView photo = (ImageView) field(MainActivity.class, "fullPageBackdrop").get(activity);
            ViewGroup page = photo == null || !(photo.getParent() instanceof ViewGroup) ? null : (ViewGroup) photo.getParent();
            Bitmap bitmap = (Bitmap) field(MainActivity.class, "backdrop").get(activity);
            check(page != null && page.getChildAt(0) == photo && photo.getLeft() == 0 && photo.getTop() == 0
                            && photo.getWidth() > 0 && photo.getHeight() > 0
                            && photo.getWidth() == page.getWidth() && photo.getHeight() == page.getHeight(),
                    "one full-page background fills the page root behind all content");
            check(bitmap != null && countBackdropCopies(page, bitmap) == 1,
                    "home, records, settings and subpages do not duplicate the full-page photo inside a hero");
        });
    }

    private static int countBackdropCopies(View view, Bitmap bitmap) {
        int count = view instanceof ImageView && ((ImageView) view).getDrawable() instanceof BitmapDrawable
                && ((BitmapDrawable) ((ImageView) view).getDrawable()).getBitmap() == bitmap ? 1 : 0;
        if (view instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) view).getChildCount(); index++)
            count += countBackdropCopies(((ViewGroup) view).getChildAt(index), bitmap);
        return count;
    }

    private void checkAppearanceTransparency(Context context) throws Exception {
        android.content.SharedPreferences display = context.getSharedPreferences("display", Context.MODE_PRIVATE);
        Map<String, ?> before = new HashMap<>(display.getAll());
        VehiclePreview preview = (VehiclePreview) field(MainActivity.class, "appearancePreview").get(activity);
        WebView web = findWebView(preview);
        JSONObject report = (JSONObject) field(MainActivity.class, "dashboardData").get(activity);
        String values = report.toString();
        long attempt = field(MainActivity.class, "dashboardAttempt").getLong(activity);
        CloudVehicleClient client = CloudVehicleClient.getInstance(context);
        long generation = client.sessionGeneration();
        Object pendingTask = field(CloudVehicleClient.class, "pendingTaskId").get(client);
        Object pendingAir = field(CloudVehicleClient.class, "pendingAirHandle").get(client);
        Bitmap originalBackdrop = (Bitmap) field(MainActivity.class, "backdrop").get(activity);
        try {
            for (int target : new int[]{0, 100}) {
                dragTransparencySlider("backdropTransparencySlider", target);
                dragTransparencySlider("cardTransparencySlider", target);
                onMain(() -> {
                    ImageView photo = (ImageView) field(MainActivity.class, "fullPageBackdrop").get(activity);
                    ViewGroup panel = panelForTitle("透明度");
                    int fill = ((GradientDrawable) panel.getBackground()).getColor().getDefaultColor();
                    check(photo.getImageAlpha() == (target == 0 ? 255 : 0)
                                    && Color.alpha(fill) == (target == 0 ? 255 : 0) && panel.getAlpha() == 1f,
                            "transparency " + target + "% changes only photo and card background alpha to finite endpoints");
                    requireOpaqueLabelsAndIcons(activity.getWindow().getDecorView());
                    check(display.getInt("backdropTransparency", -1) == target
                                    && display.getInt("cardTransparency", -1) == target,
                            "stopping real transparency drags persists the exact " + target + "% values");
                });
            }
            check(field(MainActivity.class, "appearancePreview").get(activity) == preview && findWebView(preview) == web
                            && field(MainActivity.class, "dashboardData").get(activity) == report && values.equals(report.toString())
                            && field(MainActivity.class, "dashboardAttempt").getLong(activity) == attempt
                            && client.sessionGeneration() == generation
                            && java.util.Objects.equals(pendingTask, field(CloudVehicleClient.class, "pendingTaskId").get(client))
                            && java.util.Objects.equals(pendingAir, field(CloudVehicleClient.class, "pendingAirHandle").get(client)),
                    "transparency gestures preserve the WebView, vehicle report, request attempt and pending control state");
            onMain(() -> {
                View restore = findTextAction(activity.getWindow().getDecorView(), "恢复默认");
                if (restore == null) throw new AssertionError("appearance restore action missing");
                restore.performClick();
            });
            onMain(() -> clickWindowText("恢复"));
            // AlertController posts the positive listener after performClick;
            // runOnMainSync returning alone does not mean that listener ran.
            settle();
            onMain(() -> {
                int backdropValue = display.getInt("backdropTransparency", -1), cardValue = display.getInt("cardTransparency", -1);
                check(backdropValue == 0 && cardValue == 12,
                        "confirmed appearance reset restores background 0% and card 12% transparency; observed="
                                + backdropValue + "/" + cardValue + " drafts="
                                + field(MainActivity.class, "backdropTransparencyDraft").getInt(activity) + "/"
                                + field(MainActivity.class, "cardTransparencyDraft").getInt(activity) + " sliders="
                                + ((SeekBar) field(MainActivity.class, "backdropTransparencySlider").get(activity)).getProgress() + "/"
                                + ((SeekBar) field(MainActivity.class, "cardTransparencySlider").get(activity)).getProgress());
            });
            CountDownLatch resetDone = new CountDownLatch(1);
            ((ExecutorService) field(MainActivity.class, "files").get(activity)).execute(resetDone::countDown);
            if (!resetDone.await(5, TimeUnit.SECONDS)) throw new AssertionError("appearance reset background queue did not drain");
            instrumentation.waitForIdleSync();
        } finally {
            onMain(() -> {
                android.content.SharedPreferences.Editor restore = display.edit();
                for (String key : new String[]{"backdropTransparency", "cardTransparency", "vehiclePaint", "vehicleViewPreset", "backdrop"}) {
                    Object value = before.get(key);
                    if (value instanceof Integer) restore.putInt(key, (Integer) value);
                    else if (value instanceof String) restore.putString(key, (String) value);
                    else restore.remove(key);
                }
                restore.commit();
                field(MainActivity.class, "backdropTransparencyDraft").setInt(activity, -1);
                field(MainActivity.class, "cardTransparencyDraft").setInt(activity, -1);
                field(MainActivity.class, "backdrop").set(activity, originalBackdrop);
                for (String method : new String[]{"updateFullPageBackdrop", "applyAppearanceTransparency", "refreshAppearanceSelections"}) {
                    Method update = MainActivity.class.getDeclaredMethod(method); update.setAccessible(true); update.invoke(activity);
                }
                ((SeekBar) field(MainActivity.class, "backdropTransparencySlider").get(activity)).setProgress(display.getInt("backdropTransparency", 0));
                ((SeekBar) field(MainActivity.class, "cardTransparencySlider").get(activity)).setProgress(display.getInt("cardTransparency", 12));
                Method paint = MainActivity.class.getDeclaredMethod("currentVehiclePaint"); paint.setAccessible(true);
                Method view = MainActivity.class.getDeclaredMethod("currentViewPreset"); view.setAccessible(true);
                preview.setPaint((String) paint.invoke(activity)); preview.setViewPreset((String) view.invoke(activity));
            });
        }
        check(before.equals(display.getAll()), "transparency and restore checks leave all original appearance preferences intact");
    }

    private void dragTransparencySlider(String name, int target) throws Exception {
        final SeekBar[] slider = {null};
        onMain(() -> {
            slider[0] = (SeekBar) field(MainActivity.class, name).get(activity);
            if (slider[0] == null || slider[0].getWidth() <= 0 || slider[0].getMax() != 100)
                throw new AssertionError("laid-out 0..100 transparency slider required: " + name);
            ScrollView scroll = findScroll(activity.getWindow().getDecorView());
            int[] location = new int[2], viewport = new int[2];
            slider[0].getLocationOnScreen(location); scroll.getLocationOnScreen(viewport);
            scroll.scrollTo(0, scroll.getScrollY() + location[1] - viewport[1] - scroll.getHeight() / 2);
        });
        settle();
        onMain(() -> {
            long time = SystemClock.uptimeMillis();
            float x = target == 0 ? 0 : slider[0].getWidth() - 1, y = slider[0].getHeight() / 2f;
            for (int index = 0; index < 3; index++) {
                int action = index == 0 ? MotionEvent.ACTION_DOWN : index == 1 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_UP;
                MotionEvent touch = MotionEvent.obtain(time, time + index * 16, action,
                        index == 0 ? slider[0].getWidth() / 2f : x, y, 0);
                try { slider[0].dispatchTouchEvent(touch); } finally { touch.recycle(); }
            }
            check(slider[0].getProgress() == target, "real native slider touch reaches " + target + "%");
        });
    }

    private static void requireOpaqueLabelsAndIcons(View view) {
        if ((view instanceof TextView || view instanceof ImageView) && Math.abs(view.getAlpha() - 1f) > .001f)
            throw new AssertionError("transparency must not fade text or icon views: " + view.getContentDescription());
        if (view instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) view).getChildCount(); index++)
            requireOpaqueLabelsAndIcons(((ViewGroup) view).getChildAt(index));
    }

    private void checkVisualColorPalette(Context context) throws Exception {
        android.content.SharedPreferences display = context.getSharedPreferences("display", Context.MODE_PRIVATE);
        final String original = display.getString("vehiclePaint", "#7B8784");
        Map<String, ?> before = new HashMap<>(display.getAll());
        ColorPickerView picker = openVisualPalette();
        final ColorPickerView cancelledPicker = picker;
        onMain(() -> {
            check(cancelledPicker.getColor() == Color.parseColor(original), "opening the palette preserves exact original RGB");
            for (View root : WindowInspector.getGlobalWindowViews())
                check(!containsTextEditor(root), "visual paint dialog never exposes a keyboard text field");
        });
        check(windowTexts().contains("自定义车漆") && windowTexts().contains("取消") && windowTexts().contains("应用")
                        && windowTexts().stream().noneMatch(value -> value.contains("HEX") || value.matches(".*#[0-9A-Fa-f]{3,8}.*")),
                "palette dialog uses visual controls and explicit cancel/apply without color-code parameters");
        String cancelledDraft = gesturePalette(picker, .34f, .79f, .43f);
        check(!cancelledDraft.equalsIgnoreCase(original) && cancelledDraft.equalsIgnoreCase(appearancePreviewPaint()),
                "tap and drag immediately change the actual local preview paint");
        check(before.equals(display.getAll()), "palette preview gestures do not persist any display preference");
        clickPaintDialogButton(AlertDialog.BUTTON_NEGATIVE);
        check(before.equals(display.getAll()) && original.equalsIgnoreCase(appearancePreviewPaint()),
                "cancelling restores original preview and leaves saved preferences untouched; " + paintDialogDiagnostic(before, original));

        picker = openVisualPalette();
        final ColorPickerView appliedPicker = picker;
        onMain(() -> check(appliedPicker.getColor() == Color.parseColor(original), "cancelled draft does not leak into the next palette"));
        String applied = gesturePalette(picker, .86f, .64f, .27f);
        check(!applied.equalsIgnoreCase(original) && original.equals(display.getString("vehiclePaint", "")),
                "second live palette draft remains unsaved before Apply");
        clickPaintDialogButton(AlertDialog.BUTTON_POSITIVE);
        check(applied.equalsIgnoreCase(display.getString("vehiclePaint", ""))
                        && applied.equalsIgnoreCase(appearancePreviewPaint()),
                "Apply persists exactly the visually chosen preview color; " + paintDialogDiagnostic(before, applied));
        onMain(() -> activity.onBackPressed());
        settle();
        navigateMain("车辆", 0);
        String[] homeColor = {null};
        onMain(() -> {
            VehiclePreview home = (VehiclePreview) field(MainActivity.class, "vehiclePreview").get(activity);
            if (home == null) throw new AssertionError("home preview required after applying a visual paint color");
            homeColor[0] = (String) field(VehiclePreview.class, "paint").get(home);
        });
        check(applied.equalsIgnoreCase(display.getString("vehiclePaint", "")) && applied.equalsIgnoreCase(homeColor[0]),
                "returning home retains the applied color in saved settings and the real native preview");
        navigateMain("设置", 2);
        onMain(() -> {
            View appearance = findTextAction(activity.getWindow().getDecorView(), "背景与车模");
            if (appearance == null) throw new AssertionError("appearance entry required after checking the applied home color");
            appearance.performClick();
        });
        settle();
        check(applied.equalsIgnoreCase(appearancePreviewPaint()), "reopening appearance retains the applied visual color");
    }

    private ColorPickerView openVisualPalette() throws Exception {
        scroll(false);
        onMain(() -> {
            View custom = findTextAction(activity.getWindow().getDecorView(), "自定义颜色");
            if (custom == null) throw new AssertionError("visual custom-color entry missing");
            custom.performClick();
        });
        settle();
        ColorPickerView[] picker = {null};
        onMain(() -> {
            AlertDialog dialog = (AlertDialog) field(MainActivity.class, "paintDialog").get(activity);
            if (dialog == null || !dialog.isShowing() || dialog.getWindow() == null)
                throw new AssertionError("visual palette requires Main's current showing paint dialog");
            picker[0] = findColorPicker(dialog.getWindow().getDecorView());
            if (picker[0] == null || !picker[0].isShown() || picker[0].getWidth() <= 0 || picker[0].getHeight() <= 0)
                throw new AssertionError("visual palette requires a visible, laid-out native picker");
            RectF colors = picker[0].getColorAreaBounds(), hue = picker[0].getHueAreaBounds();
            check(colors.width() > 0 && colors.height() > 0 && hue.width() > 0 && hue.height() > 0
                            && colors.left >= 0 && hue.left >= 0 && colors.right <= picker[0].getWidth()
                            && hue.right <= picker[0].getWidth() && colors.bottom <= picker[0].getHeight()
                            && hue.bottom <= picker[0].getHeight(),
                    "color field and hue touch region are inside the actual native picker");
        });
        return picker[0];
    }

    private void clickPaintDialogButton(int which) throws Exception {
        final AlertDialog[] target = {null};
        onMain(() -> {
            target[0] = (AlertDialog) field(MainActivity.class, "paintDialog").get(activity);
            if (target[0] == null || !target[0].isShowing() || target[0].getWindow() == null)
                throw new AssertionError("current Main.paintDialog must be showing before a palette action");
            View button = target[0].getButton(which);
            String expected = which == AlertDialog.BUTTON_NEGATIVE ? "取消" : "应用";
            if (!(button instanceof TextView) || !expected.contentEquals(((TextView) button).getText())
                    || !button.isEnabled() || !button.performClick())
                throw new AssertionError("actual paint dialog action missing or not clicked: " + expected);
        });
        long deadline = SystemClock.uptimeMillis() + 2500;
        final boolean[] dismissed = {false};
        do {
            settle();
            onMain(() -> dismissed[0] = !target[0].isShowing() && field(MainActivity.class, "paintDialog").get(activity) == null);
        } while (!dismissed[0] && SystemClock.uptimeMillis() < deadline);
        if (!dismissed[0]) throw new AssertionError("actual paint dialog did not dismiss and clear Main.paintDialog; "
                + paintDialogDiagnostic(Collections.emptyMap(), "not specified"));
    }

    private String paintDialogDiagnostic(Map<String, ?> before, String expected) throws Exception {
        final String[] actual = {"unread"};
        onMain(() -> {
            AlertDialog dialog = (AlertDialog) field(MainActivity.class, "paintDialog").get(activity);
            actual[0] = "field=" + (dialog == null ? "null" : "present/showing=" + dialog.isShowing())
                    + ",draft=" + field(MainActivity.class, "paintDraft").get(activity);
        });
        return "prefsBefore=" + before + "; prefsAfter=" + instrumentation.getTargetContext()
                .getSharedPreferences("display", Context.MODE_PRIVATE).getAll() + "; expectedRGB=" + expected
                + "; previewRGB=" + appearancePreviewPaint() + "; actualDialog={" + actual[0] + "}";
    }

    private void checkDarkVisualColorPalette(Context context) throws Exception {
        android.content.SharedPreferences display = context.getSharedPreferences("display", Context.MODE_PRIVATE);
        Map<String, ?> before = new HashMap<>(display.getAll());
        final boolean hadAppearance = display.contains("appearance");
        final int originalAppearance = display.getInt("appearance", 0);
        final boolean originalNight = field(MainActivity.class, "night").getBoolean(activity);
        final String originalPaint = display.getString("vehiclePaint", "#7B8784");
        try {
            onMain(() -> {
                display.edit().putInt("appearance", 2).commit();
                Method theme = MainActivity.class.getDeclaredMethod("setThemeColors");
                theme.setAccessible(true); theme.invoke(activity);
                render();
            });
            settle();
            final ColorPickerView picker = openVisualPalette();
            onMain(() -> {
                AlertDialog dialog = (AlertDialog) field(MainActivity.class, "paintDialog").get(activity);
                if (dialog == null || !dialog.isShowing() || dialog.getWindow() == null)
                    throw new AssertionError("dark palette requires the actual visible paint dialog");
                android.util.TypedValue background = new android.util.TypedValue();
                if (!dialog.getContext().getTheme().resolveAttribute(android.R.attr.colorBackground, background, true))
                    throw new AssertionError("dark palette dialog theme must resolve its background color");
                int backgroundColor = background.resourceId == 0 ? background.data
                        : dialog.getContext().getResources().getColor(background.resourceId, dialog.getContext().getTheme());
                int labelColor = field(ColorPickerView.class, "labelColor").getInt(picker);
                double backgroundLight = colorLuminance(backgroundColor), labelLight = colorLuminance(labelColor);
                check(field(MainActivity.class, "night").getBoolean(activity) && backgroundLight < .20,
                        "night palette uses a genuinely dark dialog theme background");
                check(labelLight > .60 && (labelLight + .05) / (backgroundLight + .05) >= 4.5,
                        "night palette canvas labels remain light with readable contrast against the dialog background");
                check(!containsTextEditor(dialog.getWindow().getDecorView()),
                        "night palette contains no keyboard text input");
                check(picker.getColor() == Color.parseColor(originalPaint),
                        "night palette preserves the exact saved RGB when opened");
                RectF hue = picker.getHueAreaBounds();
                long time = SystemClock.uptimeMillis();
                dispatchPaletteTouch(picker, time, time, MotionEvent.ACTION_DOWN,
                        hue.left + hue.width() * .19f, hue.centerY());
                dispatchPaletteTouch(picker, time, time + 16, MotionEvent.ACTION_UP,
                        hue.left + hue.width() * .19f, hue.centerY());
            });
            check(!originalPaint.equalsIgnoreCase(appearancePreviewPaint())
                            && originalPaint.equals(display.getString("vehiclePaint", "")),
                    "night palette touch previews another color without persisting it");
            clickPaintDialogButton(AlertDialog.BUTTON_NEGATIVE);
            check(originalPaint.equalsIgnoreCase(appearancePreviewPaint())
                            && originalPaint.equals(display.getString("vehiclePaint", "")),
                    "cancelling the night palette restores the original RGB; " + paintDialogDiagnostic(before, originalPaint));
        } finally {
            onMain(() -> {
                AlertDialog dialog = (AlertDialog) field(MainActivity.class, "paintDialog").get(activity);
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
                android.content.SharedPreferences.Editor restore = display.edit();
                if (hadAppearance) restore.putInt("appearance", originalAppearance); else restore.remove("appearance");
                restore.commit();
                Method theme = MainActivity.class.getDeclaredMethod("setThemeColors");
                theme.setAccessible(true); theme.invoke(activity);
                render();
            });
            settle();
        }
        check(before.equals(display.getAll())
                        && field(MainActivity.class, "night").getBoolean(activity) == originalNight
                        && originalPaint.equalsIgnoreCase(appearancePreviewPaint()),
                "night palette check restores the original theme, exact RGB and all display preferences");
    }

    private static double colorLuminance(int color) {
        double[] channels = {Color.red(color) / 255.0, Color.green(color) / 255.0, Color.blue(color) / 255.0};
        for (int index = 0; index < channels.length; index++)
            channels[index] = channels[index] <= .04045 ? channels[index] / 12.92
                    : Math.pow((channels[index] + .055) / 1.055, 2.4);
        return channels[0] * .2126 + channels[1] * .7152 + channels[2] * .0722;
    }

    private String gesturePalette(ColorPickerView picker, float hueFraction, float saturation, float darkness) throws Exception {
        int[] chosen = {0};
        onMain(() -> {
            RectF hue = picker.getHueAreaBounds(), colors = picker.getColorAreaBounds();
            int initial = picker.getColor();
            long time = SystemClock.uptimeMillis();
            float hx = hue.left + hue.width() * hueFraction, hy = hue.centerY();
            check(dispatchPaletteTouch(picker, time, time, MotionEvent.ACTION_DOWN, hx, hy), "hue strip accepts a real native touch");
            dispatchPaletteTouch(picker, time, time + 16, MotionEvent.ACTION_UP, hx, hy);
            check(picker.getColor() != initial, "hue tap changes the selected visual color");
            float sx = colors.left + colors.width() * .22f, sy = colors.top + colors.height() * .15f;
            time += 32;
            check(dispatchPaletteTouch(picker, time, time, MotionEvent.ACTION_DOWN, sx, sy), "color field accepts a real native drag");
            int started = picker.getColor();
            float ex = colors.left + colors.width() * saturation, ey = colors.top + colors.height() * darkness;
            dispatchPaletteTouch(picker, time, time + 16, MotionEvent.ACTION_MOVE, ex, ey);
            check(picker.getColor() != started, "dragging the native color field changes the live preview selection");
            dispatchPaletteTouch(picker, time, time + 32, MotionEvent.ACTION_UP, ex, ey);
            chosen[0] = picker.getColor();
        });
        return String.format(Locale.ROOT, "#%06X", chosen[0] & 0x00ffffff);
    }

    private static boolean dispatchPaletteTouch(ColorPickerView picker, long down, long eventTime, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, eventTime, action, x, y, 0);
        try { return picker.dispatchTouchEvent(event); }
        finally { event.recycle(); }
    }

    private String appearancePreviewPaint() throws Exception {
        String[] paint = {null};
        onMain(() -> {
            VehiclePreview preview = (VehiclePreview) field(MainActivity.class, "appearancePreview").get(activity);
            if (preview == null) throw new AssertionError("live appearance preview missing");
            paint[0] = (String) field(VehiclePreview.class, "paint").get(preview);
        });
        return paint[0];
    }

    private static ColorPickerView findColorPicker(View view) {
        if (view instanceof ColorPickerView) return (ColorPickerView) view;
        if (view instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) view).getChildCount(); index++) {
            ColorPickerView found = findColorPicker(((ViewGroup) view).getChildAt(index));
            if (found != null) return found;
        }
        return null;
    }

    private static boolean containsTextEditor(View view) {
        if (view instanceof EditText) return true;
        if (view instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) view).getChildCount(); index++)
            if (containsTextEditor(((ViewGroup) view).getChildAt(index))) return true;
        return false;
    }

    private void checkMainAirCard() throws Exception {
        onMain(() -> {
            ViewGroup air = panelForTitle("空调控制"), controls = panelForTitle("快捷控制");
            if (air.getParent() != controls.getParent() || air.getBottom() > controls.getTop())
                throw new AssertionError("independent air card must precede quick controls");
            List<String> labels = new ArrayList<>(); collect(controls, labels);
            if (!labels.containsAll(Arrays.asList("寻车", "锁车", "解锁")) || labels.contains("空调"))
                throw new AssertionError("quick controls must retain only find, lock and unlock tiles");
            List<String> airLabels = new ArrayList<>(); collect(air, airLabels);
            if (!airLabels.containsAll(Arrays.asList("车内", "车辆设定", "27℃", "19℃", "目标 24℃ · 选择")))
                throw new AssertionError("home air card must distinguish reported readings and saved target");
        });
        check(true, "dedicated air card precedes three-item quick controls and shows real report readings");
        chooseMainAirTarget(0);
        check(texts().contains("目标 16℃ · 选择") && texts().contains("开启并设为 16℃"), "home target picker includes the lower 16 degree boundary");
        chooseMainAirTarget(16);
        check(texts().contains("目标 32℃ · 选择") && texts().contains("开启并设为 32℃"), "home target picker includes the upper 32 degree boundary");
        onMain(() -> {
            List<String> labels = new ArrayList<>(); collect(panelForTitle("空调控制"), labels);
            if (!labels.contains("19℃") || !labels.contains("27℃"))
                throw new AssertionError("target selection must not overwrite reported cabin or vehicle-set temperature");
            JSONObject report = (JSONObject) field(MainActivity.class, "dashboardData").get(activity);
            if (report.getInt("airConditioningSetTemperature") != 19 || report.getInt("vehicleTemperature") != 27)
                throw new AssertionError("draft selection must leave original report data untouched");
        });
        check(true, "changing the home draft does not mutate either reported temperature");
    }

    private ViewGroup panelForTitle(String title) {
        View view = findText(activity.getWindow().getDecorView(), title);
        while (view != null) {
            if (view instanceof ViewGroup && view.getBackground() != null) return (ViewGroup) view;
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        throw new AssertionError("panel missing: " + title);
    }

    private void chooseMainAirTarget(int index) throws Exception {
        onMain(() -> {
            View chooser = (View) field(MainActivity.class, "dashboardAirTarget").get(activity);
            if (chooser == null) throw new AssertionError("home temperature selector missing");
            chooser.performClick();
            ListView list = null;
            for (View root : WindowInspector.getGlobalWindowViews()) {
                list = findList(root); if (list != null) break;
            }
            if (list == null || list.getAdapter().getCount() != 17) throw new AssertionError("home integer 16..32 picker expected");
            list.performItemClick(null, index, index);
        });
    }

    private TripStore.Trip syntheticTrip(int index, String start, String end, String source) throws Exception {
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        date.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        List<TripStore.Point> points = Arrays.asList(new TripStore.Point(31.2304, 121.4737, date.parse(start).getTime()),
                new TripStore.Point(31.2450 + index * .002, 121.5050 + index * .002, date.parse(end).getTime()));
        StringBuilder sha = new StringBuilder();
        for (int i = 0; i < 64; i++) sha.append((char) ('a' + index));
        Constructor<TripStore.Trip> constructor = TripStore.Trip.class.getDeclaredConstructor(String.class, String.class, String.class, List.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(source + "-" + sha, "离线示例行程 " + index, source, points, sha.toString());
    }

    private void navigateMain(String label, int expectedTab) throws Exception {
        onMain(() -> {
            View navigation = findDescription(activity.getWindow().getDecorView(), label);
            if (navigation == null) navigation = findTextAction(activity.getWindow().getDecorView(), label);
            if (navigation == null) {
                List<String> labels = new ArrayList<>(); collect(activity.getWindow().getDecorView(), labels);
                throw new AssertionError("main bottom navigation missing: " + label + "; visible labels=" + labels);
            }
            navigation.performClick();
        });
        settle();
        int[] tab = {-1};
        onMain(() -> tab[0] = field(MainActivity.class, "tab").getInt(activity));
        check(tab[0] == expectedTab, "main bottom navigation switches to " + label);
        checkBottomNavigation();
    }

    private void checkBottomNavigation() throws Exception {
        onMain(() -> {
            View first = findDescription(activity.getWindow().getDecorView(), "车辆");
            if (first == null || !(first.getParent() instanceof View) || !(((View) first.getParent()).getParent() instanceof View))
                throw new AssertionError("bottom navigation container required");
            View bar = (View) first.getParent(), viewport = (View) bar.getParent();
            int expectedHeight = Math.round(62 * activity.getResources().getDisplayMetrics().density);
            if (bar.getWidth() != viewport.getWidth() || bar.getHeight() != expectedHeight)
                throw new AssertionError("bottom bar must fill viewport width and remain 62dp high");
            int[] barPosition = new int[2], viewportPosition = new int[2];
            bar.getLocationOnScreen(barPosition); viewport.getLocationOnScreen(viewportPosition);
            if (barPosition[0] != viewportPosition[0]) throw new AssertionError("bottom bar must meet the viewport's left edge");
            for (String label : new String[]{"车辆", "记录", "设置"}) {
                View item = findDescription(activity.getWindow().getDecorView(), label);
                if (item == null || item.getHeight() <= 0 || !item.isShown()) throw new AssertionError("persistent bottom nav: " + label);
                int[] position = new int[2]; item.getLocationOnScreen(position);
                if (position[1] + item.getHeight() > activity.getWindow().getDecorView().getHeight() + 2)
                    throw new AssertionError("bottom navigation outside viewport");
            }
        });
        check(true, "all three destinations stay visible in a full-width, 62dp bottom bar");
    }

    private void checkMainShortcutIntent(View[] actions) throws Exception {
        onMain(() -> field(MainActivity.class, "waitingForLogin").setBoolean(activity, true));
        final List<Intent> started = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (intent.getComponent() != null && CloudVehicleActivity.class.getName().equals(intent.getComponent().getClassName())) {
                    started.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            // Saved views retain their real click listeners after a tab
            // changes. One main-thread batch checks their wiring without
            // depending on a new UI after instrumentation's lifecycle work.
            onMain(() -> { for (View action : actions) action.performClick(); });
            check(started.size() == 5, "all five entry listeners open only the intercepted cloud destination");
            Method scopeMethod = CloudVehicleActivity.class.getDeclaredMethod("airPreferenceScope", JSONObject.class);
            scopeMethod.setAccessible(true);
            String scope = (String) scopeMethod.invoke(null, CloudVehicleClient.getInstance(instrumentation.getTargetContext()).sessionInfo());
            Intent airOn = started.get(0), airOff = started.get(1);
            check(airOn.getIntExtra(CloudVehicleActivity.EXTRA_SECTION, -1) == 3
                    && "AirOn".equals(airOn.getStringExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND))
                    && airOn.getIntExtra(CloudVehicleActivity.EXTRA_AIR_TARGET_TEMPERATURE, -1) == 32
                    && scope.equals(airOn.getStringExtra(CloudVehicleActivity.EXTRA_AIR_DRAFT_SCOPE)),
                    "home air-on carries the saved target and matching account/car scope to confirmation");
            check(airOff.getIntExtra(CloudVehicleActivity.EXTRA_SECTION, -1) == 3
                    && "AirOff".equals(airOff.getStringExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND))
                    && !airOff.hasExtra(CloudVehicleActivity.EXTRA_AIR_TARGET_TEMPERATURE)
                    && scope.equals(airOff.getStringExtra(CloudVehicleActivity.EXTRA_AIR_DRAFT_SCOPE)),
                    "home air-off carries scope but never a target temperature");
            String[] commands = {"LockDoor", "CloseAndLock"};
            for (int i = 0; i < commands.length; i++) {
                String command = commands[i];
                check(started.get(i + 2).getIntExtra(CloudVehicleActivity.EXTRA_SECTION, -1) == 2
                        && command.equals(started.get(i + 2).getStringExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND)),
                        command + " home shortcut opens only the control confirmation destination");
            }
            check(started.get(4).getIntExtra(CloudVehicleActivity.EXTRA_SECTION, -1) == 4
                    && !started.get(4).hasExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND),
                    "main camera history entry opens image history without submitting a capture command");
        } finally { instrumentation.removeMonitor(monitor); }
    }

    private void navigate(String label, int expectedSection) throws Exception {
        onMain(() -> {
            View navigation = findClickableText(activity.getWindow().getDecorView(), label);
            if (navigation == null) throw new AssertionError("navigation missing: " + label);
            navigation.performClick();
        });
        instrumentation.waitForIdleSync();
        int[] section = {-1};
        onMain(() -> section[0] = field(CloudVehicleActivity.class, "section").getInt(activity));
        check(section[0] == expectedSection, "navigation switches to " + label);
    }

    private void scroll(boolean bottom) throws Exception {
        settle();
        onMain(() -> {
            ScrollView scroll = findScroll(activity.getWindow().getDecorView());
            if (scroll == null || scroll.getChildCount() == 0) throw new AssertionError("screen body ScrollView required");
            scroll.scrollTo(0, bottom ? scroll.getChildAt(0).getHeight() : 0);
        });
        settle();
    }

    /** Captures only the isolated Activity's own current View tree, never the OS display. */
    private void capture(String name) throws Exception {
        settle();
        Bitmap[] rendered = {null};
        onMain(() -> {
            View root = activity.getWindow().getDecorView().getRootView();
            if (root.getWidth() <= 0 || root.getHeight() <= 0) throw new AssertionError("capture requires laid-out view");
            Bitmap bitmap = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            root.draw(canvas);
            rendered[0] = bitmap;
        });
        File output = new File(captureDirectory, name + ".png");
        try (FileOutputStream stream = new FileOutputStream(output)) {
            if (!rendered[0].compress(Bitmap.CompressFormat.PNG, 100, stream)) throw new IOException("PNG encode failed");
        } finally { rendered[0].recycle(); }
        captured++;
    }

    private void settle() {
        instrumentation.waitForIdleSync();
        SystemClock.sleep(80); // Let the next layout/draw frame run; never blocks the UI thread.
        instrumentation.waitForIdleSync();
    }

    private void choose(int index) throws Exception {
        onMain(() -> {
            Method chooser = CloudVehicleActivity.class.getDeclaredMethod("chooseAirTarget");
            chooser.setAccessible(true); chooser.invoke(activity);
            ListView list = null;
            for (View root : WindowInspector.getGlobalWindowViews()) {
                list = findList(root); if (list != null) break;
            }
            if (list == null || list.getAdapter().getCount() != 17) throw new AssertionError("integer 16..32 picker expected");
            list.performItemClick(null, index, index);
        });
    }
    private void checkAutoWakeSettings(Context context) throws Exception {
        onMain(() -> {
            android.content.SharedPreferences display = context.getSharedPreferences("display", Context.MODE_PRIVATE);
            boolean hadAddress = display.contains("autoAddress"), originalAddress = display.getBoolean("autoAddress", true);
            try {
                display.edit().putBoolean("autoAddress", false).commit();
                Method enabled = MainActivity.class.getDeclaredMethod("lookUpAddresses"); enabled.setAccessible(true);
                check(Boolean.TRUE.equals(enabled.invoke(activity)), "legacy autoAddress=false no longer disables automatic lookup");
                check(findText(activity.getWindow().getDecorView(), "自动查询行程地址") == null
                                && !field(MainActivity.class, "addressesAvailable").getBoolean(activity),
                        "address switch is absent and synthetic fixture cannot invoke the system Geocoder");
            } finally {
                android.content.SharedPreferences.Editor restore = display.edit();
                if (hadAddress) restore.putBoolean("autoAddress", originalAddress); else restore.remove("autoAddress");
                restore.commit();
            }
            check(findText(activity.getWindow().getDecorView(), "前台自动同步车机行程") instanceof Switch,
                    "automatic car-trip synchronization remains an independent visible switch");
            View entry = findText(activity.getWindow().getDecorView(), "前台自动唤醒并刷新车况");
            check(entry instanceof Switch, "automatic vehicle wake has a visible settings switch");
            Switch wake = (Switch) entry;
            check(!wake.isChecked() && !context.getSharedPreferences("display", Context.MODE_PRIVATE)
                    .getBoolean("autoVehicleWake", false), "automatic wake defaults off");
            long attempt = field(MainActivity.class, "dashboardAttempt").getLong(activity);
            wake.performClick();
            check(wake.isChecked() && context.getSharedPreferences("display", Context.MODE_PRIVATE)
                    .getBoolean("autoVehicleWake", false), "enabling automatic wake is saved");
            check(field(MainActivity.class, "dashboardAttempt").getLong(activity) == attempt,
                    "enabling while in settings does not wake the physical vehicle");
            wake.performClick();
            check(!wake.isChecked() && !context.getSharedPreferences("display", Context.MODE_PRIVATE)
                    .getBoolean("autoVehicleWake", true), "automatic wake can be switched back off");
        });
    }

    private void checkRemovedGpxImport(Context context) throws Exception {
        onMain(() -> {
            View menu = findDescription(activity.getWindow().getDecorView(), "记录操作");
            if (menu == null) throw new AssertionError("record menu is required for import-removal verification");
            menu.performClick();
        });
        settle();
        check(windowTexts().stream().noneMatch(value -> value.startsWith("导入 GPX")),
                "record menu no longer offers manual GPX import");
        onMain(() -> clickWindowText("查看全部本机记录"));
        settle();
        check(texts().stream().noneMatch(value -> value.contains("导入 GPX")),
                "record collection contains no obsolete manual-import hint or entry");
        onMain(() -> activity.onBackPressed());
        settle();
        boolean hasImportField = false, hasImportMethod = false;
        for (Field value : MainActivity.class.getDeclaredFields()) hasImportField |= "IMPORT_GPX".equals(value.getName());
        for (Method value : MainActivity.class.getDeclaredMethods()) hasImportMethod |= "chooseImport".equals(value.getName());
        check(!hasImportField && !hasImportMethod, "manual import request code and launcher are removed");
        check(TripStore.class.getMethod("importGpx", byte[].class, String.class, String.class) != null
                        && TripStore.class.getMethod("exportGpx", String.class) != null
                        && MainActivity.class.getDeclaredMethod("chooseExport", TripStore.Trip.class) != null,
                "internal vehicle GPX parser and explicit GPX export remain available");
        TripStore storage = new TripStore(context);
        List<String> before = tripIds(storage.list());
        Object records = field(MainActivity.class, "trips").get(activity);
        File obsoleteSelection = File.createTempFile("removed-manual-import-", ".gpx", context.getCacheDir());
        try {
            String xml = "<?xml version=\"1.0\"?><gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><trkseg>"
                    + "<trkpt lat=\"31.2304\" lon=\"121.4737\"><time>2026-12-08T00:00:00Z</time></trkpt>"
                    + "<trkpt lat=\"31.2404\" lon=\"121.4837\"><time>2026-12-08T00:10:00Z</time></trkpt>"
                    + "</trkseg></trk></gpx>";
            try (FileOutputStream output = new FileOutputStream(obsoleteSelection)) {
                output.write(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            onMain(() -> {
                Method result = MainActivity.class.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
                result.setAccessible(true);
                result.invoke(activity, 21, Activity.RESULT_OK, new Intent().setData(android.net.Uri.fromFile(obsoleteSelection)));
            });
            CountDownLatch filesDrained = new CountDownLatch(1);
            ((ExecutorService) field(MainActivity.class, "files").get(activity)).execute(filesDrained::countDown);
            if (!filesDrained.await(5, TimeUnit.SECONDS)) throw new AssertionError("obsolete import callback file queue did not drain");
            instrumentation.waitForIdleSync();
            check(before.equals(tripIds(storage.list())) && field(MainActivity.class, "trips").get(activity) == records,
                    "a stale successful request-21 result cannot import a valid GPX or alter existing history");
        } finally { obsoleteSelection.delete(); }
    }

    private static List<String> tripIds(List<TripStore.Trip> trips) {
        List<String> ids = new ArrayList<>();
        for (TripStore.Trip trip : trips) ids.add(trip.id);
        Collections.sort(ids); return ids;
    }

    private void checkQueuedAutoWakeCancellation(Context context) throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), completed = new CountDownLatch(1);
        ExecutorService worker = (ExecutorService) field(MainActivity.class, "sessionWorker").get(activity);
        worker.execute(() -> {
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        if (!entered.await(2, TimeUnit.SECONDS)) throw new AssertionError("could not hold the isolated request queue");
        try {
            onMain(() -> {
                context.getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("autoVehicleWake", true).commit();
                field(MainActivity.class, "lastDashboardAttempt").setLong(activity, -300_000L);
                Method request = MainActivity.class.getDeclaredMethod("requestDashboard", boolean.class);
                request.setAccessible(true); request.invoke(activity, false);
                check(field(MainActivity.class, "dashboardLoading").getBoolean(activity), "automatic request can wait behind session work");
                context.getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("autoVehicleWake", false).commit();
            });
            worker.execute(completed::countDown);
        } finally { release.countDown(); }
        if (!completed.await(5, TimeUnit.SECONDS)) throw new AssertionError("isolated request did not leave the queue");
        instrumentation.waitForIdleSync();
        onMain(() -> {
            check(!field(MainActivity.class, "dashboardLoading").getBoolean(activity)
                    && "".equals(field(MainActivity.class, "dashboardMessage").get(activity)),
                    "turning off automatic wake while queued cancels before transport without a refresh error");
            check(!field(MainActivity.class, "dashboardRequested").getBoolean(activity), "cancelled automatic request releases the request state");
            field(MainActivity.class, "dashboardRequested").setBoolean(activity, true);
        });
    }

    private void render() throws Exception {
        Method method = activity.getClass().getDeclaredMethod("render");
        method.setAccessible(true); method.invoke(activity);
    }
    private interface Checked { void run() throws Exception; }
    private void onMain(Checked operation) throws Exception {
        Throwable[] failure = {null};
        instrumentation.runOnMainSync(() -> { try { operation.run(); } catch (Throwable error) { failure[0] = error; } });
        if (failure[0] instanceof Exception) throw (Exception) failure[0];
        if (failure[0] instanceof Error) throw (Error) failure[0];
    }
    private List<String> texts() throws Exception {
        List<String> result = new ArrayList<>();
        onMain(() -> collect(activity.getWindow().getDecorView(), result)); return result;
    }
    private List<String> windowTexts() throws Exception {
        List<String> result = new ArrayList<>();
        onMain(() -> { for (View root : WindowInspector.getGlobalWindowViews()) collect(root, result); }); return result;
    }
    private static void collect(View view, List<String> into) {
        if (view instanceof TextView) into.add(((TextView) view).getText().toString());
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) collect(((ViewGroup) view).getChildAt(i), into);
    }
    private static View findText(View view, String wanted) {
        if (view instanceof TextView && wanted.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            View found = findText(((ViewGroup) view).getChildAt(i), wanted); if (found != null) return found;
        }
        return null;
    }
    private static View findClickableText(View view, String wanted) {
        if (view instanceof TextView && wanted.contentEquals(((TextView) view).getText()) && view.isClickable()) return view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            View found = findClickableText(((ViewGroup) view).getChildAt(i), wanted); if (found != null) return found;
        }
        return null;
    }
    private static View findDescription(View view, String wanted) {
        if (view.isClickable() && wanted.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) return view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            View found = findDescription(((ViewGroup) view).getChildAt(i), wanted); if (found != null) return found;
        }
        return null;
    }
    private static View findTextAction(View view, String wanted) {
        if (view instanceof TextView && wanted.contentEquals(((TextView) view).getText())) {
            View target = view;
            while (target != null) {
                if (target.isClickable()) return target;
                target = target.getParent() instanceof View ? (View) target.getParent() : null;
            }
        }
        if (view instanceof ViewGroup) {
            // Bottom navigation is added last, after the scroller. Prefer it
            // over a same-label settings link embedded in the record content.
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View target = findTextAction(group.getChildAt(i), wanted); if (target != null) return target;
            }
        }
        return null;
    }
    private static ScrollView findScroll(View view) {
        if (view instanceof ScrollView) return (ScrollView) view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            ScrollView found = findScroll(((ViewGroup) view).getChildAt(i)); if (found != null) return found;
        }
        return null;
    }
    private static ListView findList(View view) {
        if (view instanceof ListView) return (ListView) view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            ListView found = findList(((ViewGroup) view).getChildAt(i)); if (found != null) return found;
        }
        return null;
    }
    private static void clickWindowText(String text) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            View match = findText(root, text); if (match != null) { match.performClick(); return; }
        }
        throw new AssertionError("dialog action missing");
    }
    private static Field field(Class<?> type, String name) throws Exception {
        Field value = type.getDeclaredField(name); value.setAccessible(true); return value;
    }
    private static JSONObject session(String phone, String car) throws Exception {
        return new JSONObject().put("phone", phone).put("carId", car).put("carName", "离线测试车辆")
                .put("token", "synthetic-offline-token").put("expiresAt", System.currentTimeMillis() + 3600000);
    }
    private void check(boolean condition, String message) {
        checks++; if (!condition) throw new AssertionError(message);
    }
}
