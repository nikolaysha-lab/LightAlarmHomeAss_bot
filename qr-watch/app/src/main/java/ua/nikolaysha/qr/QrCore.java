package ua.nikolaysha.qr;

import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

import java.util.EnumMap;
import java.util.Map;

/** Матрица QR по тексту (на часах код только рисуется; распознавание фото — в приложении на телефоне) */
public final class QrCore {
    private QrCore() {}

    /** Модули без поля: true — тёмный. Уровень коррекции M, как на телефоне. */
    public static boolean[][] matrix(String text) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        ByteMatrix m = Encoder.encode(text, ErrorCorrectionLevel.M, hints).getMatrix();
        int n = m.getWidth();
        boolean[][] out = new boolean[n][n];
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) out[y][x] = m.get(x, y) == 1;
        return out;
    }
}
