package br.com.autoscanobd.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * O carro em 3D, que gira com o dedo. Usa as mesmas fotos do modelo 3D que já vão no app (showroom/3d/fotos),
 * então não precisa de placa de vídeo boa nem de WebView. Se a pessoa escolheu uma foto dela no Painel, mostra a foto.
 */
final class CarView extends View {
    private static final int LIGHT = 140; // força da luz do ambiente, de 0 a 255
    private static final class Frame { Bitmap b; float x, y; } // pedaço da cena e onde ele fica, nas medidas da cena

    private final SharedPreferences prefs; private final File photo; private final float dp;
    private final ExecutorService io = Executors.newSingleThreadExecutor(MapaView::quiet);
    private final LruCache<String, Frame> frames = new LruCache<>(8);
    private final Set<String> asked = new HashSet<>();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private volatile JSONObject info;
    private String kind = "hatch", key = ""; private int paint = 1; private float yaw = 40;
    private Frame shown; private Bitmap own; private float half = 390, top = 495; private Shader glow;
    private float downX, downYaw; private boolean moved;

    CarView(Context c, SharedPreferences prefs, File photo) {
        super(c); this.prefs = prefs; this.photo = photo; dp = getResources().getDisplayMetrics().density;
        yaw = prefs.getFloat("carYaw", 40);
        refresh();
    }

    void close() { io.shutdownNow(); }
    boolean turned() { return kind.isEmpty() || prefs.contains("carYaw"); }

    /** Lê de novo a escolha feita no Painel do AutoScan. */
    void refresh() {
        String k = prefs.getString("carKind", "hatch"); int pt = prefs.getInt("carPaint", 1);
        String now = k + pt + (k.isEmpty() ? photo.lastModified() : 0);
        if (now.equals(key)) return;
        key = now; kind = k; paint = pt; frames.evictAll(); asked.clear();
        if (!kind.isEmpty()) { own = null; want(yaw); return; }
        io.execute(() -> { Bitmap b = BitmapFactory.decodeFile(photo.getPath()); post(() -> { if (now.equals(key)) { own = b; shown = null; if (b == null) { kind = "hatch"; want(yaw); } invalidate(); } }); });
    }

    /* ---------------- ângulos ---------------- */
    private static int snap(float yaw) { int y = Math.round(yaw / 10) * 10 % 360; return y > 180 ? y - 360 : y <= -180 ? y + 360 : y; }

    private void want(float yaw) {
        int y = snap(yaw); String id = key + "@" + y; Frame f = frames.get(id);
        if (f != null) { shown = f; invalidate(); return; }
        if (!asked.add(id) || io.isShutdown()) return;
        final String k = kind; final int pt = paint;
        io.execute(() -> {
            Frame n = null; try { n = build(k, pt, y); } catch (Exception | OutOfMemoryError ignored) {}
            final Frame r = n;
            post(() -> { asked.remove(id); if (r == null) return; frames.put(id, r); if (id.equals(key + "@" + snap(this.yaw)) || shown == null) { shown = r; invalidate(); } });
        });
    }

    private Bitmap asset(String n) throws java.io.IOException { try (InputStream i = getContext().getAssets().open("public/showroom/3d/fotos/" + n)) { return BitmapFactory.decodeStream(i); } }

    /** Junta as camadas da foto: carro, pintura na cor escolhida, luz do ambiente e reflexo no piso. */
    private Frame build(String k, int paint, int y) throws Exception {
        if (info == null) try (InputStream i = getContext().getAssets().open("public/showroom/3d/fotos/fotos.json")) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[4096]; for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
            info = new JSONObject(o.toString("UTF-8"));
        }
        JSONObject crop = info.getJSONObject("crop"); float W = info.getInt("w"), hf = 0, tp = 9999;
        for (int a = 0; a <= 180; a += 10) { JSONArray c = crop.getJSONArray(k + "-" + a); hf = Math.max(hf, Math.max(W / 2 - c.getInt(0), c.getInt(0) + c.getInt(2) - W / 2)); tp = Math.min(tp, c.getInt(1)); }
        half = hf; top = tp;
        String n = k + "-" + Math.abs(y); JSONArray c = crop.getJSONArray(n), t = info.getJSONArray("tint"); t = t.getJSONArray(paint < t.length() ? paint : 0);
        Bitmap a = asset(n + "-a.webp"), d = asset(n + "-d.jpg"), e = asset(n + "-e.jpg"), r = asset(n + "-r.webp");
        int w = a.getWidth(), h = a.getHeight(), tr = (int) (t.getDouble(0) * 256), tg = (int) (t.getDouble(1) * 256), tb = (int) (t.getDouble(2) * 256);
        int[] A = new int[w], D = new int[w], E = new int[w];
        Bitmap car = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); int floor = 0;
        for (int row = 0; row < h; row++) {
            a.getPixels(A, 0, w, 0, row, w, 1); d.getPixels(D, 0, w, 0, row, w, 1); e.getPixels(E, 0, w, 0, row, w, 1);
            boolean any = false;
            for (int x = 0; x < w; x++) {
                int q = A[x], al = q >>> 24; if (al == 0) { A[x] = 0; continue; }
                if (al > 128) any = true;
                int dv = D[x] & 255, ev = (E[x] & 255) * LIGHT >> 8;
                A[x] = al << 24 | Math.min(255, (q >> 16 & 255) + (dv * tr >> 8) + ev) << 16 | Math.min(255, (q >> 8 & 255) + (dv * tg >> 8) + ev) << 8 | Math.min(255, (q & 255) + (dv * tb >> 8) + ev);
            }
            if (any) floor = row;
            car.setPixels(A, 0, w, 0, row, w, 1);
        }
        Frame f = new Frame(); f.b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); f.y = c.getInt(1);
        Canvas g = new Canvas(f.b); if (y < 0) g.scale(-1, 1, w / 2f, 0);
        Paint q = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG); q.setAlpha(120); g.drawBitmap(r, null, new RectF(0, 0, w, h), q);
        q.setAlpha(255); q.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        q.setShader(new LinearGradient(0, floor * .7f, 0, Math.min(h, floor + (h - floor) * .75f), 0xFF000000, 0, Shader.TileMode.CLAMP)); g.drawRect(0, 0, w, h, q);
        g.drawBitmap(car, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        f.x = y < 0 ? W - c.getInt(0) - c.getInt(2) - W / 2 : c.getInt(0) - W / 2;
        car.recycle(); a.recycle(); d.recycle(); e.recycle(); r.recycle();
        return f;
    }

    /* ---------------- desenho ---------------- */
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        glow = new RadialGradient(0, 0, 1, new int[] { 0xFF2B323B, 0xFF1A1F26, 0x000B0D10 }, new float[] { 0, .45f, 1 }, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), floor = h * .855f;
        // luz de estúdio atrás do carro e no piso
        p.setShader(glow);
        c.save(); c.translate(w / 2, h * .55f); c.scale(w * .56f, h * .50f); c.drawCircle(0, 0, 1, p); c.restore();
        c.save(); c.translate(w / 2, floor); c.scale(w * .52f, h * .17f); c.drawCircle(0, 0, 1, p); c.restore();
        p.setShader(null);
        if (kind.isEmpty()) { if (own != null) drawOwn(c, w, h, floor); return; }
        if (shown == null) return;
        float k = Math.min(w / (2 * half), h * .56f / (825 - top));
        float side = Math.max(0, Math.min(34 * dp, w / 2 - (shown.x + shown.b.getWidth()) * k)); // abre espaço para os textos da esquerda
        c.save(); c.translate(w / 2 + side, floor - 825 * k); c.scale(k, k);
        c.drawBitmap(shown.b, shown.x, shown.y, p); c.restore();
    }

    private void drawOwn(Canvas c, float w, float h, float floor) {
        boolean cut = prefs.getBoolean("carCut", true);
        float k = Math.min(w * .9f / own.getWidth(), h * .56f / own.getHeight()), cw = own.getWidth() * k, ch = own.getHeight() * k;
        RectF r = new RectF((w - cw) / 2, floor - ch, (w + cw) / 2, floor);
        if (cut) { c.drawBitmap(own, null, r, p); return; }
        Path clip = new Path(); clip.addRoundRect(r, 16 * dp, 16 * dp, Path.Direction.CW); c.save(); c.clipPath(clip); c.drawBitmap(own, null, r, p); c.restore();
    }

    /* ---------------- dedo ---------------- */
    private final Runnable rest = () -> { Frame f = shown; frames.evictAll(); if (f != null) frames.put(key + "@" + snap(yaw), f); }; // parado, guarda só a imagem da tela

    @Override public boolean performClick() { return super.performClick(); }
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = e.getX(); downYaw = yaw; moved = false; removeCallbacks(rest); return true;
            case MotionEvent.ACTION_MOVE:
                float dx = e.getX() - downX;
                if (!moved && Math.abs(dx) < 10 * dp || kind.isEmpty()) return true;
                moved = true; float next = downYaw - dx / dp * .45f, dir = next > yaw ? 10 : -10;
                if (snap(next) != snap(yaw)) { yaw = next; want(yaw); want(yaw + dir); } else yaw = next;
                return true;
            case MotionEvent.ACTION_UP:
                if (!moved) performClick();
            case MotionEvent.ACTION_CANCEL:
                if (moved) { yaw = snap(yaw); want(yaw); prefs.edit().putFloat("carYaw", yaw).apply(); }
                postDelayed(rest, 6000);
                return true;
        }
        return super.onTouchEvent(e);
    }
}
