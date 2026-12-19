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
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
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
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.ColorFilter;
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
    private int BG = 0xFFF2F5F8, CARD = Color.WHITE;
    private int WHITE = 0xFF1D2E3A, MUTED = 0xFF6B808D, CYAN = 0xFF167E82;
    private boolean night;
    private ThemeController themes;
    private DesktopPager pager;
    private MusicPlayerView playerPage;
    private final java.util.ArrayList<Runnable> themeBindings = new java.util.ArrayList<>();
    private int permanentThemeBindings;
    private static final int LYRICS_FILE = 3101, LYRICS_DIRECTORY = 3102, SHOWCASE_WALLPAPER = 3103;
    private final Handler main = new Handler(Looper.getMainLooper());
    private EmbeddedNavigationView navigation;
    private AmapHomeWidget amapHomeWidget;
    private AmapFloatingMap floatingMap;
    private boolean floatingMapRequired;
    private View floatingMapBounds;
    private FrameLayout contentRoot;
    private AlertDialog sheetOverMap;
    private boolean waitingForSettingsFocus;
    private final Runnable restoreMapAfterSettings = () -> {
        waitingForSettingsFocus = false;
        updateFloatingMap();
    };
    private FrameLayout mapPanel;
    private static final String AMAP_FLOAT_ENABLED = "amap-home-floating-enabled";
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
    private ForegroundSpeedBadge speedBadge;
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
        @Override public void onState(CarState.Snapshot state) { }
        @Override public void onEvent(Events.Event event, CarState.Snapshot state) {
            if (event == null) return;
            if (!resumed && !vehicleScreenActive()) {
                android.util.Log.i("EadoCarEventVoice", "Skipped event=" + event.key + " reason=screen_inactive");
                return;
            }
            if (eventVoiceEnabled()) {
                android.util.Log.i("EadoCarEventVoice", "Dispatch event=" + event.key);
                CarEventVoice.speak(LauncherActivity.this, event, state, text -> {
                    if (eventVoiceEnabled()) showEventSpeechPrompt(text);
                }, vehicleVoiceDucking);
            } else {
                android.util.Log.i("EadoCarEventVoice", "Skipped event=" + event.key + " reason=voice_disabled");
                if (LauncherPreferences.prefs(LauncherActivity.this)
                        .getBoolean("car-event-cue-enabled", DesktopFullscreen.hasVehicleBar())) {
                    CarEventCue.play(LauncherActivity.this, event);
                }
            }
        }
        @Override public void onReverseEntered() {
            if (eventFlash != null) eventFlash.clear();
        }
        @Override public void onStatus(String status) { }
    };
    private DesktopStartupController startup;
    private TextView trackStatus, editHint;
    private AnalogClockView clock;
    private TextView conditionsInfo, conditionsSource;
    private LocalConditionsController conditions;
    private final java.util.ArrayList<Runnable> dockBindings = new java.util.ArrayList<>();
    private final java.util.ArrayList<DockIconView> dockIcons = new java.util.ArrayList<>();
    private LinearLayout globalDock;
    private DockRibbonDrawable dockRibbon;
    private HomeAmbientDrawable homeAmbient;
    private WidgetWorkspace workspace;
    private View desktopStage;
    private HomeShowcaseView showcaseHome;
    private DesktopMusicView showcaseMusic;
    private boolean showcaseVisible;
    private LinearLayout editHeader;
    private ClockPanel clockPanel;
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
    private final Runnable hideVehicleBar = () -> {
        if (resumed && hasWindowFocus()) DesktopFullscreen.setVehicleBarHidden(this, true);
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateStatus();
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
        if (saved != null && saved.getBoolean("showcase-home", false)) {
            showcaseVisible = true;
            if (desktopStage != null) { desktopStage.setVisibility(View.VISIBLE); desktopStage.setAlpha(0f); }
            if (showcaseHome != null) showcaseHome.setVisibility(View.VISIBLE);
            syncFloatingMapBounds();
        }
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
        DesktopFullscreen.setVehicleBarHidden(this, true);
        DesktopReturnBallService.setLauncherVisible(true);
        DesktopReturnBallService.startIfAllowed(this);
        for (DockIconView icon : dockIcons) icon.setHostResumed(true);
        applyApps();
        music.start();
        rhythm.setState(music.getState()); rhythm.start();
        if (themes != null) themes.refresh();
        if (steering != null) steering.refresh();
        if (carEngine != null) carEngine.start();
        if (playerPage != null) playerPage.onVisible(pager != null && pager.isPlayerVisible());
        if (musicPanel != null) musicPanel.onVisible(pager == null || !pager.isPlayerVisible());
        if (homeRhythm != null) homeRhythm.onVisible(pager == null || !pager.isPlayerVisible());
        if (showcaseHome != null) {
            showcaseHome.onVisible(showcaseVisible);
            if (showcaseVisible && rhythm != null) showcaseHome.setRhythmFrame(rhythm.getFrame());
        }
        if (amapHomeWidget != null) {
            amapHomeWidget.start();
            onNavigationReady();
        }
        updateDockSelection();
        updateSpeedBadge();
        if (conditions != null) conditions.start();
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
        main.removeCallbacks(hideVehicleBar);
        DesktopFullscreen.setVehicleBarHidden(this, false);
        if (homeAmbient != null) homeAmbient.setRunning(false);
        if (rhythm != null) rhythm.stop();
        for (DockIconView icon : dockIcons) icon.setHostResumed(false);
        if (playerPage != null) playerPage.onVisible(false);
        if (musicPanel != null) musicPanel.onVisible(false);
        if (homeRhythm != null) homeRhythm.onVisible(false);
        if (showcaseHome != null) showcaseHome.onVisible(false);
        if (amapHomeWidget != null) amapHomeWidget.stop();
        if (dockRibbon != null) dockRibbon.setRunning(false);
        if (conditions != null) conditions.stop();
        resumed = false;
        updateSpeedBadge();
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
                main.removeCallbacks(hideVehicleBar);
                main.postDelayed(hideVehicleBar, 500);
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
        if (speedBadge != null) speedBadge.setActive(false);
        for (DockIconView icon : dockIcons) icon.release();
        if (themes != null) themes.stop();
        if (steering != null) steering.stop();
        if (carEngine != null) { carEngine.removeListener(carEngineListener); carEngine.stop(); }
        android.util.Log.i("EadoCarEventVoice", "Desktop destroyed, releasing playback");
        CarEventVoice.release();
        CarEventCue.release();
        if (playerPage != null) playerPage.release();
        if (musicPanel != null) musicPanel.release();
        if (homeRhythm != null) homeRhythm.release();
        if (showcaseHome != null) showcaseHome.release();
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
        if (showcaseVisible) { closeShowcaseHome(); return; }
        if (pager != null && pager.isPlayerVisible()) { pager.showDesktop(); return; }
        if (workspace != null && workspace.isEditing()) finishLayout();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("music-page", pager != null && pager.isPlayerVisible());
        state.putBoolean("showcase-home", showcaseVisible);
        super.onSaveInstanceState(state);
    }
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] grants) {
        super.onRequestPermissionsResult(request, names, grants);
        if (request == FG_LOCATION && cn.eado1027.track.Settings.fine(this)
                && cn.eado1027.track.Settings.prefs(this).getBoolean(cn.eado1027.track.Settings.ENABLED, true)) {
            cn.eado1027.track.Settings.start(this);
        }
        if (request == FG_LOCATION) updateSpeedBadge();
        if (conditions != null && resumed) conditions.refresh();
        if (request == AUDIO_RHYTHM && rhythm != null) rhythm.refresh();
        if (startup != null) startup.startIfNeeded();
    }

    private void makeView() {
        boolean car = DesktopFullscreen.hasVehicleBar();
        LinearLayout desktop = column();
        themeBindings.add(() -> desktop.setBackgroundColor(Color.TRANSPARENT));
        desktop.setPadding(dp(8), dp(8), dp(8), dp(8));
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
        themeBindings.add(() -> map.setBackground(CockpitTheme.homeCard(this, night, 23, false))); clipPanel(map, 23);
        boolean amapOverlay = supportsMountedAmapOverlay();
        if (amapOverlay && floatingMapEnabled()) {
            // Leave this card clear until Amap draws its own window at the settled bounds.
            // A full-width widget under it would reveal a differently scaled map on every swipe.
            floatingMapRequired = true;
        } else if (amapOverlay || AmapHomeWidget.usesWidgetMode(this)) {
            addAmapWidget(map);
        } else {
            final EmbeddedNavigationView embeddedNavigation = new EmbeddedNavigationView(this);
            navigation = embeddedNavigation;
            navigation.setStatusListener((status, embedded, interactive) -> {
                if (embedded) onNavigationReady();
                if (DesktopFullscreen.hasVehicleBar() && resumed) {
                    main.removeCallbacks(hideVehicleBar);
                    main.postDelayed(hideVehicleBar, 500);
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
        clockPanel = new ClockPanel();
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
        pager = new DesktopPager(this); pager.setPages(playerPage, desktop);
        pager.setListener(visible -> {
            if (visible) userAction();
            playerPage.onVisible(visible && resumed);
            musicPanel.onVisible(!visible && resumed);
            if (visible) playerPage.setState(music.getState());
            updateDockSelection();
            updateFloatingMap();
            updateSpeedBadge();
            renderRhythm(rhythm.getFrame());
        });
        pager.setSwipeGate((x, y, playerVisible) -> canStartPageSwipe(x, y, playerVisible));
        LinearLayout shell = column();
        homeAmbient = new HomeAmbientDrawable(this, night);
        shell.setBackground(homeAmbient);
        themeBindings.add(() -> homeAmbient.applyNight(night));
        shell.addView(pager, new LinearLayout.LayoutParams(-1, 0, 1));
        homeRhythm = new MusicRhythmView(this);
        homeRhythm.setPadding(dp(19), dp(2), dp(19), dp(2));
        homeRhythm.setAmplitudeScale(1.35f);
        themeBindings.add(() -> homeRhythm.applyNight(night));
        shell.addView(homeRhythm, new LinearLayout.LayoutParams(-1, dp(car ? 46 : 36)));
        LinearLayout dock = row(); dock.setPadding(dp(10), 0, dp(10), 0);
        globalDock = dock;
        dockRibbon = new DockRibbonDrawable(this, night);
        dock.setBackground(dockRibbon);
        dockRibbon.setEnabled(LauncherPreferences.prefs(this).getBoolean("dock-ribbon-enabled", true));
        themeBindings.add(() -> dockRibbon.applyNight(night));
        View original = dockItem("original", "桌面", () -> { userAction(); VehiclePageLauncher.openOriginal(this); });
        original.setOnLongClickListener(v -> { userAction(); VehiclePageLauncher.chooseOriginal(this); return true; });
        dock.addView(original);
        dock.addView(dockItem("home", "首页", this::showShowcaseHome));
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
        dock.addView(dockItem("settings", "设置", this::showSettings));
        LinearLayout.LayoutParams dockSpace = new LinearLayout.LayoutParams(-1, dp(car ? 82 : 52));
        dockSpace.setMargins(dp(13), dp(2), dp(13), dp(8)); shell.addView(dock, dockSpace);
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
        desktopStage = stage;
        root.addView(desktopStage, new FrameLayout.LayoutParams(-1, -1));
        showcaseMusic = new DesktopMusicView(this, music, new DesktopMusicView.Host() {
            @Override public void onOpenPlayer() { closeShowcaseHome(); showPlayer(); }
            @Override public void onOpenApp() { if (configuredMusic.isEmpty()) chooseApp(false, true); else openApp(configuredMusic); }
            @Override public void onConnectMusic() { launchSettings(music.getNotificationAccessIntent()); }
        });
        showcaseHome = new HomeShowcaseView(this, showcaseMusic, new HomeShowcaseView.Host() {
            @Override public void onReturnDesktop() { closeShowcaseHome(); }
            @Override public void onVehicleHome() {
                closeShowcaseHome(); userAction(); VehiclePageLauncher.openOriginal(LauncherActivity.this);
            }
            @Override public void onMap() {
                closeShowcaseHome(); userAction();
                if (navigation != null && VehiclePageLauncher.mapUsesEmbeddedPackage(LauncherActivity.this)) navigation.openFullscreen();
                else VehiclePageLauncher.openMap(LauncherActivity.this);
            }
            @Override public void onClimate() { userAction(); VehiclePageLauncher.openClimate(LauncherActivity.this); }
            @Override public void onEntertainment() { userAction(); VehiclePageLauncher.openEntertainment(LauncherActivity.this); }
            @Override public void onChooseWallpaper() { chooseShowcaseWallpaper(); }
            @Override public void onRefreshConditions() { if (conditions != null) conditions.refresh(); }
            @Override public void onOpenPlayer() { closeShowcaseHome(); showPlayer(); }
            @Override public void onOpenMusicApp() { if (configuredMusic.isEmpty()) chooseApp(false, true); else openApp(configuredMusic); }
            @Override public void onConnectMusic() { launchSettings(music.getNotificationAccessIntent()); }
        }, night);
        if (amapHomeWidget != null) showcaseHome.setMapThumbnail(amapHomeWidget.createThumbnail(() -> { }));
        showcaseHome.setVisibility(View.GONE);
        root.addView(showcaseHome, new FrameLayout.LayoutParams(-1, -1));
        eventFlash = new CarEventFlashView(this, car);
        root.addView(eventFlash, new FrameLayout.LayoutParams(-1, -1));
        if (floatingMapRequired) {
            floatingMap = new AmapFloatingMap(this, floatingMapBounds, this::onNavigationReady);
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> onFloatingMapBoundsChanged());
            if (mapPanel != null) mapPanel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> onFloatingMapBoundsChanged());
            showcaseHome.setMapBoundsChangedListener(this::onFloatingMapBoundsChanged);
            syncFloatingMapBounds();
        }
        setContentView(root); applyTheme(night); renderMusic(music.getState());
        clockPanel.setConditions(conditions.getState());
        permanentThemeBindings = themeBindings.size();
    }

    private void addAmapWidget(FrameLayout map) {
        amapHomeWidget = new AmapHomeWidget(this, () -> openApp(AmapHomeWidget.AMAP_PACKAGE));
        map.addView(amapHomeWidget, new FrameLayout.LayoutParams(-1, -1));
        if (resumed) {
            amapHomeWidget.start();
            onNavigationReady();
        }
    }

    private boolean floatingMapEnabled() {
        return LauncherPreferences.prefs(this).getBoolean(AMAP_FLOAT_ENABLED, true);
    }

    private boolean supportsMountedAmapOverlay() {
        return AmapHomeWidget.AMAP_PACKAGE.equals(LauncherPreferences.mapPackage(this))
                && AmapFloatingMap.isSupported(this);
    }

    private void updateFloatingMap() {
        if (floatingMap == null) return;
        if (sheetOverMap != null && !sheetOverMap.isShowing()) sheetOverMap = null;
        View target = showcaseVisible && showcaseHome != null ? showcaseHome.mapCardView() : mapPanel;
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
        View target = showcaseVisible && showcaseHome != null ? showcaseHome.mapCardView() : mapPanel;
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

    private void updateSpeedBadge() {
        if (speedBadge == null) return;
        boolean active = resumed && pager != null && pager.isPlayerVisible();
        speedBadge.setVisibility(active ? View.VISIBLE : View.GONE);
        speedBadge.setActive(active);
    }

    private boolean canKeepFloatingMap() {
        return resumed && AmapHomeWidget.AMAP_PACKAGE.equals(configuredMap)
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

    private final class ClockPanel extends FrameLayout {
        private final LinearLayout trackRow;
        private final TextView tracks, date, weather, location;
        private final DigitalClockView digitalClock;
        private boolean digitalClockMode;
        private final android.graphics.Rect trackBox = new android.graphics.Rect();
        private final android.graphics.Rect clockBox = new android.graphics.Rect();
        private final android.graphics.Rect digitalClockBox = new android.graphics.Rect();
        private final android.graphics.Rect dateBox = new android.graphics.Rect();
        private final android.graphics.Rect weatherBox = new android.graphics.Rect();
        private final android.graphics.Rect locationBox = new android.graphics.Rect();
        private final Paint sizingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics sizingMetrics = new Paint.FontMetrics();
        private final android.graphics.Rect glyphBounds = new android.graphics.Rect();
        private final SimpleDateFormat calendarDate = new SimpleDateFormat("MM月dd日 '·' EEEE", Locale.CHINA);

        ClockPanel() {
            super(LauncherActivity.this);
            setClipChildren(true);
            trackRow = row(); trackRow.setGravity(Gravity.CENTER_VERTICAL);
            trackRow.setPadding(dp(10), 0, dp(10), 0);
            tracks = text("轨迹助手  ›", 15, WHITE);
            tracks.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tracks.setSingleLine(true); tracks.setEllipsize(TextUtils.TruncateAt.END);
            trackRow.addView(tracks, new LinearLayout.LayoutParams(0, -1, .64f));
            trackStatus = text("已开启", 11, CYAN);
            trackStatus.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            trackStatus.setSingleLine(true); trackStatus.setEllipsize(TextUtils.TruncateAt.END);
            trackRow.addView(trackStatus, new LinearLayout.LayoutParams(0, -1, .36f));
            trackRow.setOnClickListener(v -> openTrips());
            trackRow.setContentDescription("打开轨迹助手和行程记录");
            addView(trackRow, new FrameLayout.LayoutParams(-1, -1));

            clock = new AnalogClockView(LauncherActivity.this);
            addView(clock, new FrameLayout.LayoutParams(-1, -1));
            digitalClock = new DigitalClockView(LauncherActivity.this);
            addView(digitalClock, new FrameLayout.LayoutParams(-1, -1));
            clock.setOnClickListener(v -> toggleClock());
            digitalClock.setOnClickListener(v -> toggleClock());
            clock.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View view,
                        android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(view, info);
                    CharSequence time = info.getContentDescription();
                    info.setContentDescription((time == null ? "指针时钟" : time)
                            + "，点按切换为数字时钟");
                }
            });
            try { digitalClockMode = LauncherPreferences.prefs(LauncherActivity.this)
                    .getBoolean("clock-digital-mode", false); }
            catch (RuntimeException invalidPreference) { digitalClockMode = false; }
            showClockMode();
            date = text("", 20, WHITE);
            date.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            date.setSingleLine(true);
            date.setEllipsize(TextUtils.TruncateAt.END);
            addView(date, new FrameLayout.LayoutParams(-1, -1));
            weather = text("暂无天气", 16, WHITE);
            weather.setEllipsize(TextUtils.TruncateAt.END);
            addView(weather, new FrameLayout.LayoutParams(-1, -1));
            location = text("定位中…", 13, MUTED);
            location.setEllipsize(TextUtils.TruncateAt.END);
            addView(location, new FrameLayout.LayoutParams(-1, -1));
            for (TextView label : new TextView[]{tracks, trackStatus, date, weather, location}) {
                // CJK fallback glyphs can extend beyond the primary font's
                // ascent/descent; retain font padding and a small physical inset.
                label.setIncludeFontPadding(true);
                label.setPadding(0, dp(1), 0, dp(1));
                label.setLineSpacing(0, 1f);
                if (Build.VERSION.SDK_INT >= 28) label.setFallbackLineSpacing(true);
                if (label != trackStatus) label.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            }
            themeBindings.add(() -> {
                setBackground(CockpitTheme.homeArtwork(LauncherActivity.this, night,
                        R.drawable.card_clock_background));
                trackRow.setBackground(round(night ? 0x3D779A8C : 0x70DAEBDF, 12));
                clock.applyNight(night);
                digitalClock.applyNight(night);
            });
            clipPanel(this, 23);
        }

        void setConditions(LocalConditionsController.State state) {
            if (state == null) return;
            setTextIfChanged(weather, state.weatherLabel);
            setTextIfChanged(location, state.locationLabel);
        }

        void setDate(Date value) {
            digitalClock.setTime(value.getTime());
            setTextIfChanged(date, calendarDate.format(value));
        }

        private void toggleClock() {
            userAction();
            boolean next = !digitalClockMode;
            boolean saved;
            try { saved = LauncherPreferences.prefs(LauncherActivity.this).edit()
                    .putBoolean("clock-digital-mode", next).commit(); }
            catch (RuntimeException unavailable) { saved = false; }
            if (!saved) {
                toast("时钟样式未保存，请重试"); return;
            }
            digitalClockMode = next; showClockMode();
        }

        private void showClockMode() {
            clock.setVisibility(digitalClockMode ? View.GONE : View.VISIBLE);
            digitalClock.setVisibility(digitalClockMode ? View.VISIBLE : View.GONE);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = resolveSize(dp(340), widthSpec), height = resolveSize(dp(240), heightSpec);
            setMeasuredDimension(width, height);
            float density = getResources().getDisplayMetrics().density;
            float wd = width / density, hd = height / density;
            boolean micro = hd < 112 || wd < 180, compact = hd < 165 || wd < 260;
            boolean large = wd >= 360 && hd >= 184;
            int pad = Math.min(dp(micro ? 6 : large ? 16 : 10), Math.min(width, height) / 8);
            int inner = Math.max(0, width - pad * 2), usable = Math.max(0, height - pad * 2);
            int header = Math.min(dp(micro ? 24 : large ? 36 : 31), usable / 3);
            int gap = Math.min(dp(micro ? 5 : large ? 12 : 8), Math.max(0, usable - header) / 5);
            int bodyY = pad + header + gap, bodyHeight = Math.max(0, usable - header - gap);
            int columnGap = Math.min(dp(micro ? 6 : large ? 16 : 10), inner / 10);
            int clockColumn = Math.max(0, Math.round((inner - columnGap) * .43f));
            int face = Math.min(clockColumn, bodyHeight);
            box(trackBox, pad, pad, inner, header);
            box(clockBox, pad + (clockColumn - face) / 2,
                    bodyY + (bodyHeight - face) / 2, face, face);
            box(digitalClockBox, pad, bodyY, clockColumn, bodyHeight);
            int infoX = pad + clockColumn + columnGap;
            int infoWidth = Math.max(0, width - pad - infoX);
            int lineGap = Math.min(dp(micro ? 2 : 5), bodyHeight / 24);
            int infoHeight = bodyHeight - lineGap * 2;
            int dateHeight = Math.min(dp(micro ? 22 : large ? 36 : 29), Math.round(infoHeight * .36f));
            int locationHeight = Math.min(dp(micro ? 20 : large ? 45 : 29), Math.round(infoHeight * .32f));
            int weatherHeight = Math.max(0, infoHeight - dateHeight - locationHeight);
            box(dateBox, infoX, bodyY, infoWidth, dateHeight);
            box(weatherBox, infoX, dateBox.bottom + lineGap, infoWidth, weatherHeight);
            box(locationBox, infoX, weatherBox.bottom + lineGap, infoWidth, locationHeight);

            int headerInner = Math.max(0, inner - trackRow.getPaddingLeft() - trackRow.getPaddingRight());
            fit(tracks, micro ? 11 : large ? 16 : 14, Math.round(headerInner * .64f), header, 1, true);
            fit(trackStatus, micro ? 9 : large ? 12 : 11, Math.round(headerInner * .36f), header, 1, true);
            fit(date, micro ? 12 : large ? 21 : compact ? 15 : 18,
                    infoWidth, dateHeight, 1, true);
            fit(weather, micro ? 11 : large ? 19 : 15,
                    infoWidth, weatherHeight, compact ? 1 : 2, false);
            fit(location, micro ? 10 : large ? 16 : 13, infoWidth, locationHeight, large ? 2 : 1, false);
            measureBox(trackRow, trackBox); measureBox(clock, clockBox);
            measureBox(digitalClock, digitalClockBox);
            measureBox(date, dateBox);
            measureBox(weather, weatherBox); measureBox(location, locationBox);
        }

        private void fit(TextView label, int sp, int width, int height, int lines, boolean fitWidth) {
            if (label.getMaxLines() != lines) label.setMaxLines(lines);
            float desired = cockpitTextSize(sp) * getResources().getDisplayMetrics().scaledDensity;
            sizingPaint.setTypeface(label.getTypeface()); sizingPaint.setTextSize(Math.max(1, desired));
            sizingPaint.getFontMetrics(sizingMetrics);
            String value = label.getText().toString();
            // Measure the actual Chinese glyphs too: a fallback font can be
            // taller than the Latin font's nominal top/bottom on this car.
            String sample = value.replace('\n', ' ');
            if (sample.isEmpty()) sample = "国星期";
            sizingPaint.getTextBounds(sample, 0, sample.length(), glyphBounds);
            float glyphTop = Math.min(sizingMetrics.top, glyphBounds.top);
            float glyphBottom = Math.max(sizingMetrics.bottom, glyphBounds.bottom);
            float lineHeight = Math.max(1, glyphBottom - glyphTop);
            int neededLines = lines > 1 && (value.indexOf('\n') >= 0
                    || sizingPaint.measureText(value) > Math.max(0, width)) ? lines : 1;
            float availableHeight = Math.max(0, height - label.getPaddingTop() - label.getPaddingBottom() - dp(2));
            float factor = Math.min(1, availableHeight / (lineHeight * neededLines));
            if (fitWidth) {
                float widest = 0; int start = 0;
                for (int line = 0; line < lines && start < value.length(); line++) {
                    int end = value.indexOf('\n', start);
                    if (end < 0) end = value.length();
                    widest = Math.max(widest, sizingPaint.measureText(value, start, end));
                    start = end + 1;
                }
                if (widest > 0) factor = Math.min(factor, Math.max(0, width) / widest);
            }
            float pixels = Math.max(1, desired * factor);
            if (Math.abs(label.getTextSize() - pixels) > .1f)
                label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pixels);
        }
        private void box(android.graphics.Rect rect, int x, int y, int width, int height) {
            rect.set(x, y, x + Math.max(0, width), y + Math.max(0, height));
        }
        private void measureBox(View view, android.graphics.Rect rect) {
            view.measure(MeasureSpec.makeMeasureSpec(rect.width(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rect.height(), MeasureSpec.EXACTLY));
        }
        private void place(View view, android.graphics.Rect rect) {
            view.layout(rect.left, rect.top, rect.right, rect.bottom);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            place(trackRow, trackBox); place(clock, clockBox); place(digitalClock, digitalClockBox);
            place(date, dateBox);
            place(weather, weatherBox); place(location, locationBox);
        }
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
            boolean shouldDuck = supportsMountedAmapOverlay() && KuwoPlaybackClient.PACKAGE.equals(configuredMusic);
            navigationAudio.setEnabled(shouldDuck);
            if (resumed) navigationAudio.setKuwoPlaybackType(music.navigationDuckingContentType());
        }
        startup.onPackagesChanged();
    }
    private void updateStatus() {
        Date now = new Date();
        if (clock != null) clock.setTime(now.getTime());
        if (clockPanel != null) clockPanel.setDate(now);
        SharedPreferences p = cn.eado1027.track.Settings.prefs(this);
        boolean on = p.getBoolean(cn.eado1027.track.Settings.ENABLED, true);
        String status = p.getString(cn.eado1027.track.Settings.STATUS, "等待定位");
        String recordLabel = !on ? "轨迹已暂停" : !cn.eado1027.track.Settings.fine(this) ? "定位未授权"
                : status.startsWith("正在记录") ? "● 轨迹记录中"
                : status.contains("等待车辆") || status.contains("等待下一次") ? "● 等待行驶"
                : status.contains("失败") ? "轨迹需检查" : "● 自动轨迹";
        setTextIfChanged(trackStatus, on ? "已开启" : "已暂停");
        trackStatus.setTextColor(on && cn.eado1027.track.Settings.fine(this) ? CYAN : MUTED);
        trackStatus.setContentDescription(on ? "自动轨迹：" + status : "轨迹记录已暂停");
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
        if (showcaseHome != null) showcaseHome.setMusic(state);
        for (DockIconView icon : dockIcons) icon.setPlaying(state != null && state.playingKnown && state.playing);
        if (rhythm != null && state != null) rhythm.setState(state);
        updateHomeAmbient();
    }
    private void updateHomeAmbient() {
        if (homeAmbient == null) return;
        ExternalMusicController.State state = music == null ? null : music.getState();
        boolean playing = state != null && state.playingKnown && state.playing;
        homeAmbient.setRunning(resumed && !showcaseVisible && (pager == null || !pager.isPlayerVisible()) && playing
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
        if (showcaseHome != null && showcaseVisible) showcaseHome.setRhythmFrame(frame);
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
                    if (useOverlay != (floatingMap != null) || useWidget != (amapHomeWidget != null)) {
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
        if (showcaseHome != null) showcaseHome.setConditions(state);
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
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1f);
        params.setMargins(dp(3), dp(2), dp(3), dp(2));
        row.addView(button, params);
    }

    private void showSettingsCategory(SettingsCategory category) {
        userAction();
        LinearLayout box = column();
        switch (category) {
            case VEHICLE_EVENTS:
                addSetting(box, "语音提示词", () -> CarEventVoiceSettingsView.show(this));
                addSettingsSwitch(box, "语音播报与屏幕提示", CarEventVoice.PREF_ENABLED, DesktopFullscreen.hasVehicleBar(),
                        () -> { if (eventFlash != null) eventFlash.clear(); });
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
                addSettingsSwitch(box, "主页背景变色", "home-color-motion-enabled", true, this::updateHomeAmbient);
                addSettingsSwitch(box, "底栏彩带", "dock-ribbon-enabled", true, this::updateDockSelection);
                addSetting(box, "编辑组件布局", this::startLayout);
                addSetting(box, "预设布局", this::showLayoutPresets);
                break;
            case NAVIGATION:
                addSetting(box, "选择地图 · " + LauncherPreferences.appName(this, configuredMap, "高德地图"), () -> chooseApp(true, false));
                addSetting(box, "重新打开导航", () -> {
                    if (floatingMap != null) floatingMap.refresh();
                    if (amapHomeWidget != null) amapHomeWidget.refresh();
                    else if (navigation != null) navigation.refresh();
                });
                if (supportsMountedAmapOverlay()) {
                    boolean enabled = floatingMapEnabled();
                    addSetting(box, enabled ? "关闭高德悬浮地图" : "开启高德悬浮地图", () -> {
                        LauncherPreferences.prefs(this).edit().putBoolean(AMAP_FLOAT_ENABLED, !enabled).apply();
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
                addSetting(box, "小白球 · 透明度设置", () -> DesktopReturnBallSettingsView.show(this));
                addSetting(box, DesktopReturnBallService.hasPermission(this)
                        ? "小白球 · 已开启" : "开启小白球与后台启动权限", () -> {
                    if (DesktopReturnBallService.hasPermission(this)) DesktopReturnBallService.startIfAllowed(this);
                    else launchSettings(DesktopReturnBallService.permissionIntent(this));
                });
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
                addSetting(box, "车机系统设置", () -> launchSettings(new Intent(Settings.ACTION_SETTINGS)));
                addSetting(box, "退出桌面并停止轨迹", this::exitDesktop);
                break;
        }
        showSettingsSheet(category.title, box, this::showSettings);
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
        TextView source = text("前进时的后车测距未接入，以下开关仅保存偏好", 14, MUTED);
        source.setPadding(dp(8), dp(6), dp(8), dp(4));
        box.addView(source);
        addSettingsSwitch(box, "行驶中后车过近", RearAssist.DRIVE_PREF, true, carEngine::clearRearTarget);
        addSettingsSwitch(box, "等红灯与低速跟车", RearAssist.QUEUE_PREF, true, carEngine::clearRearTarget);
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
        CarEventVoice.speak(this, Events.get("engine_start"), null, this::showEventSpeechPrompt, vehicleVoiceDucking);
    }

    private void showEventSpeechPrompt(String text) {
        // A factory reversing image may leave the launcher focused under the camera.
        if (!resumed || !hasWindowFocus() || eventFlash == null || carEngine.cameraOverlayBlocked()) return;
        boolean aboveFloatingMap = floatingMap != null && pager != null && !pager.isPlayerVisible();
        eventFlash.show(text, night, aboveFloatingMap);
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
            clearSheetBindings(); if (settingsDialog == dialog) settingsDialog = null;
            deferMapRestore();
            applyApps();
        });
    }
    private void updatePalette() {
        BG = night ? 0xFF223A37 : 0xFFDFEFE5;
        CARD = night ? 0x80456158 : 0x80F2FAEF;
        WHITE = CockpitTheme.foreground(night); MUTED = CockpitTheme.secondary(night);
        CYAN = CockpitTheme.accent(night);
    }
    private void applyTheme(boolean value) {
        night = value; updatePalette();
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
        if (playerPage != null) playerPage.applyNight(night);
        if (musicPanel != null) musicPanel.applyNight(night);
        if (showcaseHome != null) showcaseHome.applyNight(night);
        if (speedBadge != null) speedBadge.setNight(night);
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
        if (amapHomeWidget != null && amapHomeWidget.onActivityResult(request, result, data)) return;
        if (request == SHOWCASE_WALLPAPER) {
            if (result == RESULT_OK && data != null && data.getData() != null && showcaseHome != null)
                showcaseHome.loadWallpaper(data.getData(), true);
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
    private LinearLayout card() { LinearLayout v = column(); v.setPadding(dp(12), dp(8), dp(12), dp(10)); v.setBackground(round(CARD, 18)); return v; }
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
    private LinearLayout.LayoutParams margin(int w, int h, int left) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(w), dp(h)); p.leftMargin = dp(left); return p; }
    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { return "2.3.0"; }
    }
    private Drawable panel(int color, int radius) {
        if (color == CARD) return CockpitTheme.card(this, night, radius);
        GradientDrawable drawable = round(color, radius);
        drawable.setStroke(dp(1), night ? 0x18D8E9EE : 0xFFDDE6EC);
        return drawable;
    }
    private StateListDrawable pressBackground() {
        StateListDrawable result = new StateListDrawable();
        result.addState(new int[]{android.R.attr.state_pressed}, round(night ? 0x3EA4DBCF : 0x2C36836C, 12));
        result.addState(new int[]{android.R.attr.state_focused}, round(night ? 0x2EA4DBCF : 0x2236836C, 12));
        result.addState(new int[]{}, round(Color.TRANSPARENT, 12));
        return result;
    }
    private void clipPanel(View view, int radius) {
        if (Build.VERSION.SDK_INT >= 21) view.setClipToOutline(true);
    }
    private TextView editAction(String label, Runnable action) {
        TextView view = text(label, 11, WHITE); view.setGravity(Gravity.CENTER);
        themeBindings.add(() -> view.setBackground(pressBackground())); view.setOnClickListener(v -> action.run()); return view;
    }
    private GlyphButton iconButton(String kind, String title, Runnable action) {
        GlyphButton button = new GlyphButton(kind); button.setContentDescription(title);
        themeBindings.add(() -> button.setBackground(pressBackground())); button.setOnClickListener(v -> action.run()); return button;
    }
    private void updateDockSelection() {
        boolean home = !showcaseVisible && (pager == null || !pager.isPlayerVisible());
        updateHomeAmbient();
        if (globalDock != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) globalDock.getLayoutParams();
            int rhythmSpace = homeRhythm == null ? 0 : homeRhythm.getLayoutParams().height;
            if (pager != null) pager.setDesktopBottomInset(home ? 0 : lp.height + lp.topMargin + lp.bottomMargin + rhythmSpace);
            globalDock.setVisibility(home ? View.VISIBLE : View.GONE);
        }
        if (homeRhythm != null) {
            homeRhythm.setVisibility(home ? View.VISIBLE : View.GONE);
            homeRhythm.onVisible(resumed && home);
        }
        if (dockRibbon != null) {
            dockRibbon.setEnabled(LauncherPreferences.prefs(this).getBoolean("dock-ribbon-enabled", true));
            dockRibbon.setRunning(resumed && home);
        }
        for (DockIconView icon : dockIcons) icon.setHostResumed(resumed && home);
        for (Runnable binding : dockBindings) binding.run();
        if (showcaseHome != null) {
            showcaseHome.setVisibility(showcaseVisible ? View.VISIBLE : View.GONE);
            showcaseHome.onVisible(resumed && showcaseVisible);
        }
    }

    private void showShowcaseHome() {
        userAction();
        if (workspace != null && workspace.isEditing()) finishLayout();
        showcaseVisible = true;
        if (desktopStage != null) { desktopStage.setVisibility(View.VISIBLE); desktopStage.setAlpha(0f); }
        if (showcaseHome != null) showcaseHome.setVisibility(View.VISIBLE);
        if (musicPanel != null) musicPanel.onVisible(false);
        if (homeRhythm != null) homeRhythm.onVisible(false);
        if (homeAmbient != null) homeAmbient.setRunning(false);
        syncFloatingMapBounds(); updateDockSelection(); updateFloatingMap(); updateSpeedBadge();
        if (showcaseHome != null && rhythm != null) showcaseHome.setRhythmFrame(rhythm.getFrame());
        if (showcaseHome != null) showcaseHome.requestFocus();
    }

    private void closeShowcaseHome() {
        if (!showcaseVisible) return;
        showcaseVisible = false;
        if (showcaseHome != null) showcaseHome.setVisibility(View.GONE);
        if (desktopStage != null) { desktopStage.setVisibility(View.VISIBLE); desktopStage.setAlpha(1f); }
        syncFloatingMapBounds();
        updateDockSelection(); updateFloatingMap(); updateSpeedBadge();
    }

    private void chooseShowcaseWallpaper() {
        userAction();
        Intent picker = new Intent(Build.VERSION.SDK_INT >= 19
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        if (Build.VERSION.SDK_INT >= 19) picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(picker, SHOWCASE_WALLPAPER); }
        catch (RuntimeException unavailable) { toast("当前系统没有可用的图片选择器"); }
    }

    private View dockItem(String kind, String title, Runnable action) {
        boolean car = DesktopFullscreen.hasVehicleBar();
        LinearLayout item = row(); item.setGravity(Gravity.CENTER); item.setFocusable(true); item.setContentDescription(title);
        themeBindings.add(() -> item.setBackground(pressBackground()));
        DockIconView icon = new DockIconView(this, kind);
        int iconInset = dp(car ? 6 : 4);
        icon.setPadding(iconInset, iconInset, iconInset, iconInset);
        dockIcons.add(icon);
        int iconSize = dp(car ? 58 : 42);
        item.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));
        TextView label = text(title, car ? 23 : 16, MUTED);
        label.setGravity(Gravity.CENTER_VERTICAL); label.setSingleLine(true);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setPadding(dp(car ? 9 : 6), 0, 0, 0);
        item.addView(label, new LinearLayout.LayoutParams(-2, -1));
        Runnable selection = () -> {
            icon.setActive(false);
            icon.setColorFilter(night ? 0xFFADDCCD : 0xFF336D61, PorterDuff.Mode.SRC_IN);
            label.setTextColor(WHITE);
        };
        dockBindings.add(selection); themeBindings.add(selection);
        item.setOnClickListener(v -> { icon.animateSelection(); action.run(); });
        item.setLayoutParams(new LinearLayout.LayoutParams(0, -1, 1)); return item;
    }
    private final class GlyphButton extends ImageView {
        GlyphButton(String kind) {
            super(LauncherActivity.this); setScaleType(ScaleType.FIT_CENTER);
            setPadding(dp(12), dp(11), dp(12), dp(11));
            themeBindings.add(() -> setColorFilter(WHITE, PorterDuff.Mode.SRC_IN)); setKind(kind);
        }
        void setKind(String kind) {
            if (kind.equals("nav") || kind.equals("music") || kind.equals("apps") || kind.equals("settings")) {
                setImageDrawable(new NavigationMenuIconDrawable(kind)); return;
            }
            int resource = kind.equals("previous") ? android.R.drawable.ic_media_previous
                    : kind.equals("next") ? android.R.drawable.ic_media_next
                    : kind.equals("pause") ? android.R.drawable.ic_media_pause
                    : kind.equals("nav") ? android.R.drawable.ic_menu_compass
                    : kind.equals("apps") ? android.R.drawable.ic_menu_sort_by_size
                    : kind.equals("track") ? android.R.drawable.ic_menu_mylocation
                    : kind.equals("sync") ? android.R.drawable.ic_popup_sync
                    : kind.equals("layout") ? android.R.drawable.ic_menu_crop
                    : kind.equals("settings") ? android.R.drawable.ic_menu_preferences
                    : android.R.drawable.ic_media_play;
            setImageResource(resource);
        }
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
        LinearLayout surface = column(); surface.setPadding(dp(20), dp(12), dp(20), dp(16));
        themeBindings.add(() -> surface.setBackground(CockpitTheme.dialog(this, night, 23)));
        LinearLayout heading = row();
        final AlertDialog[] holder = new AlertDialog[1];
        if (backAction != null) {
            TextView back = editAction("返回", () -> {
                deferMapRestore();
                if (holder[0] != null) holder[0].dismiss();
                main.post(backAction);
            });
            themeBindings.add(() -> back.setTextColor(CYAN));
            heading.addView(back, new LinearLayout.LayoutParams(dp(56), -1));
        }
        TextView label = text(title, 18, WHITE); label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
        TextView done = editAction("完成", () -> { if (holder[0] != null) holder[0].dismiss(); });
        themeBindings.add(() -> done.setTextColor(CYAN)); heading.addView(done, new LinearLayout.LayoutParams(dp(54), -1));
        surface.addView(heading, new LinearLayout.LayoutParams(-1, dp(44)));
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
