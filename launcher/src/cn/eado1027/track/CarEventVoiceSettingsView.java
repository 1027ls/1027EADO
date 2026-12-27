package cn.eado1027.track;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.Map;

/** Front-end editor for local vehicle-event speech phrases and audio routing. */
public final class CarEventVoiceSettingsView extends LinearLayout {
    private final Activity activity;
    private final SharedPreferences values;
    private final Map<String, EditText> phrases = new LinkedHashMap<String, EditText>();
    private final EditText audioStream, fallbackStream, speechRate, speechPitch;
    private final SeekBar volume;
    private final TextView title, note;
    private final int foreground, muted, surface, accent;
    private final CarEventVoicePack voicePack;
    private final boolean vehicleVoice;

    public static AlertDialog show(Activity activity) {
        CarEventVoiceSettingsView content = new CarEventVoiceSettingsView(activity);
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(content);
        final AlertDialog dialog = new AlertDialog.Builder(activity).setView(scroll)
                .setPositiveButton("保存", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(ignored -> {
            Window window = dialog.getWindow();
            if (window != null) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                window.setLayout(Math.min(content.dp(620), Math.round(activity.getResources()
                        .getDisplayMetrics().widthPixels * .94f)),
                        Math.round(activity.getResources().getDisplayMetrics().heightPixels * .88f));
                window.setBackgroundDrawable(CockpitTheme.dialog(activity,
                        content.isNight(), 24));
            }
            JadeActions.buttons(dialog,content.isNight());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                content.save();
                dialog.dismiss();
            });
        });
        dialog.show();
        return dialog;
    }

    private CarEventVoiceSettingsView(Activity activity) {
        super(activity);
        this.activity = activity;
        values = LauncherPreferences.prefs(activity);
        vehicleVoice = CarEventVoice.usesVehicleVoice();
        boolean night = isNight();
        foreground = CockpitTheme.foreground(night);
        muted = CockpitTheme.secondary(night);
        surface = night ? 0xFF22303B : Color.WHITE;
        accent = CockpitTheme.accent(night);
        setOrientation(VERTICAL);
        setPadding(dp(20), dp(16), dp(20), dp(16));

        title = text("车机事件语音", 21);
        addView(title, row(0));
        note = text("提示词可使用 {temperature} 和 {fan}。", 12);
        addView(note, row(6));

        addView(section("音色"), row(16));
        voicePack = CarEventVoicePack.selected(activity);
        addView(text(vehicleVoice ? "原车讯飞" : voicePack.label, 16), row(4));
        TextView volumeLabel = section("");
        volume = new SeekBar(activity);
        volume.setMax((vehicleVoice ? VoiceVolume.MAX : VoiceVolume.NORMAL) - 1);
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                volumeLabel.setText("播报音量 " + (progress + 1) + " 档");
                bar.setContentDescription(volumeLabel.getText());
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        int initialVolume = CarEventVoice.configuredVolume(activity);
        volumeLabel.setText("播报音量 " + initialVolume + " 档");
        volume.setContentDescription(volumeLabel.getText());
        volume.setProgress(initialVolume - 1);
        addView(volumeLabel, row(8));
        addView(volume, new LayoutParams(-1, dp(44)));
        if (activity instanceof LauncherActivity) {
            addView(button("试听", () -> ((LauncherActivity) activity)
                    .previewBuiltInVoice(voicePack, volume.getProgress() + 1)), row(6));
        }

        addView(section("事件提示词"), row(18));
        for (Events.Event event : Events.ALL) {
            // No calibrated target feed yet. The independent D-gear radar prompt stays editable.
            if ("rear_close".equals(event.key)) continue;
            EditText input = new EditText(activity);
            input.setSingleLine(true);
            input.setTextSize(16);
            input.setHint(event.label);
            input.setText(CarEventVoice.configuredTemplate(activity, event));
            input.setPadding(dp(12), 0, dp(12), 0);
            input.setTag(event.key);
            phrases.put(event.key, input);
            addView(labeled(event.label, input), row(7));
        }

        audioStream = numeric("音频通道", CarEventVoice.configuredValue(activity, "audio_stream", "10"), false);
        fallbackStream = numeric("回退通道", CarEventVoice.configuredValue(activity, "fallback_audio_stream", "3"), false);
        speechRate = numeric("语速（0.5 - 2.0）", CarEventVoice.configuredValue(activity, "speech_rate", "1.0"), true);
        speechPitch = numeric("音调（0.5 - 2.0）", CarEventVoice.configuredValue(activity, "speech_pitch", "1.0"), true);
        if (!vehicleVoice) {
            addView(section("音频设置"), row(16));
            addView(labeled("音频通道", audioStream), row(8));
            addView(labeled("回退通道", fallbackStream), row(8));
            addView(labeled("语速", speechRate), row(8));
            addView(labeled("音调", speechPitch), row(8));
        }

        Button reset = button("恢复默认提示词与音频设置", this::reset);
        addView(reset, row(16));
        render();
    }

    private void save() {
        SharedPreferences.Editor editor = values.edit();
        editor.putString(CarEventVoicePack.PREFERENCE, voicePack.key);
        editor.putInt(vehicleVoice ? CarEventVoice.VEHICLE_VOLUME : CarEventVoice.PREF_VOLUME,
                volume.getProgress() + 1);
        for (Map.Entry<String, EditText> entry : phrases.entrySet()) {
            editor.putString(CarEventVoice.PREF_PHRASE_PREFIX + entry.getKey(),
                    entry.getValue().getText().toString().trim());
        }
        if (!vehicleVoice) {
            editor.putString(CarEventVoice.PREF_AUDIO_STREAM, audioStream.getText().toString().trim());
            editor.putString(CarEventVoice.PREF_FALLBACK_STREAM, fallbackStream.getText().toString().trim());
            editor.putString(CarEventVoice.PREF_SPEECH_RATE, speechRate.getText().toString().trim());
            editor.putString(CarEventVoice.PREF_SPEECH_PITCH, speechPitch.getText().toString().trim());
        }
        editor.apply();
        CarEventVoice.reload(activity);
    }

    private void reset() {
        SharedPreferences.Editor editor = values.edit();
        for (String key : phrases.keySet()) editor.remove(CarEventVoice.PREF_PHRASE_PREFIX + key);
        editor.remove(CarEventVoice.PREF_VOLUME).remove(CarEventVoice.VEHICLE_VOLUME);
        editor.remove(CarEventVoice.PREF_AUDIO_STREAM).remove(CarEventVoice.PREF_FALLBACK_STREAM)
                .remove(CarEventVoice.PREF_SPEECH_RATE).remove(CarEventVoice.PREF_SPEECH_PITCH).apply();
        CarEventVoice.reload(activity);
        post(() -> {
            volume.setProgress(CarEventVoice.configuredVolume(activity) - 1);
            for (Map.Entry<String, EditText> entry : phrases.entrySet()) {
                entry.getValue().setText(CarEventVoice.configuredTemplate(activity, Events.get(entry.getKey())));
            }
            audioStream.setText(CarEventVoice.configuredValue(activity, "audio_stream", "10"));
            fallbackStream.setText(CarEventVoice.configuredValue(activity, "fallback_audio_stream", "3"));
            speechRate.setText(CarEventVoice.configuredValue(activity, "speech_rate", "1.0"));
            speechPitch.setText(CarEventVoice.configuredValue(activity, "speech_pitch", "1.0"));
        });
    }

    private TextView section(String value) {
        TextView view = text(value, 17);
        view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    private LinearLayout labeled(String label, EditText input) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(label, 13);
        row.addView(name, new LayoutParams(dp(190), dp(48)));
        row.addView(input, new LayoutParams(0, dp(48), 1f));
        return row;
    }

    private EditText numeric(String label, String value, boolean decimal) {
        EditText input = new EditText(activity);
        input.setText(value);
        input.setSingleLine(true);
        input.setTextSize(16);
        input.setHint(label);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        input.setPadding(dp(12), 0, dp(12), 0);
        return input;
    }

    private Button button(String value, Runnable action) {
        Button button = new Button(activity);
        button.setText(value); button.setTextSize(14); button.setAllCaps(false);
        button.setMinHeight(dp(44)); button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(activity);
        view.setText(value); view.setTextSize(size); view.setGravity(Gravity.CENTER_VERTICAL);
        view.setTextColor(foreground);
        return view;
    }

    private LayoutParams row(int top) {
        LayoutParams params = new LayoutParams(-1, -2);
        params.topMargin = dp(top); return params;
    }

    private GradientDrawable card() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(surface); drawable.setCornerRadius(dp(10)); return drawable;
    }

    private void render() {
        boolean night = isNight();
        setBackground(CockpitTheme.dialog(activity, night, 24));
        title.setTextColor(foreground); note.setTextColor(muted);
        for (EditText input : phrases.values()) {
            input.setTextColor(foreground); input.setHintTextColor(muted); input.setBackground(card());
        }
        for (EditText input : new EditText[]{audioStream, fallbackStream, speechRate, speechPitch}) {
            input.setTextColor(foreground); input.setHintTextColor(muted); input.setBackground(card());
        }
    }

    private boolean isNight() { return values.getBoolean("ui-night", false); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
