package cn.eado1027.phone;

import android.app.*;
import android.content.*;
import android.hardware.biometrics.*;
import android.os.*;
import android.security.keystore.*;
import android.text.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Optional local control code. Every use requires fresh system authentication. */
final class ControlPin {
    private static final String STORE = "local-control-v1";
    private static final String PREFIX = "cn.eado1027.phone.control.";
    private static final int AUTH = BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.DEVICE_CREDENTIAL;

    private static SharedPreferences store(Context context) { return context.getSharedPreferences(STORE,Context.MODE_PRIVATE); }
    static boolean saved(Context c,String scope) { return Build.VERSION.SDK_INT >= 30 && !scope.isEmpty() && store(c).contains(scope); }
    static void remove(Context c,String scope) {
        if (scope.isEmpty()) return;
        store(c).edit().remove(scope).apply();
        try { KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null); keys.deleteEntry(PREFIX+scope); }
        catch (Exception ignored) { }
    }
    private static void toast(Activity host,String msg) { Toast.makeText(host,msg,Toast.LENGTH_LONG).show(); }
    private static boolean available(Activity host) {
        return Build.VERSION.SDK_INT >= 30 && host.getSystemService(BiometricManager.class).canAuthenticate(AUTH)==BiometricManager.BIOMETRIC_SUCCESS;
    }

    static void setup(Activity host,Runnable changed) {
        String scope = OwnerToolsActivity.currentScope(host);
        if (scope.isEmpty()) { toast(host,"请先选择车辆"); return; }
        if (Build.VERSION.SDK_INT<30) { toast(host,"当前系统请在每次控车时手动输入控车码"); return; }
        EditText input = new EditText(host);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        input.setSaveEnabled(false); input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setHint("请输入 4–12 位控车码");
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle("本机控车码")
                .setMessage("每次使用都需要验证指纹、人脸或设备密码。保存不会向车辆发送指令。")
                .setView(input).setPositiveButton("验证并保存",null).setNegativeButton("取消",null);
        if (saved(host,scope)) builder.setNeutralButton("删除",(d,w) -> { remove(host,scope); changed.run(); });
        AlertDialog dialog = builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> input.setText(""));
        dialog.show();
        dialog.getButton(-1).setOnClickListener(v -> {
            if (!available(host)) { toast(host,"请先设置系统锁屏密码"); return; }
            int length = input.length();
            if (length<4 || length>12) { input.setError("请输入 4–12 位数字"); return; }
            byte[] plain = new byte[length];
            for (int i=0;i<length;i++) {
                char digit = input.getText().charAt(i);
                if (digit<'0' || digit>'9') { Arrays.fill(plain,(byte)0); input.setError("请输入数字"); return; }
                plain[i]=(byte)digit;
            }
            dialog.dismiss();
            authenticate(host,scope,"保存控车码",plain,null,changed);
        });
    }

    static void attach(Activity host,LinearLayout form,EditText pin,AlertDialog dialog,String action) {
        String scope = OwnerToolsActivity.currentScope(host);
        if (!saved(host,scope) || !available(host)) return;
        Button verify = new Button(host); verify.setText("验证身份并确认" + action);
        form.addView(verify,new LinearLayout.LayoutParams(-1,-2));
        verify.setOnClickListener(v -> {
            if (!dialog.isShowing()) return;
            verify.setEnabled(false);
            authenticate(host,scope,"确认" + action,null,bytes -> {
                if (!dialog.isShowing() || !pin.isAttachedToWindow() || !dialog.getWindow().getDecorView().isAttachedToWindow()) return;
                char[] digits = new char[bytes.length];
                for (int i=0;i<bytes.length;i++) digits[i]=(char)bytes[i];
                try { pin.setText(digits,0,digits.length); dialog.getButton(-1).performClick(); }
                finally { Arrays.fill(digits,'\0'); pin.setText(""); }
            },() -> verify.setEnabled(true));
        });
    }

    private interface Use { void run(byte[] bytes); }

    @android.annotation.TargetApi(30)
    private static void authenticate(Activity host,String scope,String title,byte[] plain,Use use,Runnable done) {
        boolean save = plain != null;
        long generation = CloudVehicleClient.getInstance(host).sessionGeneration();
        Runnable clear = () -> {
            if (save) Arrays.fill(plain,(byte)0);
            if (!host.isDestroyed() && !host.isFinishing()) done.run();
        };
        try {
            String alias = PREFIX+scope;
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
            if (!keys.containsAlias(alias) && save) {
                KeyGenerator generator = KeyGenerator.getInstance("AES","AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setUserAuthenticationRequired(true).setUserAuthenticationParameters(0,
                                KeyProperties.AUTH_BIOMETRIC_STRONG|KeyProperties.AUTH_DEVICE_CREDENTIAL).build());
                generator.generateKey();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] encrypted = save ? null : Base64.decode(store(host).getString(scope,""),Base64.NO_WRAP);
            if (save) cipher.init(Cipher.ENCRYPT_MODE,keys.getKey(alias,null));
            else cipher.init(Cipher.DECRYPT_MODE,keys.getKey(alias,null),new GCMParameterSpec(128,encrypted,0,12));
            new BiometricPrompt.Builder(host).setTitle(title).setSubtitle("1027EADO · 仅限本次操作")
                    .setAllowedAuthenticators(AUTH).setConfirmationRequired(true).build()
                    .authenticate(new BiometricPrompt.CryptoObject(cipher),new CancellationSignal(),host.getMainExecutor(),
                            new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationError(int code,CharSequence msg) { clear.run(); }
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    byte[] raw = null;
                    try {
                        if (host.isDestroyed() || host.isFinishing() || !scope.equals(OwnerToolsActivity.currentScope(host))
                                || generation != CloudVehicleClient.getInstance(host).sessionGeneration()
                                || result.getCryptoObject()==null || result.getCryptoObject().getCipher()!=cipher) return;
                        if (save) {
                            byte[] iv = cipher.getIV(), sealed = cipher.doFinal(plain);
                            if (iv.length!=12) throw new IllegalStateException();
                            byte[] data = Arrays.copyOf(iv,iv.length+sealed.length);
                            System.arraycopy(sealed,0,data,iv.length,sealed.length);
                            if (!store(host).edit().putString(scope,Base64.encodeToString(data,Base64.NO_WRAP)).commit()) throw new IllegalStateException();
                            toast(host,"已保存到本机");
                        } else {
                            if (!saved(host,scope)) return;
                            raw = cipher.doFinal(encrypted,12,encrypted.length-12);
                            use.run(raw);
                        }
                    } catch (Exception error) { toast(host,"请重新保存控车码或手动输入"); }
                    finally { if (raw!=null) Arrays.fill(raw,(byte)0); clear.run(); }
                }
            });
        } catch (Exception error) { clear.run(); toast(host,"本机验证不可用，可手动输入控车码"); }
    }
}
