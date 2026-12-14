package cn.eado1027.phone;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import java.net.URI;
import java.net.URISyntaxException;

/** Playback of owner-selected video files and explicitly requested HTTPS streams. */
public final class DashcamActivity extends Activity {
    private static final int OPEN_VIDEO = 31;
    private static final String DEMO =
            "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8";
    private VideoView video;
    private TextView status, empty;
    private MediaController controller;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        int choice = getSharedPreferences("display", MODE_PRIVATE).getInt("appearance", 0);
        boolean dark = choice == 2 || choice == 0 && (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int background = Color.parseColor(dark ? "#101923" : "#EFF5F7");
        int ink = Color.parseColor(dark ? "#F3F7FB" : "#152D41");
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(background);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(12), dp(18), dp(24));
        scroll.addView(body);
        body.addView(button("返回记录", this::finish));
        TextView title = new TextView(this);
        title.setText("行车记录仪");
        title.setTextSize(24);
        title.setTextColor(ink);
        title.setPadding(0, dp(12), 0, dp(12));
        body.addView(title);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        body.addView(frame, new LinearLayout.LayoutParams(-1, dp(220)));
        video = new VideoView(this);
        frame.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        controller = new MediaController(this);
        video.setMediaController(controller);
        empty = new TextView(this);
        empty.setTextColor(Color.WHITE);
        empty.setGravity(Gravity.CENTER);
        empty.setText("选择本机视频或输入播放地址");
        frame.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        status = new TextView(this);
        status.setTextColor(ink);
        status.setPadding(0, dp(12), 0, dp(8));
        body.addView(status);

        EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        address.setHint("HTTPS 播放地址");
        address.setHintTextColor(Color.parseColor(dark ? "#ADC1D2" : "#536A7D"));
        address.setTextColor(ink);
        address.setSaveEnabled(false);
        body.addView(address);
        body.addView(button("在线播放", () -> {
            String value = address.getText().toString().trim();
            Uri stream = httpsUri(value);
            if (stream == null) address.setError("请输入有效的 HTTPS 视频地址");
            else load(stream, "在线视频", false);
        }));
        body.addView(button("选择本机录像", () -> {
            Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("video/*");
            try { startActivityForResult(open, OPEN_VIDEO); }
            catch (ActivityNotFoundException e) { status.setText("这台设备没有文件选择器"); }
        }));
        body.addView(button("播放公开样片", () -> load(Uri.parse(DEMO), "公开样片", true)));
        body.addView(button("停止播放", () -> stop("已停止播放")));
        body.setFocusableInTouchMode(true);
        body.requestFocus();
        setContentView(scroll);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != OPEN_VIDEO || result != RESULT_OK || data == null) return;
        Uri selected = data.getData();
        if (selected != null && "content".equals(selected.getScheme())) load(selected, "本机录像", false);
    }

    @Override protected void onPause() {
        super.onPause();
        stop("");
    }

    private void load(Uri source, String name, boolean muted) {
        stop("正在加载" + name + "…");
        video.setOnPreparedListener(player -> {
            if (muted) player.setVolume(0, 0);
            status.setText(name);
            empty.setVisibility(TextView.GONE);
        });
        video.setOnErrorListener((player, what, extra) -> {
            stop("无法播放，请检查链接、网络或视频格式。");
            return true;
        });
        video.setOnCompletionListener(player -> status.setText("播放结束"));
        video.setVideoURI(source);
        video.start();
    }

    private void stop(String message) {
        if (video == null) return;
        video.stopPlayback();
        controller.hide();
        empty.setVisibility(TextView.VISIBLE);
        status.setText(message);
    }

    private static Uri httpsUri(String input) {
        try {
            URI value = new URI(input);
            if ("https".equalsIgnoreCase(value.getScheme()) && value.getHost() != null
                    && value.getRawUserInfo() == null) return Uri.parse(value.toASCIIString()).normalizeScheme();
        } catch (URISyntaxException ignored) { }
        return null;
    }

    private Button button(String label, Runnable action) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setOnClickListener(unused -> action.run());
        return view;
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
