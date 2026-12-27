package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Human verification and explicit revocation of a local, remembered sync relationship. */
public final class HotspotActivity extends Activity {
    private static final int WHITE = Color.rgb(240, 246, 252);
    private static final int MUTED = Color.rgb(166, 184, 201);
    private static final int ACCENT = Color.rgb(134, 204, 255);

    private HotspotCoordinator hotspot;
    private InternalPageTheme pageTheme;
    private Button control, approve, reject, forget;
    private TextView status, details, comparison;
    private FrameLayout qrPanel;
    private TextView qrEmpty;
    private SyncCard syncCard;
    private String shownAddress = "";
    private TrackHotspotServer.Pairing shown;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable checkPairing = new Runnable() {
        @Override public void run() {
            render();
            main.postDelayed(this, 350L);
        }
    };

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(DesktopFullscreen.vehicleTypography(base));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        DesktopFullscreen.fitVehicleBar(this);
        getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN,
                android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT < 21) {
            showUnsupportedVersion();
            return;
        }
        hotspot = HotspotCoordinator.get(this);
        LinearLayout info = new LinearLayout(this); info.setOrientation(LinearLayout.VERTICAL);
        button(info, "‹ 返回桌面", this::returnToDesktop);
        TextView heading = line("热点同步", 30, WHITE); heading.setTypeface(null, Typeface.BOLD);
        info.addView(heading);
        info.addView(line("车机连接 iPhone 个人热点后，用 1027EADO 扫描中央二维码。", 20, MUTED));
        status = line("", 22, ACCENT); info.addView(status);
        details = line("", 17, MUTED); details.setTypeface(Typeface.MONOSPACE); info.addView(details);
        info.addView(line("首次配对时，请核对两端的六码。", 18, MUTED));
        ScrollView infoScroll = new ScrollView(this); infoScroll.addView(info);

        LinearLayout actions = new LinearLayout(this); actions.setOrientation(LinearLayout.VERTICAL);
        control = button(actions, "开启首次配对", () -> {
            if (hotspot.isManual()) hotspot.stopManual();
            else hotspot.startManual();
            render();
        });
        comparison = line("", 40, WHITE);
        comparison.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        comparison.setGravity(Gravity.CENTER);
        actions.addView(comparison);
        approve = button(actions, "号码一致，确认并记住 iPhone", () -> {
            hotspot.approve(shown);
            render();
        });
        reject = button(actions, "不一致，拒绝配对", () -> {
            TrackHotspotServer active = hotspot.server();
            if (active != null) active.rejectPairing(shown);
            render();
        });
        forget = button(actions, "忘记已配对 iPhone", () -> {
            AlertDialog confirmation = new AlertDialog.Builder(this)
                .setTitle("关闭自动同步？")
                .setMessage("将忘记这台 iPhone。车机轨迹仍会保留；再同步需重新配对。")
                .setNegativeButton("取消", null)
                .setPositiveButton("忘记配对", (dialog, which) -> {
                    hotspot.stopManual();
                    hotspot.forget();
                    render();
                }).show();
            if (pageTheme != null) pageTheme.styleDialog(confirmation);
            restoreOverlayWindow();
        });
        actions.addView(line("确认并记住后，下次可自动同步。", 18, MUTED));
        ScrollView actionScroll = new ScrollView(this); actionScroll.addView(actions);
        qrPanel = new FrameLayout(this); qrPanel.setBackgroundColor(Color.WHITE);
        qrEmpty = line("正在准备连接…", 22, Color.rgb(72, 83, 98)); qrEmpty.setGravity(Gravity.CENTER);
        qrEmpty.setPadding(dp(20), dp(20), dp(20), dp(20));
        qrPanel.addView(qrEmpty, new FrameLayout.LayoutParams(-1, -1));
        TextView caption = line("用 1027EADO 扫描", 20, WHITE); caption.setGravity(Gravity.CENTER);
        syncCard = new SyncCard(infoScroll, qrPanel, caption, actionScroll);
        setContentView(syncCard);
        restoreOverlayWindow();
        // Opening this page is the explicit request to show a usable connection.
        if (DesktopSession.isActive() && !hotspot.isManual()) hotspot.startManual();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        DesktopFullscreen.showVehicleBar(this);
        if (pageTheme == null) pageTheme = new InternalPageTheme(this);
        pageTheme.start();
        restoreOverlayWindow();
        DesktopFullscreen.apply(this);
        if (!DesktopSession.isActive()) {
            startActivity(new android.content.Intent(this, LauncherActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
        }
    }

    @Override protected void onPause() {
        if (pageTheme != null) pageTheme.stop();
        super.onPause();
    }

    @Override protected void onStart() {
        super.onStart();
        if (hotspot != null) main.post(checkPairing);
    }

    @Override protected void onStop() {
        main.removeCallbacks(checkPairing);
        if (hotspot != null) hotspot.stopManual();
        super.onStop();
    }

    private void showUnsupportedVersion() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(13, 22, 34));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(12), dp(20), dp(20));
        scroll.addView(body);
        setContentView(scroll);
        body.addView(line("热点同步", 24, WHITE));
        body.addView(line("热点同步需要 Android 5.0 或更新系统。当前系统可继续在本机使用 GPS 自动记录轨迹，并导出 GPX 文件。", 18, MUTED));
        button(body, "返回桌面", this::returnToDesktop);
    }

    private void returnToDesktop() {
        startActivity(new android.content.Intent(this, LauncherActivity.class).setAction(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    private void render() {
        TrackHotspotServer active = hotspot.server();
        boolean remembered = hotspot.hasRemembered();
        control.setText(hotspot.isManual() ? "结束手动开启" : remembered ? "临时显示连接方式" : "开启首次配对");
        forget.setVisibility(remembered ? View.VISIBLE : View.GONE);
        shown = active == null ? null : active.pendingPairing();
        int visibility = shown == null ? View.GONE : View.VISIBLE;
        comparison.setVisibility(visibility);
        approve.setVisibility(visibility);
        reject.setVisibility(visibility);
        if (shown != null) {
            status.setText("请和 iPhone 核对，只有 6 位数字完全一致才确认。");
            comparison.setText(shown.code);
        } else if (active != null && remembered) {
            status.setText(hotspot.isAdvertised() ? "已记住 iPhone · 在 iPhone 打开「记录」即可同步"
                    : "已配对 · 自动发现暂未就绪，可扫描下方二维码连接");
        } else if (active != null) {
            status.setText(hotspot.isAdvertised() ? "已开启 · 等待 iPhone 自动发现" : "已开启 · 自动搜索不到可扫下方二维码");
        } else if (hotspot.isManual() && !hotspot.problem().isEmpty()) {
            status.setText(hotspot.problem());
        } else {
            status.setText(remembered ? "已配对 · 等待车机 Wi-Fi 和轨迹助手运行" : "未配对 · 请先开启首次配对");
        }

        String address = active == null ? "" : active.address();
        if (!address.equals(shownAddress)) {
            shownAddress = address;
            qrPanel.removeAllViews();
            if (!address.isEmpty()) {
                qrPanel.addView(HotspotAddressQr.create(this, address), new FrameLayout.LayoutParams(-1, -1));
            } else qrPanel.addView(qrEmpty, new FrameLayout.LayoutParams(-1, -1));
            details.setText(address.isEmpty() ? "" : "备用地址  " + address);
        }
        if (address.isEmpty()) qrEmpty.setText(hotspot.isManual() ? "等待 Wi-Fi 连接" : "请开启配对");
        if (pageTheme != null) pageTheme.apply();
        qrEmpty.setTextColor(Color.rgb(72, 83, 98));
        restoreOverlayWindow();
        if (syncCard != null) syncCard.applyNight(LauncherPreferences.prefs(this).getBoolean("ui-night", false));
    }

    private Button button(LinearLayout parent, String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(20);
        button.setAllCaps(false);
        button.setMinHeight(dp(54));
        button.setPadding(dp(12), dp(10), dp(12), dp(10));
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(10);
        parent.addView(button, params);
        return button;
    }

    private TextView line(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setPadding(0, dp(6), 0, dp(6));
        return label;
    }

    private void restoreOverlayWindow() {
        // InternalPageTheme styles ordinary pages with an opaque window. This
        // page instead keeps its desktop visible behind the centered sync card.
        Drawable current = getWindow().getDecorView().getBackground();
        if (!(current instanceof ColorDrawable) || ((ColorDrawable) current).getColor() != Color.TRANSPARENT)
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        WindowManager.LayoutParams attributes = getWindow().getAttributes();
        if ((attributes.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) == 0)
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        if (attributes.dimAmount != .38f) {
            attributes.dimAmount = .38f;
            getWindow().setAttributes(attributes);
        }
    }

    /** Keeps the code at the physical screen center on the landscape cockpit. */
    private final class SyncCard extends ViewGroup {
        private final View info, code, caption, actions;
        private final Rect bounds = new Rect(), infoRect = new Rect(), codeRect = new Rect();
        private final Rect captionRect = new Rect(), actionsRect = new Rect();
        private Drawable cardBackground;
        private Boolean night;

        SyncCard(View info, View code, View caption, View actions) {
            super(HotspotActivity.this);
            this.info = info; this.code = code; this.caption = caption; this.actions = actions;
            setWillNotDraw(false);
            setClipChildren(true);
            for (View child : new View[]{info, code, caption, actions}) addView(child, new LayoutParams(-1, -1));
            applyNight(false);
        }
        void applyNight(boolean value) {
            if (night != null && night.booleanValue() == value) return;
            night = value;
            cardBackground = CockpitTheme.card(HotspotActivity.this, value, 28);
            cardBackground.setBounds(bounds);
            invalidate();
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(w, h);
            int margin = Math.min(dp(16), Math.min(w, h) / 10);
            boolean landscape = w >= h && w >= dp(600);
            int cw = Math.max(1, Math.min(w - margin * 2, dp(landscape ? 1280 : 580)));
            int ch = Math.max(1, Math.min(h - margin * 2, dp(landscape ? 640 : 780)));
            bounds.set((w - cw) / 2, (h - ch) / 2, (w + cw) / 2, (h + ch) / 2);
            int pad = Math.min(dp(20), Math.min(cw, ch) / 12), gap = dp(18);
            int captionHeight = Math.min(dp(40), ch / 8);
            if (landscape) {
                int edge = Math.max(37, Math.min(dp(518), ch - dp(104)) / 37 * 37);
                edge = Math.min(edge, Math.max(37, (cw - pad * 2 - gap * 2) / 2 / 37 * 37));
                codeRect.set((w - edge) / 2, (h - edge) / 2, (w + edge) / 2, (h + edge) / 2);
                infoRect.set(bounds.left + pad, bounds.top + pad, codeRect.left - gap, bounds.bottom - pad);
                actionsRect.set(codeRect.right + gap, bounds.top + pad, bounds.right - pad, bounds.bottom - pad);
            } else {
                int infoHeight = Math.min(dp(104), ch / 5), actionHeight = Math.min(dp(160), ch / 4);
                int space = Math.max(37, ch - pad * 2 - infoHeight - actionHeight - captionHeight - dp(24));
                int edge = Math.max(37, Math.min(cw - pad * 2, space) / 37 * 37);
                infoRect.set(bounds.left + pad, bounds.top + pad, bounds.right - pad, bounds.top + pad + infoHeight);
                int top = infoRect.bottom + dp(8);
                codeRect.set((w - edge) / 2, top, (w + edge) / 2, top + edge);
                actionsRect.set(bounds.left + pad, bounds.bottom - pad - actionHeight, bounds.right - pad, bounds.bottom - pad);
            }
            captionRect.set(codeRect.left, codeRect.bottom + dp(4), codeRect.right, codeRect.bottom + dp(4) + captionHeight);
            cardBackground.setBounds(bounds);
            measureAt(info, infoRect); measureAt(code, codeRect); measureAt(caption, captionRect); measureAt(actions, actionsRect);
        }
        private void measureAt(View child, Rect rect) {
            child.measure(MeasureSpec.makeMeasureSpec(Math.max(0, rect.width()), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.max(0, rect.height()), MeasureSpec.EXACTLY));
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            place(info, infoRect); place(code, codeRect); place(caption, captionRect); place(actions, actionsRect);
        }
        private void place(View child, Rect rect) { child.layout(rect.left, rect.top, rect.right, rect.bottom); }
        @Override protected void onDraw(Canvas canvas) { cardBackground.draw(canvas); }
    }

    private int dp(int size) { return (int) (size * getResources().getDisplayMetrics().density + 0.5f); }
}
