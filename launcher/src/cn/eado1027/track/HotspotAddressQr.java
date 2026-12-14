package cn.eado1027.track;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;
import java.nio.charset.Charset;

/** Small, dependency-free QR byte encoder for the public LAN address only. */
final class HotspotAddressQr extends View {
    private static final int SIZE = 29;  // ISO/IEC 18004 Model 2, version 3-L.
    private static final int DATA_WORDS = 55, ECC_WORDS = 15;
    private final boolean[][] modules;
    private final Paint paint = new Paint();

    static View create(Context context, String address) {
        return new HotspotAddressQr(context, address);
    }

    private HotspotAddressQr(Context context, String address) {
        super(context);
        modules = encode(address);
        setContentDescription("扫描二维码连接车机，不含配对密钥");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int preferred = Math.round(184 * getResources().getDisplayMetrics().density);
        setMeasuredDimension(resolveSize(preferred, widthSpec), resolveSize(preferred, heightSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int cell = Math.min(getWidth(), getHeight()) / (SIZE + 8);
        if (cell < 1) return;
        int total = (SIZE + 8) * cell;
        int left = (getWidth() - total) / 2, top = (getHeight() - total) / 2;
        paint.setColor(Color.WHITE);
        canvas.drawRect(left, top, left + total, top + total, paint);
        paint.setColor(Color.BLACK);
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            if (modules[y][x]) {
                int px = left + (x + 4) * cell, py = top + (y + 4) * cell;
                canvas.drawRect(px, py, px + cell, py + cell, paint);
            }
        }
    }

    static boolean[][] encode(String address) {
        if (!address.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}:[0-9]{1,5}")) {
            throw new IllegalArgumentException("Expected IPv4 address and port");
        }
        byte[] payload = ("eado-track://" + address).getBytes(Charset.forName("US-ASCII"));
        int[] words = new int[DATA_WORDS + ECC_WORDS];
        int offset = put(words, 0, 4, 4);       // Byte mode, then 8-bit count.
        offset = put(words, offset, payload.length, 8);
        for (byte value : payload) offset = put(words, offset, value & 255, 8);
        offset = put(words, offset, 0, 4);       // Terminator leaves byte alignment.
        for (int i = offset / 8; i < DATA_WORDS; i++) {
            words[i] = ((i - offset / 8) & 1) == 0 ? 0xec : 0x11;
        }
        appendErrorCorrection(words);

        boolean[][] matrix = new boolean[SIZE][SIZE];
        boolean[][] reserved = new boolean[SIZE][SIZE];
        for (int i = 0; i < SIZE; i++) {
            draw(matrix, reserved, i, 6, (i & 1) == 0);
            draw(matrix, reserved, 6, i, (i & 1) == 0);
        }
        finder(matrix, reserved, 3, 3);
        finder(matrix, reserved, SIZE - 4, 3);
        finder(matrix, reserved, 3, SIZE - 4);
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
            draw(matrix, reserved, 22 + dx, 22 + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        }
        format(matrix, reserved);

        int bit = 0;
        for (int right = SIZE - 1; right > 0; right -= 2) {
            if (right == 6) right--;
            boolean upward = ((right + 1) & 2) == 0;
            for (int i = 0; i < SIZE; i++) {
                int y = upward ? SIZE - 1 - i : i;
                for (int x = right; x >= right - 1; x--) {
                    if (reserved[y][x]) continue;
                    boolean dark = bit < words.length * 8
                            && ((words[bit >>> 3] >>> (7 - (bit & 7))) & 1) != 0;
                    matrix[y][x] = dark ^ (((x + y) & 1) == 0); // mask 0
                    bit++;
                }
            }
        }
        return matrix;
    }

    private static int put(int[] words, int position, int value, int count) {
        for (int i = count - 1; i >= 0; i--, position++) {
            words[position >>> 3] |= ((value >>> i) & 1) << (7 - (position & 7));
        }
        return position;
    }

    private static int multiply(int x, int y) {
        int result = 0;
        while (y != 0) {
            if ((y & 1) != 0) result ^= x;
            y >>>= 1;
            x = (x << 1) ^ ((x & 0x80) != 0 ? 0x11d : 0);
        }
        return result;
    }

    private static void appendErrorCorrection(int[] words) {
        int[] divisor = new int[ECC_WORDS];
        divisor[ECC_WORDS - 1] = 1;
        for (int i = 0, root = 1; i < ECC_WORDS; i++, root = multiply(root, 2)) {
            for (int j = 0; j < ECC_WORDS; j++) {
                divisor[j] = multiply(divisor[j], root) ^ (j + 1 < ECC_WORDS ? divisor[j + 1] : 0);
            }
        }
        for (int i = 0; i < DATA_WORDS; i++) {
            int factor = words[i] ^ words[DATA_WORDS];
            for (int j = 0; j < ECC_WORDS; j++) {
                int next = j + 1 < ECC_WORDS ? words[DATA_WORDS + j + 1] : 0;
                words[DATA_WORDS + j] = next ^ multiply(divisor[j], factor);
            }
        }
    }

    private static void draw(boolean[][] matrix, boolean[][] reserved, int x, int y, boolean dark) {
        matrix[y][x] = dark;
        reserved[y][x] = true;
    }

    private static void finder(boolean[][] matrix, boolean[][] reserved, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) {
            int x = cx + dx, y = cy + dy;
            if (x < 0 || x >= SIZE || y < 0 || y >= SIZE) continue;
            int radius = Math.max(Math.abs(dx), Math.abs(dy));
            draw(matrix, reserved, x, y, radius != 2 && radius != 4);
        }
    }

    private static void format(boolean[][] matrix, boolean[][] reserved) {
        int bits = 0x77c4; // BCH format value for error level L and mask 0.
        for (int i = 0; i <= 5; i++) draw(matrix, reserved, 8, i, set(bits, i));
        draw(matrix, reserved, 8, 7, set(bits, 6));
        draw(matrix, reserved, 8, 8, set(bits, 7));
        draw(matrix, reserved, 7, 8, set(bits, 8));
        for (int i = 9; i < 15; i++) draw(matrix, reserved, 14 - i, 8, set(bits, i));
        for (int i = 0; i < 8; i++) draw(matrix, reserved, SIZE - 1 - i, 8, set(bits, i));
        for (int i = 8; i < 15; i++) draw(matrix, reserved, 8, SIZE - 15 + i, set(bits, i));
        draw(matrix, reserved, 8, SIZE - 8, true);
    }

    private static boolean set(int value, int bit) { return ((value >>> bit) & 1) != 0; }
}
