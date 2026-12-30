package ua.nikolaysha.svet;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/** Знак «Світлячок»: дом из светящихся точек, в окне — светлячок. Рисуется кодом в четырёх состояниях:
 *  on — дом и окно горят; off — дом погас, светлячок светит сам (батарея); low — светлячок тускнеет и краснеет;
 *  nolink — всё серое, в окне «?». Значок приложения на рабочем столе — всегда «on» (ic_app.xml). */
final class Logo {
    private Logo() {}

    /** точки контура дома: x, y, радиус, яркость (0..1) — в квадрате 120×120 */
    private static final float[][] DOTS = {
            {60, 24, 4.2f, 1}, {49, 33, 3.8f, 1}, {71, 33, 3.8f, 1}, {38, 42, 3.4f, 1}, {82, 42, 3.4f, 1},
            {27, 51, 3f, 1}, {93, 51, 3f, 1}, {31, 64, 2.6f, .85f}, {89, 64, 2.6f, .85f}, {31, 77, 2.4f, .75f},
            {89, 77, 2.4f, .75f}, {31, 90, 2.2f, .65f}, {89, 90, 2.2f, .65f}, {44, 97, 2f, .55f}, {60, 97, 2f, .55f}, {76, 97, 2f, .55f}};

    static String state(String type) {
        return "on".equals(type) || "full".equals(type) ? "on" : "critical".equals(type) ? "low" : "off";
    }

    /** px — сторона картинки; plate — рисовать ли тёмную плашку (для уведомления — да, на часах — нет) */
    static Bitmap bitmap(String st, int px, boolean plate) {
        Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        draw(new Canvas(b), st, px, plate);
        return b;
    }

    static void draw(Canvas c, String st, float size, boolean plate) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.save();
        c.scale(size / 120f, size / 120f);
        if (plate) {
            p.setShader(new LinearGradient(0, 0, 0, 120, 0xFF1E2A44, 0xFF0F1626, Shader.TileMode.CLAMP));
            c.drawRoundRect(new RectF(0, 0, 120, 120), 28, 28, p);
            p.setShader(null);
        }
        boolean on = "on".equals(st), low = "low".equals(st), none = "nolink".equals(st);
        // на часах (без плашки, на чёрном) погасший дом светлее, иначе его не видно
        int dot = on ? 0xFFFFD84A : none ? (plate ? 0xFF2E3650 : 0xFF6A7390) : (plate ? 0xFF4A5470 : 0xFFA3ACC4);
        for (float[] d : DOTS) {
            p.setColor(dot); p.setAlpha(on ? (int) (255 * d[3]) : 255);
            c.drawCircle(d[0], d[1], d[2], p);
        }
        p.setAlpha(255);
        p.setColor(plate ? 0xFF0B1020 : 0xFF1A2236); // на чёрном экране часов окно чуть светлее фона
        c.drawRoundRect(new RectF(45, 58, 75, 84), 6, 6, p);
        if (none) {
            p.setColor(0xFF5A6480); p.setTextSize(16); p.setFakeBoldText(true); p.setTextAlign(Paint.Align.CENTER);
            c.drawText("?", 60, 77, p);
            c.restore();
            return;
        }
        int core = low ? 0xFFFF8A8E : on ? 0xFFFFE98A : 0xFFFFD84A;
        int mid = low ? 0x99FF5A5F : 0xB3FFD84A;
        float gr = on ? 17 : plate ? 10 : 13; // на часах светлячок светит заметнее
        p.setShader(new RadialGradient(60, on ? 71 : 73, gr, new int[]{core, mid, Color.TRANSPARENT}, new float[]{0, .45f, 1}, Shader.TileMode.CLAMP));
        c.drawCircle(60, on ? 71 : 73, gr, p);
        p.setShader(null);
        p.setColor(core); p.setAlpha(on ? 255 : 210);
        c.drawCircle(60, 73, on ? 5 : 4, p);
        p.setAlpha(255);
        // голова и крылышки
        p.setColor(0xFF2E3650); c.drawCircle(60, 66, 2.8f, p);
        p.setColor(0xBF8FB4E8);
        c.save(); c.rotate(-25, 55, 69); c.drawOval(new RectF(51.4f, 66.8f, 58.6f, 71.2f), p); c.restore();
        c.save(); c.rotate(25, 65, 69); c.drawOval(new RectF(61.4f, 66.8f, 68.6f, 71.2f), p); c.restore();
        c.restore();
    }
}
