package ua.nikolaysha.lift;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** Герой «Светлячка»: рисуется кодом (без картинок) — в уведомление и, с анимацией, на главный экран.
 *  Состояния: soon — настороже, off — решительный, on — спокойный, idle — ждёт. */
public class Hero extends View {
    String state = "idle";
    private float t; // время анимации, с
    private final ValueAnimator anim = ValueAnimator.ofFloat(0, 1);

    public Hero(Context c) {
        super(c);
        anim.setDuration(1000); anim.setRepeatCount(ValueAnimator.INFINITE); anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> { t = (System.nanoTime() / 1e9f) % 1000f; invalidate(); });
    }
    void set(String s) { state = s == null ? "idle" : s; invalidate(); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); anim.start(); }
    @Override protected void onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow(); }
    @Override protected void onDraw(Canvas c) { draw(c, state, Math.min(getWidth(), getHeight()), t); }

    /** картинка для уведомления (без анимации) */
    static Bitmap bitmap(String state, int px) {
        Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        draw(new Canvas(b), state, px, -1);
        return b;
    }

    static int accent(String s) {
        return "off".equals(s) ? 0xFFFF5A5F : "on".equals(s) ? 0xFF3ECF7A : "soon".equals(s) ? 0xFFFFB547 : 0xFFFFD84A;
    }
    private static int bg(String s) {
        return "off".equals(s) ? 0xFF33181C : "on".equals(s) ? 0xFF14301F : "soon".equals(s) ? 0xFF2E2A1A : 0xFF232634;
    }

    private static final String JACKET = "M-34 46 Q-30 22 -12 18 L12 18 Q30 22 34 46 Z",
            FACE = "M-17 -6 Q-18 14 0 17 Q18 14 17 -6 Q16 -22 0 -23 Q-16 -22 -17 -6 Z",
            HAIR = "M-21 -2 L-26 -14 L-19 -12 L-24 -26 L-14 -20 L-14 -34 L-5 -24 L0 -38 L5 -24 L14 -34 L14 -20 L24 -26 L19 -12 L26 -14 L21 -2 "
                    + "Q17 -12 12 -12 L9 -4 L5 -14 L0 -6 L-4 -15 L-9 -4 L-12 -12 Q-17 -12 -21 -2 Z",
            STREAK = "M5 -24 L9 -10 L11 -22 L14 -34 Z";

    /** t < 0 — неподвижный кадр. Координаты в квадрате 100×100 с центром в 0, круг радиусом 42. */
    static void draw(Canvas c, String s, float size, float t) {
        boolean live = t >= 0;
        float pulse = live ? 0.5f + 0.5f * (float) Math.sin(t * 2.4) : 1f;      // свечение пряди и канта
        float bob = live ? 0.9f * (float) Math.sin(t * 1.6) : 0f;              // лёгкое покачивание
        boolean blink = live && (t % 3.7f) < 0.13f;                             // моргает раз в ~4 с
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG), st = new Paint(Paint.ANTI_ALIAS_FLAG);
        st.setStyle(Paint.Style.STROKE); st.setStrokeCap(Paint.Cap.ROUND); st.setStrokeJoin(Paint.Join.ROUND);
        c.save();
        c.scale(size / 100f, size / 100f); c.translate(50, 50);
        if (live) { // ореол вокруг круга
            f.setColor(accent(s)); f.setAlpha((int) (40 + 50 * pulse)); c.drawCircle(0, 0, 47, f);
        }
        f.setAlpha(255); f.setColor(bg(s)); c.drawCircle(0, 0, 42, f);
        Path clip = new Path(); clip.addCircle(0, 0, 42, Path.Direction.CW); c.clipPath(clip);
        c.translate(0, bob);
        f.setColor(0xFF1E2230); c.drawPath(p(JACKET), f);
        int glow = (int) (150 + 105 * pulse);
        st.setColor(0xFFFFD84A); st.setAlpha(glow); st.setStrokeWidth(2f); c.drawPath(p("M-12 18 L0 30 L12 18"), st);
        st.setStrokeWidth(1.4f); st.setAlpha((int) (glow * 0.8f)); c.drawPath(p("M-30 44 Q-26 26 -12 20"), st);
        st.setAlpha(255);
        f.setColor(0xFFE9C9A8); c.drawRect(-6, 10, 6, 20, f);
        f.setColor(0xFFF2D3B3); c.drawPath(p(FACE), f);
        f.setColor(0xFF1A1B26); c.drawPath(p(HAIR), f);
        f.setColor(0xFFFFD84A); f.setAlpha(glow); c.drawPath(p(STREAK), f); f.setAlpha(255);
        face(c, s, st, f, blink);
        c.restore();
    }

    private static void face(Canvas c, String s, Paint st, Paint f, boolean blink) {
        st.setColor(0xFF1A1B26);
        String brows, eyes, mouth; float bw, ew, pr, py;
        switch (s) {
            case "soon": brows = "M-13 -5 L-4 -3 M13 -5 L4 -3"; bw = 2.4f; eyes = "M-12 1 L-5 1 M5 1 L12 1"; ew = 3f; pr = 1.5f; py = 1f; mouth = "M-4 10 L4 10"; break;
            case "off": brows = "M-14 -7 L-3 -2 M14 -7 L3 -2"; bw = 2.8f; eyes = "M-12 2 L-5 1 M5 1 L12 2"; ew = 3f; pr = 1.5f; py = 1.5f; mouth = "M-5 11 Q0 9 5 11"; break;
            default: brows = "M-13 -6 L-4 -5 M13 -6 L4 -5"; bw = 2.2f; eyes = "M-12 1 Q-8 -1 -5 1 M5 1 Q8 -1 12 1"; ew = 2.6f; pr = 1.4f; py = 1f; mouth = "M-3 10 Q2 12 6 9";
        }
        st.setStrokeWidth(bw); c.drawPath(p(brows), st);
        if (blink) { st.setStrokeWidth(1.8f); c.drawPath(p("M-12 1.5 L-5 1.5 M5 1.5 L12 1.5"), st); }
        else {
            st.setStrokeWidth(ew); c.drawPath(p(eyes), st);
            f.setColor(accent(s)); c.drawCircle(-8, py, pr, f); c.drawCircle(8, py, pr, f);
        }
        st.setColor(0xFF8A4B3A); st.setStrokeWidth(1.6f); c.drawPath(p(mouth), st);
    }

    /** Мини-разбор пути в духе SVG: только абсолютные M, L, Q, Z */
    private static Path p(String d) {
        Path path = new Path();
        String[] k = d.trim().split("\\s+");
        char cmd = 'M';
        for (int i = 0; i < k.length; ) {
            String a = k[i];
            if (Character.isLetter(a.charAt(0))) { cmd = a.charAt(0); a = a.substring(1); if (cmd == 'Z') { path.close(); i++; continue; } if (a.isEmpty()) { i++; continue; } k[i] = a; }
            float x = Float.parseFloat(k[i]), y = Float.parseFloat(k[i + 1]);
            if (cmd == 'M') { path.moveTo(x, y); i += 2; cmd = 'L'; }
            else if (cmd == 'L') { path.lineTo(x, y); i += 2; }
            else { path.quadTo(x, y, Float.parseFloat(k[i + 2]), Float.parseFloat(k[i + 3])); i += 4; }
        }
        return path;
    }
}
