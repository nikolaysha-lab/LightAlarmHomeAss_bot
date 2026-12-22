package ua.nikolaysha.qr;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Распознать QR на фото и построить матрицу кода заново. Без Android — проверяется на обычной Java. */
public final class QrCore {
    private QrCore() {}

    /** Как decode, но если не вышло — пробует уменьшенные вдвое копии: усреднение убирает шум фото */
    public static String decodeRobust(int[] argb, int w, int h) {
        String t = decode(argb, w, h);
        while (t == null && Math.min(w, h) >= 400) {
            int nw = w / 2, nh = h / 2;
            int[] out = new int[nw * nh];
            for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
                int r = 0, g = 0, b = 0;
                for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) {
                    int c = argb[(2 * y + dy) * w + 2 * x + dx];
                    r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255;
                }
                out[y * nw + x] = 0xFF000000 | ((r / 4) << 16) | ((g / 4) << 8) | (b / 4);
            }
            argb = out; w = nw; h = nh;
            t = decode(argb, w, h);
        }
        return t;
    }

    /** Текст QR с картинки (пиксели ARGB) или null. Пробует оба бинаризатора и инверсию (светлый код на тёмном). */
    public static String decode(int[] argb, int w, int h) {
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        MultiFormatReader r = new MultiFormatReader();
        r.setHints(hints);
        LuminanceSource src = new RGBLuminanceSource(w, h, argb);
        LuminanceSource[] sources = { src, src.invert() };
        for (LuminanceSource s : sources) {
            for (int k = 0; k < 2; k++) {
                try {
                    BinaryBitmap bb = new BinaryBitmap(k == 0 ? new HybridBinarizer(s) : new GlobalHistogramBinarizer(s));
                    Result res = r.decodeWithState(bb);
                    if (res != null && res.getText() != null && !res.getText().isEmpty()) return res.getText();
                } catch (Exception ignored) {
                } finally { r.reset(); }
            }
        }
        return null;
    }

    /** Матрица модулей без поля: true — тёмный. Уровень коррекции M, как у большинства рабочих кодов. */
    public static boolean[][] matrix(String text) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        ByteMatrix m = Encoder.encode(text, ErrorCorrectionLevel.M, hints).getMatrix();
        int n = m.getWidth();
        boolean[][] out = new boolean[n][n];
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) out[y][x] = m.get(x, y) == 1;
        return out;
    }

    /** Модуль входит в один из трёх «глазков» (их рисуем отдельно скруглёнными квадратами) */
    public static boolean inFinder(int x, int y, int n) {
        return (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7);
    }
}
