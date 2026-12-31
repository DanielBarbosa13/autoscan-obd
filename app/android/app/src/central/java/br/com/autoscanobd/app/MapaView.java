package br.com.autoscanobd.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.util.LruCache;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Mapa pequeno da tela inicial, sem biblioteca: imagens do OpenStreetMap escurecidas aqui mesmo.
 * Regras de uso do servidor (operations.osmfoundation.org/policies/tiles): nome próprio do app, só o que está na tela,
 * guardar cada imagem por pelo menos 7 dias e mostrar o crédito.
 */
final class MapaView extends View {
    static final String URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";
    private static final long KEEP = 7 * 86400000L, DISK = 60L << 20;

    private final File dir; private final String agent, url; private final float dp;
    private final ExecutorService net = Executors.newFixedThreadPool(2, MapaView::quiet);
    private final LruCache<String, Bitmap> tiles = new LruCache<>(20); // 128 KB cada
    private final Set<String> asked = new HashSet<>(); private final Map<String, Long> failed = new HashMap<>();
    private final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG), p = new Paint(Paint.ANTI_ALIAS_FLAG); private final Path arrow = new Path();
    private double lat, lon; private float bearing = -1; private boolean placed, fresh; private int zoom; private int accent;
    volatile boolean offline;

    MapaView(Context c, String version, String url, int zoom, int accent) {
        super(c); this.url = url; this.zoom = zoom; this.accent = accent; dp = getResources().getDisplayMetrics().density;
        dir = new File(c.getCacheDir(), "mapa"); dir.mkdirs(); agent = c.getPackageName() + "/" + version;
        net.execute(this::prune);
        arrow.moveTo(0, -11 * dp); arrow.lineTo(8 * dp, 9 * dp); arrow.lineTo(0, 5 * dp); arrow.lineTo(-8 * dp, 9 * dp); arrow.close();
    }

    /** Trabalho pesado sempre atrás da tela e do OBD: a central tem processador fraco. */
    static Thread quiet(Runnable r) { return new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "central-img"); }

    void close() { net.shutdownNow(); }
    boolean placed() { return placed; }
    int zoom(int d) { zoom = Math.max(12, Math.min(18, zoom + d)); invalidate(); return zoom; }

    /** fresh = posição de agora; senão é a última conhecida e o ponto aparece apagado. bearing < 0 = parado. */
    void place(double lat, double lon, float bearing, boolean fresh) { this.lat = lat; this.lon = lon; this.bearing = bearing; this.fresh = fresh; placed = true; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(0xFF12161B);
        if (!placed) return;
        int n = 1 << zoom, s = Math.round(256 * Math.max(1, Math.round(dp))); float w = getWidth(), h = getHeight();
        double x = (lon + 180) / 360 * n, r = Math.toRadians(lat), y = (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n;
        int left = (int) Math.round(w / 2 - x * s), top = (int) Math.round(h / 2 - y * s); // canto do mundo inteiro, em pixels da tela
        int x0 = Math.floorDiv(-left, s), x1 = Math.floorDiv((int) w - 1 - left, s), y0 = Math.max(0, Math.floorDiv(-top, s)), y1 = Math.min(n - 1, Math.floorDiv((int) h - 1 - top, s));
        Rect to = new Rect();
        for (int ty = y0; ty <= y1; ty++) for (int tx = x0; tx <= x1; tx++) {
            int wx = Math.floorMod(tx, n); Bitmap b = tiles.get(zoom + "_" + wx + "_" + ty);
            if (b == null) { ask(zoom, wx, ty); continue; }
            to.set(left + tx * s, top + ty * s, left + tx * s + s, top + ty * s + s); c.drawBitmap(b, null, to, img);
        }
        int me = fresh ? accent : 0xFF8A94A2;
        c.save(); c.translate(w / 2, h / 2);
        p.setStyle(Paint.Style.FILL); p.setColor((me & 0xFFFFFF) | 0x33000000); c.drawCircle(0, 0, 24 * dp, p);
        if (bearing >= 0) { c.rotate(bearing); p.setStyle(Paint.Style.FILL_AND_STROKE); p.setStrokeWidth(5 * dp); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(0xFFFFFFFF); c.drawPath(arrow, p); p.setStyle(Paint.Style.FILL); p.setColor(me); c.drawPath(arrow, p); }
        else { p.setColor(0xFFFFFFFF); c.drawCircle(0, 0, 10 * dp, p); p.setColor(me); c.drawCircle(0, 0, 7 * dp, p); }
        c.restore();
        p.setTextSize(11 * dp); String cr = "© OpenStreetMap"; float cw = p.measureText(cr);
        p.setColor(0xB30B0D10); c.drawRect(w - cw - 20 * dp, h - 20 * dp, w, h, p); p.setColor(0xFFB6BEC9); c.drawText(cr, w - cw - 12 * dp, h - 6 * dp, p);
    }

    private void ask(int z, int x, int y) {
        String id = z + "_" + x + "_" + y; Long f = failed.get(id);
        if (net.isShutdown() || (f != null && System.currentTimeMillis() - f < 20000) || !asked.add(id)) return;
        net.execute(() -> {
            Bitmap b = null; try { b = load(id, z, x, y); } catch (Exception | OutOfMemoryError ignored) {}
            final Bitmap r = b;
            post(() -> {
                asked.remove(id);
                if (r != null) { tiles.put(id, r); failed.remove(id); invalidate(); }
                else { failed.put(id, System.currentTimeMillis()); postDelayed(this::invalidate, 21000); }
            });
        });
    }

    /** Arquivo guardado = identificação do servidor (ETag) seguida da imagem. */
    private Bitmap load(String id, int z, int x, int y) throws IOException {
        File f = new File(dir, id); String tag = ""; byte[] png = null;
        if (f.exists()) try (DataInputStream i = new DataInputStream(new FileInputStream(f))) { tag = i.readUTF(); png = all(i); } catch (IOException e) { png = null; tag = ""; }
        if (png == null || System.currentTimeMillis() - f.lastModified() > KEEP) try {
            HttpURLConnection h = (HttpURLConnection) new URL(url.replace("{z}", "" + z).replace("{x}", "" + x).replace("{y}", "" + y)).openConnection();
            h.setRequestProperty("User-Agent", agent); h.setConnectTimeout(8000); h.setReadTimeout(12000);
            if (png != null && !tag.isEmpty()) h.setRequestProperty("If-None-Match", tag);
            try {
                int code = h.getResponseCode();
                if (code == 304) f.setLastModified(System.currentTimeMillis());
                else if (code == 200) {
                    try (InputStream i = h.getInputStream()) { png = all(i); }
                    File t = new File(dir, id + ".tmp"); String et = h.getHeaderField("ETag");
                    try (DataOutputStream o = new DataOutputStream(new FileOutputStream(t))) { o.writeUTF(et == null ? "" : et); o.write(png); }
                    t.renameTo(f);
                }
            } finally { h.disconnect(); }
            offline = false;
        } catch (IOException e) { offline = true; } // sem internet: usa a imagem guardada, mesmo antiga
        return png == null ? null : dark(png);
    }

    private static byte[] all(InputStream i) throws IOException { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n); return o.toByteArray(); }

    private void prune() {
        File[] l = dir.listFiles(); if (l == null) return;
        List<File> fs = new ArrayList<>(); final Map<File, Long> at = new HashMap<>(); long sum = 0;
        for (File f : l) { fs.add(f); at.put(f, f.lastModified()); sum += f.length(); }
        Collections.sort(fs, (a, b) -> Long.compare(at.get(a), at.get(b)));
        for (int i = 0; sum > DISK && i < fs.size(); i++) { sum -= fs.get(i).length(); fs.get(i).delete(); }
    }

    /* ---------------- mapa claro -> escuro ---------------- */
    private static final int[] TONE = new int[256];
    static { // claridade original -> claridade no mapa escuro: rua branca fica mais clara que o fundo, letra escura vira clara
        int[] a = { 0, 70, 150, 205, 238, 247, 255 }, b = { 205, 170, 88, 28, 20, 44, 68 };
        for (int i = 0, k = 0; i < 256; i++) { if (i > a[k + 1]) k++; TONE[i] = b[k] + (b[k + 1] - b[k]) * (i - a[k]) / (a[k + 1] - a[k]); }
    }
    private static Bitmap dark(byte[] png) {
        Bitmap src = BitmapFactory.decodeByteArray(png, 0, png.length); if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight(); int[] q = new int[w * h]; src.getPixels(q, 0, w, 0, 0, w, h); src.recycle();
        for (int i = 0; i < q.length; i++) {
            int r = q[i] >> 16 & 255, g = q[i] >> 8 & 255, b = q[i] & 255, l = (r * 77 + g * 150 + b * 29) >> 8;
            int warm = l <= 140 || r - b <= 18 ? 0 : Math.min(256, (r - b - 18) * 256 / 60) * Math.min(256, (l - 140) * 256 / 40) >> 8; // avenidas são coloridas no original
            int v = TONE[l] + (warm * 62 >> 8), k = 56 * (256 - warm) >> 8;
            q[i] = 0xFF000000 | cl((v * 241 + (r - l) * k) >> 8) << 16 | cl(v + ((g - l) * k >> 8)) << 8 | cl((v * 276 + (b - l) * k) >> 8);
        }
        return Bitmap.createBitmap(q, w, h, Bitmap.Config.RGB_565);
    }
    private static int cl(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }
}
