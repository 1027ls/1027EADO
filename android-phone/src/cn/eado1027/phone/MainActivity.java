package cn.eado1027.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.location.Address;
import android.location.Geocoder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.InputType;
import android.util.AtomicFile;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.text.ParsePosition;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int REQUEST_LOCATION = 11;
    private static final int REQUEST_NOTIFICATIONS = 12;
    private static final int EXPORT_GPX = 22;
    private static final int CHOOSE_BACKDROP = 23;
    private static final int SCAN_CAR_QR = 24;
    private static final int SESSION_LOGIN = 30;
    private static final int TAB_HOME = 0, TAB_TRIPS = 1, TAB_SETTINGS = 2;
    private static final int MODEL_APPEARANCE_VERSION = 1;
    private static final String MODEL_REFERENCE_PAINT = "#7B8784";
    private static final String[] PAINT_NAMES = {"安第斯灰", "珍珠白", "深海蓝", "曜石黑", "赤霞红"};
    private static final String[] PAINT_COLORS = {MODEL_REFERENCE_PAINT, "#EBEFF2", "#286FA5", "#222B35", "#A62C44"};
    private static final long AUTO_SYNC_INTERVAL = 60_000L;
    private static final long AUTO_VEHICLE_INTERVAL = 5 * 60_000L;
    private static final TimeZone CHINA = TimeZone.getTimeZone("Asia/Shanghai");
    private static final String[] BACKDROP_KEYS = {"default", "photo", "SnowRidge", "AmberDunes",
            "RainCity", "ForestMist", "OceanCliff", "MoonSalt", "AutumnRidge", "StudioGarage",
            "CityDawn", "SteppeSky", "DayStudio"};
    private static final String[] BACKDROP_NAMES = {"默认背景", "自定义照片", "雪岭蓝调", "戈壁晨光",
            "雨夜街灯", "松林薄雾", "海岸长风", "月下盐湖", "空山秋色", "静谧车库",
            "城市天际", "草原天光", "极简白昼"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService geocoding = Executors.newSingleThreadExecutor();
    private final ExecutorService sessionWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService cameraPreviewWorker = Executors.newSingleThreadExecutor();
    private final CameraPreviewRequest recentCameraRequests = new CameraPreviewRequest();
    private JSONObject recentCameraGroup;
    private String recentCameraScope = "", recentCameraError = "";
    private long recentCameraGeneration = -1;
    private boolean recentCameraRequested, recentCameraLoading;
    private final Map<String, Bitmap> recentCameraBitmaps = new HashMap<>();
    private final Map<String, ImageView> recentCameraViews = new HashMap<>();
    private final Map<String, String> addresses = new HashMap<>();
    private final Map<String, Long> lookupStarted = new HashMap<>();
    private List<TripStore.Trip> trips = Collections.emptyList();
    private final Set<String> selectedTrips = new LinkedHashSet<>();
    private HotspotSyncClient sync;
    private TripStore store;
    private SharedPreferences settings;
    private CloudVehicleClient account;
    private volatile boolean sessionReady;
    private boolean sessionChecking, waitingForLogin, backdropRequested;
    private long sessionAttempt;
    private String sessionMessage = "正在检查登录状态…";
    private Bitmap backdrop;
    private ImageView fullPageBackdrop;
    private SeekBar backdropTransparencySlider, cardTransparencySlider;
    private TextView backdropTransparencyValue, cardTransparencyValue;
    private int backdropTransparencyDraft = -1, cardTransparencyDraft = -1;
    private final List<PanelTint> panelTints = new ArrayList<>();
    private VehiclePreview vehiclePreview;
    private VehiclePreview appearancePreview;
    private TextView appearancePaintValue;
    private AlertDialog paintDialog;
    private String paintDraft;
    private final Map<String, Bitmap> appearanceThumbnails = new HashMap<>();
    private final Map<String, ImageView> appearanceThumbnailViews = new HashMap<>();
    private final Map<String, View> appearanceBackgroundTiles = new HashMap<>();
    private final Map<String, View> appearancePaintTiles = new HashMap<>();
    private final Map<String, View> appearanceViewTiles = new HashMap<>();
    private volatile boolean appearancePage;
    private boolean appearanceThumbnailsLoading;
    private long backdropAttempt;
    private boolean addressesAvailable;
    private volatile int tab;
    private int pageLimit = 50;
    private String filter = "";
    private volatile String openedTripId;
    private String exportingTripId;
    private String typedAddress = "";
    private String syncMessage = "";
    private String pendingPairCode;
    private boolean syncBusy;
    private volatile boolean syncPage;
    private volatile boolean visible;
    private volatile boolean closed;
    private boolean tripsLoaded;
    private volatile boolean allTrips;
    private volatile boolean mediaRecords;
    private boolean managingTrips;
    private boolean deletingTrips;
    private boolean waitingForNotificationPermission;
    private String lastRecorderStatus = "";
    private long lastAutoAttempt = -AUTO_SYNC_INTERVAL;
    private int background, surface, ink, muted, line, primary, soft, heroStart, heroEnd;
    private boolean night;
    private LinearLayout content;
    private ScrollView pageScroll;
    private TripMapView displayedTripMap;
    private TextView speedText, speedLabel, recordButton, syncStatus;
    private TextView dashboardPhoneSpeed;
    private TextView dashboardAirTarget, dashboardAirOn;
    private JSONObject dashboardData;
    private String dashboardScope = "", dashboardMessage = "";
    private boolean dashboardLoading, dashboardRequested;
    private volatile long dashboardAttempt;
    private long dashboardFetchedAt, lastDashboardAttempt = -AUTO_VEHICLE_INTERVAL;
    private boolean dashboardCached;
    private Boolean renderedDashboardStale;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateSpeed();
            if (visible) {
                maybeAutoSync();
                refreshDashboardFreshness();
                maybeAutoDashboard();
                main.postDelayed(this, 1000);
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        settings = getSharedPreferences("display", MODE_PRIVATE);
        migrateModelAppearance();
        account = CloudVehicleClient.getInstance(this);
        addressesAvailable = Geocoder.isPresent();
        sync = new HotspotSyncClient(this);
        if (state != null) {
            tab = state.getInt("tab", TAB_HOME);
            filter = state.getString("filter", "");
            openedTripId = state.getString("openedTrip");
            exportingTripId = state.getString("exportTrip");
            typedAddress = state.getString("address", "");
            syncPage = state.getBoolean("syncPage");
            mediaRecords = state.getBoolean("mediaRecords");
            managingTrips = state.getBoolean("managingTrips");
            allTrips = state.getBoolean("allTrips");
            appearancePage = state.getBoolean("appearancePage");
            List<String> selected = state.getStringArrayList("selectedTrips");
            if (selected != null) selectedTrips.addAll(selected);
            waitingForNotificationPermission = state.getBoolean("notificationPermission");
        } else if (sync.hasRememberedPairing()) {
            typedAddress = nonnull(sync.rememberedAddress());
        }
        acceptCarAddress(getIntent());
        setThemeColors();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        if (vehiclePreview != null && tab == TAB_HOME && !appearancePage && !syncPage && openedTripId == null) {
            vehiclePreview.setViewPreset(currentViewPreset());
            vehiclePreview.requestEntry();
        }
        checkSession();
    }

    private void resumeHome() {
        if (!visible || closed || !sessionReady) return;
        PhoneTrackService.setSpeedDisplayActive(true);
        refreshTrips();
        if (!backdropRequested) {
            backdropRequested = true;
            loadBackdrop(backdropChoice(), false);
        }
        restoreDashboardCache();
        if (tab == TAB_HOME) renderKeepingScroll();
        if (tab == TAB_HOME) requestDashboard(false);
        main.removeCallbacks(tick);
        main.post(tick);
    }

    private void checkSession() {
        if (closed || !visible || sessionChecking || waitingForLogin) return;
        sessionReady = false;
        sessionChecking = true;
        sessionMessage = "正在检查登录状态…";
        long attempt = ++sessionAttempt;
        long identity = account.sessionGeneration();
        render();
        sessionWorker.execute(() -> {
            try {
                CloudVehicleClient.SessionState result = account.validateSession();
                long checkedIdentity = identity + (result == CloudVehicleClient.SessionState.EXPIRED ? 1 : 0);
                main.post(() -> {
                    if (closed || !visible || attempt != sessionAttempt) return;
                    sessionChecking = false;
                    if (account.sessionGeneration() != checkedIdentity) { checkSession(); return; }
                    if (result == CloudVehicleClient.SessionState.VALID) {
                        sessionReady = true;
                        render();
                        resumeHome();
                    } else {
                        waitingForLogin = true;
                        sessionMessage = "请先登录1027EADO";
                        render();
                        startActivityForResult(new Intent(this, CloudVehicleActivity.class)
                                .putExtra(CloudVehicleActivity.EXTRA_LOGIN_ONLY, true), SESSION_LOGIN);
                    }
                });
            } catch (IOException error) {
                main.post(() -> {
                    if (closed || !visible || attempt != sessionAttempt) return;
                    sessionChecking = false;
                    if (account.sessionGeneration() != identity) { checkSession(); return; }
                    sessionMessage = "暂时无法校验登录状态，请检查网络后重试。";
                    render();
                });
            }
        });
    }

    private void showSessionGate() {
        LinearLayout root = column();
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(32), dp(24), dp(32), dp(24));
        root.setBackgroundColor(background);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_eado);
        root.addView(icon, new LinearLayout.LayoutParams(dp(72), dp(72)));
        TextView title = text("1027EADO", 27, ink, true);
        title.setGravity(Gravity.CENTER);
        add(root, title, 18);
        TextView status = text(sessionMessage, 15, muted, false);
        status.setGravity(Gravity.CENTER);
        add(root, status, 14);
        if (sessionChecking || waitingForLogin) {
            LinearLayout.LayoutParams indicator = new LinearLayout.LayoutParams(dp(30), dp(30));
            indicator.topMargin = dp(22);
            root.addView(new ProgressBar(this), indicator);
        } else add(root, action("重试", this::checkSession, true), 24);
        pageScroll = null;
        content = null;
        setContentView(root);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!syncBusy && pendingPairCode == null && acceptCarAddress(intent)) render();
    }

    private boolean acceptCarAddress(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return false;
        String address = carQrAddress(intent.getDataString());
        if (address == null) return false;
        typedAddress = address;
        syncMessage = "已读取车机地址，请确认后连接。";
        syncPage = true;
        appearancePage = false;
        openedTripId = null;
        intent.setData(null);
        return true;
    }

    private static String carQrAddress(String value) {
        String scheme = "eado-track://";
        if (value == null || value.length() > 34 || !value.startsWith(scheme)) return null;
        String address = value.substring(scheme.length());
        if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}:[0-9]{1,5}")) return null;
        String[] parts = address.split("[.:]");
        int[] numbers = new int[5];
        for (int i = 0; i < numbers.length; i++) numbers[i] = Integer.parseInt(parts[i]);
        for (int i = 0; i < 4; i++) if (numbers[i] > 255) return null;
        boolean local = numbers[0] == 10 || numbers[0] == 172 && numbers[1] >= 16 && numbers[1] <= 31
                || numbers[0] == 192 && numbers[1] == 168;
        if (!local || numbers[4] < 1 || numbers[4] > 65535) return null;
        return numbers[0] + "." + numbers[1] + "." + numbers[2] + "." + numbers[3] + ":" + numbers[4];
    }

    @Override protected void onPause() {
        visible = false;
        persistAppearanceTransparency();
        if (paintDialog != null) paintDialog.dismiss();
        pauseRecentCameraPreview();
        sessionReady = false;
        sessionChecking = false;
        sessionAttempt++;
        dashboardAttempt++;
        if (dashboardLoading) dashboardRequested = dashboardData != null;
        dashboardLoading = false;
        PhoneTrackService.setSpeedDisplayActive(false);
        main.removeCallbacks(tick);
        releaseAppearancePreview();
        super.onPause();
    }

    @Override protected void onDestroy() {
        closed = true;
        if (paintDialog != null) paintDialog.dismiss();
        recentCameraRequests.cancel();
        cameraPreviewWorker.shutdownNow();
        releaseRecentCameraBitmaps();
        sync.close();
        if (vehiclePreview != null) vehiclePreview.release();
        releaseAppearancePreview();
        files.shutdown();
        geocoding.shutdownNow();
        sessionWorker.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("tab", tab);
        state.putString("filter", filter);
        state.putString("openedTrip", openedTripId);
        state.putString("exportTrip", exportingTripId);
        state.putString("address", typedAddress);
        state.putBoolean("syncPage", syncPage);
        state.putBoolean("mediaRecords", mediaRecords);
        state.putBoolean("managingTrips", managingTrips);
        state.putBoolean("allTrips", allTrips);
        state.putBoolean("appearancePage", appearancePage);
        state.putStringArrayList("selectedTrips", new ArrayList<>(selectedTrips));
        state.putBoolean("notificationPermission", waitingForNotificationPermission);
        super.onSaveInstanceState(state);
    }

    @Override public void onBackPressed() {
        if (!sessionReady) {
            finish();
        } else if (appearancePage) {
            appearancePage = false;
            tab = TAB_SETTINGS;
            render();
        } else if (openedTripId != null || syncPage) {
            openedTripId = null;
            syncPage = false;
            render();
        } else if (tab == TAB_TRIPS && managingTrips) {
            finishManagingTrips();
            render();
        } else if (allTrips) {
            allTrips = false;
            filter = "";
            finishManagingTrips();
            render();
        } else if (tab != TAB_HOME) {
            switchTab(TAB_HOME);
        } else {
            super.onBackPressed();
        }
    }

    private void setThemeColors() {
        int choice = settings.getInt("appearance", 0);
        night = choice == 2 || choice == 0 && (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        background = Color.parseColor(night ? "#101923" : "#F0F5FA");
        surface = Color.parseColor(night ? "#182633" : "#FFFFFF");
        ink = Color.parseColor(night ? "#F3F7FB" : "#152D41");
        muted = Color.parseColor(night ? "#AEC2CF" : "#506779");
        line = Color.parseColor(night ? "#304350" : "#DCE7EB");
        primary = Color.parseColor(night ? "#8FB5FF" : "#2454D6");
        soft = Color.parseColor(night ? "#243C57" : "#E7F0FE");
        heroStart = Color.parseColor("#102D44");
        heroEnd = Color.parseColor(night ? "#17395B" : "#105483");
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(background);
        getWindow().getDecorView().setSystemUiVisibility(night ? 0 :
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private void render() {
        if (closed) return;
        ensureRecentCameraScope();
        recentCameraViews.clear();
        speedText = speedLabel = recordButton = syncStatus = dashboardPhoneSpeed = null;
        dashboardAirTarget = dashboardAirOn = null;
        displayedTripMap = null;
        fullPageBackdrop = null;
        backdropTransparencySlider = cardTransparencySlider = null;
        backdropTransparencyValue = cardTransparencyValue = null;
        panelTints.clear();
        appearancePaintValue = null;
        appearanceThumbnailViews.clear();
        appearanceBackgroundTiles.clear();
        appearancePaintTiles.clear();
        appearanceViewTiles.clear();
        if (!appearancePage || !sessionReady) releaseAppearancePreview();
        if (appearancePage && vehiclePreview != null) {
            vehiclePreview.release();
            vehiclePreview = null;
        }
        if (!sessionReady) { showSessionGate(); return; }
        FrameLayout page = new FrameLayout(this);
        page.setBackgroundColor(background);
        fullPageBackdrop = new ImageView(this);
        fullPageBackdrop.setContentDescription("全页背景");
        fullPageBackdrop.setScaleType(ImageView.ScaleType.MATRIX);
        fullPageBackdrop.setCropToPadding(true);
        fullPageBackdrop.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                positionPageBackdrop((ImageView) view));
        page.addView(fullPageBackdrop, new FrameLayout.LayoutParams(-1, -1));
        // Keep the photo behind the car. Fade into a reading surface under the controls.
        boolean home = tab == TAB_HOME && !appearancePage && !syncPage && !allTrips && openedTripId == null;
        View tint = new View(this);
        int clear = background & 0x00ffffff;
        int wash = clear | (night ? 0xaa000000 : 0x80000000);
        tint.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                home ? new int[]{background,clear,clear,wash,background,background,background,background}
                     : new int[]{background,wash,wash}));
        page.addView(tint,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout root = column();
        page.addView(root, new FrameLayout.LayoutParams(-1, -1));
        updateFullPageBackdrop();
        boolean subpage = openedTripId != null || syncPage || allTrips || appearancePage;
        LinearLayout head = row();
        head.setPadding(dp(18), dp(7), dp(18), dp(5));
        head.setMinimumHeight(dp(54));
        if (subpage) head.addView(iconButton(R.drawable.ui_back, "返回", this::onBackPressed), wrapWidth(8));
        else {
            ImageView brand = image(tab == TAB_HOME ? R.drawable.ic_eado
                    : tab == TAB_TRIPS ? R.drawable.ui_history : R.drawable.ui_settings,
                    tab == TAB_HOME ? null : primary);
            brand.setPadding(dp(tab == TAB_HOME ? 0 : 5), dp(tab == TAB_HOME ? 0 : 5),
                    dp(tab == TAB_HOME ? 0 : 5), dp(tab == TAB_HOME ? 0 : 5));
            brand.setBackground(rounded(tab == TAB_HOME ? 0xff09121f : soft, null, 9));
            brand.setClipToOutline(true);
            LinearLayout.LayoutParams brandSize = new LinearLayout.LayoutParams(dp(28), dp(28));
            brandSize.rightMargin = dp(9);
            head.addView(brand, brandSize);
        }
        LinearLayout heading = column();
        if (home) {
            TextView brandLabel = text("1027EADO",10,primary,true);
            brandLabel.setLetterSpacing(.14f);
            heading.addView(brandLabel);
        }
        String title = appearancePage ? "背景与车模" : openedTripId != null ? "行程详情" : syncPage ? "热点同步" : allTrips ? "行程记录"
                : tab == TAB_TRIPS ? "车辆记录" : tab == TAB_SETTINGS ? "设置" : "我的爱车";
        TextView headingTitle = text(title,21,ink,true);
        headingTitle.setSingleLine(true);
        headingTitle.setAutoSizeTextTypeUniformWithConfiguration(15,21,1,TypedValue.COMPLEX_UNIT_SP);
        heading.addView(headingTitle);
        head.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (appearancePage) head.addView(textLink("恢复默认", this::confirmRestoreAppearance));
        else if (!subpage && tab == TAB_HOME) {
            head.addView(iconButton(R.drawable.ui_refresh, "刷新车况", () -> requestDashboard(true)), wrapWidth(5));
            head.addView(iconButton(R.drawable.ui_more, "更多", this::showMainMenu));
        } else if (!subpage && tab == TAB_TRIPS) {
            head.addView(iconButton(R.drawable.ui_more, "记录操作", this::showRecordMenu));
        } else if (allTrips && managingTrips) head.addView(textLink("完成", () -> {
            finishManagingTrips(); render();
        }));
        else if (allTrips) head.addView(textLink("管理", () -> { managingTrips = true; render(); }));
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout viewport = new FrameLayout(this);
        ScrollView scroller = new ScrollView(this);
        pageScroll = scroller;
        scroller.setFillViewport(true);
        scroller.setClipToPadding(false);
        content = column();
        content.setPadding(dp(18), dp(4), dp(18), dp(22));
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroller.addView(content, new ScrollView.LayoutParams(-1, -2));
        viewport.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
        root.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
        if (appearancePage) showAppearancePage();
        else if (openedTripId != null) showTrip();
        else if (syncPage) showSync();
        else if (tab == TAB_HOME) showHome();
        else if (tab == TAB_TRIPS) showTrips();
        else showSettings();
        if (!subpage) {
            LinearLayout.LayoutParams nav = new LinearLayout.LayoutParams(-1,dp(64));
            nav.setMargins(dp(14),dp(5),dp(14),dp(7));
            root.addView(bottomBar(),nav);
        }
        updateSpeed();
    }

    private void positionPageBackdrop(ImageView photo) {
        android.graphics.drawable.Drawable image = photo.getDrawable();
        int width = photo.getWidth(), height = photo.getHeight();
        if (image == null || width <= 0 || height <= 0) return;
        int imageWidth = image.getIntrinsicWidth(), imageHeight = image.getIntrinsicHeight();
        if (imageWidth <= 0 || imageHeight <= 0) return;
        // The bundled landscapes keep their road below the skyline. Bring that
        // road behind the tyre contacts while leaving personal photos less cropped.
        float overscan = "photo".equals(backdropChoice()) ? 1.34f : 1.70f;
        float scale = Math.max((float) width / imageWidth, height * overscan / imageHeight);
        float scaledWidth = imageWidth * scale, scaledHeight = imageHeight * scale;
        float x = (width - scaledWidth) * .5f;
        float minY = Math.min(0f, height - scaledHeight);
        float y = Math.max(minY, Math.min(0f, (height - scaledHeight) * .5f - height * (overscan - 1f) * .5f));
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(x, y);
        photo.setImageMatrix(matrix);
    }

    private void updateFullPageBackdrop() {
        if (fullPageBackdrop == null) return;
        fullPageBackdrop.setImageBitmap(backdrop);
        positionPageBackdrop(fullPageBackdrop);
        fullPageBackdrop.setImageAlpha(Math.round(255f * (100 - currentBackdropTransparency()) / 100f));
        if (vehiclePreview != null) vehiclePreview.setBackdropVisible(backdrop != null);
    }

    private int currentBackdropTransparency() {
        return clampTransparency(backdropTransparencyDraft >= 0 ? backdropTransparencyDraft
                : settings.getInt("backdropTransparency", 0));
    }

    private int currentCardTransparency() {
        return clampTransparency(cardTransparencyDraft >= 0 ? cardTransparencyDraft
                : settings.getInt("cardTransparency", 12));
    }

    private static int clampTransparency(int value) { return Math.max(0, Math.min(100, value)); }

    private static int transparentColor(int color, int percent) {
        return Color.argb(Math.round(Color.alpha(color) * (100 - clampTransparency(percent)) / 100f),
                Color.red(color), Color.green(color), Color.blue(color));
    }

    private void applyAppearanceTransparency() {
        if (fullPageBackdrop != null)
            fullPageBackdrop.setImageAlpha(Math.round(255f * (100 - currentBackdropTransparency()) / 100f));
        int percent = currentCardTransparency();
        for (PanelTint panel : panelTints) panel.apply(percent);
        if (backdropTransparencyValue != null) backdropTransparencyValue.setText(currentBackdropTransparency() + "%");
        if (cardTransparencyValue != null) cardTransparencyValue.setText(percent + "%");
    }

    private void persistAppearanceTransparency() {
        if (backdropTransparencyDraft < 0 && cardTransparencyDraft < 0) return;
        settings.edit().putInt("backdropTransparency", currentBackdropTransparency())
                .putInt("cardTransparency", currentCardTransparency()).apply();
        backdropTransparencyDraft = cardTransparencyDraft = -1;
    }

    private View transparencyControl(String label, boolean forBackdrop) {
        LinearLayout control = column();
        LinearLayout heading = row();
        heading.addView(text(label, 14, ink, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = text((forBackdrop ? currentBackdropTransparency() : currentCardTransparency()) + "%", 12, muted, false);
        heading.addView(value);
        control.addView(heading);
        SeekBar slider = new SeekBar(this);
        slider.setMax(100);
        slider.setProgress(forBackdrop ? currentBackdropTransparency() : currentCardTransparency());
        slider.setContentDescription(label);
        slider.setProgressTintList(ColorStateList.valueOf(primary));
        slider.setThumbTintList(ColorStateList.valueOf(primary));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                if (forBackdrop) backdropTransparencyDraft = clampTransparency(progress);
                else cardTransparencyDraft = clampTransparency(progress);
                applyAppearanceTransparency();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { persistAppearanceTransparency(); }
        });
        control.addView(slider, new LinearLayout.LayoutParams(-1, dp(44)));
        if (forBackdrop) { backdropTransparencySlider = slider; backdropTransparencyValue = value; }
        else { cardTransparencySlider = slider; cardTransparencyValue = value; }
        return control;
    }

    private GradientDrawable panelBackground(int fill, Integer border, int radius) {
        GradientDrawable drawable = rounded(fill, border, radius);
        PanelTint panel = new PanelTint(drawable, fill, border, dp(1));
        panelTints.add(panel);
        panel.apply(currentCardTransparency());
        return drawable;
    }

    private static final class PanelTint {
        final GradientDrawable drawable;
        final int fill, strokeWidth;
        final Integer border;
        PanelTint(GradientDrawable drawable, int fill, Integer border, int strokeWidth) {
            this.drawable = drawable; this.fill = fill; this.border = border; this.strokeWidth = strokeWidth;
        }
        void apply(int percent) {
            drawable.setColor(transparentColor(fill, percent));
            if (border != null) drawable.setStroke(strokeWidth, transparentColor(border, percent));
        }
    }

    private void renderKeepingScroll() {
        int position = pageScroll == null ? 0 : pageScroll.getScrollY();
        render();
        ScrollView next = pageScroll;
        if (next != null && position > 0) next.post(() -> {
            if (next == pageScroll) next.scrollTo(0, position);
        });
    }

    private void showHome() {
        LinearLayout flags = row();
        String locked = lockSummary();
        flags.addView(statusPill(locked, "已锁车".equals(locked) ? R.drawable.ui_lock : R.drawable.ui_unlock,
                "未锁车".equals(locked)), wrapWidth(7));
        flags.addView(statusPill(dashboardConnectionSummary(),R.drawable.ui_sync,false));
        View gap = new View(this);
        flags.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        TextView odometer = text(dashboardNumber("totalOdometer", 0, 10000000, 0, " km"), 12, ink, true);
        odometer.setSingleLine(true);
        odometer.setAutoSizeTextTypeUniformWithConfiguration(9,12,1,TypedValue.COMPLEX_UNIT_SP);
        odometer.setPadding(dp(8), dp(4), dp(8), dp(4));
        odometer.setBackground(rounded(surface, null, 13));
        flags.addView(odometer);
        add(content, flags, 1);
        addVehiclePreview();
        LinearLayout mainStats = card();
        mainStats.setPadding(dp(8), dp(13), dp(8), dp(10));
        LinearLayout reading = row();
        reading.addView(dashboardMetric(dashboardNumber("remainingFuel", 0, 100, 0, "%"), "剩余油量", R.drawable.ui_fuel));
        reading.addView(dashboardMetric(dashboardNumber("remainedOilMile", 0, 10000, 0, " km"), "续航里程", R.drawable.ui_speed));
        reading.addView(dashboardMetric(dashboardNumber("fuelConsumption100km", 0, 100, 1, " L"), "百公里油耗", R.drawable.ui_fuel));
        reading.addView(dashboardMetric(dashboardNumber("environmentalTemp", -80, 100, 0, "℃"), "车外温度", R.drawable.ui_temperature));
        mainStats.addView(reading);

        String notice = dashboardLoading ? "正在请求车辆上报…" : dashboardNotice();
        if (!notice.isEmpty()) {
            addDivider(mainStats);
            TextView stamp = centeredText(notice,11,muted,false);
            stamp.setMaxLines(dashboardMessage.isEmpty() ? 2 : 5);
            add(mainStats,stamp,2);
        }
        add(content,mainStats,0);
        if (account.sessionInfo().optString("carId", "").isEmpty()) {
            add(content, textLink("选择车辆后显示实时车况", () -> openCloudSection(0)), 5);
        }
        LinearLayout details = card();
        details.addView(sectionHeading("车况详情", "更多车况", () -> openCloudSection(0)));
        LinearLayout values = row();
        values.addView(dashboardMetric(dashboardVoltage(), "电瓶电压", R.drawable.ui_battery));
        LinearLayout speed = column();
        speed.setGravity(Gravity.CENTER);
        speed.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        dashboardPhoneSpeed = text("—", 18, ink, true);
        dashboardPhoneSpeed.setMaxLines(1);
        dashboardPhoneSpeed.setAutoSizeTextTypeUniformWithConfiguration(11, 18, 1, TypedValue.COMPLEX_UNIT_SP);
        dashboardPhoneSpeed.setGravity(Gravity.CENTER);
        speed.addView(dashboardPhoneSpeed);
        add(speed, metricCaption("手机测速", R.drawable.ui_speed), 3);
        speed.setOnClickListener(v -> openDriving());
        speed.setContentDescription("手机GPS测速，点击打开驾驶仪表");
        values.addView(speed);
        values.addView(dashboardMetric(dashboardNumber("vehicleTemperature", -80, 100, 0, "℃"), "车内温度", R.drawable.ui_temperature));
        values.addView(dashboardMetric(tireSummary(), "胎压上报", R.drawable.ui_tire));
        add(details, values, 10);
        String warning = VehicleWatch.warning(this,AirTargetStore.scope(account.sessionInfo()),currentDashboardData());
        if (!warning.isEmpty()) add(details,text(warning,13,night ? 0xffffbf78 : 0xffa44914,true),8);
        add(content, details, 9);
        LinearLayout controls = card();
        controls.addView(sectionHeading("快捷控制", "全部控制", () -> openCloudSection(2)));
        LinearLayout tiles = row();
        tiles.addView(quickTile("寻车", R.drawable.ui_search, 0xff6255d9, () -> openQuickCommand("RemoteSearchCar")));
        int[] shortcuts = shortcuts();
        for (int slot = 0; slot < 3; slot++) {
            int command = shortcuts[slot];
            tiles.addView(quickTile(CloudVehicleActivity.COMMAND_NAMES[command], CloudVehicleActivity.commandIcon(command),
                    command == 8 ? 0xffb27716 : primary, () -> openQuickCommand(CloudVehicleActivity.COMMANDS[command])));
        }
        add(controls, tiles, 9);
        addDivider(controls);
        controls.addView(closeAndLockEntry());
        add(content, controls, 10);
        showDashboardAirCard();
        showParkingCard();
        LinearLayout tools = card();
        tools.addView(settingRow("停车助手","车位与提醒",R.drawable.ui_parking,
                () -> startActivity(new Intent(this,OwnerToolsActivity.class))));
        addDivider(tools);
        tools.addView(settingRow("加油账单","油费与油耗",R.drawable.ui_fuel,
                () -> startActivity(new Intent(this,OwnerToolsActivity.class).putExtra("fuel",true))));
        add(content,tools,9);
        renderedDashboardStale = dashboardIsStale();
    }

    private void showDashboardAirCard() {
        final String scope = AirTargetStore.scope(account.sessionInfo());
        final long identity = account.sessionGeneration();
        final int target = AirTargetStore.load(this, account.sessionInfo());
        LinearLayout air = card();
        LinearLayout heading = row();
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(28), dp(28));
        iconSize.rightMargin = dp(8);
        heading.addView(controlIcon(R.drawable.ui_air, 0xff009ab8), iconSize);
        heading.addView(text("空调控制", 16, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        dashboardAirTarget = action("目标 " + target + "℃ · 选择",
                () -> chooseDashboardAirTarget(scope, identity), false);
        dashboardAirTarget.setTextSize(11);
        dashboardAirTarget.setMinHeight(dp(36));
        dashboardAirTarget.setPadding(dp(8), 0, dp(8), 0);
        dashboardAirTarget.setContentDescription("待发送目标温度 " + target + "摄氏度，点击选择");
        heading.addView(dashboardAirTarget, new LinearLayout.LayoutParams(-2, dp(36)));
        air.addView(heading);

        LinearLayout reported = row();
        reported.addView(dashboardMetric(dashboardReportedAirTemperature("vehicleTemperature"), "车内", R.drawable.ui_temperature));
        reported.addView(dashboardMetric(dashboardReportedAirTemperature("airConditioningSetTemperature"), "车辆设定", R.drawable.ui_air));
        add(air, reported, 6);

        dashboardAirOn = text("开启并设为 " + target + "℃", 12, ink, true);
        TextView off = text("关闭空调", 12, ink, true);
        View onButton = dashboardAirAction(dashboardAirOn, R.drawable.ui_air, 0xff009ab8,
                () -> openDashboardAir(true, scope, identity));
        View offButton = dashboardAirAction(off, R.drawable.ui_air_off, 0xff6255d9,
                () -> openDashboardAir(false, scope, identity));
        add(air, actions(onButton, offButton), 8);
        add(air, centeredText("确认后发送指令", 11, muted, false), 6);
        add(content, air, 9);
    }

    private String dashboardReportedAirTemperature(String key) {
        if (!dashboardIdentity().equals(dashboardScope)) return "—";
        Double value = dashboardValue(key);
        if (value == null || value < -80 || value > 100) return "—";
        return String.format(Locale.CHINA, value == Math.rint(value) ? "%.0f℃" : "%.1f℃", value);
    }

    private View dashboardAirAction(TextView label, int symbol, int color, Runnable action) {
        LinearLayout button = row();
        button.setPadding(dp(7), dp(5), dp(7), dp(5));
        button.setMinimumHeight(dp(46));
        boolean start = label == dashboardAirOn;
        button.setBackground(ripple(start ? primary : soft, null, 14));
        if (start) label.setTextColor(night ? 0xff102031 : Color.WHITE);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(28), dp(28));
        iconSize.rightMargin = dp(6);
        button.addView(start ? image(symbol,night ? 0xff102031 : Color.WHITE) : controlIcon(symbol, color), iconSize);
        label.setMaxLines(1);
        label.setAutoSizeTextTypeUniformWithConfiguration(10, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        label.setGravity(Gravity.CENTER);
        button.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        button.setOnClickListener(v -> action.run());
        button.setFocusable(true);
        return button;
    }

    private void chooseDashboardAirTarget(String expectedScope, long identity) {
        if (!dashboardAirContextMatches(expectedScope, identity)) return;
        String[] choices = new String[AirTargetStore.MAX - AirTargetStore.MIN + 1];
        for (int i = 0; i < choices.length; i++) choices[i] = (AirTargetStore.MIN + i) + "℃";
        new AlertDialog.Builder(this).setTitle("选择目标温度")
                .setSingleChoiceItems(choices, AirTargetStore.load(this, account.sessionInfo()) - AirTargetStore.MIN, (dialog, index) -> {
                    dialog.dismiss();
                    if (!dashboardAirContextMatches(expectedScope, identity)) return;
                    int target = AirTargetStore.MIN + index;
                    if (!AirTargetStore.save(this, account.sessionInfo(), expectedScope, target)) {
                        showToast("账号或车辆已变化，请重新选择温度。");
                        return;
                    }
                    if (dashboardAirTarget != null) {
                        dashboardAirTarget.setText("目标 " + target + "℃ · 选择");
                        dashboardAirTarget.setContentDescription("待发送目标温度 " + target + "摄氏度，点击选择");
                    }
                    if (dashboardAirOn != null) dashboardAirOn.setText("开启并设为 " + target + "℃");
                }).setNegativeButton("取消", null).show();
    }

    private boolean dashboardAirContextMatches(String expectedScope, long identity) {
        if (closed || !visible || !sessionReady) return false;
        if (!account.isLoggedIn() || identity != account.sessionGeneration()
                || !expectedScope.equals(AirTargetStore.scope(account.sessionInfo()))) {
            showToast("账号或车辆已变化，请重新操作。");
            renderKeepingScroll();
            return false;
        }
        if (expectedScope.isEmpty()) {
            showToast("请先选择车辆。");
            openCloudSection(0);
            return false;
        }
        return true;
    }

    private void openDashboardAir(boolean on, String expectedScope, long identity) {
        if (!dashboardAirContextMatches(expectedScope, identity)) return;
        Intent intent = new Intent(this, CloudVehicleActivity.class)
                .putExtra(CloudVehicleActivity.EXTRA_SECTION, 3)
                .putExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND, on ? "AirOn" : "AirOff")
                .putExtra(CloudVehicleActivity.EXTRA_AIR_DRAFT_SCOPE, expectedScope);
        if (on) intent.putExtra(CloudVehicleActivity.EXTRA_AIR_TARGET_TEMPERATURE,
                AirTargetStore.load(this, account.sessionInfo()));
        startActivity(intent);
    }

    private void showParkingCard() {
        LinearLayout parking = card();
        parking.setOrientation(LinearLayout.HORIZONTAL);
        parking.setGravity(Gravity.CENTER_VERTICAL);
        ImageView symbol = image(R.drawable.ui_parking, primary);
        symbol.setPadding(dp(5), dp(5), dp(5), dp(5));
        symbol.setBackground(rounded(soft, null, 18));
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(36), dp(36));
        iconSize.rightMargin = dp(11);
        parking.addView(symbol, iconSize);
        LinearLayout data = column();
        data.addView(text("最近停车点", 14, ink, true));
        TripStore.Trip car = newestCarTrip();
        TripStore.Point point = car == null ? null : endpoint(car, false);
        if (point == null) {
            add(data, text("同步车机行程后显示停车位置", 11, muted, false), 4);
            parking.setOnClickListener(v -> openSync());
        } else {
            long parkedAt = point.timeMillis > 0 ? point.timeMillis : car.endedAtMs;
            add(data, text(date(parkedAt, "yyyy-MM-dd HH:mm:ss"), 13, ink, false), 3);
            TextView place = text(knownAddress(point, "已记录停车位置"), 11, muted, false);
            add(data, place, 3);
            if (lookUpAddresses()) resolveAddress(point, place, false);
            parking.setOnClickListener(v -> openMap(point, "最近停车点"));
        }
        parking.addView(data, new LinearLayout.LayoutParams(0, -2, 1));
        parking.addView(image(R.drawable.ui_map, primary), new LinearLayout.LayoutParams(dp(21), dp(21)));
        add(content, parking, 9);
    }

    private void openDriving() { startActivity(new Intent(this, DrivingActivity.class)); }

    private void migrateModelAppearance() {
        if (settings.getInt("modelAppearanceVersion", 0) >= MODEL_APPEARANCE_VERSION) return;
        // User approved this one-time change from the previous white appearance.
        // Subsequent paint choices stay under the user's control.
        settings.edit().putString("vehiclePaint", MODEL_REFERENCE_PAINT)
                .putInt("modelAppearanceVersion", MODEL_APPEARANCE_VERSION).apply();
    }

    private void openCloudVehicle() { openCloudSection(0); }

    private void openCloudSection(int section) {
        startActivity(new Intent(this, CloudVehicleActivity.class).putExtra(CloudVehicleActivity.EXTRA_SECTION, section));
    }

    private void openQuickCommand(String command) {
        startActivity(new Intent(this, CloudVehicleActivity.class)
                .putExtra(CloudVehicleActivity.EXTRA_SECTION, 2)
                .putExtra(CloudVehicleActivity.EXTRA_QUICK_COMMAND, command));
    }

    private int[] shortcuts() {
        int[] result = {0,1,8,3,4,2,7,6,5,10,11};
        String[] order = settings.getString("quickOrder","").split(",");
        int next = 0;
        for (String key : order) {
            for (int i = next; i < result.length; i++) {
                if (!CloudVehicleActivity.COMMANDS[result[i]].equals(key)) continue;
                int selected = result[i];
                System.arraycopy(result, next, result, next + 1, i - next);
                result[next++] = selected;
                break;
            }
        }
        return result;
    }

    private void editShortcuts() {
        int[] order = shortcuts();
        String[] titles = new String[order.length];
        for (int i=0;i<order.length;i++) titles[i] = (i < 3 ? "首页 " + (i+2) + "    " : "备选    ")
                + CloudVehicleActivity.COMMAND_NAMES[order[i]];
        new AlertDialog.Builder(this).setTitle("寻车固定首位，选择要移动的操作")
                .setItems(titles,(dialog,index) -> new AlertDialog.Builder(this).setTitle("放到首页")
                        .setItems(new String[]{"第二位","第三位","第四位"},(d,slot) -> {
                            java.util.List<String> keys = new java.util.ArrayList<>();
                            for (int command : order) keys.add(CloudVehicleActivity.COMMANDS[command]);
                            keys.add(slot,keys.remove(index));
                            settings.edit().putString("quickOrder",android.text.TextUtils.join(",",keys)).apply();
                            render(); editShortcuts();
                        }).setNegativeButton("取消",null).show())
                .setNeutralButton("恢复默认",(d,i) -> { settings.edit().remove("quickOrder").apply(); render(); })
                .setPositiveButton("完成",null).show();
    }

    private void showMainMenu() {
        new AlertDialog.Builder(this).setTitle("我的爱车")
                .setItems(new String[]{"查看全部车况", "查看全部控制", "驾驶仪表", "背景与车模", "车机轨迹同步", "播报缓存车况"}, (d, index) -> {
                    if (index == 0) openCloudSection(0);
                    else if (index == 1) openCloudSection(2);
                    else if (index == 2) openDriving();
                    else if (index == 3) chooseVehicleAppearance();
                    else if (index == 4) openSync();
                    else startActivity(new Intent(this,CachedStatusActivity.class));
                }).setNegativeButton("取消", null).show();
    }

    private void addVehiclePreview() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.TRANSPARENT);
        String paint = currentVehiclePaint();
        if (vehiclePreview != null && !vehiclePreview.body.equals(selectedBody())) {
            vehiclePreview.release(); vehiclePreview=null;
        }
        if (vehiclePreview == null) {
            vehiclePreview = new VehiclePreview(this, paint, night,selectedBody(),true);
            vehiclePreview.setViewPreset(currentViewPreset());
        }
        else {
            ViewGroup parent = (ViewGroup) vehiclePreview.getParent();
            if (parent != null) parent.removeView(vehiclePreview);
            vehiclePreview.setPaint(paint);
            vehiclePreview.applyNight(night);
        }
        vehiclePreview.setBackdropVisible(backdrop != null);
        vehiclePreview.setVehicleState(VehicleSceneState.fromStatus(currentDashboardData(), dashboardIsStale()));
        FrameLayout.LayoutParams modelSize = new FrameLayout.LayoutParams(-1, -1);
        modelSize.bottomMargin = dp(8);
        frame.addView(vehiclePreview, modelSize);
        TextView switcher = text("  " + BodyChoice.title(selectedBody()) + "   ›  ",12,ink,true);
        switcher.setGravity(Gravity.CENTER);
        switcher.setBackground(ripple(night ? 0xe91b3044 : 0xefffffff,null,16));
        switcher.setContentDescription("切换车模，当前" + BodyChoice.title(selectedBody()));
        switcher.setOnClickListener(v -> chooseVehicleAppearance());
        FrameLayout.LayoutParams chip = new FrameLayout.LayoutParams(-2,dp(32), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        frame.addView(switcher,chip);
        Boolean engine = VehicleSceneState.engineOn(currentDashboardData(),dashboardIsStale());
        if (engine!=null) {
            View motor = statusPill(engine ? "发动机运行" : "已熄火",R.drawable.ui_engine,false);
            FrameLayout.LayoutParams motorSize = new FrameLayout.LayoutParams(-2,-2,Gravity.START|Gravity.BOTTOM);
            motorSize.setMargins(dp(18),0,0,dp(3));
            frame.addView(motor,motorSize);
        }
        frame.post(() -> {
            android.graphics.Rect hit = new android.graphics.Rect();
            switcher.getHitRect(hit); hit.inset(-dp(9),-dp(8));
            frame.setTouchDelegate(new android.view.TouchDelegate(hit,switcher));
        });
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, vehicleStageHeight());
        size.leftMargin = size.rightMargin = -dp(18);
        size.topMargin = dp(4);
        size.bottomMargin = dp(10);
        content.addView(frame, size);
    }

    private int vehicleStageHeight() {
        float screenDp = getResources().getDisplayMetrics().heightPixels / getResources().getDisplayMetrics().density;
        float width = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        return dp(Math.max(180, Math.min(Math.min(246,width*.60f), screenDp*.29f)));
    }

    private void requestDashboard(boolean force) {
        if (closed || !visible || !sessionReady || dashboardLoading) return;
        if (!force && (tab != TAB_HOME || appearancePage || syncPage || openedTripId != null
                || !settings.getBoolean("autoVehicleWake", false))) return;
        String scope = dashboardIdentity();
        if (!scope.equals(dashboardScope)) {
            dashboardScope = scope;
            dashboardData = null;
            dashboardRequested = false;
            dashboardMessage = "";
            dashboardFetchedAt = 0;
            dashboardCached = false;
            lastDashboardAttempt = -AUTO_VEHICLE_INTERVAL;
        }
        if (!force && VehicleWatch.low(this,AirTargetStore.scope(account.sessionInfo()),account.cachedStatus())) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastDashboardAttempt < AUTO_VEHICLE_INTERVAL) return;
        if (account.sessionInfo().optString("carId", "").isEmpty()) return;
        dashboardRequested = dashboardLoading = true;
        lastDashboardAttempt = now;
        long attempt = ++dashboardAttempt, identity = account.sessionGeneration();
        if (tab == TAB_HOME && !syncPage && openedTripId == null) renderKeepingScroll();
        sessionWorker.execute(() -> {
            // Preferences/navigation may have changed while session validation held the queue.
            // Recheck immediately before any automatic request can wake the vehicle.
            boolean allowed = !closed && visible && sessionReady && attempt == dashboardAttempt
                    && identity == account.sessionGeneration() && scope.equals(dashboardIdentity())
                    && (force || tab == TAB_HOME && !appearancePage && !syncPage && openedTripId == null
                    && settings.getBoolean("autoVehicleWake", false)
                    && !VehicleWatch.low(this,AirTargetStore.scope(account.sessionInfo()),account.cachedStatus()));
            if (!allowed) {
                main.post(() -> {
                    if (attempt != dashboardAttempt || closed) return;
                    dashboardLoading = dashboardRequested = false;
                    if (tab == TAB_HOME && !appearancePage && !syncPage && openedTripId == null) renderKeepingScroll();
                });
                return;
            }
            try {
                JSONObject result = account.status();
                main.post(() -> {
                    if (closed || !visible || !sessionReady || attempt != dashboardAttempt) return;
                    dashboardLoading = false;
                    if (identity != account.sessionGeneration() || !scope.equals(dashboardIdentity())) {
                        dashboardRequested = false; dashboardData = null; return;
                    }
                    dashboardData = result;
                    dashboardFetchedAt = System.currentTimeMillis();
                    dashboardCached = false;
                    dashboardMessage = "";
                    if (tab == TAB_HOME && !syncPage && openedTripId == null) renderKeepingScroll();
                });
            } catch (IOException error) {
                if (error instanceof CloudVehicleClient.SessionExpiredException) {
                    try { account.logoutIfGeneration(identity); } catch (IOException ignored) { }
                }
                main.post(() -> {
                    if (closed || !visible || attempt != dashboardAttempt) return;
                    dashboardLoading = false;
                    dashboardRequested = false;
                    if (!account.isLoggedIn()) { sessionReady = false; checkSession(); return; }
                    dashboardMessage = error.getMessage() == null ? "暂时未能读取车况，点击刷新重试" : error.getMessage();
                    if (tab == TAB_HOME && !syncPage && openedTripId == null) renderKeepingScroll();
                });
            }
        });
    }

    private void maybeAutoDashboard() {
        if (visible && sessionReady && tab == TAB_HOME && !appearancePage && !syncPage && openedTripId == null)
            requestDashboard(false);
    }

    private void refreshDashboardFreshness() {
        if (sessionReady && tab == TAB_HOME && !appearancePage && !syncPage && openedTripId == null
                && renderedDashboardStale != null && renderedDashboardStale != dashboardIsStale())
            renderKeepingScroll(); // Expiring an old reading is local; it never requests a wake.
    }

    private void restoreDashboardCache() {
        String scope = dashboardIdentity();
        long identity = account.sessionGeneration();
        JSONObject cached = account.cachedStatus();
        long fetched = account.cachedStatusFetchedAt();
        if (identity != account.sessionGeneration() || !scope.equals(dashboardIdentity())) return;
        if (!scope.equals(dashboardScope)) {
            dashboardScope = scope;
            dashboardData = null; dashboardMessage = ""; dashboardFetchedAt = 0;
            dashboardCached = false; dashboardRequested = false;
            lastDashboardAttempt = -AUTO_VEHICLE_INTERVAL;
        }
        if (cached != null && (dashboardData == null || fetched > dashboardFetchedAt)) {
            dashboardData = cached; dashboardFetchedAt = fetched; dashboardCached = true;
            dashboardMessage = "";
        }
    }

    private JSONObject currentDashboardData() {
        return dashboardScope.equals(dashboardIdentity()) ? dashboardData : null;
    }

    private long dashboardReportedAt() {
        JSONObject data = currentDashboardData();
        String raw = data == null ? "" : data.optString("terminalTime", "");
        if (raw.length() != 19) return 0;
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
        format.setTimeZone(CHINA); format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = format.parse(raw, position);
        return parsed != null && position.getIndex() == raw.length() ? parsed.getTime() : 0;
    }

    private boolean dashboardIsStale() {
        long reported = dashboardReportedAt(), age = System.currentTimeMillis() - reported;
        long fetchedAge = System.currentTimeMillis() - dashboardFetchedAt;
        return !dashboardMessage.isEmpty() || reported <= 0 || age < -60_000 || age > 180_000
                || dashboardFetchedAt <= 0 || fetchedAge < -60_000 || fetchedAge > 180_000;
    }

    private String dashboardConnectionSummary() {
        JSONObject data = currentDashboardData();
        Boolean online = VehicleSceneState.online(data);
        if (online != null) return dashboardIsStale() ? online ? "上次在线" : "上次离线" : online ? "车辆在线" : "车辆离线";
        long reported = dashboardReportedAt(), age = System.currentTimeMillis() - reported;
        if (reported > 0 && age >= -60_000 && age <= 180_000) return "近期上报";
        return reported > 0 ? "上报较早" : "在线状态未上报";
    }

    private String dashboardNotice() {
        if (!dashboardMessage.isEmpty()) return (currentDashboardData() == null ? "读取车况失败：" : "刷新失败，显示上次车况：") + dashboardMessage;
        if (currentDashboardData() == null) return "暂无车况，点击右上角刷新，请求车辆上报。";
        JSONObject data = currentDashboardData();
        String reported = data.optString("terminalTime", "");
        return (dashboardIsStale() || dashboardCached ? "上次上报  " : "车辆上报  ")
                + (reported.isEmpty() ? "时间未知" : reported.replaceFirst("[.]0+$",""))
                + (dashboardFetchedAt > 0 ? "   ·   读取 " + date(dashboardFetchedAt, "HH:mm") : "");
    }

    private String dashboardIdentity() {
        JSONObject info = account.sessionInfo();
        return info.optString("phone", "") + ":" + info.optString("carId", "");
    }

    private Double dashboardValue(String key) {
        JSONObject data = currentDashboardData();
        if (data == null) return null;
        Object raw = data.opt(key);
        if (raw == null || raw == JSONObject.NULL || raw instanceof Boolean) return null;
        try { double value = Double.parseDouble(String.valueOf(raw)); return Double.isFinite(value) ? value : null; }
        catch (NumberFormatException ignored) { return null; }
    }

    private String dashboardNumber(String key, double minimum, double maximum, int decimals, String unit) {
        Double value = dashboardValue(key);
        if (value == null || value < minimum || value > maximum) return "—";
        return String.format(Locale.CHINA, "%1$." + decimals + "f", value) + unit;
    }

    private String dashboardVoltage() {
        String value = dashboardNumber("batteryVoltage", 0.01, 30, 1, " V");
        return "—".equals(value) ? dashboardNumber("voltage", .01, 30, 1, " V") : value;
    }

    private Boolean dashboardBoolean(String key) {
        if (dashboardData == null || !dashboardData.has(key) || dashboardData.isNull(key)) return null;
        Object raw = dashboardData.opt(key);
        if (raw instanceof Boolean) return (Boolean) raw;
        String value = String.valueOf(raw).toLowerCase(Locale.ROOT);
        return "1".equals(value) || "true".equals(value) ? Boolean.TRUE
                : "0".equals(value) || "false".equals(value) ? Boolean.FALSE : null;
    }

    private String lockSummary() {
        boolean missing = false;
        for (String key : new String[]{"driverDoorLock", "passengerDoorLock", "leftRearDoorLock", "rightRearDoorLock"}) {
            Double value = dashboardValue(key);
            if (value != null && value == 1) return "未锁车";
            if (value == null || value != 0) missing = true;
        }
        return missing ? "锁态未知" : "已锁车";
    }

    private String tireSummary() {
        int count = 0;
        String[][] keys = {{"lfTyrePressure", "leftFrontTyrePressure"}, {"rfTyrePressure", "rightFrontTyrePressure"},
                {"lrTyrePressure", "leftRearTyrePressure"}, {"rrTyrePressure", "rightRearTyrePressure"}};
        for (String[] choices : keys) {
            Double value = dashboardValue(choices[0]);
            if (value == null) value = dashboardValue(choices[1]);
            if (value != null && value >= 10 && value <= 600) count++;
        }
        return count == 0 ? "—" : count + "/4 轮";
    }

    private void choosePaint() {
        if (paintDialog != null) paintDialog.dismiss();
        final String original = currentVehiclePaint();
        final boolean[] applied = {false};
        LinearLayout form = column(); form.setPadding(dp(16), 0, dp(16), dp(8));
        form.addView(text("拖动色板调整深浅，色带切换颜色。", 12, muted, false));
        ColorPickerView picker = new ColorPickerView(this);
        picker.setColor(Color.parseColor(original)); picker.setLabelColor(ink);
        form.addView(picker, new LinearLayout.LayoutParams(-1, dp(320)));
        picker.setOnColorChangedListener(color -> {
            paintDraft = String.format(Locale.ROOT, "#%06X", color & 0xffffff);
            previewPaint(paintDraft);
        });
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(false);
        scroll.addView(form, new ScrollView.LayoutParams(-1, -2));
        android.content.Context dialogContext = new android.view.ContextThemeWrapper(this,
                night ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert);
        AlertDialog custom = new AlertDialog.Builder(dialogContext).setTitle("自定义车漆")
                .setView(scroll).setNegativeButton("取消", null).setPositiveButton("应用", (dialog, which) -> {
                    applied[0] = true; paintDraft = null;
                    setPaint(String.format(Locale.ROOT, "#%06X", picker.getColor() & 0xffffff));
                }).create();
        paintDialog = custom;
        custom.setOnDismissListener(dialog -> {
            picker.setOnColorChangedListener(null);
            if (paintDialog == custom) { paintDialog = null; paintDraft = null; }
            if (!applied[0]) previewPaint(original);
        });
        custom.show();
        if (custom.getWindow() != null) {
            custom.getWindow().setGravity(Gravity.BOTTOM);
            custom.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    private void previewPaint(String color) {
        if (closed) return;
        if (vehiclePreview != null) vehiclePreview.setPaint(color);
        if (appearancePreview != null) appearancePreview.setPaint(color);
    }

    private void setPaint(String color) {
        String normalized = normalizeVehiclePaint(color);
        if (normalized == null) return;
        settings.edit().putString("vehiclePaint", normalized).apply();
        if (vehiclePreview != null) vehiclePreview.setPaint(normalized);
        if (appearancePreview != null) appearancePreview.setPaint(normalized);
        refreshAppearanceSelections();
    }

    private String currentVehiclePaint() {
        String color = normalizeVehiclePaint(settings.getString("vehiclePaint", MODEL_REFERENCE_PAINT));
        return color == null ? MODEL_REFERENCE_PAINT : color;
    }

    private static String normalizeVehiclePaint(String raw) {
        String value = raw == null ? "" : raw.trim().replaceFirst("^#", "");
        if (value.matches("[0-9A-Fa-f]{8}")) value = value.substring(2);
        if (value.matches("[0-9A-Fa-f]{3}")) value = "" + value.charAt(0) + value.charAt(0)
                + value.charAt(1) + value.charAt(1) + value.charAt(2) + value.charAt(2);
        return value.matches("[0-9A-Fa-f]{6}") ? "#" + value.toUpperCase(Locale.ROOT) : null;
    }

    private String currentViewPreset() {
        String value = settings.getString("vehicleViewPreset", "front");
        return "side".equals(value) ? "side" : "front";
    }

    private void chooseBackdrop() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        try { startActivityForResult(picker, CHOOSE_BACKDROP); }
        catch (ActivityNotFoundException unavailable) { showToast("此设备没有图片选择器"); }
    }

    private void saveBackdrop(Uri uri) {
        if (!"content".equals(uri.getScheme())) return;
        final long attempt = ++backdropAttempt;
        runFile(() -> {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(input, null, options);
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("图片无法读取");
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            long side = Math.max(options.outWidth, options.outHeight);
            while (side / options.inSampleSize > 1280) options.inSampleSize *= 2;
            Bitmap chosen;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                chosen = BitmapFactory.decodeStream(input, null, options);
            }
            if (chosen == null) throw new IOException("图片无法读取");
            AtomicFile file = backdropFile();
            FileOutputStream output = file.startWrite();
            try {
                if (!chosen.compress(Bitmap.CompressFormat.JPEG, 90, output)) throw new IOException("无法保存图片");
                file.finishWrite(output);
            } catch (IOException | RuntimeException error) {
                file.failWrite(output);
                throw error;
            }
            main.post(() -> {
                if (closed || attempt != backdropAttempt) return;
                settings.edit().putString("backdrop", "photo").apply();
                backdrop = chosen;
                appearanceThumbnails.remove("photo");
                if (sessionReady) updateFullPageBackdrop();
                if (appearancePage && sessionReady) {
                    updateAppearancePreview();
                    loadAppearanceThumbnails();
                }
                showToast("背景已更新");
            });
        }, "更换背景失败");
    }

    private AtomicFile backdropFile() {
        return new AtomicFile(new File(getFilesDir(), "vehicle-backdrop.jpg"));
    }

    private String backdropChoice() {
        String choice = settings.getString("backdrop", backdropFile().getBaseFile().isFile() ? "photo" : "default");
        if ("photo".equals(choice) && !backdropFile().getBaseFile().isFile()) return "default";
        for (String key : BACKDROP_KEYS) if (key.equals(choice)) return key;
        return "default";
    }

    private void loadBackdrop(String choice, boolean saveChoice) {
        final long attempt = ++backdropAttempt;
        final String previousChoice = backdropChoice();
        if (saveChoice) {
            settings.edit().putString("backdrop", choice).apply();
            refreshAppearanceSelections();
        }
        runFile(() -> {
            Bitmap loaded = null;
            try {
                String asset = "default".equals(choice) ? "AmberDunes" : choice;
                try (InputStream input = "photo".equals(choice) ? backdropFile().openRead()
                        : getAssets().open("backdrops/" + asset + ".jpg")) {
                    loaded = BitmapFactory.decodeStream(input);
                } catch (FileNotFoundException missing) {
                    if (saveChoice) throw missing;
                }
                if (saveChoice && loaded == null) throw new IOException("图片无法读取");
            } catch (IOException | RuntimeException error) {
                if (saveChoice) main.post(() -> {
                    if (!closed && attempt == backdropAttempt) {
                        settings.edit().putString("backdrop", previousChoice).apply();
                        refreshAppearanceSelections();
                    }
                });
                throw error;
            }
            Bitmap ready = loaded;
            main.post(() -> {
                if (closed || attempt != backdropAttempt) return;
                backdrop = ready;
                if (sessionReady) updateFullPageBackdrop();
                if (appearancePage && sessionReady) updateAppearancePreview();
            });
        }, "读取车模背景失败");
    }

    private void showTrips() {
        if (allTrips) { showTripCollection(); return; }
        LinearLayout segments = row();
        segments.setPadding(dp(3), dp(3), dp(3), dp(3));
        segments.setBackground(rounded(night ? 0xff263747 : 0xffcfddea, null, 18));
        segments.addView(segment("行程与轨迹", !mediaRecords, () -> switchRecordSection(false)), weight());
        segments.addView(segment("车辆影像", mediaRecords, () -> switchRecordSection(true)), weight());
        add(content, segments, 0);
        if (mediaRecords) {
            showRecentCameraCard();
            LinearLayout media = card();
            media.addView(sectionHeading("行车记录仪", "打开", () -> startActivity(new Intent(this, DashcamActivity.class))));
            add(media, settingRow("播放本机录像或 HTTPS 视频", "", R.drawable.ui_video,
                    () -> startActivity(new Intent(this, DashcamActivity.class))), 5);
            add(content, media, 13);
            return;
        }
        List<TripStore.Trip> carTrips = tripsFrom(TripStore.SOURCE_CAR);
        add(content, sectionHeading("车机行程", "查看全部（" + carTrips.size() + "）",
                () -> openTripCollection(TripStore.SOURCE_CAR)), 13);
        if (carTrips.isEmpty()) add(content, text("同步后显示车机行程", 13, muted, false), 12);
        for (int i = 0; i < Math.min(3, carTrips.size()); i++) {
            add(content, compactTripRow(carTrips.get(i)), 3);
            if (i < Math.min(3, carTrips.size()) - 1) addDivider(content);
        }
        add(content, compactPrimary("同步车机行程", R.drawable.ui_sync, this::openSync, false), 11);
        LinearLayout syncLine = row();
        syncLine.addView(image(R.drawable.ui_sync, muted), new LinearLayout.LayoutParams(dp(14), dp(14)));
        String connection = syncBusy ? "正在同步车机行程…" : !syncMessage.isEmpty() ? syncMessage
                : sync.hasRememberedPairing() ? "已配对车机" : "尚未配对车机";
        TextView connectionText = text(connection, 11, muted, false);
        LinearLayout.LayoutParams connectionSize = new LinearLayout.LayoutParams(0, -2, 1);
        connectionSize.leftMargin = dp(7);
        syncLine.addView(connectionText, connectionSize);
        syncLine.addView(textLink("设置", this::openSync));
        add(content, syncLine, 7);
        LinearLayout phoneTracks = card();
        int phoneCount = tripsFrom(TripStore.SOURCE_PHONE).size();
        phoneTracks.addView(sectionHeading("手机轨迹", "查看记录（" + phoneCount + "）",
                () -> openTripCollection(TripStore.SOURCE_PHONE)));
        recordButton = compactPrimary("开始记录", R.drawable.ui_history, this::toggleRecording, true);
        add(phoneTracks, recordButton, 9);
        speedLabel = text("", 11, muted, false);
        add(phoneTracks, speedLabel, 5);
        add(content, phoneTracks, 11);
        if (!tripsFrom(TripStore.SOURCE_IMPORTED).isEmpty()) {
            LinearLayout extra = card();
            extra.addView(settingRow("历史导入轨迹", String.valueOf(tripsFrom(TripStore.SOURCE_IMPORTED).size()),
                    R.drawable.ui_import, () -> openTripCollection(TripStore.SOURCE_IMPORTED)));
            add(content, extra, 11);
        }
    }

    private boolean recentCameraPageActive() {
        return !closed && visible && sessionReady && tab == TAB_TRIPS && mediaRecords && !allTrips
                && !appearancePage && !syncPage && openedTripId == null;
    }

    private boolean recentCameraCurrent(CameraPreviewRequest.Ticket ticket) {
        return recentCameraRequests.current(ticket) && recentCameraPageActive()
                && ticket.generation == account.sessionGeneration()
                && ticket.scope.equals(AirTargetStore.scope(account.sessionInfo()));
    }

    private void ensureRecentCameraScope() {
        if (account == null) return;
        String scope = AirTargetStore.scope(account.sessionInfo());
        long identity = account.sessionGeneration();
        if (scope.equals(recentCameraScope) && identity == recentCameraGeneration) return;
        recentCameraRequests.cancel(); releaseRecentCameraBitmaps();
        recentCameraScope = scope; recentCameraGeneration = identity;
        recentCameraGroup = null; recentCameraError = "";
        recentCameraRequested = recentCameraLoading = false;
    }

    private void releaseRecentCameraBitmaps() {
        for (ImageView view : recentCameraViews.values()) view.setImageDrawable(null);
        recentCameraViews.clear();
        for (Bitmap bitmap : recentCameraBitmaps.values()) if (!bitmap.isRecycled()) bitmap.recycle();
        recentCameraBitmaps.clear();
    }

    private void pauseRecentCameraPreview() {
        recentCameraRequests.cancel();
        if (recentCameraLoading && recentCameraRequested) recentCameraError = "照片读取已暂停，可点刷新重试。";
        recentCameraLoading = false;
    }

    private void openCameraHistory() {
        // Returning from history may follow a new capture; fetch handles again once.
        recentCameraRequested = false;
        openCloudSection(4);
    }

    private void showRecentCameraCard() {
        LinearLayout card = card();
        card.addView(sectionHeading("最近360照片", "查看拍照历史", this::openCameraHistory));
        card.setOnClickListener(v -> openCameraHistory()); card.setFocusable(true);
        card.setContentDescription("最近360照片，查看拍照历史");
        if (recentCameraScope.isEmpty()) {
            add(card, text("选择已绑定车辆后查看照片。", 13, muted, false), 12);
        } else if (recentCameraGroup == null) {
            String state = !recentCameraError.isEmpty() ? "暂时无法读取最近照片"
                    : recentCameraLoading || !recentCameraRequested ? "正在读取最近照片…" : "暂无已上传的360照片";
            add(card, text(state, 13, muted, false), 12);
        } else {
            String when = recentCameraGroup.optString("time", "").trim();
            add(card, text(CameraPhotoGroups.time(when) >= 0 ? "拍摄于 " + when : "拍摄时间未提供", 12, muted, false), 8);
            JSONArray items = recentCameraGroup.optJSONArray("items");
            int count = items == null ? 0 : Math.min(4, items.length());
            if (count == 0) add(card, text("该次照片尚未上传完成。", 13, muted, false), 12);
            for (int i = 0; i < count; i += 2) {
                LinearLayout pair = row();
                for (int j = i; j < Math.min(i + 2, count); j++) {
                    JSONObject item = items.optJSONObject(j); if (item == null) continue;
                    String handle = item.optString("mediaHandle", "");
                    LinearLayout cell = column();
                    ImageView image = image(R.drawable.ui_camera, muted);
                    image.setPadding(dp(24), dp(24), dp(24), dp(24));
                    image.setBackground(rounded(soft, null, 13));
                    cell.addView(image, new LinearLayout.LayoutParams(-1, dp(98)));
                    if (!handle.isEmpty()) recentCameraViews.put(handle, image);
                    Bitmap cached = recentCameraBitmaps.get(handle);
                    if (cached != null && !cached.isRecycled()) applyRecentCameraBitmap(image, cached);
                    TextView caption = centeredText(CameraPhotoGroups.direction(item), 11, ink, true);
                    add(cell, caption, 5);
                    if (!item.optBoolean("imageAvailable", false) || handle.isEmpty())
                        add(cell, centeredText("照片暂不可读", 10, muted, false), 2);
                    LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
                    if (j == i) size.rightMargin = dp(7); pair.addView(cell, size);
                }
                add(card, pair, 9);
            }
        }
        if (!recentCameraError.isEmpty()) add(card, text(recentCameraError, 11, muted, false), 9);
        TextView refresh = textLink(recentCameraLoading ? "正在读取照片…" : "刷新照片", () -> requestRecentCameraPhotos(true));
        refresh.setEnabled(!recentCameraLoading); add(card, refresh, 9);
        add(content, card, 13);
        if (!recentCameraRequested && !recentCameraLoading && !recentCameraScope.isEmpty())
            main.post(() -> requestRecentCameraPhotos(false));
    }

    private void requestRecentCameraPhotos(boolean force) {
        if (!recentCameraPageActive() || !force && recentCameraRequested) return;
        ensureRecentCameraScope();
        CameraPreviewRequest.Ticket ticket = recentCameraRequests.begin(recentCameraScope, recentCameraGeneration);
        if (ticket == null) return;
        recentCameraRequested = recentCameraLoading = true; recentCameraError = "";
        renderKeepingScroll();
        cameraPreviewWorker.execute(() -> {
            boolean imageFailed = false;
            try {
                if (!recentCameraCurrent(ticket)) return;
                JSONArray groups = CameraPhotoGroups.read(account, () -> {
                    if (!recentCameraCurrent(ticket)) throw new IOException("照片读取已取消");
                });
                if (!recentCameraCurrent(ticket)) return;
                JSONObject latest = CameraPhotoGroups.latest(groups);
                main.post(() -> {
                    if (!recentCameraCurrent(ticket)) return;
                    releaseRecentCameraBitmaps(); recentCameraGroup = latest;
                    renderKeepingScroll();
                });
                JSONArray items = latest == null ? null : latest.optJSONArray("items");
                for (int i = 0; items != null && i < Math.min(4, items.length()); i++) {
                    if (!recentCameraCurrent(ticket) || Thread.currentThread().isInterrupted()) return;
                    JSONObject item = items.optJSONObject(i); if (item == null) continue;
                    String handle = item.optString("mediaHandle", "");
                    if (handle.isEmpty() || !item.optBoolean("imageAvailable", false)) continue;
                    try {
                        byte[] bytes = account.cameraImage(handle, true);
                        if (!recentCameraCurrent(ticket) || Thread.currentThread().isInterrupted()) return;
                        Bitmap bitmap = decodeRecentCameraBitmap(bytes);
                        main.post(() -> {
                            if (!recentCameraCurrent(ticket)) { bitmap.recycle(); return; }
                            Bitmap old = recentCameraBitmaps.put(handle, bitmap);
                            ImageView target = recentCameraViews.get(handle);
                            if (target != null) applyRecentCameraBitmap(target, bitmap);
                            if (old != null && old != bitmap && !old.isRecycled()) old.recycle();
                        });
                    } catch (IOException | RuntimeException unavailable) { imageFailed = true; }
                }
                if (imageFailed) main.post(() -> {
                    if (recentCameraCurrent(ticket)) recentCameraError = "部分照片暂不可读，可点刷新重试。";
                });
            } catch (IOException | RuntimeException unavailable) {
                main.post(() -> {
                    if (recentCameraCurrent(ticket)) recentCameraError = recentCameraGroup == null
                            ? "照片列表读取失败，请稍后刷新重试。" : "照片列表读取失败，当前显示上次照片。";
                });
            } finally {
                recentCameraRequests.finish(ticket);
                main.post(() -> {
                    if (recentCameraCurrent(ticket)) { recentCameraLoading = false; renderKeepingScroll(); }
                    else if (recentCameraPageActive() && !recentCameraRequested) requestRecentCameraPhotos(false);
                });
            }
        });
    }

    private static Bitmap decodeRecentCameraBitmap(byte[] bytes) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth > 16000 || options.outHeight > 16000)
            throw new IOException("图片格式无法读取");
        options.inJustDecodeBounds = false; options.inSampleSize = 1; options.inPreferredConfig = Bitmap.Config.RGB_565;
        int edge = Math.max(options.outWidth, options.outHeight);
        while ((edge + options.inSampleSize - 1) / options.inSampleSize > 480) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("图片无法读取");
        return bitmap;
    }

    private static void applyRecentCameraBitmap(ImageView view, Bitmap bitmap) {
        view.setImageTintList(null); view.setPadding(0, 0, 0, 0);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP); view.setCropToPadding(true); view.setImageBitmap(bitmap);
    }

    private List<TripStore.Trip> tripsFrom(String source) {
        List<TripStore.Trip> values = new ArrayList<>();
        for (TripStore.Trip trip : trips) if (source.equals(trip.source)) values.add(trip);
        return values;
    }

    private void openTripCollection(String source) {
        pauseRecentCameraPreview();
        filter = source;
        allTrips = true;
        mediaRecords = false;
        pageLimit = 50;
        finishManagingTrips();
        render();
    }

    private void showRecordMenu() {
        new AlertDialog.Builder(this).setTitle("记录与数据")
                .setItems(new String[]{"查看全部本机记录", "车机配对与同步", "驾驶仪表"}, (d, index) -> {
                    if (index == 0) openTripCollection("");
                    else if (index == 1) openSync();
                    else openDriving();
                }).setNegativeButton("取消", null).show();
    }

    private View compactTripRow(TripStore.Trip trip) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(55));
        row.setPadding(0, dp(7), 0, dp(7));
        LinearLayout labels = column();
        labels.addView(text(date(trip.startedAtMs, "yyyy-MM-dd HH:mm:ss"), 14, ink, true));
        add(labels, text(kilometers(trip.distanceMeters) + " · "
                + duration(Math.max(0, trip.endedAtMs - trip.startedAtMs)), 11, muted, false), 4);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(image(R.drawable.ui_chevron, muted), new LinearLayout.LayoutParams(dp(17), dp(17)));
        row.setOnClickListener(v -> { openedTripId = trip.id; render(); });
        row.setFocusable(true);
        return row;
    }

    private void showTripCollection() {
        LinearLayout filters = row();
        boolean hasImported = !tripsFrom(TripStore.SOURCE_IMPORTED).isEmpty();
        if (!hasImported && TripStore.SOURCE_IMPORTED.equals(filter)) filter = "";
        String[] values = hasImported ? new String[]{"", TripStore.SOURCE_CAR, TripStore.SOURCE_PHONE, TripStore.SOURCE_IMPORTED}
                : new String[]{"", TripStore.SOURCE_CAR, TripStore.SOURCE_PHONE};
        String[] labels = hasImported ? new String[]{"全部", "车机", "手机", "历史导入"}
                : new String[]{"全部", "车机", "手机"};
        for (int i = 0; i < values.length; i++) {
            String type = values[i];
            boolean active = filter.equals(type);
            TextView chip = action(labels[i], () -> {
                filter = type;
                pageLimit = 50;
                selectedTrips.clear();
                render();
            }, active);
            chip.setSelected(active);
            chip.setPadding(dp(5), 0, dp(5), 0);
            LinearLayout.LayoutParams size = weight();
            if (i + 1 < values.length) size.rightMargin = dp(6);
            filters.addView(chip, size);
        }
        add(content, filters, 9);

        List<TripStore.Trip> filtered = new ArrayList<>();
        for (TripStore.Trip trip : trips) {
            if (filter.isEmpty() || filter.equals(trip.source)) filtered.add(trip);
        }
        if (!filtered.isEmpty()) {
            if (managingTrips) {
                boolean allSelected = selectedTrips.size() == filtered.size();
                TextView selectAll = action(allSelected ? "取消全选" : "全选 " + filtered.size() + " 条", () -> {
                    selectedTrips.clear();
                    if (!allSelected) for (TripStore.Trip trip : filtered) selectedTrips.add(trip.id);
                    renderKeepingScroll();
                }, false);
                TextView delete = action("删除（" + selectedTrips.size() + "）", this::confirmSelectedTrips, true);
                selectAll.setEnabled(!deletingTrips);
                delete.setEnabled(!deletingTrips && !selectedTrips.isEmpty());
                delete.setAlpha(delete.isEnabled() ? 1f : .5f);
                add(content, actions(selectAll, delete), 9);
            } else {
                add(content, actions(action("同步车机", this::openSync, false), action("管理记录", () -> {
                    managingTrips = true;
                    render();
                }, false)), 9);
            }
        }

        int shown = Math.min(filtered.size(), pageLimit);
        String day = "";
        for (int index = 0; index < shown; index++) {
            TripStore.Trip trip = filtered.get(index);
            String date = date(trip.startedAtMs, "yyyy-MM-dd");
            if (!day.equals(date)) {
                day = date;
                add(content, text(date, 16, ink, true), 16);
            }
            add(content, tripRow(trip), 8);
        }
        if (shown == 0) {
            LinearLayout empty = card();
            empty.addView(text("暂无行程", 18, ink, true));
            add(empty, text("同步车机行程，或在记录页开始记录。", 14, muted, false), 8);
            add(empty, action("同步车机", this::openSync, false), 12);
            add(content, empty, 14);
        }
        if (filtered.size() > shown) add(content, action("加载更多", () -> { pageLimit += 50; render(); }, false), 14);
    }

    private void switchRecordSection(boolean media) {
        if (mediaRecords == media) return;
        if (!media) pauseRecentCameraPreview();
        mediaRecords = media;
        allTrips = false;
        finishManagingTrips();
        render();
    }

    private void finishManagingTrips() {
        managingTrips = false;
        selectedTrips.clear();
    }

    private void confirmSelectedTrips() {
        if (deletingTrips || selectedTrips.isEmpty()) return;
        Set<String> targets = new LinkedHashSet<>(selectedTrips);
        new AlertDialog.Builder(this).setTitle("删除 " + targets.size() + " 条本机行程？")
                .setMessage("删除后无法从手机恢复这些记录。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, button) -> {
                    deletingTrips = true;
                    render();
                    runFile(() -> {
                        Set<String> removed = new LinkedHashSet<>();
                        try {
                            TripStore local = store();
                            for (String target : targets) {
                                try {
                                    local.delete(target);
                                    removed.add(target);
                                } catch (IOException ignored) { }
                            }
                        } finally {
                            main.post(() -> {
                                if (closed) return;
                                deletingTrips = false;
                                selectedTrips.removeAll(removed);
                                if (removed.size() == targets.size()) finishManagingTrips();
                                showToast("已移除 " + removed.size() + " 条行程");
                                render();
                                refreshTrips();
                            });
                        }
                    }, "删除失败");
                }).show();
    }

    private View tripRow(TripStore.Trip trip) {
        LinearLayout item = row();
        item.setPadding(dp(14), dp(12), dp(14), dp(12));
        boolean selecting = managingTrips && tab == TAB_TRIPS;
        boolean selected = selecting && selectedTrips.contains(trip.id);
        item.setBackground(ripple(selected ? soft : surface, line, 14));
        item.setSelected(selected);
        item.setMinimumHeight(dp(66));
        item.setFocusable(true);
        item.setOnClickListener(view -> {
            if (selecting) {
                if (deletingTrips) return;
                if (!selectedTrips.add(trip.id)) selectedTrips.remove(trip.id);
                renderKeepingScroll();
            } else {
                openedTripId = trip.id;
                render();
            }
        });
        if (selecting) {
            item.addView(text(selected ? "✓" : "○", 19, primary, true), wrapWidth(11));
        }
        LinearLayout data = column();
        data.addView(text(sourceName(trip.source) + " · " + date(trip.startedAtMs, "HH:mm"), 16, ink, true));
        add(data, text(timestamp(trip.startedAtMs) + " · "
                + duration(Math.max(0, trip.endedAtMs - trip.startedAtMs)), 12, muted, false), 4);
        item.addView(data, new LinearLayout.LayoutParams(0, -2, 1));
        item.addView(text(kilometers(trip.distanceMeters) + (selecting ? "" : "  ›"), 15, primary, true));
        return item;
    }

    private void showTrip() {
        TripStore.Trip trip = findTrip(openedTripId);
        if (trip == null) {
            add(content, text("正在读取行程…", 16, muted, false), 12);
            return;
        }
        LinearLayout summary = card();
        summary.addView(text(sourceName(trip.source), 15, muted, true));
        LinearLayout metrics = row();
        long millis = Math.max(0, trip.endedAtMs - trip.startedAtMs);
        metrics.addView(metric(kilometers(trip.distanceMeters), "里程", 1));
        metrics.addView(metric(duration(millis), "用时", 1));
        double average = millis > 0 ? trip.distanceMeters * 3600.0 / millis : 0;
        metrics.addView(metric(millis > 0 ? String.format(Locale.CHINA, "%.0f km/h", average) : "—",
                "平均速度", 1));
        add(summary, metrics, 10);
        add(content, summary, 0);
        TripMapView map = new TripMapView(this);
        displayedTripMap = map;
        map.applyNight(night);
        map.setTrip(trip);
        updateRouteLabels();
        map.setStreetMap(settings.getBoolean("streetMap", false));
        map.setTileCredits(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")));
            } catch (ActivityNotFoundException ignored) { }
        });
        LinearLayout.LayoutParams height = new LinearLayout.LayoutParams(-1, dp(290));
        height.topMargin = dp(12);
        content.addView(map, height);
        TextView tiles = action(settings.getBoolean("streetMap", false) ? "使用离线轨迹" : "显示在线底图",
                () -> chooseStreetMap(map), false);
        add(content, tiles, 8);
        add(content, endpointCard("起点", endpoint(trip, true), trip.startedAtMs), 12);
        add(content, endpointCard("终点", endpoint(trip, false), trip.endedAtMs), 9);
        add(content, actions(action("导出 GPX", () -> chooseExport(trip), true),
                action("删除行程", () -> confirmDelete(trip), false)), 14);
    }

    private void updateRouteLabels() {
        if (displayedTripMap == null) return;
        TripStore.Trip trip = findTrip(openedTripId);
        if (trip == null) return;
        TripStore.Point start = endpoint(trip, true), end = endpoint(trip, false);
        displayedTripMap.setEndpointAddresses(start == null ? "" : knownAddress(start, ""),
                end == null ? "" : knownAddress(end, ""));
    }

    private void chooseStreetMap(TripMapView map) {
        if (settings.getBoolean("streetMap", false)) {
            map.setStreetMap(false);
            settings.edit().putBoolean("streetMap", false).apply();
            renderKeepingScroll();
            return;
        }
        Runnable activate = () -> {
            settings.edit().putBoolean("streetMap", true).putBoolean("streetMapAccepted", true).apply();
            renderKeepingScroll();
        };
        if (settings.getBoolean("streetMapAccepted", false)) activate.run();
        else new AlertDialog.Builder(this).setTitle("显示 OpenStreetMap 底图")
                .setMessage("联网获取当前地图范围的图块。原始轨迹保存在本机。")
                .setNegativeButton("取消", null).setPositiveButton("开启", (dialog, which) -> activate.run()).show();
    }

    private View endpointCard(String label, TripStore.Point point, long time) {
        LinearLayout card = card();
        card.addView(text(label, 16, ink, true));
        add(card, text(timestamp(time), 13, muted, false), 5);
        if (point != null) {
            TextView address = text(knownAddress(point, coordinates(point)), 14, muted, false);
            add(card, address, 4);
            add(card, actions(action("查地址", () -> resolveAddress(point, address, true), false),
                    action("在地图查看", () -> openMap(point, label), false)), 9);
            if (lookUpAddresses()) resolveAddress(point, address, false);
        }
        return card;
    }

    private void showSettings() {
        LinearLayout display = card();
        display.addView(text("显示与体验", 16, ink, true));
        LinearLayout modes = row();
        String[] labels = {"跟随系统", "明亮", "黑暗"};
        int[] symbols = {R.drawable.ui_theme, R.drawable.ui_sun, R.drawable.ui_moon};
        int selected = settings.getInt("appearance", 0);
        for (int index = 0; index < 3; index++) {
            final int choice = index;
            LinearLayout tile = column();
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4), dp(8), dp(4), dp(8));
            tile.setBackground(ripple(selected == choice ? soft : background, selected == choice ? primary : line, 11));
            tile.addView(image(symbols[index], selected == choice ? primary : ink), new LinearLayout.LayoutParams(dp(19), dp(19)));
            add(tile, centeredText(labels[index], 11, selected == choice ? primary : ink, true), 5);
            tile.setOnClickListener(v -> {
                settings.edit().putInt("appearance", choice).apply();
                setThemeColors(); render();
            });
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(58), 1);
            if (index < 2) size.rightMargin = dp(6);
            modes.addView(tile, size);
        }
        add(display, modes, 8);
        addDivider(display);
        display.addView(settingRow("背景与车模", "", R.drawable.ui_palette, this::chooseVehicleAppearance));
        add(content, display, 0);
        LinearLayout sharing = card();
        sharing.addView(text("同步与数据", 16, ink, true));
        Switch automatic = compactSwitch("前台自动同步车机行程", settings.getBoolean("autoSync", true));
        automatic.setOnCheckedChangeListener((button, enabled) -> {
            settings.edit().putBoolean("autoSync", enabled).apply();
            if (enabled) { lastAutoAttempt = -AUTO_SYNC_INTERVAL; maybeAutoSync(); }
        });
        add(sharing, automatic, 3);
        addDivider(sharing);
        sharing.addView(settingRow("车机配对与同步", "", R.drawable.ui_sync, this::openSync));
        add(content, sharing, 10);
        LinearLayout vehicle = card();
        vehicle.addView(text("车辆与提醒", 16, ink, true));
        String owner = AirTargetStore.scope(account.sessionInfo());
        Switch wake = compactSwitch("前台自动唤醒并刷新车况", settings.getBoolean("autoVehicleWake", false));
        wake.setOnCheckedChangeListener((button, enabled) -> {
            if (enabled) VehicleWatch.enable(this,owner,false);
            settings.edit().putBoolean("autoVehicleWake", enabled).apply();
            if (enabled) lastDashboardAttempt = -AUTO_VEHICLE_INTERVAL;
            renderKeepingScroll();
        });
        add(vehicle, wake, 3);
        Switch hourly = compactSwitch("每小时唤醒刷新车况",VehicleWatch.hourly(this,owner));
        hourly.setOnCheckedChangeListener((button,enabled) -> {
            if (!VehicleWatch.enable(this,owner,enabled)) showToast("无法设置定时刷新，请检查车辆和系统设置");
            else if (enabled) settings.edit().putBoolean("autoVehicleWake",false).apply();
            renderKeepingScroll();
        });
        add(vehicle,hourly,3);
        add(vehicle,text("前台模式每 5 分钟刷新。两种模式互斥，默认关闭。定时请求可能唤醒车辆并消耗电瓶电量。后台由系统调度，低电压时暂停。",11,muted,false),4);
        addDivider(vehicle);
        vehicle.addView(settingRow("电瓶保护",VehicleWatch.low(this,owner,account.cachedStatus()) ? "电压偏低" : "",
                R.drawable.ui_battery,() -> VehicleWatch.configure(this,this::renderKeepingScroll)));
        addDivider(vehicle);
        vehicle.addView(settingRow("控车码", ControlPin.saved(this,owner) ? "已保存" : Build.VERSION.SDK_INT>=30 ? "未保存" : "手动输入",
                R.drawable.ui_lock,() -> ControlPin.setup(this,this::renderKeepingScroll)));
        addDivider(vehicle);
        vehicle.addView(settingRow("操作记录", "最近 20 条", R.drawable.ui_history, () -> openCloudSection(5)));
        addDivider(vehicle);
        vehicle.addView(settingRow("诊断日志", "查看与导出", R.drawable.ui_history,
                () -> startActivity(new Intent(this, DiagnosticsActivity.class))));
        addDivider(vehicle);
        vehicle.addView(settingRow("快捷控制排序", "", R.drawable.ui_flash, this::editShortcuts));
        addDivider(vehicle);
        add(vehicle, settingRow("保养提醒", "", R.drawable.ui_calendar,
                () -> startActivity(new Intent(this, MaintenanceActivity.class))), 3);
        addDivider(vehicle);
        vehicle.addView(settingRow("驾驶仪表", "手机 GPS", R.drawable.ui_speed, this::openDriving));
        add(content, vehicle, 10);
        add(content, centeredText("手机轨迹保存在本机，地址查询由系统提供。", 11, muted, false), 17);
        add(content, centeredText("1027EADO 安卓助手 " + installedVersion(), 11, muted, false), 6);
    }

    private void chooseVehicleAppearance() {
        appearancePage = true;
        tab = TAB_SETTINGS;
        openedTripId = null;
        syncPage = allTrips = false;
        render();
        if (!backdropRequested || backdrop == null) {
            backdropRequested = true;
            loadBackdrop(backdropChoice(), false);
        }
    }

    private String selectedBody() {
        return BodyChoice.valid(settings.getString("vehicleBody","standard"));
    }

    private void showAppearancePage() {
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.TRANSPARENT);
        if (appearancePreview == null) {
            appearancePreview = new VehiclePreview(this, paintDraft == null ? currentVehiclePaint() : paintDraft, night,selectedBody(),false);
            appearancePreview.setViewPreset(currentViewPreset());
        } else {
            ViewGroup parent = (ViewGroup) appearancePreview.getParent();
            if (parent != null) parent.removeView(appearancePreview);
        }
        stage.addView(appearancePreview, new FrameLayout.LayoutParams(-1, -1));
        content.addView(stage, new LinearLayout.LayoutParams(-1, dp(204)));
        LinearLayout models = card();
        models.addView(text("车模",16,ink,true));
        String saved = BodyChoice.valid(settings.getString("vehicleBody","standard"));
        for (int i=0;i<BodyChoice.KEYS.length;i+=2) {
            LinearLayout pair = row();
            for (int j=i;j<i+2;j++) {
                if (j==BodyChoice.KEYS.length) { pair.addView(new View(this),new LinearLayout.LayoutParams(0,1,1)); break; }
                String key = BodyChoice.KEYS[j];
                boolean chosen = key.equals(saved);
                TextView choice = centeredText((chosen ? "✓  " : "")+BodyChoice.title(key),14,chosen?primary:ink,chosen);
                choice.setBackground(ripple(chosen?soft:Color.TRANSPARENT,chosen?primary:line,13));
                choice.setSelected(chosen);
                choice.setOnClickListener(v -> {
                    if (key.equals(saved)) return;
                    settings.edit().putString("vehicleBody",key).apply();
                    releaseAppearancePreview();
                    renderKeepingScroll();
                });
                LinearLayout.LayoutParams tile = new LinearLayout.LayoutParams(0,dp(46),1);
                tile.setMargins(dp(3),0,dp(3),0); pair.addView(choice,tile);
            }
            add(models,pair,7);
        }
        add(models,text("仅更换外观，车况和控制仍对应已绑定车辆。",11,muted,false),9);
        add(content,models,8);

        LinearLayout backgrounds = card();
        LinearLayout backgroundHeading = row();
        backgroundHeading.addView(text("背景", 16, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        backgroundHeading.addView(text("左右滑动选择", 11, muted, false));
        backgrounds.addView(backgroundHeading);
        HorizontalScrollView gallery = new HorizontalScrollView(this);
        gallery.setHorizontalScrollBarEnabled(false);
        LinearLayout backgroundRow = row();
        for (int index = 0; index < BACKDROP_KEYS.length; index++) {
            final String key = BACKDROP_KEYS[index];
            LinearLayout tile = column();
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4), dp(4), dp(4), dp(5));
            ImageView thumbnail = image(R.drawable.ui_palette, primary);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setBackground(rounded(soft, null, 10));
            thumbnail.setClipToOutline(true);
            tile.addView(thumbnail, new LinearLayout.LayoutParams(dp(88), dp(60)));
            TextView label = centeredText(BACKDROP_NAMES[index], 10, ink, false);
            label.setMaxLines(1);
            label.setMinHeight(dp(22));
            add(tile, label, 2);
            tile.setContentDescription(BACKDROP_NAMES[index]);
            tile.setFocusable(true);
            tile.setOnClickListener(v -> {
                if ("photo".equals(key) && !backdropFile().getBaseFile().isFile()) chooseBackdrop();
                else loadBackdrop(key, true);
            });
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(96), -2);
            if (index + 1 < BACKDROP_KEYS.length) size.rightMargin = dp(7);
            backgroundRow.addView(tile, size);
            appearanceThumbnailViews.put(key, thumbnail);
            appearanceBackgroundTiles.put(key, tile);
        }
        gallery.addView(backgroundRow, new HorizontalScrollView.LayoutParams(-2, -2));
        add(backgrounds, gallery, 9);
        addDivider(backgrounds);
        backgrounds.addView(settingRow("从相册选择照片", "保存在本机", R.drawable.ui_camera, this::chooseBackdrop));
        add(content, backgrounds, 12);

        LinearLayout transparency = card();
        transparency.addView(text("透明度", 16, ink, true));
        add(transparency, transparencyControl("背景透明度", true), 5);
        add(transparency, transparencyControl("卡片透明度", false), 3);
        add(transparency, text("0%为完全显示，100%为完全透明；卡片透明度仅调整卡片和底栏背景。", 11, muted, false), 4);
        add(content, transparency, 11);

        LinearLayout paints = card();
        LinearLayout paintHeading = row();
        paintHeading.addView(text("车漆", 16, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        appearancePaintValue = textLink("调色板", this::choosePaint);
        appearancePaintValue.setContentDescription("打开车漆调色板");
        paintHeading.addView(appearancePaintValue);
        paints.addView(paintHeading);
        LinearLayout paintRow = row();
        for (int index = 0; index < PAINT_COLORS.length; index++) {
            final String color = PAINT_COLORS[index];
            LinearLayout tile = column();
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(2), dp(7), dp(2), dp(5));
            View sample = new View(this);
            sample.setBackground(rounded(Color.parseColor(color), line, 18));
            tile.addView(sample, new LinearLayout.LayoutParams(dp(32), dp(32)));
            TextView label = centeredText(PAINT_NAMES[index], 10, ink, false);
            label.setMaxLines(1);
            label.setAutoSizeTextTypeUniformWithConfiguration(9, 10, 1, TypedValue.COMPLEX_UNIT_SP);
            add(tile, label, 6);
            tile.setContentDescription(PAINT_NAMES[index] + "车漆");
            tile.setFocusable(true);
            tile.setOnClickListener(v -> setPaint(color));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
            if (index + 1 < PAINT_COLORS.length) size.rightMargin = dp(4);
            paintRow.addView(tile, size);
            appearancePaintTiles.put(color, tile);
        }
        add(paints, paintRow, 6);
        addDivider(paints);
        paints.addView(settingRow("自定义颜色", "点选或拖动调色", R.drawable.ui_palette, this::choosePaint));
        add(content, paints, 11);

        LinearLayout views = card();
        views.addView(sectionHeading("默认视角", "回到选定视角", () -> {
            if (appearancePreview != null) appearancePreview.setViewPreset(currentViewPreset());
        }));
        LinearLayout viewRow = row();
        String[] keys = {"front", "side"}, labels = {"侧前方", "侧面"};
        for (int index = 0; index < keys.length; index++) {
            final String preset = keys[index];
            TextView button = (TextView) segment(labels[index], preset.equals(currentViewPreset()), () -> {
                settings.edit().putString("vehicleViewPreset", preset).apply();
                if (appearancePreview != null) appearancePreview.setViewPreset(preset);
                refreshAppearanceSelections();
            });
            button.setMinHeight(dp(42));
            LinearLayout.LayoutParams size = weight();
            if (index + 1 < keys.length) size.rightMargin = dp(7);
            viewRow.addView(button, size);
            appearanceViewTiles.put(preset, button);
        }
        add(views, viewRow, 7);
        add(content, views, 11);
        updateAppearancePreview();
        loadAppearanceThumbnails();
    }

    private void updateAppearancePreview() {
        if (!appearancePage || !sessionReady) return;
        updateFullPageBackdrop();
        if (appearancePreview != null) {
            appearancePreview.setPaint(paintDraft == null ? currentVehiclePaint() : paintDraft);
            appearancePreview.applyNight(night);
            appearancePreview.setBackdropVisible(backdrop != null);
            appearancePreview.setVehicleState(VehicleSceneState.fromStatus(currentDashboardData(), dashboardIsStale()));
        }
        refreshAppearanceSelections();
    }

    private void refreshAppearanceSelections() {
        String backdropKey = backdropChoice(), color = currentVehiclePaint(), preset = currentViewPreset();
        if (appearancePaintValue != null) appearancePaintValue.setText("调色板");
        for (Map.Entry<String, View> entry : appearanceBackgroundTiles.entrySet()) {
            boolean selected = entry.getKey().equals(backdropKey);
            entry.getValue().setSelected(selected);
            entry.getValue().setBackground(ripple(selected ? soft : surface, selected ? primary : line, 14));
        }
        for (Map.Entry<String, View> entry : appearancePaintTiles.entrySet()) {
            boolean selected = entry.getKey().equals(color);
            entry.getValue().setSelected(selected);
            entry.getValue().setBackground(ripple(selected ? soft : surface, selected ? primary : line, 13));
        }
        for (Map.Entry<String, View> entry : appearanceViewTiles.entrySet()) {
            boolean selected = entry.getKey().equals(preset);
            TextView button = (TextView) entry.getValue();
            button.setSelected(selected);
            button.setTextColor(selected ? primary : ink);
            button.setBackground(ripple(selected ? soft : background, selected ? primary : line, 14));
        }
        for (Map.Entry<String, ImageView> entry : appearanceThumbnailViews.entrySet()) {
            Bitmap thumbnail = appearanceThumbnails.get(entry.getKey());
            if (thumbnail != null) {
                entry.getValue().setImageTintList(null);
                entry.getValue().setImageBitmap(thumbnail);
            }
        }
    }

    private void loadAppearanceThumbnails() {
        if (closed || appearanceThumbnailsLoading) return;
        List<String> missing = new ArrayList<>();
        for (String key : BACKDROP_KEYS) {
            if (!appearanceThumbnails.containsKey(key)
                    && (!"photo".equals(key) || backdropFile().getBaseFile().isFile())) missing.add(key);
        }
        if (missing.isEmpty()) return;
        appearanceThumbnailsLoading = true;
        files.execute(() -> {
            Map<String, Bitmap> ready = new HashMap<>();
            for (String key : missing) {
                try {
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inJustDecodeBounds = true;
                    try (InputStream input = openBackdropInput(key)) { BitmapFactory.decodeStream(input, null, options); }
                    if (options.outWidth <= 0 || options.outHeight <= 0) continue;
                    options.inJustDecodeBounds = false;
                    options.inSampleSize = 1;
                    while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 240) options.inSampleSize *= 2;
                    options.inPreferredConfig = Bitmap.Config.RGB_565;
                    try (InputStream input = openBackdropInput(key)) {
                        Bitmap bitmap = BitmapFactory.decodeStream(input, null, options);
                        if (bitmap != null) ready.put(key, bitmap);
                    }
                } catch (IOException | RuntimeException ignored) { }
            }
            main.post(() -> {
                if (closed) return;
                appearanceThumbnailsLoading = false;
                appearanceThumbnails.putAll(ready);
                if (appearancePage && sessionReady) refreshAppearanceSelections();
            });
        });
    }

    private InputStream openBackdropInput(String key) throws IOException {
        return "photo".equals(key) ? backdropFile().openRead()
                : getAssets().open("backdrops/" + ("default".equals(key) ? "AmberDunes" : key) + ".jpg");
    }

    private void confirmRestoreAppearance() {
        new AlertDialog.Builder(this).setTitle("恢复默认外观")
                .setMessage("将车模、背景、透明度、车漆和默认视角恢复为初始设置。")
                .setNegativeButton("取消", null).setPositiveButton("恢复", (dialog, which) -> {
                    settings.edit().remove("vehicleBody").putString("vehiclePaint", MODEL_REFERENCE_PAINT)
                            .putString("vehicleViewPreset", "front")
                            .putInt("backdropTransparency", 0).putInt("cardTransparency", 12).apply();
                    backdropTransparencyDraft = cardTransparencyDraft = -1;
                    if (backdropTransparencySlider != null) backdropTransparencySlider.setProgress(0);
                    if (cardTransparencySlider != null) cardTransparencySlider.setProgress(12);
                    applyAppearanceTransparency();
                    if (appearancePreview != null) {
                        appearancePreview.setPaint(MODEL_REFERENCE_PAINT);
                        appearancePreview.resetView();
                    }
                    releaseAppearancePreview();
                    renderKeepingScroll();
                    loadBackdrop("default", true);
                }).show();
    }

    private void releaseAppearancePreview() {
        if (appearancePreview == null) return;
        ViewGroup parent = (ViewGroup) appearancePreview.getParent();
        if (parent != null) parent.removeView(appearancePreview);
        appearancePreview.release();
        appearancePreview = null;
    }

    private Switch compactSwitch(String label, boolean checked) {
        Switch value = new Switch(this);
        value.setText(label);
        value.setTextColor(ink);
        value.setTextSize(14);
        value.setMinHeight(dp(46));
        value.setChecked(checked);
        return value;
    }

    private void showSync() {
        LinearLayout panel = card();
        panel.addView(text("车机轨迹同步", 19, ink, true));
        add(panel, text("让车机加入手机热点，或让两端连接同一 Wi-Fi，然后打开车机里的热点同步。", 14, muted, false), 8);
        EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setTextColor(ink);
        address.setHintTextColor(muted);
        address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        address.setText(typedAddress);
        address.setHint("车机 IP:端口或二维码地址");
        address.setContentDescription("车机 IP 和端口");
        address.setSelectAllOnFocus(true);
        address.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                typedAddress = value.toString();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        add(panel, address, 12);
        TextView find = action("查找车机", this::discoverCars, false);
        TextView scan = action("扫车机二维码", () -> startActivityForResult(
                new Intent(this, CarQrScannerActivity.class), SCAN_CAR_QR), false);
        TextView connect = action(sync.hasRememberedPairing() ? "立即同步" : "开始配对",
                this::runPrimarySyncAction, true);
        find.setEnabled(!syncBusy);
        scan.setEnabled(!syncBusy);
        connect.setEnabled(!syncBusy);
        add(panel, actions(find, scan), 10);
        add(panel, syncBusy ? action("停止", this::cancelSync, false) : connect, 9);
        syncStatus = text(syncMessage.isEmpty()
                ? sync.hasRememberedPairing() ? "已配对" : "尚未配对" : syncMessage, 14, muted, false);
        add(panel, syncStatus, 13);
        if (pendingPairCode != null) {
            TextView code = text(pendingPairCode, 32, primary, true);
            code.setLetterSpacing(0.14f);
            add(panel, code, 6);
            add(panel, text("核对车机上的六位码，先在车机上点允许。", 14, muted, false), 4);
            TextView confirm = action("车机已确认", this::confirmPairing, true);
            confirm.setEnabled(!syncBusy);
            TextView restart = action("重新配对", () -> {
                pendingPairCode = null;
                runPrimarySyncAction();
            }, false);
            restart.setEnabled(!syncBusy);
            add(panel, actions(restart, confirm), 9);
        }
        if (sync.hasRememberedPairing()) {
            TextView forget = action("解除手机配对", this::confirmForget, false);
            forget.setEnabled(!syncBusy);
            add(panel, forget, 10);
        }
        add(content, panel, 0);

        LinearLayout help = card();
        help.addView(text("首次配对", 16, ink, true));
        add(help, text("车机每次只配对一台手机。若车机已和 iPhone 配对，切换到安卓手机时请在车机端解除旧配对，再核对六位码。", 14, muted, false), 7);
        add(content, help, 13);
    }

    private void cancelSync() {
        sync.cancel();
        syncBusy = false;
        pendingPairCode = null;
        syncMessage = "已停止连接。";
        rerenderSync();
    }

    private void discoverCars() {
        if (syncBusy) return;
        syncBusy = true;
        syncMessage = "正在查找车机…";
        render();
        sync.discover(callback(found -> {
            syncBusy = false;
            if (found.isEmpty()) {
                syncMessage = "暂未发现车机，可填写车机页面显示的地址。";
            } else if (found.size() == 1) {
                typedAddress = found.get(0).address;
                syncMessage = "已找到车机。";
            } else {
                List<String> labels = new ArrayList<>();
                for (HotspotSyncClient.Endpoint endpoint : found) {
                    labels.add(endpoint.name + " · " + endpoint.address);
                }
                new AlertDialog.Builder(this).setTitle("选择车机")
                        .setItems(labels.toArray(new String[0]), (d, which) -> {
                            typedAddress = found.get(which).address;
                            syncMessage = "已选车机。";
                            render();
                        }).setNegativeButton("取消", null).show();
                syncMessage = "发现 " + found.size() + " 台车机。";
            }
            rerenderSync();
        }, false));
    }

    private void runPrimarySyncAction() {
        if (syncBusy) return;
        if (pendingPairCode != null) {
            confirmPairing();
            return;
        }
        String address = typedAddress.trim();
        String fromQr = carQrAddress(address);
        if (fromQr != null) address = fromQr;
        if (sync.hasRememberedPairing()) {
            resumeAndSync(address.isEmpty() ? null : address, false);
        } else if (address.isEmpty()) {
            setSyncMessage("请先查找车机，或填写车机显示的 IP 和端口。");
        } else {
            syncBusy = true;
            syncMessage = "正在连接车机…";
            rerenderSync();
            sync.pair(address, callback(pair -> {
                syncBusy = false;
                typedAddress = pair.address;
                pendingPairCode = pair.code;
                syncMessage = "请在车机端核对并确认配对。";
                rerenderSync();
            }, false));
        }
    }

    private void confirmPairing() {
        if (syncBusy) return;
        syncBusy = true;
        syncMessage = "正在验证配对…";
        rerenderSync();
        sync.confirmPairing(callback(result -> {
            pendingPairCode = null;
            lastAutoAttempt = SystemClock.elapsedRealtime();
            startSync(false);
        }, false));
    }

    private void resumeAndSync(String address, boolean automatic) {
        syncBusy = true;
        lastAutoAttempt = SystemClock.elapsedRealtime();
        if (!automatic) {
            syncMessage = "正在连接车机…";
            rerenderSync();
        }
        sync.resume(address, callback(result -> startSync(automatic), automatic));
    }

    private void startSync(boolean automatic) {
        if (!automatic) {
            syncMessage = "正在同步行程…";
            rerenderSync();
        }
        sync.sync((bytes, name, source) -> store().importGpx(bytes, name, source),
                callback(result -> {
                    syncBusy = false;
                    syncMessage = result.message;
                    DiagnosticJournal.record(DiagnosticJournal.SYNC,"成功","同步完成，接收 " + result.received + " 趟");
                    if (!automatic) showToast("已接收 " + result.received + " 趟");
                    if (!automatic || result.received > 0) refreshTrips();
                    rerenderSync();
                }, automatic));
    }

    private void maybeAutoSync() {
        long now = SystemClock.elapsedRealtime();
        if (syncPage || syncBusy || pendingPairCode != null || !settings.getBoolean("autoSync", true)
                || !sync.hasRememberedPairing() || now - lastAutoAttempt < AUTO_SYNC_INTERVAL) return;
        lastAutoAttempt = now;
        resumeAndSync(null, true);
    }

    private <T> HotspotSyncClient.Callback<T> callback(Consumer<T> success, boolean silent) {
        return new HotspotSyncClient.Callback<T>() {
            @Override public void onSuccess(T value) { if (!closed) success.accept(value); }
            @Override public void onError(Exception error) {
                if (closed) return;
                syncBusy = false;
                DiagnosticJournal.record(DiagnosticJournal.SYNC,"异常","车机同步未完成");
                if (silent) {
                    syncMessage = "等待连接车机";
                } else {
                    String detail = error.getMessage();
                    syncMessage = detail == null || detail.trim().isEmpty() ? "同步未完成，请检查车机连接。" : detail;
                }
                rerenderSync();
            }
        };
    }

    private void confirmForget() {
        new AlertDialog.Builder(this).setTitle("解除手机配对")
                .setMessage("解除后，本机已保存的行程仍可查看。重新同步时也需要在车机端解除原手机配对。")
                .setNegativeButton("取消", null).setPositiveButton("解除", (dialog, which) -> {
                    try {
                        sync.forgetPairing();
                        pendingPairCode = null;
                        syncMessage = "本机配对已解除。";
                        render();
                    } catch (IllegalStateException error) {
                        showToast(error.getMessage());
                    }
                }).show();
    }

    private void setSyncMessage(String message) {
        syncMessage = message;
        if (syncStatus != null) syncStatus.setText(message);
    }

    private void rerenderSync() { if (syncPage) render(); }

    private void openSync() {
        appearancePage = false;
        syncPage = true;
        openedTripId = null;
        render();
    }

    private void toggleRecording() {
        PhoneTrackService.Snapshot state = PhoneTrackService.snapshot();
        if (state.recording || state.starting) {
            PhoneTrackService.stop(this);
            lastRecorderStatus = "";
            main.postDelayed(this::refreshTrips, 500);
            return;
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST_LOCATION);
            return;
        }
        startRecordingAfterPermission();
    }

    private void startRecordingAfterPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !settings.getBoolean("askedNotifications", false)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            settings.edit().putBoolean("askedNotifications", true).apply();
            waitingForNotificationPermission = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        } else if (!PhoneTrackService.start(this)) {
            showToast("请开启手机定位，并授权精确位置。");
        }
        updateSpeed();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_LOCATION) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                startRecordingAfterPermission();
            } else {
                showToast("记录轨迹需要精确位置。");
            }
        } else if (request == REQUEST_NOTIFICATIONS && waitingForNotificationPermission) {
            waitingForNotificationPermission = false;
            if (!PhoneTrackService.start(this)) showToast("手机定位暂不可用。");
            updateSpeed();
        }
    }

    private void updateSpeed() {
        PhoneTrackService.Snapshot current = PhoneTrackService.snapshot();
        String state = nonnull(current.status);
        if (!state.equals(lastRecorderStatus)) {
            boolean returningToIdle = visible && !current.recording && !current.starting && !lastRecorderStatus.isEmpty();
            lastRecorderStatus = state;
            if (returningToIdle) refreshTrips();
        }
        if (dashboardPhoneSpeed != null) dashboardPhoneSpeed.setText(current.speedKnown
                ? String.format(Locale.CHINA, "%.0f km/h", current.speedKmh) : "—");
        if (speedText != null) speedText.setText(current.speedKnown ? String.format(Locale.CHINA, "%.0f", current.speedKmh) : "—");
        if (speedLabel == null || recordButton == null) return;
        if (current.recording || current.starting) {
            String label = state.isEmpty() ? "正在获取定位" : state;
            if (current.recording && current.pointCount > 0) label += " · " + current.pointCount + " 个轨迹点";
            speedLabel.setText(label);
            recordButton.setText("停止并保存");
        } else {
            speedLabel.setText(state.isEmpty() ? "开始记录后使用手机 GPS" : state);
            recordButton.setText("开始记录");
        }
    }

    private void refreshTrips() {
        if (closed) return;
        runFile(() -> {
            List<TripStore.Trip> loaded = store().list();
            main.post(() -> {
                if (closed) return;
                boolean changed = !tripsLoaded || trips.size() != loaded.size();
                for (int index = 0; !changed && index < loaded.size(); index++) {
                    changed = !loaded.get(index).id.equals(trips.get(index).id);
                }
                if (!changed) return;
                tripsLoaded = true;
                trips = loaded;
                if (openedTripId != null && findTrip(openedTripId) == null) openedTripId = null;
                if (!syncPage && tab != TAB_SETTINGS) render();
            });
        }, "读取行程失败");
    }

    private synchronized TripStore store() throws IOException {
        if (store == null) store = new TripStore(getApplicationContext());
        return store;
    }

    private void chooseExport(TripStore.Trip trip) {
        exportingTripId = trip.id;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/gpx+xml")
                .putExtra(Intent.EXTRA_TITLE, "1027EADO-" + date(trip.startedAtMs, "yyyyMMdd-HHmmss") + ".gpx");
        startActivityForResult(intent, EXPORT_GPX);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SESSION_LOGIN) {
            waitingForLogin = false;
            sessionReady = false;
            if (result != RESULT_OK) finish();
            return;
        }
        if (request == SCAN_CAR_QR) {
            if (result == RESULT_OK && data != null && !syncBusy) {
                String address = carQrAddress(data.getStringExtra(CarQrScannerActivity.EXTRA_QR_CODE));
                if (address != null) {
                    typedAddress = address;
                    syncMessage = "已读取车机地址，请确认后连接。";
                    rerenderSync();
                }
            }
            return;
        }
        if (request == CHOOSE_BACKDROP) {
            if (result == RESULT_OK && data != null && data.getData() != null) saveBackdrop(data.getData());
            return;
        }
        if (request != EXPORT_GPX) return;
        String exporting = exportingTripId;
        exportingTripId = null;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (exporting != null) {
            runFile(() -> {
                byte[] bytes = store().exportGpx(exporting);
                try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                    if (output == null) throw new IOException("文件无法写入");
                    output.write(bytes);
                }
                main.post(() -> showToast("GPX 已导出"));
            }, "导出 GPX 失败");
        }
    }

    private void confirmDelete(TripStore.Trip trip) {
        new AlertDialog.Builder(this).setTitle("删除这趟行程？")
                .setMessage(timestamp(trip.startedAtMs) + " · " + kilometers(trip.distanceMeters))
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    runFile(() -> {
                        if (!store().delete(trip.id)) throw new IOException("行程已移除");
                        main.post(() -> {
                            if (closed) return;
                            openedTripId = null;
                            refreshTrips();
                        });
                    }, "删除失败");
                }).show();
    }

    private boolean lookUpAddresses() { return true; }

    private void resolveAddress(TripStore.Point point, TextView display, boolean requested) {
        String key = coordinates(point);
        String cached = addresses.get(key);
        if (cached != null) {
            display.setText(cached);
            return;
        }
        if (!addressesAvailable) {
            if (requested) {
                display.setText(key);
                showToast("本机暂无可用的地址解析服务");
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        Long previous = lookupStarted.get(key);
        if (previous != null && (previous == Long.MAX_VALUE || !requested && now - previous < 120_000L)) return;
        lookupStarted.put(key, Long.MAX_VALUE);
        display.setText("正在解析地址…");
        geocoding.execute(() -> {
            String result = null;
            try {
                List<Address> matches = new Geocoder(getApplicationContext(), Locale.SIMPLIFIED_CHINESE)
                        .getFromLocation(point.latitude, point.longitude, 1);
                if (matches != null && !matches.isEmpty()) result = matches.get(0).getAddressLine(0);
            } catch (IOException | RuntimeException ignored) {}
            final String text = result;
            main.post(() -> {
                if (closed) return;
                boolean found = text != null && !text.trim().isEmpty();
                lookupStarted.put(key, SystemClock.elapsedRealtime());
                if (found) {
                    addresses.put(key, text);
                    updateRouteLabels();
                }
                if (display.isAttachedToWindow()) display.setText(found ? text : key);
                else if (found && !syncPage && (tab == TAB_HOME || openedTripId != null)) render();
                if (requested && !found) showToast("暂未查到地址");
            });
        });
    }

    private void openMap(TripStore.Point point, String name) { openMap(this,point,name); }
    static void openMap(android.app.Activity host,TripStore.Point point, String name) {
        String lat = Double.toString(point.latitude);
        String lon = Double.toString(point.longitude);
        Uri amap = new Uri.Builder().scheme("androidamap").authority("viewMap")
                .appendQueryParameter("sourceApplication", "1027EADO")
                .appendQueryParameter("poiname", name)
                .appendQueryParameter("lat", lat)
                .appendQueryParameter("lon", lon)
                .appendQueryParameter("dev", "1").build();
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, amap).setPackage("com.autonavi.minimap"));
        } catch (ActivityNotFoundException unavailable) {
            Uri geo = Uri.parse("geo:" + lat + "," + lon + "?q=" + lat + "," + lon + "(" + Uri.encode(name) + ")");
            try {
                host.startActivity(new Intent(Intent.ACTION_VIEW, geo));
            } catch (ActivityNotFoundException noMap) {
                new AlertDialog.Builder(host).setTitle(name).setMessage(coordinates(point))
                        .setPositiveButton("关闭", null).show();
            }
        }
    }

    private TripStore.Trip newestCarTrip() {
        TripStore.Trip newest = null;
        for (TripStore.Trip trip : trips) {
            if (TripStore.SOURCE_CAR.equals(trip.source) && (newest == null || trip.endedAtMs > newest.endedAtMs)) {
                newest = trip;
            }
        }
        return newest;
    }

    private TripStore.Trip findTrip(String id) {
        for (TripStore.Trip trip : trips) if (trip.id.equals(id)) return trip;
        return null;
    }

    private static TripStore.Point endpoint(TripStore.Trip trip, boolean first) {
        List<TripStore.Point> points = trip.points;
        return points.isEmpty() ? null : points.get(first ? 0 : points.size() - 1);
    }

    private String knownAddress(TripStore.Point point, String fallback) {
        String address = addresses.get(coordinates(point));
        return address == null ? fallback : address;
    }

    private void runFile(FileTask action, String failure) {
        files.execute(() -> {
            try {
                action.run();
            } catch (Exception error) {
                main.post(() -> {
                    if (closed) return;
                    String message = error.getMessage();
                    showToast(message == null || message.isEmpty() ? failure : failure + " · " + message);
                });
            }
        });
    }

    private interface FileTask { void run() throws Exception; }

    private View bottomBar() {
        LinearLayout nav = row();
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(dp(5), dp(5), dp(5), dp(5));
        nav.setBackground(panelBackground(night ? 0xff1d3042 : Color.WHITE, line, 21));
        nav.setElevation(dp(3));
        String[] labels = {"车辆", "记录", "设置"};
        int[] icons = {R.drawable.ui_car, R.drawable.ui_history, R.drawable.ui_settings};
        for (int index = 0; index < labels.length; index++) {
            final int requested = index;
            boolean selected = tab == index;
            LinearLayout item = column();
            item.setGravity(Gravity.CENTER);
            item.setBackground(ripple(selected ? soft : Color.TRANSPARENT, null, 16));
            item.addView(image(icons[index], selected ? primary : muted), new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView label = centeredText(labels[index], 10, selected ? primary : muted, selected);
            add(item, label, 2);
            item.setSelected(selected);
            item.setContentDescription(labels[index]);
            item.setOnClickListener(v -> switchTab(requested));
            item.setFocusable(true);
            nav.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        return nav;
    }

    private void switchTab(int destination) {
        if (destination == TAB_HOME && vehiclePreview != null) {
            vehiclePreview.setViewPreset(currentViewPreset());
            vehiclePreview.requestEntry();
        }
        if (destination != tab) pauseRecentCameraPreview();
        if (destination != tab) finishManagingTrips();
        appearancePage = false;
        tab = destination;
        openedTripId = null;
        syncPage = false;
        allTrips = false;
        if (destination == TAB_HOME) restoreDashboardCache();
        render();
        if (destination == TAB_HOME) requestDashboard(false);
    }

    private ImageView image(int resource, Integer tint) {
        ImageView view = new ImageView(this);
        view.setImageResource(resource);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (tint != null) view.setImageTintList(ColorStateList.valueOf(tint));
        return view;
    }

    private View iconButton(int resource, String label, Runnable operation) {
        FrameLayout touch = new FrameLayout(this);
        touch.setMinimumWidth(dp(44));
        touch.setMinimumHeight(dp(44));
        touch.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        ImageView icon = image(resource, ink);
        icon.setPadding(dp(8), dp(8), dp(8), dp(8));
        icon.setBackground(ripple(surface, null, 20));
        touch.addView(icon, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        touch.setOnClickListener(v -> operation.run());
        touch.setContentDescription(label);
        touch.setFocusable(true);
        return touch;
    }

    private TextView centeredText(String value, int size, int color, boolean bold) {
        TextView view = text(value, size, color, bold);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private TextView textLink(String label, Runnable operation) {
        TextView view = text(label, 11, primary, true);
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        view.setMinHeight(dp(36));
        view.setPadding(dp(6), 0, 0, 0);
        view.setOnClickListener(v -> operation.run());
        view.setFocusable(true);
        return view;
    }

    private LinearLayout sectionHeading(String title, String link, Runnable operation) {
        LinearLayout row = row();
        row.addView(text(title, 16, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(textLink(link, operation));
        return row;
    }

    private View statusPill(String label, int symbol, boolean highlighted) {
        LinearLayout row = row();
        row.setPadding(dp(7), dp(4), dp(8), dp(4));
        row.setBackground(rounded(highlighted ? soft : surface, highlighted ? primary : null, 14));
        row.addView(image(symbol, highlighted ? primary : muted), new LinearLayout.LayoutParams(dp(12), dp(12)));
        TextView value = text(label, 11, highlighted ? (night ? 0xffffbf78 : 0xffa44914) : ink, true);
        value.setSingleLine(true);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        size.leftMargin = dp(4);
        row.addView(value, size);
        return row;
    }

    private View dashboardMetric(String value, String label, int symbol) {
        LinearLayout cell = column();
        cell.setGravity(Gravity.CENTER);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView reading = centeredText(value, 18, ink, true);
        reading.setMaxLines(1);
        reading.setAutoSizeTextTypeUniformWithConfiguration(11, 18, 1, TypedValue.COMPLEX_UNIT_SP);
        cell.addView(reading);
        add(cell, metricCaption(label, symbol), 4);
        return cell;
    }

    private View metricCaption(String label, int symbol) {
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER);
        row.addView(image(symbol, muted), new LinearLayout.LayoutParams(dp(10), dp(10)));
        TextView value = text(label, 11, muted, false);
        value.setSingleLine(true);
        value.setAutoSizeTextTypeUniformWithConfiguration(9,11,1,TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        size.leftMargin = dp(3);
        row.addView(value, size);
        return row;
    }

    private View quickTile(String label, int symbol, int color, Runnable operation) {
        LinearLayout tile = column();
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(3), dp(6), dp(3), dp(6));
        tile.setBackground(ripple(night ? 0xff203244 : 0xfff4f7fb, null, 13));
        ImageView icon = controlIcon(symbol, color);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(33), dp(33)));
        TextView caption = centeredText(label, 11, ink, true);
        caption.setSingleLine(true);
        caption.setAutoSizeTextTypeUniformWithConfiguration(9,11,1,TypedValue.COMPLEX_UNIT_SP);
        add(tile,caption,5);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(68), 1);
        size.leftMargin = size.rightMargin = dp(3);
        tile.setLayoutParams(size);
        tile.setOnClickListener(v -> operation.run());
        tile.setFocusable(true);
        tile.setContentDescription(label + "，打开确认页");
        return tile;
    }

    private ImageView controlIcon(int symbol, int color) {
        ImageView icon = image(symbol, color);
        icon.setPadding(dp(7), dp(7), dp(7), dp(7));
        icon.setBackground(rounded(night ? 0xff314563 : Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)), null, 11));
        return icon;
    }

    private View closeAndLockEntry() {
        LinearLayout row = row();
        row.setMinimumHeight(dp(62));
        row.setPadding(0, dp(7), 0, dp(7));
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(33), dp(33));
        iconSize.rightMargin = dp(11);
        row.addView(controlIcon(R.drawable.ui_car_lock, primary), iconSize);
        LinearLayout labels = column();
        labels.addView(text("一键收车", 14, ink, true));
        add(labels, text("关车窗 → 关天窗 → 锁车", 11, muted, false), 4);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(image(R.drawable.ui_chevron, primary), new LinearLayout.LayoutParams(dp(18), dp(18)));
        row.setOnClickListener(v -> openQuickCommand("CloseAndLock"));
        row.setContentDescription("一键收车，关车窗、关天窗、锁车，打开确认页");
        row.setFocusable(true);
        return row;
    }

    private View segment(String label, boolean selected, Runnable operation) {
        TextView value = centeredText(label, 12, selected ? ink : muted, selected);
        value.setMinHeight(dp(31));
        value.setPadding(dp(4), dp(5), dp(4), dp(5));
        value.setBackground(ripple(selected ? surface : Color.TRANSPARENT, null, 16));
        value.setOnClickListener(v -> operation.run());
        return value;
    }

    private TextView compactPrimary(String label, int icon, Runnable operation, boolean filled) {
        TextView value = action(label, operation, filled);
        value.setTextSize(13);
        value.setMinHeight(dp(40));
        value.setBackground(ripple(filled ? primary : night ? soft : 0xffc2d3f5, null, 24));
        value.setTextColor(filled ? Color.WHITE : ink);
        android.graphics.drawable.Drawable drawable = getDrawable(icon).mutate();
        drawable.setTint(filled ? Color.WHITE : ink);
        drawable.setBounds(0, 0, dp(16), dp(16));
        value.setCompoundDrawables(drawable, null, null, null);
        value.setCompoundDrawablePadding(dp(6));
        value.setPadding(dp(16), dp(6), dp(16), dp(6));
        return value;
    }

    private View settingRow(String title, String detail, int symbol, Runnable operation) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(46));
        ImageView icon = image(symbol, primary);
        icon.setPadding(dp(6), dp(6), dp(6), dp(6));
        icon.setBackground(rounded(soft, null, 9));
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(29), dp(29));
        iconSize.rightMargin = dp(9);
        row.addView(icon, iconSize);
        row.addView(text(title, 14, ink, false), new LinearLayout.LayoutParams(0, -2, 1));
        if (!detail.isEmpty()) row.addView(text(detail, 11, muted, false), wrapWidth(7));
        row.addView(image(R.drawable.ui_chevron, muted), new LinearLayout.LayoutParams(dp(15), dp(15)));
        row.setOnClickListener(v -> operation.run());
        row.setFocusable(true);
        return row;
    }

    private void addDivider(LinearLayout parent) {
        View divider = new View(this);
        divider.setBackgroundColor(line);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(.5f));
        size.topMargin = dp(3);
        size.bottomMargin = dp(3);
        parent.addView(divider, size);
    }

    private View metric(String value, String label, float weight) {
        LinearLayout cell = column();
        cell.setPadding(0, 0, dp(5), 0);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, -2, weight));
        cell.addView(text(value, 18, ink, true));
        add(cell, text(label, 12, muted, false), 3);
        return cell;
    }

    private TextView action(String label, Runnable action, boolean filled) {
        TextView view = text(label, 14, filled ? (night ? Color.BLACK : Color.WHITE) : primary, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        view.setMinHeight(dp(44));
        view.setBackground(ripple(filled ? primary : soft, null, 14));
        view.setFocusable(true);
        view.setOnClickListener(item -> action.run());
        return view;
    }

    private LinearLayout actions(View first, View second) {
        LinearLayout row = row();
        LinearLayout.LayoutParams left = weight();
        left.rightMargin = dp(8);
        row.addView(first, left);
        row.addView(second, weight());
        return row;
    }

    private LinearLayout card() {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(11), dp(14), dp(11));
        card.setBackground(panelBackground(surface, line, 19));
        return card;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView textView = new TextView(this);
        textView.setText(value);
        textView.setTextSize(size);
        textView.setTextColor(color);
        if (bold) textView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return textView;
    }

    private GradientDrawable rounded(int fill, Integer border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (border != null) shape.setStroke(dp(1), border);
        return shape;
    }

    private RippleDrawable ripple(int fill, Integer border, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(night ? 0x29FFFFFF : 0x24126ADD),
                rounded(fill, border, radius), rounded(Color.WHITE, null, radius));
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(top);
        parent.addView(child, size);
    }

    private LinearLayout.LayoutParams wrapWidth(int right) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        size.rightMargin = dp(right);
        return size;
    }

    private static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private int dp(float value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    private void showToast(String text) { if (!closed) Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
    private static String nonnull(String text) { return text == null ? "" : text; }

    private String installedVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { return ""; }
    }

    static String timestamp(long millis) { return millis > 0 ? date(millis, "yyyy-MM-dd HH:mm:ss") : "时间未知"; }
    private static String date(long millis, String format) {
        SimpleDateFormat formatter = new SimpleDateFormat(format, Locale.CHINA);
        formatter.setTimeZone(CHINA);
        return formatter.format(new Date(millis));
    }
    private static String coordinates(TripStore.Point point) {
        return String.format(Locale.US, "%.6f, %.6f", point.latitude, point.longitude);
    }
    private static String kilometers(double meters) {
        return String.format(Locale.CHINA, "%.1f km", meters / 1000.0);
    }
    private static String duration(long ms) {
        if (ms < 60_000) return ms / 1000 + " 秒";
        long minutes = ms / 60_000;
        return minutes >= 60 ? minutes / 60 + " 小时 " + minutes % 60 + " 分" : minutes + " 分钟";
    }
    private static String sourceName(String type) {
        if (TripStore.SOURCE_CAR.equals(type)) return "车机行程";
        if (TripStore.SOURCE_PHONE.equals(type)) return "手机轨迹";
        return "导入轨迹";
    }
}
