package cn.eado1027.phone;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.ImageFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Local QR decoding, independent of Google Play Services and third-party scanner apps.
 * The only successful result is an unmodified eado-track://private-IPv4:port QR.
 * The caller must validate it again, show the address, then perform six-digit pairing separately.
 */
@SuppressWarnings("deprecation")
public final class CarQrScannerActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    public static final String EXTRA_QR_CODE = "qrCode";
    public static final String EXTRA_MANUAL_ENTRY = "manualEntry";
    private static final int CAMERA_PERMISSION = 40;
    private static final int MAX_PIXELS = 1280 * 720;
    private static final long FRAME_INTERVAL_MS = 330;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "eado-qr-decoder"); thread.setDaemon(true); return thread;
    });
    private final MultiFormatReader reader = new MultiFormatReader();
    private FrameLayout preview;
    private SurfaceView surface;
    private TextView status, cameraAction, torchAction;
    private Camera camera;
    private int frameWidth, frameHeight, previewRotation;
    private int generation;
    private long lastFrame;
    private boolean resumed, surfaceReady, decoding, returned, permissionAsked, torch;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        permissionAsked = state != null && state.getBoolean("permissionAsked");
        getWindow().setStatusBarColor(Color.rgb(10, 17, 26));
        getWindow().setNavigationBarColor(Color.rgb(10, 17, 26));
        getWindow().getDecorView().setSystemUiVisibility(0);
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        reader.setHints(hints);
        buildView();
    }

    private void buildView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(10, 17, 26));
        preview = new FrameLayout(this);
        preview.setClipChildren(true);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        preview.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        root.addView(new ScanFrame(), new FrameLayout.LayoutParams(-1, -1));
        preview.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> fitPreview());
        surface.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                Camera active = camera;
                if (active != null) try { active.autoFocus((success, owner) -> { }); } catch (RuntimeException ignored) { }
                view.performClick();
            }
            return true;
        });

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(18), dp(14), dp(18), dp(12));
        header.setBackgroundColor(0xD90A111A);
        TextView back = action("返回", this::finish);
        header.addView(back, new LinearLayout.LayoutParams(-2, dp(44)));
        TextView title = label("扫描车机二维码", 23, Color.WHITE);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        header.addView(title);
        TextView instructions = label("打开车机「热点同步」，将二维码放入框内", 14, 0xFFD7E4F3);
        instructions.setPadding(0, dp(8), 0, 0);
        header.addView(instructions);
        root.addView(header, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(18), dp(12), dp(18), dp(16));
        footer.setBackgroundColor(0xE60A111A);
        status = label("正在准备相机…", 14, 0xFFD7E4F3);
        status.setGravity(Gravity.CENTER);
        footer.addView(status, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout buttons = new LinearLayout(this);
        cameraAction = action("开启相机", this::requestCamera);
        buttons.addView(cameraAction, new LinearLayout.LayoutParams(0, dp(48), 1));
        torchAction = action("补光", this::toggleTorch);
        torchAction.setVisibility(View.GONE);
        buttons.addView(torchAction, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView manual = action("手动输入地址", () -> {
            returned = true;
            setResult(RESULT_CANCELED, new Intent().putExtra(EXTRA_MANUAL_ENTRY, true));
            finish();
        });
        buttons.addView(manual, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams buttonSize = new LinearLayout.LayoutParams(-1, -2);
        buttonSize.topMargin = dp(12);
        footer.addView(buttons, buttonSize);
        root.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera();
        else if (!permissionAsked) requestCamera();
        else showPermissionFallback();
    }

    @Override protected void onPause() {
        resumed = false;
        stopCamera();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onPause();
    }

    @Override protected void onDestroy() {
        stopCamera();
        decoder.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("permissionAsked", permissionAsked);
        super.onSaveInstanceState(state);
    }

    private void requestCamera() {
        if (!resumed || returned) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera(); return;
        }
        if (permissionAsked && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))); }
            catch (RuntimeException unavailable) { status.setText("可在系统设置允许相机，或手动输入车机地址"); }
            return;
        }
        permissionAsked = true;
        requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != CAMERA_PERMISSION || !resumed) return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) openCamera();
        else showPermissionFallback();
    }

    private void showPermissionFallback() {
        status.setText("允许相机后可扫码，也可以手动输入车机地址");
        cameraAction.setText(permissionAsked && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                ? "相机权限设置" : "开启相机");
        cameraAction.setVisibility(View.VISIBLE);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { surfaceReady = true; openCamera(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { fitPreview(); }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { surfaceReady = false; stopCamera(); }

    private void openCamera() {
        if (!resumed || !surfaceReady || returned || camera != null
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        Camera opened = null;
        try {
            int count = Camera.getNumberOfCameras(), selected = -1;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int index = 0; index < count; index++) {
                Camera.getCameraInfo(index, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { selected = index; break; }
            }
            if (selected < 0 && count > 0) selected = 0;
            if (selected < 0) throw new IOException("No camera");
            Camera.getCameraInfo(selected, info);
            opened = Camera.open(selected);
            Camera.Parameters parameters = opened.getParameters();
            Camera.Size size = chooseSize(parameters.getSupportedPreviewSizes());
            if (size == null) throw new IOException("No bounded preview");
            parameters.setPreviewSize(size.width, size.height);
            parameters.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = parameters.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            else if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_AUTO))
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            opened.setParameters(parameters);
            Camera.Size actual = opened.getParameters().getPreviewSize();
            if (actual.width <= 0 || actual.height <= 0 || (long) actual.width * actual.height > MAX_PIXELS)
                throw new IOException("Unbounded preview");
            frameWidth = actual.width; frameHeight = actual.height;
            int display = getWindowManager().getDefaultDisplay().getRotation();
            int degrees = display == Surface.ROTATION_90 ? 90 : display == Surface.ROTATION_180 ? 180
                    : display == Surface.ROTATION_270 ? 270 : 0;
            previewRotation = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                    ? (360 - (info.orientation + degrees) % 360) % 360
                    : (info.orientation - degrees + 360) % 360;
            opened.setDisplayOrientation(previewRotation);
            opened.setPreviewDisplay(surface.getHolder());
            camera = opened; generation++; decoding = false; lastFrame = 0; torch = false;
            opened.setPreviewCallbackWithBuffer(this);
            int bufferLength = frameWidth * frameHeight * 3 / 2;
            opened.addCallbackBuffer(new byte[bufferLength]);
            opened.addCallbackBuffer(new byte[bufferLength]);
            opened.startPreview();
            fitPreview();
            cameraAction.setVisibility(View.GONE);
            List<String> flash = parameters.getSupportedFlashModes();
            torchAction.setText("补光");
            torchAction.setVisibility(flash != null && flash.contains(Camera.Parameters.FLASH_MODE_TORCH) ? View.VISIBLE : View.GONE);
            status.setText("对准车机二维码，点击画面可对焦");
        } catch (IOException | RuntimeException unavailable) {
            if (camera == opened) camera = null;
            if (opened != null) try { opened.release(); } catch (RuntimeException ignored) { }
            generation++; decoding = false;
            torchAction.setVisibility(View.GONE);
            cameraAction.setText("重试相机"); cameraAction.setVisibility(View.VISIBLE);
            status.setText("相机暂不可用，可重试或手动输入车机地址");
        }
    }

    private static Camera.Size chooseSize(List<Camera.Size> sizes) {
        Camera.Size chosen = null;
        long best = Long.MAX_VALUE;
        if (sizes == null) return null;
        for (Camera.Size size : sizes) {
            long pixels = (long) size.width * size.height;
            if (size.width <= 0 || size.height <= 0 || pixels > MAX_PIXELS) continue;
            long score = Math.abs(pixels - 640L * 480L);
            if (score < best) { chosen = size; best = score; }
        }
        return chosen;
    }

    private void fitPreview() {
        if (surface == null || preview == null || frameWidth <= 0 || frameHeight <= 0
                || preview.getWidth() == 0 || preview.getHeight() == 0) return;
        boolean rotated = previewRotation == 90 || previewRotation == 270;
        int width = rotated ? frameHeight : frameWidth, height = rotated ? frameWidth : frameHeight;
        float scale = Math.max(preview.getWidth() / (float) width, preview.getHeight() / (float) height);
        int targetWidth = Math.round(width * scale), targetHeight = Math.round(height * scale);
        android.view.ViewGroup.LayoutParams old = surface.getLayoutParams();
        if (old != null && old.width == targetWidth && old.height == targetHeight) return;
        surface.setLayoutParams(new FrameLayout.LayoutParams(targetWidth, targetHeight, Gravity.CENTER));
    }

    @Override public void onPreviewFrame(byte[] bytes, Camera owner) {
        if (owner != camera || !resumed || returned || !surfaceReady) return;
        try {
            long now = SystemClock.elapsedRealtime();
            int width = frameWidth, height = frameHeight, length = width * height;
            if (decoding || now - lastFrame < FRAME_INTERVAL_MS || length <= 0
                    || length > MAX_PIXELS || bytes == null || bytes.length < length) return;
            lastFrame = now; decoding = true;
            int epoch = generation;
            byte[] luminance = Arrays.copyOf(bytes, length);
            try {
                decoder.execute(() -> {
                    String found = null;
                    try {
                        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                                luminance, width, height, 0, 0, width, height, false);
                        Result result = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(source)));
                        if (result != null) found = result.getText();
                    } catch (ReaderException | RuntimeException notReadable) {
                        // No result is normal. Never log or persist camera pixels or scanned text.
                    } finally { reader.reset(); }
                    final String value = found;
                    main.post(() -> {
                        if (epoch != generation || !resumed || returned || isFinishing()) return;
                        decoding = false;
                        if (value == null) return;
                        if (!isValidCarCode(value)) {
                            status.setText("这不是有效的车机同步二维码，请对准车机「热点同步」页面");
                            return;
                        }
                        returned = true;
                        setResult(RESULT_OK, new Intent().putExtra(EXTRA_QR_CODE, value));
                        finish();
                    });
                });
            } catch (RejectedExecutionException stopping) { decoding = false; }
        } finally {
            if (owner == camera && resumed) try { owner.addCallbackBuffer(bytes); } catch (RuntimeException ignored) { }
        }
    }

    /** Only the self-owned local pairing URI. No arbitrary URL, token, query or fragment is accepted. */
    public static boolean isValidCarCode(String value) {
        final String prefix = "eado-track://";
        if (value == null || value.length() > 34 || !value.startsWith(prefix)) return false;
        String address = value.substring(prefix.length());
        if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}:[0-9]{1,5}")) return false;
        String[] fields = address.split("[.:]");
        if (fields.length != 5) return false;
        int[] numbers = new int[5];
        for (int index = 0; index < 5; index++) numbers[index] = Integer.parseInt(fields[index]);
        for (int index = 0; index < 4; index++) if (numbers[index] > 255) return false;
        boolean privateHost = numbers[0] == 10
                || numbers[0] == 172 && numbers[1] >= 16 && numbers[1] <= 31
                || numbers[0] == 192 && numbers[1] == 168;
        return privateHost && numbers[4] >= 1 && numbers[4] <= 65535;
    }

    private void toggleTorch() {
        Camera active = camera;
        if (active == null) return;
        try {
            Camera.Parameters parameters = active.getParameters();
            List<String> flash = parameters.getSupportedFlashModes();
            if (flash == null || !flash.contains(Camera.Parameters.FLASH_MODE_TORCH)) return;
            torch = !torch;
            parameters.setFlashMode(torch ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            active.setParameters(parameters);
            torchAction.setText(torch ? "关闭补光" : "补光");
        } catch (RuntimeException unavailable) { status.setText("此设备暂不支持补光，可继续扫码或手动输入"); }
    }

    private void stopCamera() {
        generation++; decoding = false;
        Camera old = camera; camera = null;
        if (old == null) return;
        try { old.setPreviewCallbackWithBuffer(null); } catch (RuntimeException ignored) { }
        if (torch) try {
            Camera.Parameters parameters = old.getParameters();
            parameters.setFlashMode(Camera.Parameters.FLASH_MODE_OFF); old.setParameters(parameters);
        } catch (RuntimeException ignored) { }
        torch = false;
        try { old.stopPreview(); } catch (RuntimeException ignored) { }
        try { old.release(); } catch (RuntimeException ignored) { }
    }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
    }
    private TextView action(String text, Runnable action) {
        TextView view = label(text, 15, 0xFFB6D8FF);
        view.setGravity(Gravity.CENTER); view.setPadding(dp(9), dp(8), dp(9), dp(8));
        view.setMinHeight(dp(44));
        view.setOnClickListener(unused -> action.run()); return view;
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class ScanFrame extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        ScanFrame() { super(CarQrScannerActivity.this); setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); }
        @Override protected void onDraw(Canvas canvas) {
            float side = Math.min(getWidth() * .74f, getHeight() * .46f);
            float left = (getWidth() - side) * .5f, top = (getHeight() - side) * .5f;
            box.set(left, top, left + side, top + side);
            paint.setStyle(Paint.Style.FILL); paint.setColor(0x4D000000);
            canvas.drawRect(0, 0, getWidth(), top, paint);
            canvas.drawRect(0, box.bottom, getWidth(), getHeight(), paint);
            canvas.drawRect(0, top, left, box.bottom, paint);
            canvas.drawRect(box.right, top, getWidth(), box.bottom, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2)); paint.setColor(0xFFE6F2FF);
            canvas.drawRoundRect(box, dp(16), dp(16), paint);
        }
    }
}
