package cn.eado1027.track;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.graphics.drawable.Drawable;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** One home surface, one fixed startup sequence, and one integrated GPS recorder. */
public final class LauncherActivity extends Activity {
    private static final int FG_LOCATION = 1028;
    private static final int AUDIO_RHYTHM = 1029;
    private static final int CAR_READ = 1030;
    private TextView instrumentStatus;
    private int BG = 0xFFF2F5F8;
    private int WHITE = 0xFF1D2E3A, MUTED = 0xFF6B808D, CYAN = 0xFF167E82;
    private boolean night;
    private ThemeController themes;
    private DesktopPager pager;
    private MusicPlayerView playerPage;
    private final java.util.ArrayList<Runnable> themeBindings = new java.util.ArrayList<>();
    private int permanentThemeBindings;
    private static final int LYRICS_FILE = 3101, LYRICS_DIRECTORY = 3102, JADE_WALLPAPER = 3103;
    private final Handler main = new Handler(Looper.getMainLooper());
    private EmbeddedNavigationView navigation;
    private AmapHomeWidget amapHomeWidget;
    private AmapFloatingMap floatingMap;
    private boolean floatingMapRequired;
    private TextView mapAction;
    private static final int MAP_AUTH = 3104;
    private View floatingMapBounds;
    private FrameLayout contentRoot;
    private AlertDialog sheetOverMap;
    private boolean waitingForSettingsFocus;
    private final Runnable restoreMapAfterSettings = () -> {
        waitingForSettingsFocus = false;
        updateFloatingMap();
    };
    private FrameLayout mapPanel;
    private static final String NATIVE_MAP_PANEL = "amap-native-panel";
    private ExternalMusicController music;
    private NavigationAudioDucking navigationAudio;
    private MusicRhythmController rhythm;
    private MusicRhythmView homeRhythm;
    private SteeringWheelController steering;
    private Engine carEngine;
    private TextView rearObservation;
    private TextView driveRadarStatus;
    private ReverseFlashSwitch reverseFlashSwitch;
    private CarEventFlashView eventFlash;
    private final CarEventVoice.PlaybackDucking vehicleVoiceDucking = new CarEventVoice.PlaybackDucking() {
        @Override public boolean begin() {
            if (music == null) return false;
            int contentType = music.navigationDuckingContentType();
            if (navigationAudio != null && contentType != 0) {
                navigationAudio.setKuwoPlaybackType(contentType);
                navigationAudio.setVehicleVoiceActive(true);
                return true;
            }
            ExternalMusicController.State state = music.getState();
            return state != null && state.playingKnown && state.playing;
        }
        @Override public void end() {
            if (navigationAudio != null) navigationAudio.setVehicleVoiceActive(false);
        }
    };
    private final Engine.Listener carEngineListener = new Engine.Listener() {
        @Override public void onState(CarState.Snapshot state) {
            if (resumed && clockPanel != null && pager != null && !pager.isPlayerVisible())
                clockPanel.vehicleEvent(state);
        }
        @Override public void onEvent(Events.Event event, CarState.Snapshot state) {
            if (event == null) return;
            if (!resumed && !vehicleScreenActive()) {
                android.util.Log.i("EadoCarEventVoice", "Skipped event=" + event.key + " reason=screen_inactive");
                return;
            }
            if (eventVoiceEnabled()) {
                android.util.Log.i("EadoCarEventVoice", "Dispatch event=" + event.key);
                CarEventVoice.speak(LauncherActivity.this, event, state, text -> {
                    if (eventVoiceEnabled()) showEventSpeechPrompt(event, text);
                }, vehicleVoiceDucking);
            } else {
                android.util.Log.i("EadoCarEventVoice", "Skipped event=" + event.key + " reason=voice_disabled");
                if (LauncherPreferences.prefs(LauncherActivity.this)
                        .getBoolean("car-event-cue-enabled", DesktopFullscreen.hasVehicleBar())) {
                    CarEventCue.play(LauncherActivity.this, event);
                }
            }
        }
        @Override public void onDoorsCleared() {
            if (eventFlash != null) eventFlash.clearDoorOnly();
        }
        @Override public void onBeltsCleared() {
            if (eventFlash != null) eventFlash.clearBeltOnly();
        }
        @Override public void onReverseEntered() {
            if (eventFlash != null) eventFlash.clear();
        }
        @Override public void onStatus(String status) { }
    };
    private DesktopStartupController startup;
    private TextView editHint;
    private TextView conditionsInfo, conditionsSource;
    private LocalConditionsController conditions;
    private DockRibbonDrawable dockRibbon;
    private HomeAmbientDrawable homeAmbient;
    private WidgetWorkspace workspace;
    private LinearLayout editHeader;
    private JadePanel clockPanel;
    private DesktopMusicView musicPanel;
    private boolean resumed;
    private boolean embeddingStartedAfterSequence;
    private boolean pendingStartupAgain;
    private boolean pendingEventVoicePreview;
    private final Runnable playEventVoicePreview = this::playPendingEventVoicePreview;
    private boolean lastLayoutSaved = true;
    private AlertDialog settingsDialog;
    private TextView themeStatus;
    private long desktopSessionOwner;
    private String configuredMap = "", configuredMusic = "";
    private Boolean lastMapNight;
    private boolean navigationThemeReady;
    private final Runnable retryNavigationTheme = () -> syncNavigationTheme(true);
    private final Runnable restoreVehicleBar = () -> {
        if (resumed && hasWindowFocus()) DesktopFullscreen.showVehicleBar(this);
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateStatus();
            if (instrumentStatus!=null && clockPanel!=null)
                setTextIfChanged(instrumentStatus, clockPanel.readerStatus());
            if (driveRadarStatus != null) setTextIfChanged(driveRadarStatus, carEngine.driveRadarStatus());
            if (rearObservation != null) setTextIfChanged(rearObservation, carEngine.rearObservation());
            if (reverseFlashSwitch != null) reverseFlashSwitch.refresh();
            if (resumed) main.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L);
        }
    };

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(DesktopFullscreen.vehicleTypography(base));
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        DesktopFullscreen.fitVehicleBar(this);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        DesktopFullscreen.apply(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
        startup = DesktopStartupController.get(this);
        VehiclePageLauncher.captureOriginalHome(this);
        boolean forcedHome = getIntent() != null && getIntent().getBooleanExtra(
                DesktopReturnBallService.EXTRA_FORCE_DESKTOP, false);
        boolean restoringHome = getIntent() != null && getIntent().getBooleanExtra(
                DesktopStartupController.EXTRA_RESTORE_DESKTOP, false);
        startup.onDesktopCreated(saved != null || restoringHome, forcedHome);
        themes = new ThemeController(this, theme -> { applyTheme(theme.night); renderThemeStatus(theme); });
        night = themes.isNight();
        updatePalette();
        // Only the fresh-install default changes. A previously paused recorder stays paused.
        SharedPreferences track = cn.eado1027.track.Settings.prefs(this);
        if (!track.contains(cn.eado1027.track.Settings.ENABLED)) {
            track.edit().putBoolean(cn.eado1027.track.Settings.ENABLED, true).commit();
        }
        desktopSessionOwner = DesktopSession.begin(this);
        music = new ExternalMusicController(this, state -> runOnUiThread(() -> renderMusic(state)));
        if (Build.VERSION.SDK_INT >= 26) navigationAudio = new NavigationAudioDucking(this);
        rhythm = new MusicRhythmController(this, frame -> runOnUiThread(() -> renderRhythm(frame)));
        steering = new SteeringWheelController(this, new SteeringWheelController.Host() {
            @Override public boolean onSteeringWheelAction(SteeringWheelPolicy.Action action) {
                return handleSteeringAction(action);
            }
            @Override public boolean canHandleConfirmationKey() {
                return canPlayPauseWithConfirmationKey();
            }
        });
        carEngine = Engine.get(this);
        carEngine.addListener(carEngineListener);
        conditions = new LocalConditionsController(this, state -> runOnUiThread(() -> renderConditions(state)));
        makeView();
        themes.start();
        steering.start();
        carEngine.start();
        if (!forcedHome && saved != null && saved.getBoolean("music-page", false)) showPlayer();
        if (saved == null && !cn.eado1027.track.Settings.fine(this) && Build.VERSION.SDK_INT >= 23
                && !LauncherPreferences.prefs(this).getBoolean("asked-location", false)) {
            LauncherPreferences.prefs(this).edit().putBoolean("asked-location", true).apply();
            main.postDelayed(() -> requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, FG_LOCATION), 200);
        }
    }
    @Override protected void onResume() {
        super.onResume();
        DesktopFullscreen.apply(this);
        resumed = true;
        DesktopFullscreen.showVehicleBar(this);
        DesktopReturnBallService.setLauncherVisible(true);
        DesktopReturnBallService.startIfAllowed(this);
        applyApps();
        music.start();
        rhythm.setState(music.getState()); rhythm.start();
        if (themes != null) themes.refresh();
        if (steering != null) steering.refresh();
        if (carEngine != null) carEngine.start();
        if (playerPage != null) playerPage.onVisible(pager != null && pager.isPlayerVisible());
        if (musicPanel != null) musicPanel.onVisible(pager == null || !pager.isPlayerVisible());
        if (homeRhythm != null) homeRhythm.onVisible(pager == null || !pager.isPlayerVisible());
        if (amapHomeWidget != null) {
            amapHomeWidget.start();
            onNavigationReady();
        }
        updateDockSelection();
        if (conditions != null) {
            conditions.start();
            if (clockPanel != null) clockPanel.setConditions(conditions.getState());
        }
        if (cn.eado1027.track.Settings.prefs(this).getBoolean(cn.eado1027.track.Settings.ENABLED, true)
                && cn.eado1027.track.Settings.fine(this)) cn.eado1027.track.Settings.start(this);
        startup.onDesktopResumed(this);
        updateFloatingMap();
        main.removeCallbacks(tick);
        main.post(tick);
        // Start embedding only after the fixed external-app startup has returned.
        embeddingStartedAfterSequence = !startup.isRunning();
        if (embeddingStartedAfterSequence && navigation != null) navigation.onHostResume();
    }
    @Override protected void onPause() {
        if (steering != null) steering.cancelPendingPresses();
        if (carEngine != null && !DesktopStartupController.vehicleProfile()) carEngine.stop();
        pendingEventVoicePreview = false;
        main.removeCallbacks(playEventVoicePreview);
        if (eventFlash != null) eventFlash.clear();
        DesktopReturnBallService.setLauncherVisible(false);
        if (floatingMap != null) floatingMap.setVisible(false);
        main.removeCallbacks(restoreVehicleBar);
        if (homeAmbient != null) homeAmbient.setRunning(false);
        if (rhythm != null) rhythm.stop();
        if (playerPage != null) playerPage.onVisible(false);
        if (musicPanel != null) musicPanel.onVisible(false);
        if (homeRhythm != null) homeRhythm.onVisible(false);
        if (clockPanel != null) clockPanel.pauseVehicle();
        if (amapHomeWidget != null) amapHomeWidget.stop();
        if (dockRibbon != null) dockRibbon.setRunning(false);
        if (conditions != null) conditions.stop();
        resumed = false;
        main.removeCallbacks(tick);
        startup.onDesktopPaused(this);
        music.stop();
        super.onPause();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && steering != null) steering.cancelPendingPresses();
        if (!focused && eventFlash != null) eventFlash.clear();
        if (focused) {
            DesktopFullscreen.apply(this);
            if (DesktopFullscreen.hasVehicleBar()) {
                main.removeCallbacks(restoreVehicleBar);
                main.postDelayed(restoreVehicleBar, 500);
            }
        }
        if (startup != null) startup.onWindowFocusChanged(this, focused);
        if (focused) tryStartupAgain();
        if (focused) deferMapRestore();
        else updateFloatingMap();
        if (focused) scheduleEventVoicePreview();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(DesktopReturnBallService.EXTRA_FORCE_DESKTOP, false)) {
            pendingStartupAgain = false;
            userAction();
            if (pager != null) pager.showDesktop();
        }
        if (intent != null && intent.hasCategory(Intent.CATEGORY_HOME) && pager != null) pager.showDesktop();
    }
    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (floatingMap != null) floatingMap.release();
        if (themes != null) themes.stop();
        if (steering != null) steering.stop();
        if (carEngine != null) { carEngine.removeListener(carEngineListener); carEngine.stop(); }
        android.util.Log.i("EadoCarEventVoice", "Desktop destroyed, releasing playback");
        CarEventVoice.release();
        CarEventCue.release();
        if (playerPage != null) playerPage.release();
        if (musicPanel != null) musicPanel.release();
        if (homeRhythm != null) homeRhythm.release();
        if (clockPanel != null) clockPanel.release();
        if (dockRibbon != null) dockRibbon.release();
        if (homeAmbient != null) homeAmbient.release();
        if (conditions != null) conditions.release();
        if (navigationAudio != null) navigationAudio.release();
        if (music != null) music.release();
        if (rhythm != null) rhythm.release();
        if (navigation != null) navigation.release();
        if (amapHomeWidget != null) amapHomeWidget.release();
        if (!isChangingConfigurations()) DesktopSession.end(this, desktopSessionOwner);
        if (isFinishing() && !isChangingConfigurations()) DesktopReturnBallService.stop(this);
        super.onDestroy();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (steering != null && steering.handleKeyEvent(event)) return true;
        return super.dispatchKeyEvent(event);
    }
    private boolean canPlayPauseWithConfirmationKey() {
        if (!resumed || !hasWindowFocus() || pager == null || workspace == null || workspace.isEditing()
                || (settingsDialog != null && settingsDialog.isShowing())) return false;
        View focused = getCurrentFocus();
        // Cockpit buttons can receive ordinary directional focus. Their focus
        // does not cancel a steering OK binding on the home/player pages.
        return focused == null || (!focused.onCheckIsTextEditor() && !(focused instanceof android.widget.AdapterView));
    }
    private boolean handleSteeringAction(SteeringWheelPolicy.Action action) {
        userAction();
        if (action == SteeringWheelPolicy.Action.OPEN_NAVIGATION) {
            if (configuredMap.isEmpty() || getPackageManager().getLaunchIntentForPackage(configuredMap) == null) return false;
            openApp(configuredMap); return true;
        }
        if (action == SteeringWheelPolicy.Action.SHOW_DESKTOP) {
            if (!resumed) {
                try { startActivity(new Intent(this, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)); }
                catch (RuntimeException unavailable) { return false; }
            }
            if (pager != null) pager.showDesktop();
            return true;
        }
        boolean transientConnection = !resumed;
        if (transientConnection) music.start();
        try {
            if (action == SteeringWheelPolicy.Action.PREVIOUS) return music.previous();
            if (action == SteeringWheelPolicy.Action.NEXT) return music.next();
            if (action == SteeringWheelPolicy.Action.PLAY_PAUSE) return music.toggle();
            return false;
        } finally { if (transientConnection) music.stop(); }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (startup != null && startup.isRunning()) userAction();
            else if (navigation != null) navigation.cancelPendingColdStart();
        }
        return super.dispatchTouchEvent(event);
    }
    @Override public void onBackPressed() {
        if (pager != null && pager.isPlayerVisible()) { pager.showDesktop(); return; }
        if (workspace != null && workspace.isEditing()) finishLayout();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("music-page", pager != null && pager.isPlayerVisible());
        super.onSaveInstanceState(state);
    }
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] grants) {
        super.onRequestPermissionsResult(request, names, grants);
        if (request == FG_LOCATION && cn.eado1027.track.Settings.fine(this)
                && cn.eado1027.track.Settings.prefs(this).getBoolean(cn.eado1027.track.Settings.ENABLED, true)) {
            cn.eado1027.track.Settings.start(this);
        }
        if (request == CAR_READ && clockPanel!=null) {
            clockPanel.pauseVehicle();
            updateStatus();
        }
        if (conditions != null && resumed) conditions.refresh();
        if (request == AUDIO_RHYTHM && rhythm != null) rhythm.refresh();
        if (startup != null) startup.startIfNeeded();
    }

    private void makeView() {
        LinearLayout desktop = column();
        themeBindings.add(() -> desktop.setBackgroundColor(Color.TRANSPARENT));
        final FrameLayout editBar = new FrameLayout(this);
        editBar.setVisibility(View.GONE);
        editHeader = row(); editHeader.setPadding(dp(8), 0, dp(4), 0);
        editHint = text("拖动组件 · 右下角调整大小", 11, CYAN);
        editHint.setSingleLine(true); editHint.setEllipsize(TextUtils.TruncateAt.END);
        editHeader.addView(editHint, new LinearLayout.LayoutParams(0, -1, 1));
        editHeader.addView(editAction("选择组件", this::chooseWidget), new LinearLayout.LayoutParams(dp(72), -1));
        editHeader.addView(editAction("预设布局", this::showLayoutPresets), new LinearLayout.LayoutParams(dp(72), -1));
        editHeader.addView(editAction("恢复默认", () -> workspace.resetLayout()), new LinearLayout.LayoutParams(dp(72), -1));
        TextView done = editAction("完成布局", this::finishLayout);
        themeBindings.add(() -> { done.setTextColor(night ? 0xFF153B31 : Color.WHITE); done.setBackground(round(CYAN, 10)); });
        LinearLayout.LayoutParams doneParams = new LinearLayout.LayoutParams(dp(92), dp(32));
        doneParams.leftMargin = dp(8); editHeader.addView(done, doneParams);
        editBar.addView(editHeader, new FrameLayout.LayoutParams(-1, -1));
        desktop.addView(editBar, new LinearLayout.LayoutParams(-1, dp(38)));

        workspace = new WidgetWorkspace(this);
        workspace.setListener(new WidgetWorkspace.Listener() {
            @Override public void onEditingChanged(boolean editing) {
                editBar.setVisibility(editing ? View.VISIBLE : View.GONE);
                updateFloatingMap();
            }
            @Override public void onLayoutChanged(boolean saved) {
                lastLayoutSaved = saved;
                if (!saved) toast("布局未能保存，请重试");
            }
            @Override public void onSelectionChanged(String id, String title) {
                editHint.setText((title.isEmpty() ? "选择组件" : title) + " · 拖动移动，右下角缩放");
            }
        });
        final FrameLayout map = new FrameLayout(this);
        mapPanel = map;
        themeBindings.add(() -> map.setBackgroundColor(night ? 0xff0e1d2b : 0xffe6efe7));
        boolean amapOverlay = supportsMountedAmapOverlay();
        if (amapOverlay && floatingMapEnabled()) {
            // Leave this card clear until Amap draws its own window at the settled bounds.
            // A full-width widget under it would reveal a differently scaled map on every swipe.
            floatingMapRequired = true;
            if (R24MapSession.PACKAGE.equals(LauncherPreferences.mapPackage(this))) {
                mapAction = text("", 16, CYAN);
                mapAction.setGravity(Gravity.CENTER);
                mapAction.setPadding(dp(14), dp(14), dp(14), dp(14));
                mapAction.setVisibility(View.GONE);
                map.addView(mapAction, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            }
        } else if (amapOverlay || AmapHomeWidget.usesWidgetMode(this)) {
            addAmapWidget(map);
        } else {
            final EmbeddedNavigationView embeddedNavigation = new EmbeddedNavigationView(this);
            navigation = embeddedNavigation;
            navigation.setStatusListener((status, embedded, interactive) -> {
                if (embedded) onNavigationReady();
                if (DesktopFullscreen.hasVehicleBar() && resumed) {
                    main.removeCallbacks(restoreVehicleBar);
                    main.postDelayed(restoreVehicleBar, 500);
                }
            });
            navigation.setFrameTimeoutListener(() -> restoreBoundAmapWidget(map, embeddedNavigation));
            map.addView(navigation, new FrameLayout.LayoutParams(-1, -1));
        }
        workspace.addWidget(WidgetLayoutPolicy.MAP, map, "导航");
        musicPanel = new DesktopMusicView(this, music, new DesktopMusicView.Host() {
            @Override public void onOpenPlayer() { showPlayer(); }
            @Override public void onOpenApp() { if (configuredMusic.isEmpty()) chooseApp(false, true); else openApp(configuredMusic); }
            @Override public void onConnectMusic() { launchSettings(music.getNotificationAccessIntent()); }
        });
        workspace.addWidget(WidgetLayoutPolicy.MUSIC, musicPanel, "音乐");
        homeRhythm = new MusicRhythmView(this);
        homeRhythm.setAmplitudeScale(1.35f);
        dockRibbon = new DockRibbonDrawable(this, night);
        clockPanel = new JadePanel(this, homeRhythm, dockRibbon, this::openTrips, this::chooseJadeBackground, this::userAction, this::editPlate);
        themeBindings.add(() -> {
            clockPanel.applyNight(night);
            homeRhythm.applyNight(night);
            dockRibbon.applyNight(night);
        });
        workspace.addWidget(WidgetLayoutPolicy.CLOCK, clockPanel, "时间与天气");
        desktop.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
        playerPage = new MusicPlayerView(this, music, new MusicPlayerView.Host() {
            @Override public void onBackToDesktop() { pager.showDesktop(); }
            @Override public void onChooseLyrics() { chooseLyrics(false); }
            @Override public void onChooseLyricsDirectory() { chooseLyrics(true); }
            @Override public void onOpenPlayerSettings() { openMountedPlayer(); }
            @Override public void onChoosePlayer() { chooseApp(false, true); }
            @Override public void onOpenRhythmSettings() { showRhythmSettings(); }
            @Override public void onRequestRhythmPermission() { requestRhythmPermission(); }
        });
        LinearLayout body = row();
        LinearLayout dock = column();
        themeBindings.add(() -> {
            int choice = clockPanel.backdrop();
            dock.setBackground(JadeRailItem.background(night,choice));
            musicPanel.setPalette(choice);
        });
        View home = dockItem("home", "首页", () -> {
            if (workspace.isEditing()) finishLayout();
            else pager.showDesktop();
        });
        home.setOnLongClickListener(v -> { startLayout(); return true; });
        dock.addView(home);
        View mapShortcut = dockItem("map", "地图", () -> {
            userAction();
            if (navigation != null && VehiclePageLauncher.mapUsesEmbeddedPackage(this)) navigation.openFullscreen();
            else VehiclePageLauncher.openMap(this);
        });
        mapShortcut.setOnLongClickListener(v -> { userAction(); VehiclePageLauncher.chooseMap(this); return true; });
        dock.addView(mapShortcut);
        View climate = dockItem("climate", "空调", () -> { userAction(); VehiclePageLauncher.openClimate(this); });
        climate.setOnLongClickListener(v -> { userAction(); VehiclePageLauncher.chooseClimate(this); return true; });
        dock.addView(climate);
        View entertainment = dockItem("entertainment", "车娱", () -> { userAction(); VehiclePageLauncher.openEntertainment(this); });
        entertainment.setOnLongClickListener(v -> { userAction(); VehiclePageLauncher.chooseEntertainment(this); return true; });
        dock.addView(entertainment);
        View original = dockItem("original", "原车", () -> { userAction(); VehiclePageLauncher.openOriginal(this); });
        original.setOnLongClickListener(v -> { userAction(); VehiclePageLauncher.chooseOriginal(this); return true; });
        dock.addView(original);
        dock.addView(dockItem("settings", "设置", this::showSettings));
        body.addView(dock, new LinearLayout.LayoutParams(0, -1, .066f));
        body.addView(desktop, new LinearLayout.LayoutParams(0, -1, .934f));
        pager = new DesktopPager(this); pager.setPages(playerPage, body);
        pager.setListener(visible -> {
            if (visible) userAction();
            if (visible || !resumed) clockPanel.pauseVehicle();
            else clockPanel.vehicleState(carEngine.snapshot());
            playerPage.onVisible(visible && resumed);
            musicPanel.onVisible(!visible && resumed);
            if (visible) playerPage.setState(music.getState());
            updateDockSelection();
            updateFloatingMap();
            renderRhythm(rhythm.getFrame());
        });
        pager.setSwipeGate((x, y, playerVisible) -> canStartPageSwipe(x, y, playerVisible));
        LinearLayout shell = column();
        homeAmbient = new HomeAmbientDrawable(this, night);
        shell.setBackground(homeAmbient);
        themeBindings.add(() -> homeAmbient.applyNight(night));
        shell.addView(pager, new LinearLayout.LayoutParams(-1, 0, 1));
        LandscapeStage stage = new LandscapeStage(this, shell);
        themeBindings.add(() -> stage.setBackground(CockpitTheme.background(night)));
        FrameLayout root = new FrameLayout(this);
        contentRoot = root;
        if (floatingMapRequired) {
            floatingMapBounds = new View(this);
            floatingMapBounds.setAlpha(0f);
            floatingMapBounds.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(floatingMapBounds, new FrameLayout.LayoutParams(1, 1));
        }
        root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        eventFlash = new CarEventFlashView(this);
        root.addView(eventFlash, new FrameLayout.LayoutParams(-1, -1));
        if (floatingMapRequired) {
            floatingMap = new AmapFloatingMap(this, floatingMapBounds, this::onNavigationReady, this::mapStatus);
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> onFloatingMapBoundsChanged());
            if (mapPanel != null) mapPanel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> onFloatingMapBoundsChanged());
            syncFloatingMapBounds();
        }
        setContentView(root); applyTheme(night); renderMusic(music.getState());
        clockPanel.setConditions(conditions.getState());
        permanentThemeBindings = themeBindings.size();
    }

    private void addAmapWidget(FrameLayout map) {
        amapHomeWidget = new AmapHomeWidget(this, () -> openApp(AmapHomeWidget.AMAP_PACKAGE));
        amapHomeWidget.applyNight(night);
        if (conditions != null) amapHomeWidget.setLocation(conditions.getState());
        map.addView(amapHomeWidget, new FrameLayout.LayoutParams(-1, -1));
        if (resumed) {
            amapHomeWidget.start();
            onNavigationReady();
        }
    }

    private void mapStatus(String code) {
        if (mapAction == null) return;
        if ("visible".equals(code) || "connecting".equals(code)) {
            mapAction.setVisibility(View.GONE);
            return;
        }
        String label;
        switch (code) {
            case "HOST_AUTHORIZATION_REQUIRED":
            case "UNAUTHORIZED_HOST": label = "允许桌面连接高德"; break;
            case "PERMISSION_REQUIRED": label = "开启高德悬浮窗权限"; break;
            case "USER_SETUP_REQUIRED": label = "前往高德开启桌面悬浮"; break;
            case "MAP_OPEN_REQUIRED": label = "打开高德地图"; break;
            default: label = "重新连接高德地图";
        }
        mapAction.setText(label);
        mapAction.setVisibility(View.VISIBLE);
        mapAction.setOnClickListener(v -> {
            try {
                switch (code) {
                    case "HOST_AUTHORIZATION_REQUIRED":
                    case "UNAUTHORIZED_HOST":
                        startActivityForResult(new Intent().setClassName(R24MapSession.PACKAGE, R24MapSession.AUTH), MAP_AUTH);
                        break;
                    case "PERMISSION_REQUIRED":
                        startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + R24MapSession.PACKAGE)), MAP_AUTH);
                        break;
                    case "USER_SETUP_REQUIRED":
                    case "MAP_OPEN_REQUIRED": openApp(R24MapSession.PACKAGE); break;
                    default: floatingMap.retry();
                }
            } catch (RuntimeException unavailable) { toast("无法打开高德授权页面"); }
        });
    }

    private boolean floatingMapEnabled() {
        if (R24MapSession.PACKAGE.equals(LauncherPreferences.mapPackage(this))) return true;
        // A previously bound widget is retained for fallback, not a choice of renderer.
        // Start on Amap's own panel after upgrade; remember subsequent explicit switches.
        return LauncherPreferences.prefs(this).getBoolean(NATIVE_MAP_PANEL, true);
    }

    private boolean supportsMountedAmapOverlay() {
        String pkg = LauncherPreferences.mapPackage(this);
        return R24MapSession.supported(this, pkg)
                || (AmapHomeWidget.AMAP_PACKAGE.equals(pkg) && AmapFloatingMap.isSupported(this));
    }

    private void updateFloatingMap() {
        if (floatingMap == null) return;
        if (sheetOverMap != null && !sheetOverMap.isShowing()) sheetOverMap = null;
        View target = mapPanel;
        if (target == null || target.getWidth() < 2 || target.getHeight() < 2) {
            floatingMap.setVisible(false);
            return;
        }
        syncFloatingMapBounds();
        floatingMap.setVisible(canKeepFloatingMap() && hasWindowFocus()
                && !waitingForSettingsFocus && sheetOverMap == null
                && workspace != null && !workspace.isEditing()
                && pager != null && !pager.isPlayerVisible());
    }

    private void onFloatingMapBoundsChanged() {
        syncFloatingMapBounds();
        if (resumed && floatingMap != null) updateFloatingMap();
    }

    private void syncFloatingMapBounds() {
        if (floatingMapBounds == null || contentRoot == null || mapPanel == null) return;
        View target = mapPanel;
        if (target.getWidth() < 2 || target.getHeight() < 2) return;
        int[] targetLocation = new int[2];
        int[] rootLocation = new int[2];
        target.getLocationOnScreen(targetLocation);
        contentRoot.getLocationOnScreen(rootLocation);
        int left = targetLocation[0] - rootLocation[0];
        int top = targetLocation[1] - rootLocation[1];
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) floatingMapBounds.getLayoutParams();
        if (params.width == target.getWidth() && params.height == target.getHeight()
                && params.leftMargin == left && params.topMargin == top) return;
        params.width = target.getWidth();
        params.height = target.getHeight();
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.leftMargin = left;
        params.topMargin = top;
        floatingMapBounds.setLayoutParams(params);
    }

    private void deferMapRestore() {
        if (floatingMap == null) return;
        waitingForSettingsFocus = true;
        main.removeCallbacks(restoreMapAfterSettings);
        main.postDelayed(restoreMapAfterSettings, 180L);
    }

    private boolean canKeepFloatingMap() {
        return resumed && (floatingMap.usesR24() ? R24MapSession.PACKAGE : AmapHomeWidget.AMAP_PACKAGE).equals(configuredMap)
                && floatingMapEnabled() && !startup.isRunning();
    }

    private void restoreBoundAmapWidget(FrameLayout map, EmbeddedNavigationView attempt) {
        if (navigation != attempt || isFinishing() || attempt.getWindowVisibility() != View.VISIBLE
                || !AmapHomeWidget.hasApprovedCarWidget(this)) return;
        LauncherPreferences.prefs(this).edit().putBoolean(AmapHomeWidget.MODE_PREFERENCE, true).apply();
        navigation = null;
        attempt.release();
        map.removeView(attempt);
        addAmapWidget(map);
        android.util.Log.i("EadoNavigation", "blank virtual display; restored approved Amap widget");
    }

    private void startLayout() {
        userAction(); workspace.setEditing(true);
    }
    private void finishLayout() {
        workspace.setEditing(false);
        if (resumed && !startup.isRunning() && navigation != null) navigation.onHostResume();
        if (lastLayoutSaved) toast("布局已保存");
    }
    private void chooseWidget() {
        showChoices("选择要调整的组件", new String[]{"导航", "音乐", "时钟"}, which ->
                workspace.selectWidget(new String[]{WidgetLayoutPolicy.MAP, WidgetLayoutPolicy.MUSIC,
                        WidgetLayoutPolicy.CLOCK}[which]));
    }
    private void showLayoutPresets() {
        userAction();
        showChoices("预设布局", new String[]{"地图在左侧", "地图在右侧", "地图主屏 · 浮动组件"}, which -> {
            workspace.applyPreset(which);
            if (resumed && !startup.isRunning() && navigation != null) navigation.onHostResume();
        });
    }
    private void applyApps() {
        String map = LauncherPreferences.mapPackage(this), player = LauncherPreferences.musicPackage(this);
        if (!map.equals(configuredMap)) {
            configuredMap = map;
            navigationThemeReady = false;
            lastMapNight = null;
            main.removeCallbacks(retryNavigationTheme);
            if (navigation != null) navigation.setNavigationPackage(map);
            embeddingStartedAfterSequence = false;
        }
        if (!player.equals(configuredMusic)) { configuredMusic = player; music.setPackage(player); }
        if (navigationAudio != null) {
            // R24 already requests transient ducking. Applying Kuwo gain on top of it
            // doubles attenuation and depends on an end callback from another app.
            boolean shouldDuck = !R24MapSession.PACKAGE.equals(configuredMap)
                    && supportsMountedAmapOverlay() && KuwoPlaybackClient.PACKAGE.equals(configuredMusic);
            navigationAudio.setEnabled(shouldDuck);
            if (resumed) navigationAudio.setKuwoPlaybackType(music.navigationDuckingContentType());
        }
        startup.onPackagesChanged();
    }
    private void updateStatus() {
        Date now = new Date();
        if (clockPanel != null) {
            clockPanel.setDate(now);
            if (resumed && pager != null && !pager.isPlayerVisible()) clockPanel.vehicleState(carEngine.snapshot());
        }
        SharedPreferences p = cn.eado1027.track.Settings.prefs(this);
        boolean on = p.getBoolean(cn.eado1027.track.Settings.ENABLED, true);
        String status = p.getString(cn.eado1027.track.Settings.STATUS, "等待定位");
        String recordLabel = !on ? "轨迹已暂停" : !cn.eado1027.track.Settings.fine(this) ? "定位未授权"
                : status.startsWith("正在记录") ? "● 轨迹记录中"
                : status.contains("等待车辆") || status.contains("等待下一次") ? "● 等待行驶"
                : status.contains("失败") ? "轨迹需检查" : "● 自动轨迹";
        clockPanel.setTrip(recordLabel.replace("● ", ""), on && cn.eado1027.track.Settings.fine(this),
                on && status.startsWith("正在记录") ? TrackService.currentTrip() : "");
        if (!startup.isRunning() && resumed && !embeddingStartedAfterSequence && navigation != null) {
            embeddingStartedAfterSequence = true;
            navigation.onHostResume();
        }
        updateFloatingMap();
    }
    private void renderMusic(ExternalMusicController.State state) {
        if (resumed && navigationAudio != null)
            navigationAudio.setKuwoPlaybackType(music.navigationDuckingContentType());
        if (playerPage != null) playerPage.setState(state);
        if (musicPanel != null) musicPanel.setState(state);
        if (homeRhythm != null) homeRhythm.setState(state);
        if (rhythm != null && state != null) rhythm.setState(state);
        updateHomeAmbient();
    }
    private void updateHomeAmbient() {
        if (homeAmbient == null) return;
        ExternalMusicController.State state = music == null ? null : music.getState();
        boolean playing = state != null && state.playingKnown && state.playing;
        homeAmbient.setRunning(resumed && (pager == null || !pager.isPlayerVisible()) && playing
                && LauncherPreferences.prefs(this).getBoolean("home-color-motion-enabled", true));
    }
    private void renderRhythm(MusicRhythmController.Frame frame) {
        if (!resumed || pager == null) return;
        if (pager.isPlayerVisible()) {
            if (playerPage != null) playerPage.setRhythmFrame(frame);
            return;
        }
        if (musicPanel != null) musicPanel.setRhythmFrame(frame);
        if (homeRhythm != null) homeRhythm.setFrame(frame);
    }
    private void requestRhythmPermission() {
        userAction();
        if (Build.VERSION.SDK_INT >= 23 && !MusicRhythmController.hasAudioPermission(this))
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_RHYTHM);
        else if (rhythm != null) rhythm.refresh();
    }
    private void showRhythmSettings() {
        userAction();
        MusicRhythmSettingsView.show(this, rhythm, this::requestRhythmPermission,
                () -> renderRhythm(rhythm.getFrame()));
    }
    private void openTrips() { userAction(); startActivity(new Intent(this, MainActivity.class)); }
    private void userAction() {
        if (navigation != null) navigation.cancelPendingColdStart();
        startup.cancelForUserAction("已由你接管桌面");
    }
    private void openApp(String packageName) {
        userAction();
        try {
            if (navigation != null && packageName != null && packageName.equals(configuredMap)) {
                navigation.openFullscreen(); return;
            }
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch == null) { toast("没有找到应用，请先在设置中选择"); return; }
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) { toast("暂时无法打开，请检查应用是否可用"); }
    }
    private void chooseApp(boolean mapsOnly, boolean musicTarget) {
        userAction();
        List<LauncherPreferences.App> apps = LauncherPreferences.apps(this, mapsOnly);
        if (apps.isEmpty()) { toast(mapsOnly ? "未找到已安装的高德地图" : "未找到可打开的应用"); return; }
        final AlertDialog[] dialog = new AlertDialog[1];
        GridLayout grid = new GridLayout(this);
        int columns = sheetWidth() >= dp(540) ? 5 : 4;
        grid.setColumnCount(columns);
        int cellWidth = Math.max(dp(68), (sheetWidth() - dp(40)) / columns);
        for (LauncherPreferences.App app : apps) {
            LinearLayout tile = column(); tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4), dp(10), dp(4), dp(6)); tile.setBackground(pressBackground());
            ImageView icon = new ImageView(this); icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            try { icon.setImageDrawable(getPackageManager().getApplicationIcon(app.packageName)); }
            catch (RuntimeException | PackageManager.NameNotFoundException ignored) { icon.setImageResource(android.R.drawable.sym_def_app_icon); }
            tile.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
            TextView label = text(app.label, 11, WHITE); label.setMaxLines(2);
            label.setGravity(Gravity.CENTER); label.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, dp(33));
            labelParams.topMargin = dp(7); tile.addView(label, labelParams);
            tile.setContentDescription(app.label); tile.setFocusable(true);
            tile.setOnClickListener(v -> {
                if (dialog[0] != null) dialog[0].dismiss();
                if (!mapsOnly && !musicTarget) { openApp(app.packageName); return; }
                LauncherPreferences.prefs(this).edit().putString(mapsOnly ? LauncherPreferences.MAP
                        : LauncherPreferences.MUSIC, app.packageName).commit();
                applyApps(); music.refresh(); toast("已选择 " + app.label);
                if (mapsOnly) {
                    boolean supportsOverlay = supportsMountedAmapOverlay();
                    boolean useOverlay = supportsOverlay && floatingMapEnabled();
                    boolean useWidget = !useOverlay && (supportsOverlay || AmapHomeWidget.usesWidgetMode(this));
                    if (useOverlay != (floatingMap != null) || useWidget != (amapHomeWidget != null)
                            || (useOverlay && floatingMap.usesR24() != R24MapSession.PACKAGE.equals(app.packageName))) {
                        if (navigation != null) navigation.release();
                        recreate();
                    }
                    else if (amapHomeWidget != null) amapHomeWidget.refresh();
                    else if (navigation != null) navigation.refresh();
                }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(); lp.width = cellWidth; lp.height = dp(104);
            grid.addView(tile, lp);
        }
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(false); scroll.addView(grid);
        dialog[0] = showSheet(mapsOnly ? "选择高德地图" : musicTarget ? "选择音乐 App" : "应用",
                scroll, Math.min(dp(250), Math.max(dp(108), ((apps.size() + columns - 1) / columns) * dp(104))));
    }
    private void renderConditions(LocalConditionsController.State state) {
        if (clockPanel != null) clockPanel.setConditions(state);
        if (amapHomeWidget != null) amapHomeWidget.setLocation(state);
        if (conditionsInfo != null) setTextIfChanged(conditionsInfo, conditionsDetail(state));
        if (conditionsSource != null) {
            setTextIfChanged(conditionsSource, "天气数据：" + state.sourceLabel + "  ↗");
            conditionsSource.setVisibility(state.weatherAvailable ? View.VISIBLE : View.GONE);
        }
    }
    private String conditionsDetail(LocalConditionsController.State state) {
        String value = state.locationLabel + "\n\n" + state.weatherLabel;
        SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.CHINA);
        if (state.locationTimeMillis > 0) value += "\n位置更新于 " + format.format(new Date(state.locationTimeMillis));
        if (state.weatherTimeMillis > 0) value += "\n天气更新于 " + format.format(new Date(state.weatherTimeMillis));
        if (!TextUtils.isEmpty(state.weatherStationLabel)) value += "\n附近气象站：" + state.weatherStationLabel;
        if (!cn.eado1027.track.Settings.fine(this)) value += "\n请开启定位权限以获取当前位置";
        return value;
    }
    private void showConditions() {
        userAction();
        LinearLayout body = column(); body.setPadding(dp(6), 0, dp(6), dp(8));
        conditionsInfo = text(conditionsDetail(conditions.getState()), 14, WHITE);
        conditionsInfo.setPadding(0, dp(8), 0, dp(14)); body.addView(conditionsInfo);
        conditionsSource = text("天气数据：" + conditions.getState().sourceLabel + "  ↗", 12, CYAN);
        conditionsSource.setPadding(0, dp(6), 0, dp(10));
        conditionsSource.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(conditions.getState().sourceUrl))); }
            catch (RuntimeException unavailable) { toast("暂时无法打开来源页面"); }
        });
        conditionsSource.setVisibility(conditions.getState().weatherAvailable ? View.VISIBLE : View.GONE);
        body.addView(conditionsSource);
        body.addView(button("刷新天气与位置", () -> conditions.refresh()), new LinearLayout.LayoutParams(-1, dp(46)));
        if (!cn.eado1027.track.Settings.fine(this)) body.addView(button("定位权限", () -> {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, FG_LOCATION);
        }), new LinearLayout.LayoutParams(-1, dp(46)));
        ScrollView scroll = new ScrollView(this); scroll.addView(body);
        AlertDialog dialog = showSheet("天气与位置", scroll, Math.min(dp(250), getResources().getDisplayMetrics().heightPixels - dp(132)));
        dialog.setOnDismissListener(ignored -> { clearSheetBindings(); conditionsInfo = null; conditionsSource = null; });
    }
    private enum SettingsCategory {
        VEHICLE_EVENTS("车辆事件"),
        APPEARANCE("桌面与外观"),
        NAVIGATION("导航"),
        MUSIC("音乐与律动"),
        TRIPS("行程与同步"),
        CONTROLS("方向盘与辅助"),
        STARTUP("开机与返回"),
        APP_BINDINGS("应用绑定"),
        SYSTEM("系统");

        final String title;
        SettingsCategory(String title) { this.title = title; }
    }

    private void showSettings() {
        userAction();
        LinearLayout box = column();
        SettingsCategory[] categories = SettingsCategory.values();
        for (int i = 0; i < categories.length; i += 2) {
            LinearLayout pair = row();
            addCategoryButton(pair, categories[i]);
            if (i + 1 < categories.length) addCategoryButton(pair, categories[i + 1]);
            else pair.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            box.addView(pair, new LinearLayout.LayoutParams(-1, dp(50)));
        }
        showSettingsSheet("设置", box, null);
    }

    private void addCategoryButton(LinearLayout row, SettingsCategory category) {
        Button button = settingButton(category.title + "  ›", () -> showSettingsCategory(category));
        button.setPadding(dp(14), 0, dp(10), 0);
        button.setCompoundDrawablePadding(dp(11));
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        Drawable icon;
        switch (category) {
            case NAVIGATION: icon = new NavigationMenuIconDrawable("nav"); break;
            case MUSIC: icon = new NavigationMenuIconDrawable("music"); break;
            case TRIPS: icon = new UnifiedDockIconDrawable("map"); break;
            case APPEARANCE: icon = new UnifiedDockIconDrawable("original"); break;
            case APP_BINDINGS: icon = new UnifiedDockIconDrawable("apps"); break;
            case STARTUP: icon = new UnifiedDockIconDrawable("home"); break;
            case VEHICLE_EVENTS: icon = new NavigationMenuIconDrawable("menu"); break;
            case CONTROLS: icon = new UnifiedDockIconDrawable("entertainment"); break;
            default: icon = new UnifiedDockIconDrawable("settings");
        }
        icon.setBounds(0,0,dp(21),dp(21));
        button.setCompoundDrawables(icon,null,null,null);
        Runnable style = () -> {
            icon.setColorFilter(CYAN,android.graphics.PorterDuff.Mode.SRC_IN);
            StateListDrawable tile = new StateListDrawable();
            tile.addState(new int[]{android.R.attr.state_pressed},round(night ? 0xff214859 : 0xffc2e9d9,12));
            tile.addState(new int[]{android.R.attr.state_focused},round(night ? 0xff285761 : 0xffccebe0,12));
            tile.addState(new int[0],round(night ? 0x80405f76 : 0x1608765a,12));
            button.setBackground(tile);
        };
        themeBindings.add(style);
        style.run();
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1f);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        row.addView(button, params);
    }

    private void showInstruments() {
        LinearLayout box=column();
        addSettingsSwitch(box,"主页显示车速与转速",DriveInstruments.SHOW,true,clockPanel::refreshDisplayPreference);
        TextView info=text(clockPanel.readerStatus(),15,MUTED);
        box.addView(info);
        java.util.ArrayList<String> needed=new java.util.ArrayList<>();
        if (Build.VERSION.SDK_INT>=23) {
            for (String permission : new String[]{"android.car.permission.CAR_SPEED",
                    "android.car.permission.CAR_ENGINE_DETAILED_3P","android.car.permission.CAR_POWERTRAIN",
                    "android.car.permission.READ_CAR_EXTERIOR_LIGHTS","android.car.permission.READ_CAR_PEDALS"}) {
                try {
                    int type=getPackageManager().getPermissionInfo(permission,0).protectionLevel;
                    if ((type & 15)==android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
                            && checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        needed.add(permission);
                } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
            }
        }
        if (!needed.isEmpty()) addSetting(box,"授权读取车辆数据",() -> {
            if (Build.VERSION.SDK_INT>=23) requestPermissions(needed.toArray(new String[0]),CAR_READ);
        });
        showSettingsSheet("车速与转速",box,() -> showSettingsCategory(SettingsCategory.VEHICLE_EVENTS));
        instrumentStatus=info;
    }

    private void showSettingsCategory(SettingsCategory category) {
        userAction();
        LinearLayout box = column();
        switch (category) {
            case VEHICLE_EVENTS:
                addSetting(box, "车速与转速", this::showInstruments);
                addSetting(box, "语音提示词", () -> CarEventVoiceSettingsView.show(this));
                addSettingsSwitch(box, "语音播报与屏幕提示", CarEventVoice.PREF_ENABLED, DesktopFullscreen.hasVehicleBar(),
                        () -> { if (eventFlash != null) eventFlash.clear(); });
                addSettingsSwitch(box, "车门未关检测", VehicleClosureState.PREF, true, carEngine::doorSettingsChanged);
                addSettingsSwitch(box, "前排安全带检测", FrontBelts.PREF, true, () -> {
                    carEngine.beltSettingsChanged();
                    if (carEngine.beltDetectionEnabled()) clockPanel.refreshBelts();
                });
                addSetting(box, "测试语音与屏幕提示", this::requestEventVoicePreview);
                addSettingsSwitch(box, "车机事件提示音", "car-event-cue-enabled", DesktopFullscreen.hasVehicleBar(), null);
                break;
            case TRIPS:
                addSetting(box, "轨迹助手 · 行程记录", this::openTrips);
                addSetting(box, "热点同步", () -> startActivity(new Intent(this, HotspotActivity.class)));
                addSetting(box, "天气与位置", this::showConditions);
                break;
            case APPEARANCE:
                addSetting(box, "白天与黑夜模式", this::showThemeSettings);
                addSetting(box, "主页面主题与背景", this::chooseJadeBackground);
                addSetting(box, "车模车牌", this::editPlate);
                addSettingsSwitch(box, "主页背景变色", "home-color-motion-enabled", true, this::updateHomeAmbient);
                addSettingsSwitch(box, "底栏彩带", "dock-ribbon-enabled", true, this::updateDockSelection);
                addSetting(box, "编辑组件布局", this::startLayout);
                break;
            case NAVIGATION:
                addSetting(box, "选择地图 · " + LauncherPreferences.appName(this, configuredMap, "高德地图"), () -> chooseApp(true, false));
                addSetting(box, "重新打开导航", () -> {
                    if (floatingMap != null) floatingMap.retry();
                    if (amapHomeWidget != null) amapHomeWidget.refresh();
                    else if (navigation != null) navigation.refresh();
                });
                if (floatingMap != null && floatingMap.usesR24()) break;
                if (supportsMountedAmapOverlay()) {
                    boolean enabled = floatingMapEnabled();
                    addSetting(box, enabled ? "使用青瓷地图 · 高德小组件" : "使用高德原生地图", () -> {
                        LauncherPreferences.prefs(this).edit().putBoolean(NATIVE_MAP_PANEL, !enabled).apply();
                        recreate();
                    });
                } else {
                    addSetting(box, amapHomeWidget != null ? "使用内嵌导航" : "使用高德桌面小组件", () -> {
                        LauncherPreferences.prefs(this).edit().putBoolean(AmapHomeWidget.MODE_PREFERENCE, amapHomeWidget == null).apply();
                        if (navigation != null) navigation.release();
                        recreate();
                    });
                }
                break;
            case MUSIC:
                addSetting(box, "选择音乐 · " + LauncherPreferences.appName(this, configuredMusic, "音乐 App"), () -> chooseApp(false, true));
                addSetting(box, "打开播放器", this::showPlayer);
                addSetting(box, "音乐律动", this::showRhythmSettings);
                addSetting(box, music.hasNotificationAccess() ? "音乐信息与控制 · 已连接" : "连接音乐信息与控制", () -> launchSettings(music.getNotificationAccessIntent()));
                break;
            case CONTROLS:
                addSetting(box, "后车监测与倒车双闪", this::showRearAssist);
                addSetting(box, "D 挡雷达提醒", this::showDriveRadar);
                addSetting(box, "方向盘按键", () -> SteeringWheelSettingsView.show(this, steering));
                addSetting(box, AccessibilitySvc.enabled(this)
                        ? "导航与方向盘辅助 · 已开启" : "开启导航与方向盘辅助", () ->
                        launchSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
                break;
            case STARTUP:
                addSetting(box, LauncherPreferences.defaultHome(this) ? "默认桌面 · 已设置" : "设为默认桌面", this::requestDefaultHome);
                addSetting(box, "开机应用顺序", () -> startActivity(new Intent(this, BootAppsActivity.class)));
                addSetting(box, "小白球 · 权限与透明度", () -> DesktopReturnBallSettingsView.show(this));
                addSetting(box, "重新执行启动流程", () -> { pendingStartupAgain = true; main.post(this::tryStartupAgain); });
                break;
            case APP_BINDINGS:
                addSetting(box, "桌面应用绑定", () -> VehiclePageLauncher.chooseOriginal(this));
                addSetting(box, "地图应用绑定", () -> VehiclePageLauncher.chooseMap(this));
                addSetting(box, "空调应用绑定", () -> VehiclePageLauncher.chooseClimate(this));
                addSetting(box, "车娱应用绑定", () -> VehiclePageLauncher.chooseEntertainment(this));
                break;
            case SYSTEM:
                TextView version = text("1027EADO  /  " + versionName(), 12, MUTED);
                version.setPadding(dp(8), dp(4), 0, dp(12)); box.addView(version);
                addSetting(box, "日志清理", this::showLogCleanup);
                addSetting(box, "车机系统设置", () -> launchSettings(new Intent(Settings.ACTION_SETTINGS)));
                addSetting(box, "退出桌面并停止轨迹", this::exitDesktop);
                break;
        }
        showSettingsSheet(category.title, box, this::showSettings);
    }

    private void showLogCleanup() {
        LinearLayout box = column();
        TextView usage = text("正在统计路测日志…", 17, WHITE);
        usage.setPadding(dp(8), dp(8), dp(8), dp(4));
        box.addView(usage);
        TextView detail = text("每个存储目录最多保留两份，每份 512 KB。清理不影响行程、配对或车辆设置。", 14, MUTED);
        detail.setPadding(dp(8), dp(2), dp(8), dp(8));
        box.addView(detail);
        Button clear = button("清理路测日志", () -> {});
        box.addView(clear, new LinearLayout.LayoutParams(-1, dp(50)));
        showSettingsSheet("日志清理", box, () -> showSettingsCategory(SettingsCategory.SYSTEM));
        updateLogCleanup(usage, clear, false);
    }

    private void updateLogCleanup(TextView usage, Button action, boolean clear) {
        AlertDialog owner = settingsDialog;
        Context app = getApplicationContext();
        action.setEnabled(false);
        action.setAlpha(.55f);
        usage.setText(clear ? "正在清理…" : "正在统计路测日志…");
        boolean queued = DriveRadarLog.manage(external -> external ? app.getExternalFilesDir(null)
                : app.getFilesDir(), clear, result -> main.post(() -> {
            if (owner != settingsDialog || !owner.isShowing() || isFinishing() || isDestroyed()) return;
            String message = "路测日志  " + android.text.format.Formatter.formatFileSize(app, result.bytes);
            if (clear) message += "  ·  已释放 " + android.text.format.Formatter.formatFileSize(app, result.removed);
            if (result.incomplete) message += "  ·  部分文件或存储不可用";
            usage.setText(message);
            enableLogAction(usage, action, result.bytes > 0);
        }));
        if (!queued) {
            usage.setText("日志写入繁忙，请稍后重试");
            enableLogAction(usage, action, false);
        }
    }

    private void enableLogAction(TextView usage, Button action, boolean hasLogs) {
        action.setText(hasLogs ? "清理路测日志" : "重新统计");
        action.setEnabled(true);
        action.setAlpha(1f);
        action.setOnClickListener(v -> updateLogCleanup(usage, action, hasLogs));
    }

    private void showDriveRadar() {
        LinearLayout box = column();
        driveRadarStatus = text(carEngine.driveRadarStatus(), 15, WHITE);
        driveRadarStatus.setPadding(dp(8), dp(6), dp(8), dp(8));
        box.addView(driveRadarStatus);
        addSettingsSwitch(box, "行驶时提醒", RadarSignals.MOVING_PREF, true, carEngine::driveRadarSettingsChanged);
        addSettingsSwitch(box, "停车等候时提醒", RadarSignals.STOPPED_PREF, true, carEngine::driveRadarSettingsChanged);
        addSettingsSwitch(box, "本地路测日志", RadarSignals.LOG_PREF, true, carEngine::driveLoggingChanged);
        TextView detail = text("仅提示雷达信号变化，无法判断车距或来车方向。", 14, MUTED);
        detail.setPadding(dp(8), dp(4), dp(8), dp(8));
        box.addView(detail);
        showSettingsSheet("D 挡雷达提醒", box, () -> showSettingsCategory(SettingsCategory.CONTROLS));
    }

    private void showRearAssist() {
        LinearLayout box = column();
        if (DesktopStartupController.vehicleProfile()) {
            ReverseFlashSwitch control = new ReverseFlashSwitch(this);
            control.setTextColor(WHITE);
            control.setPadding(dp(8), 0, dp(8), 0);
            themeBindings.add(() -> control.setTextColor(WHITE));
            box.addView(control, new LinearLayout.LayoutParams(-1, -2));
            reverseFlashSwitch = control;
        }
        if (Build.VERSION.SDK_INT >= 24) {
            addSetting(box, "车机登录与倒挡闪灯  ›", () ->
                    startActivity(new Intent(this, ReverseFlashActivity.class)));
        } else {
            box.addView(text("倒挡闪灯需要 Android 7.0 及以上版本", 14, MUTED));
        }
        rearObservation = text(carEngine.rearObservation(), 14, WHITE);
        rearObservation.setPadding(dp(8), dp(4), dp(8), dp(8));
        box.addView(rearObservation);
        showSettingsSheet("后车监测与倒车双闪", box, () -> showSettingsCategory(SettingsCategory.CONTROLS));
    }

    private void addSettingsSwitch(LinearLayout box, String title, String key, boolean onByDefault, Runnable onChanged) {
        SharedPreferences preferences = LauncherPreferences.prefs(this);
        android.widget.Switch control = new android.widget.Switch(this);
        control.setText(title);
        control.setTextSize(cockpitTextSize(15));
        control.setTextColor(WHITE);
        themeBindings.add(() -> control.setTextColor(WHITE));
        control.setPadding(dp(8), 0, dp(8), 0);
        control.setChecked(preferences.getBoolean(key, onByDefault));
        control.setOnCheckedChangeListener((button, checked) -> {
            preferences.edit().putBoolean(key, checked).apply();
            if (onChanged != null) onChanged.run();
        });
        box.addView(control, new LinearLayout.LayoutParams(-1, dp(48)));
    }

    private boolean eventVoiceEnabled() {
        return LauncherPreferences.prefs(this).getBoolean(CarEventVoice.PREF_ENABLED, DesktopFullscreen.hasVehicleBar());
    }

    private boolean vehicleScreenActive() {
        if (!DesktopStartupController.vehicleProfile() || isFinishing()) return false;
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        return power != null && power.isInteractive();
    }

    void previewBuiltInVoice(CarEventVoicePack pack, int volume) {
        CarEventVoice.previewBuiltIn(this, pack, vehicleVoiceDucking, volume);
    }

    private void requestEventVoicePreview() {
        pendingEventVoicePreview = resumed;
        if (settingsDialog != null) settingsDialog.dismiss();
        scheduleEventVoicePreview();
    }

    private void scheduleEventVoicePreview() {
        if (!pendingEventVoicePreview || !resumed || !hasWindowFocus()) return;
        main.removeCallbacks(playEventVoicePreview);
        main.postDelayed(playEventVoicePreview, 250L);
    }

    private void playPendingEventVoicePreview() {
        if (!pendingEventVoicePreview || !resumed || !hasWindowFocus()) return;
        pendingEventVoicePreview = false;
        Events.Event event = Events.get("engine_start");
        CarEventVoice.speak(this, event, null, text -> showEventSpeechPrompt(event, text), vehicleVoiceDucking);
    }

    private void showEventSpeechPrompt(Events.Event event, String text) {
        // A factory reversing image may leave the launcher focused under the camera.
        if (!resumed || !hasWindowFocus() || eventFlash == null || carEngine.cameraOverlayBlocked()) return;
        boolean aboveFloatingMap = floatingMap != null && pager != null && !pager.isPlayerVisible();
        eventFlash.show(event, text, night, aboveFloatingMap);
    }

    private void showSettingsSheet(String title, LinearLayout body, Runnable backAction) {
        int bodyWidth = Math.max(1, sheetWidth() - dp(40));
        body.measure(View.MeasureSpec.makeMeasureSpec(bodyWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        ScrollView scroll = new ScrollView(this); scroll.addView(body);
        final AlertDialog dialog = showSheet(title, scroll,
                Math.min(body.getMeasuredHeight(), Math.min(dp(300),
                        getResources().getDisplayMetrics().heightPixels - dp(132))), backAction);
        settingsDialog = dialog;
        dialog.setOnDismissListener(d -> {
            clearSheetBindings();
            if (settingsDialog == dialog) {
                settingsDialog = null;
                instrumentStatus = null;
            }
            deferMapRestore();
            applyApps();
        });
    }
    private void updatePalette() {
        BG = night ? 0xFF0C1B2A : 0xFFDFEFE5;
        WHITE = CockpitTheme.foreground(night); MUTED = CockpitTheme.secondary(night);
        CYAN = CockpitTheme.accent(night);
    }
    private void applyTheme(boolean value) {
        night = value; updatePalette();
        if (floatingMap != null) floatingMap.setNight(night);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setNavigationBarColor(BG);
            getWindow().setStatusBarColor(BG);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            getWindow().getDecorView().setSystemUiVisibility(night
                    ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    : flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        LauncherPreferences.prefs(this).edit().putBoolean("ui-night", night).apply();
        refreshThemeBindings();
        if (navigation != null) navigation.applyNight(night);
        if (workspace != null) workspace.applyNight(night);
        if (amapHomeWidget != null) amapHomeWidget.applyNight(night);
        if (playerPage != null) playerPage.applyNight(night);
        if (musicPanel != null) musicPanel.applyNight(night);
        DesktopFullscreen.apply(this);
        syncNavigationTheme(false);
    }
    private void onNavigationReady() {
        if (navigationThemeReady || !configuredMap.startsWith("com.autonavi.")) return;
        navigationThemeReady = true;
        syncNavigationTheme(false);
        // A freshly mounted engine may register its standard receiver just after the first request.
        main.postDelayed(retryNavigationTheme, 700);
    }
    private void syncNavigationTheme(boolean retry) {
        if (floatingMap != null && floatingMap.usesR24()) return;
        if (!navigationThemeReady || !configuredMap.startsWith("com.autonavi.")) return;
        if (!retry && lastMapNight != null && lastMapNight == night) return;
        Intent intent = new Intent("AUTONAVI_STANDARD_BROADCAST_RECV").setPackage(configuredMap)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra("KEY_TYPE", 10048).putExtra("EXTRA_DAY_NIGHT_MODE", night ? 2 : 1);
        try {
            sendBroadcast(intent);
            lastMapNight = night;
            android.util.Log.i("EadoAmapTheme", "requested mode=" + (night ? "night" : "day") + (retry ? " retry" : ""));
        } catch (RuntimeException unavailable) {
            android.util.Log.w("EadoAmapTheme", "map theme broadcast unavailable", unavailable);
        }
    }
    private void clearSheetBindings() {
        rearObservation = null;
        driveRadarStatus = null;
        reverseFlashSwitch = null;
        if (themeBindings.size() > permanentThemeBindings)
            themeBindings.subList(permanentThemeBindings, themeBindings.size()).clear();
    }
    private void refreshThemeBindings() {
        for (Runnable binding : themeBindings) binding.run();
    }
    private void showPlayer() {
        userAction();
        if (workspace != null && workspace.isEditing()) finishLayout();
        if (pager != null) pager.showPlayer();
    }
    private boolean canStartPageSwipe(float x, float y, boolean playerVisible) {
        if (workspace != null && workspace.isEditing()) return false;
        if (playerVisible) return !touchesSeekBar(playerPage, x, y);
        return !touchesSeekBar(musicPanel, x, y) && !pointInView(mapPanel, x, y);
    }
    private boolean pointInView(View view, float x, float y) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        int[] origin = new int[2], location = new int[2];
        pager.getLocationOnScreen(origin); view.getLocationOnScreen(location);
        float screenX = origin[0] + x, screenY = origin[1] + y;
        return screenX >= location[0] && screenX < location[0] + view.getWidth()
                && screenY >= location[1] && screenY < location[1] + view.getHeight();
    }
    private boolean touchesSeekBar(View view, float x, float y) {
        if (view instanceof android.widget.SeekBar) return pointInView(view, x, y);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) if (touchesSeekBar(group.getChildAt(i), x, y)) return true;
        }
        return false;
    }
    private void chooseLyrics(boolean directory) {
        userAction();
        if (Build.VERSION.SDK_INT < (directory ? 21 : 19)) {
            toast(directory ? "歌词目录需要 Android 5.0 及以上" : "导入歌词需要 Android 4.4 及以上"); return;
        }
        Intent intent = new Intent(directory ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT);
        if (!directory) { intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("*/*"); }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent, directory ? LYRICS_DIRECTORY : LYRICS_FILE); }
        catch (RuntimeException missingPicker) { toast("当前系统没有文件选择器，请安装支持系统文档选择的文件管理器"); }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == MAP_AUTH) { deferMapRestore(); return; }
        if (amapHomeWidget != null && amapHomeWidget.onActivityResult(request, result, data)) return;
        if (request == JADE_WALLPAPER) {
            if (result == RESULT_OK && data != null && data.getData() != null && clockPanel != null)
                clockPanel.loadWallpaper(data.getData(), true);
            return;
        }
        if ((request != LYRICS_FILE && request != LYRICS_DIRECTORY) || result != RESULT_OK
                || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
            if (flags != 0) getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (RuntimeException ignored) { }
        boolean accepted = request == LYRICS_DIRECTORY ? music.setLyricsDirectory(uri) : music.setLyricsFile(uri);
        toast(accepted ? (request == LYRICS_DIRECTORY ? "已选择歌词目录，按歌名匹配 LRC" : "已为当前歌曲选择歌词")
                : "歌词读取失败，请确认文件和访问权限");
    }
    private void openMountedPlayer() {
        toast("请在音乐 App 内调整音效及其他专属设置");
        openApp(configuredMusic);
    }

    private void showThemeSettings() {
        userAction(); themes.refresh();
        ThemeController.Theme state = themes.getTheme();
        ScrollView scroll = new ScrollView(this); LinearLayout list = column(); scroll.addView(list);
        String[] labels = {"跟随长安大灯（默认）", "白天 · 白色", "黑夜 · 深色", "跟随系统"};
        int[] modes = {ThemeController.MODE_FOLLOW_HEADLIGHTS, ThemeController.MODE_DAY,
                ThemeController.MODE_NIGHT, ThemeController.MODE_SYSTEM};
        final AlertDialog[] dialog = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int mode = modes[i];
            Button option = button((state.mode == mode ? "✓  " : "    ") + labels[i], () -> {
                themes.setMode(mode); if (dialog[0] != null) dialog[0].dismiss(); main.post(this::showThemeSettings);
            });
            list.addView(option, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        themeStatus = text(state.status, 12, MUTED);
        themeStatus.setPadding(dp(8), dp(10), dp(8), dp(12)); list.addView(themeStatus);
        if (state.mode == ThemeController.MODE_FOLLOW_HEADLIGHTS) {
            TextView note = text("自动读取长安大灯状态。未获取到车辆状态时保持白色，也可手动选择白天或黑夜。", 12, MUTED);
            note.setPadding(dp(8), 0, dp(8), dp(10)); list.addView(note);
        }
        dialog[0] = showSheet("外观与昼夜模式", scroll,
                Math.min(dp(320), getResources().getDisplayMetrics().heightPixels - dp(132)));
        renderThemeStatus(themes.getTheme());
        dialog[0].setOnDismissListener(ignored -> { clearSheetBindings(); themeStatus = null; });
    }
    private void renderThemeStatus(ThemeController.Theme state) {
        if (themeStatus != null) themeStatus.setText(state.status);
    }

    private void tryStartupAgain() {
        if (!pendingStartupAgain || !resumed || !hasWindowFocus()) return;
        pendingStartupAgain = false;
        embeddingStartedAfterSequence = false;
        startup.runAgain();
    }
    private void exitDesktop() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        java.util.ArrayList<android.content.pm.ResolveInfo> alternatives = new java.util.ArrayList<>();
        for (android.content.pm.ResolveInfo r : getPackageManager().queryIntentActivities(home, 0)) {
            if (r.activityInfo != null && !getPackageName().equals(r.activityInfo.packageName)) alternatives.add(r);
        }
        if (alternatives.isEmpty()) { toast("请先在系统设置中更换默认桌面，再关闭本桌面"); requestDefaultHome(); return; }
        String[] names = new String[alternatives.size()];
        for (int i = 0; i < names.length; i++) names[i] = alternatives.get(i).loadLabel(getPackageManager()).toString();
        new AlertDialog.Builder(this).setTitle("返回哪个桌面？").setItems(names, (d, index) -> {
            android.content.pm.ActivityInfo info = alternatives.get(index).activityInfo;
            try {
                Intent other = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setComponent(new android.content.ComponentName(info.packageName, info.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(other);
                DesktopSession.end(this, desktopSessionOwner);
                finish();
            } catch (RuntimeException e) { toast("无法返回该桌面，当前记录继续保留"); }
        }).setNegativeButton("取消", null).show();
    }
    private void requestDefaultHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Object roles = getSystemService("role");
                Class<?> type = Class.forName("android.app.role.RoleManager");
                boolean available = (Boolean) type.getMethod("isRoleAvailable", String.class).invoke(roles, "android.app.role.HOME");
                if (available) {
                    Intent request = (Intent) type.getMethod("createRequestRoleIntent", String.class).invoke(roles, "android.app.role.HOME");
                    startActivityForResult(request, 201); return;
                }
            } catch (Exception | LinkageError ignored) { }
        }
        try { startActivity(new Intent("android.settings.HOME_SETTINGS")); }
        catch (RuntimeException e) { toast("按车机 Home 键，在桌面选择中选 1027EADO 并设为始终"); }
    }
    private void launchSettings(Intent intent) {
        try { if (intent != null) startActivity(intent); else toast("当前系统没有此设置入口"); }
        catch (RuntimeException e) { toast("请在车机系统设置中开启对应权限"); }
    }
    private void addSetting(LinearLayout parent, String title, Runnable action) {
        parent.addView(settingButton(title, action), new LinearLayout.LayoutParams(-1, dp(50)));
    }
    private Button settingButton(String title, Runnable action) {
        return button(title, () -> {
            if (settingsDialog != null) {
                deferMapRestore();
                settingsDialog.dismiss();
                // Dialog dispatches OnDismiss on the UI queue. Build the next
                // sheet only after the old sheet releases its scoped bindings.
                main.post(action);
            } else action.run();
        });
    }
    private LinearLayout row() { LinearLayout v = new LinearLayout(this); v.setGravity(Gravity.CENTER_VERTICAL); return v; }
    private LinearLayout column() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private GradientDrawable round(int color, int radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private TextView text(String value, int sp, int color) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(cockpitTextSize(sp));
        final int role = color == MUTED ? 1 : color == CYAN ? 2 : 0;
        themeBindings.add(() -> t.setTextColor(role == 1 ? MUTED : role == 2 ? CYAN : WHITE));
        t.setTextColor(color); return t;
    }
    private Button button(String title, Runnable click) {
        Button b = new Button(this); b.setText(title); b.setTextSize(cockpitTextSize(13)); b.setTextColor(WHITE);
        b.setAllCaps(false); b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(dp(6), 0, dp(6), 0);
        b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        themeBindings.add(() -> { b.setTextColor(WHITE); b.setBackground(pressBackground()); });
        b.setOnClickListener(v -> click.run()); return b;
    }
    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { return "版本未知"; }
    }
    private StateListDrawable pressBackground() {
        StateListDrawable result = new StateListDrawable();
        result.addState(new int[]{android.R.attr.state_pressed}, round(night ? 0x414b98a5 : 0x2C36836C, 12));
        result.addState(new int[]{android.R.attr.state_focused}, round(night ? 0x335cbfbd : 0x2236836C, 12));
        result.addState(new int[]{}, round(Color.TRANSPARENT, 12));
        return result;
    }
    private TextView editAction(String label, Runnable action) {
        TextView view = text(label, 11, WHITE); view.setGravity(Gravity.CENTER);
        themeBindings.add(() -> view.setBackground(pressBackground())); view.setOnClickListener(v -> action.run()); return view;
    }
    private void updateDockSelection() {
        boolean home = (pager == null || !pager.isPlayerVisible());
        updateHomeAmbient();
        if (homeRhythm != null) {
            homeRhythm.setVisibility(home ? View.VISIBLE : View.GONE);
            homeRhythm.onVisible(resumed && home);
        }
        if (dockRibbon != null) {
            dockRibbon.setEnabled(LauncherPreferences.prefs(this).getBoolean("dock-ribbon-enabled", true));
            dockRibbon.setRunning(resumed && home);
        }
    }

    private void chooseJadeWallpaper() {
        userAction();
        Intent picker = new Intent(Build.VERSION.SDK_INT >= 19
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        if (Build.VERSION.SDK_INT >= 19) picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(picker, JADE_WALLPAPER); }
        catch (RuntimeException unavailable) { toast("当前系统没有可用的图片选择器"); }
    }

    private View dockItem(String kind, String title, Runnable action) {
        JadeRailItem item = new JadeRailItem(this, kind, title);
        themeBindings.add(() -> item.setPalette(night,clockPanel.backdrop()));
        item.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
        item.setOnClickListener(v -> action.run());
        return item;
    }
    private void editPlate() {
        userAction();
        String saved = LauncherPreferences.prefs(this).getString(JadePlate.PREF, "");
        StringBuilder draft = new StringBuilder(JadePlate.valid(saved) ? saved : "");
        LinearLayout pad = column(), actions = row();
        TextView sample = text("",19,WHITE);
        sample.setGravity(Gravity.CENTER);
        sample.setSingleLine();
        TextView[] keys = new TextView[36];
        Runnable refresh = () -> {
            int n = draft.length();
            sample.setText(n == 0 ? "选择省份" : JadePlate.format(draft.toString()));
            String labels = n == 0 ? JadePlate.REGIONS : JadePlate.KEYS;
            for (int i = 0; i < keys.length; i++) {
                TextView key = keys[i];
                key.setVisibility(i < labels.length() ? View.VISIBLE : View.INVISIBLE);
                if (i >= labels.length()) continue;
                key.setText(String.valueOf(labels.charAt(i)));
                key.setEnabled(JadePlate.accepts(n, labels.charAt(i)));
                key.setAlpha(key.isEnabled() ? 1f : .32f);
            }
        };
        actions.addView(sample, new LinearLayout.LayoutParams(0,-1,1));
        actions.addView(editAction("退格", () -> {
            if (draft.length()>0) draft.deleteCharAt(draft.length()-1);
            refresh.run();
        }), new LinearLayout.LayoutParams(dp(65),-1));
        actions.addView(editAction("清空", () -> {
            draft.setLength(0);
            refresh.run();
        }), new LinearLayout.LayoutParams(dp(65),-1));
        pad.addView(actions,new LinearLayout.LayoutParams(-1,0,1.15f));
        for (int i=0; i<4; i++) {
            LinearLayout line = row();
            for (int j=0; j<9; j++) {
                int pos = i*9+j;
                TextView key = editAction("", () -> {
                    char ch = keys[pos].getText().charAt(0);
                    if (JadePlate.accepts(draft.length(),ch)) draft.append(ch);
                    refresh.run();
                });
                key.setTextSize(cockpitTextSize(16));
                keys[pos] = key;
                line.addView(key,new LinearLayout.LayoutParams(0,-1,1));
            }
            pad.addView(line,new LinearLayout.LayoutParams(-1,0,1));
        }
        refresh.run();
        int height = Math.min(dp(270),getResources().getDisplayMetrics().heightPixels-dp(112));
        showSheet("车模车牌",pad,height,null, () -> {
            String value = draft.toString();
            if (!value.isEmpty() && !JadePlate.valid(value)) {
                toast("请输入 7 位或 8 位车牌，或清空恢复默认");
                return false;
            }
            SharedPreferences.Editor prefs = LauncherPreferences.prefs(this).edit();
            if (value.isEmpty()) prefs.remove(JadePlate.PREF);
            else prefs.putString(JadePlate.PREF,value);
            prefs.apply();
            clockPanel.reloadPlate();
            return true;
        });
    }

    private void chooseJadeBackground() {
        showChoices("主页面主题与背景", new String[]{"青瓷车影", "日照金峰", "云雾青岚", "暗夜金浪", "选择本地图片"},
                i -> { if (i == 4) chooseJadeWallpaper(); else { clockPanel.selectBackdrop(i); refreshThemeBindings(); } });
    }

    private interface Choice { void selected(int index); }
    private void showChoices(String title, String[] choices, Choice callback) {
        LinearLayout list = column();
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < choices.length; i++) {
            final int index = i;
            TextView row = text(choices[i], 14, WHITE);
            row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(8), 0, dp(8), 0);
            row.setBackground(pressBackground()); row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss(); callback.selected(index);
            });
            list.addView(row, new LinearLayout.LayoutParams(-1, dp(46)));
        }
        holder[0] = showSheet(title, list, choices.length * dp(46));
    }
    private int sheetWidth() { return Math.min(dp(640), getResources().getDisplayMetrics().widthPixels - dp(40)); }
    private AlertDialog showSheet(String title, View body, int height) {
        return showSheet(title, body, height, null);
    }
    private AlertDialog showSheet(String title, View body, int height, Runnable backAction) {
        return showSheet(title,body,height,backAction,null);
    }
    private interface SaveAction { boolean save(); }
    private AlertDialog showSheet(String title, View body, int height, Runnable backAction, SaveAction save) {
        LinearLayout surface = column(); surface.setPadding(dp(20), dp(12), dp(20), dp(16));
        themeBindings.add(() -> surface.setBackground(CockpitTheme.dialog(this, night, 23)));
        LinearLayout heading = row();
        final AlertDialog[] holder = new AlertDialog[1];
        int actionWidth=dp(DesktopFullscreen.hasVehicleBar()?102:92);
        if (backAction != null) {
            TextView back = editAction("返回", () -> {
                deferMapRestore();
                if (holder[0] != null) holder[0].dismiss();
                main.post(backAction);
            });
            themeBindings.add(() -> JadeActions.style(back,night,false));
            heading.addView(back, new LinearLayout.LayoutParams(actionWidth, -1));
        } else heading.addView(new View(this),new LinearLayout.LayoutParams(actionWidth,-1));
        TextView label = text(title, 18, WHITE); label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setGravity(Gravity.CENTER); label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END); label.setIncludeFontPadding(false);
        heading.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
        TextView done = editAction(save == null ? "完成" : "保存", () -> {
            if (holder[0] != null && (save == null || save.save())) holder[0].dismiss();
        });
        themeBindings.add(() -> JadeActions.style(done,night,true));
        heading.addView(done, new LinearLayout.LayoutParams(actionWidth, -1));
        surface.addView(heading, new LinearLayout.LayoutParams(-1, dp(48)));
        View separator = new View(this);
        themeBindings.add(() -> separator.setBackgroundColor(night?0x316ca8be:0x22003d2c));
        LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)));
        rule.setMargins(dp(4),dp(6),dp(4),dp(4));
        surface.addView(separator,rule);
        surface.addView(body, new LinearLayout.LayoutParams(-1, Math.max(dp(70), height)));
        holder[0] = new AlertDialog.Builder(this).setView(surface).create();
        holder[0].setOnDismissListener(ignored -> {
            clearSheetBindings();
            deferMapRestore();
        });
        refreshThemeBindings();
        sheetOverMap = holder[0];
        if (floatingMap != null) floatingMap.setVisible(false);
        holder[0].show();
        if (holder[0].getWindow() != null) {
            holder[0].getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            holder[0].getWindow().setLayout(sheetWidth(), -2);
            holder[0].getWindow().setDimAmount(.55f);
        }
        return holder[0];
    }
    private static void setTextIfChanged(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }
    private int cockpitTextSize(int sp) { return DesktopFullscreen.hasVehicleBar() ? Math.round(sp * 1.2f) : sp; }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_SHORT).show(); }
}
