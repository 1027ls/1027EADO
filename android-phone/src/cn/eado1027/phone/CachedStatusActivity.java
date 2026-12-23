package cn.eado1027.phone;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.view.WindowManager;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

/** Reads only a saved snapshot after a local identity check. No vehicle connection. */
public final class CachedStatusActivity extends Activity {
    private TextToSpeech speaker;
    private String owner;
    private long identity;
    private boolean verified;
    private CloudVehicleClient client;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        client = CloudVehicleClient.getInstance(this);
        identity = client.sessionGeneration();
        owner = OwnerToolsActivity.currentScope(this);
        if (owner.isEmpty() || client.cachedStatus() == null) { stop("没有已保存的车况"); return; }
        if (state != null) { finish(); return; }
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        Intent check = keyguard.createConfirmDeviceCredentialIntent("播报缓存车况","仅朗读本机已保存的车辆信息");
        if (check == null) { stop("请先设置系统锁屏密码"); return; }
        startActivityForResult(check,1);
    }

    private boolean current() {
        return !isFinishing() && !isDestroyed() && client.sessionGeneration()==identity
                && owner.equals(OwnerToolsActivity.currentScope(this));
    }

    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if (code!=1 || result!=RESULT_OK || !current()) { finish(); return; }
        JSONObject saved = client.cachedStatus();
        long at = client.cachedStatusFetchedAt();
        if (saved == null || at<=0 || !current()) { stop("没有已保存的车况"); return; }
        verified=true;
        String line = summary(saved,at);
        new AlertDialog.Builder(this).setTitle("缓存车况").setMessage(line).setPositiveButton("完成",null)
                .setOnDismissListener(d -> finish()).show();
        speaker = new TextToSpeech(this,status -> getWindow().getDecorView().post(() -> {
            if (!current() || !verified || speaker==null) return;
            Set<Voice> voices = status==TextToSpeech.SUCCESS ? speaker.getVoices() : null;
            if (voices!=null) for (Voice voice : voices) {
                if (!"zh".equals(voice.getLocale().getLanguage()) || voice.isNetworkConnectionRequired()) continue;
                if (speaker.setVoice(voice)==TextToSpeech.SUCCESS &&
                        speaker.speak(line,TextToSpeech.QUEUE_FLUSH,null,"cached-status")==TextToSpeech.SUCCESS) return;
            }
            Toast.makeText(this,"未找到可用的离线中文语音",Toast.LENGTH_SHORT).show();
        }));
    }
    static String summary(JSONObject saved,long at) {
        String time = new SimpleDateFormat("yyyy年M月d日 H点mm分",Locale.CHINA).format(new Date(at));
        double v = VehicleWatch.voltage(saved);
        double fuel = saved.optDouble("remainingFuel",Double.NaN), range = saved.optDouble("remainedOilMile",Double.NaN);
        return "本机保存时间 " + time + "。"
                + (fuel>=0 && fuel<=100 ? "剩余油量百分之" + Math.round(fuel) : "油量未提供") + "，"
                + (range>=0 && range<=10000 ? "续航" + Math.round(range) + "公里" : "续航未提供") + "，"
                + (Double.isNaN(v) ? "电压未提供" : String.format(Locale.ROOT,"电瓶电压%.1f伏",v)) + "。";
    }
    private void stop(String message) { Toast.makeText(this,message,Toast.LENGTH_SHORT).show(); finish(); }
    @Override protected void onStop() {
        if (verified) { verified=false; if (speaker!=null) speaker.stop(); finish(); }
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (speaker!=null) { speaker.stop(); speaker.shutdown(); speaker=null; }
        super.onDestroy();
    }
}
