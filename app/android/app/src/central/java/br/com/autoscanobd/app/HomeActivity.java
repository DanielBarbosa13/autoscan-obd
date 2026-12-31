package br.com.autoscanobd.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tela inicial da multimídia. Feita só com telas nativas do Android, sem WebView nem biblioteca,
 * porque fica sempre na memória de uma central com pouca RAM. O AutoScan completo só abre quando é tocado.
 */
public class HomeActivity extends Activity {
    private static final int TEXT = 0xFFFAFAFA, MUTED = 0xFFA1A1AA, WARN = 0xFFF59E0B;

    private static final class App { String label, pkg, cls; boolean system; Bitmap icon; String id() { return pkg + "/" + cls; } }

    /** Botão da tela inicial: nome, apps preferidos em ordem, palavra que identifica o app da central e pacote para instalar. */
    private static final class Slot {
        final String name, word, store; final String[] pkgs; App app; ImageView icon; TextView text;
        Slot(String name, String word, String store, String... pkgs) { this.name = name; this.word = word; this.store = store; this.pkgs = pkgs; }
    }
    private final Slot[] slots = {
        new Slot("Waze", null, "com.waze", "com.waze"),
        new Slot("Maps", null, "com.google.android.apps.maps", "com.google.android.apps.maps", "com.google.android.apps.mapslite"),
        new Slot("Navegador", "browser", "com.android.chrome", "com.android.chrome", "org.mozilla.firefox"),
        new Slot("Rádio", "radio", null, "com.jancar.radio"),
        new Slot("Música", "music", null, "com.spotify.music", "com.jancar.music"),
        new Slot("Bluetooth", "bluetooth", null, "com.jancar.bluetooth"),
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private List<App> apps = new ArrayList<>();
    private SharedPreferences prefs;
    private FrameLayout root;
    private View panel;          // lista de apps ou ajustes, por cima da tela inicial
    private AppsAdapter adapter;
    private Stage stage;
    private TextView stText, spdText, kmText, voltText, rpmText, tempText, kmlText, songText, artistText, playText;
    private ImageView wifiIcon, btIcon, obdIcon, art, playIcon;
    private long carSeen = -1; // data da imagem do carro já desenhada
    private BroadcastReceiver pkgRx;
    private String painted = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("central", MODE_PRIVATE);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        accent = THEMES[prefs.getInt("theme", 0) % THEMES.length];
        root.addView(buildHome());
        setContentView(root);
        pkgRx = new BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) { loadApps(); } };
        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED); f.addAction(Intent.ACTION_PACKAGE_CHANGED); f.addDataScheme("package");
        registerReceiver(pkgRx, f);
        loadApps();
        openOnBoot();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(pkgRx);
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDestroy();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { paintCar(); paintStatus(); main.postDelayed(this, 1000); }
    };
    @Override protected void onResume() { super.onResume(); main.removeCallbacks(tick); beat = 0; tick.run(); startMusic();
        long t = carFile().lastModified(); if (carSeen != -1 && t != carSeen) stage.refresh(); carSeen = t; }
    @Override protected void onPause() { main.removeCallbacks(tick); stopMusic(); super.onPause(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closePanel(); } // botão Início
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { closePanel(); } // a tela inicial não fecha

    /* ---------------- desenho ---------------- */
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private Drawable card(boolean press) {
        Drawable g = glass(16, 0xFF111418, 0x1FFFFFFF);
        return press ? press(g) : g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private LinearLayout box(boolean vertical) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return l;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    /* ---------------- cor do tema ---------------- */
    private static final int[] THEMES = { 0xFF00B2FF, 0xFF1FC7AE, 0xFFF26B21, 0xFFFF4545 };
    private static final String[] THEME_NAMES = { "Azul", "Verde-água", "Laranja", "Vermelho" };
    private int accent;
    private static int alpha(int c, int a) { return (c & 0xFFFFFF) | a << 24; }
    /** Mistura a cor do tema com o preto do fundo: p = quanto da cor entra, de 0 a 1. */
    private static int shade(int c, float p) { return Color.rgb(Math.round(5 + (Color.red(c) - 5) * p), Math.round(8 + (Color.green(c) - 8) * p), Math.round(14 + (Color.blue(c) - 14) * p)); }

    private Drawable press(Drawable d) { return new RippleDrawable(ColorStateList.valueOf(alpha(accent, 90)), d, null); }
    private Drawable glass(float radius, int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(radius)); g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    /** Botão inclinado da fileira de atalhos. */
    private final class Slant extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path(); private final boolean solid;
        Slant(boolean solid) { this.solid = solid; line.setStyle(Paint.Style.STROKE); line.setStrokeWidth(Math.max(1, dp(1))); line.setColor(alpha(accent, solid ? 255 : 110)); }
        @Override protected void onBoundsChange(Rect b) {
            float k = dp(14), i = line.getStrokeWidth() / 2;
            path.reset(); path.moveTo(b.left + k, b.top + i); path.lineTo(b.right - i, b.top + i); path.lineTo(b.right - k, b.bottom - i); path.lineTo(b.left + i, b.bottom - i); path.close();
            fill.setShader(solid ? null : new LinearGradient(b.left, 0, b.right, 0, shade(accent, .38f), shade(accent, .12f), Shader.TileMode.CLAMP));
            if (solid) fill.setColor(accent);
        }
        @Override public void draw(Canvas c) { c.drawPath(path, fill); c.drawPath(path, line); }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter f) {}
        @SuppressWarnings("deprecation") @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** Fundo com luz, piso em perspectiva e o carro. É desenhado uma vez só numa imagem: depois disso não gasta processador. */
    private final class Stage extends View {
        private Bitmap done;
        Stage() { super(HomeActivity.this); }
        void refresh() { done = null; invalidate(); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { done = null; }
        @Override protected void onDraw(Canvas c) {
            if (done == null && getWidth() > 0) { done = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888); paint(new Canvas(done), getWidth(), getHeight()); }
            if (done != null) c.drawBitmap(done, 0, 0, null);
        }
        private void paint(Canvas c, int w, int h) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG | Paint.FILTER_BITMAP_FLAG);
            float hor = h * .46f, floor = h * .635f, cx = w / 2f; // horizonte e linha onde o carro pisa
            c.drawColor(shade(accent, .03f));
            p.setShader(new RadialGradient(cx, h * .40f, w * .52f, new int[] { shade(accent, .42f), shade(accent, .16f), shade(accent, .03f) }, new float[] { 0, .5f, 1 }, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p); p.setShader(null);
            // piso: linhas que fogem para o horizonte e somem nele
            p.setStrokeWidth(Math.max(1, dp(1.2f)));
            p.setShader(new LinearGradient(0, hor, 0, h, alpha(accent, 0), alpha(accent, 70), Shader.TileMode.CLAMP));
            for (int i = -16; i <= 16; i++) c.drawLine(cx + i * w * .035f, hor, cx + i * w * .16f, h, p);
            for (int i = 1; i < 9; i++) { float y = hor + (h - hor) * i * i / 64f; c.drawLine(0, y, w, y, p); }
            p.setShader(null);
            Bitmap car = car(); if (car == null) return;
            boolean cut = prefs.getBoolean("carCut", true);
            float mw = w - dp(2 * 226), mh = floor - dp(94), k = Math.min(mw / car.getWidth(), mh / car.getHeight()), cw = car.getWidth() * k, ch = car.getHeight() * k;
            RectF r = new RectF(cx - cw / 2, floor - ch, cx + cw / 2, floor);
            if (!cut) { // foto inteira: moldura arredondada
                Path clip = new Path(); clip.addRoundRect(r, dp(18), dp(18), Path.Direction.CW);
                c.save(); c.clipPath(clip); c.drawBitmap(car, null, r, p); c.restore();
                p.setStyle(Paint.Style.STROKE); p.setColor(alpha(accent, 130)); c.drawPath(clip, p);
                return;
            }
            // reflexo no piso
            int s = c.saveLayer(r.left, floor, r.right, floor + ch * .4f, null);
            c.save(); c.scale(1, -1, 0, floor - ch * .02f); p.setAlpha(70); c.drawBitmap(car, null, r, p); p.setAlpha(255); c.restore();
            p.setShader(new LinearGradient(0, floor, 0, floor + ch * .35f, 0xFF000000, 0, Shader.TileMode.CLAMP));
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN)); c.drawRect(r.left, floor, r.right, floor + ch * .4f, p); p.setXfermode(null); p.setShader(null);
            c.restoreToCount(s);
            // sombra embaixo do carro
            c.save(); c.translate(cx, floor - ch * .09f); c.scale(1, .17f);
            p.setShader(new RadialGradient(0, 0, cw * .56f, new int[] { 0xE6000000, 0xB3000000, 0 }, new float[] { 0, .7f, 1 }, Shader.TileMode.CLAMP));
            c.drawCircle(0, 0, cw * .56f, p); c.restore(); p.setShader(null);
            c.drawBitmap(car, null, r, p);
        }
        private Bitmap car() {
            File f = carFile();
            Bitmap b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
            return b != null ? b : BitmapFactory.decodeResource(getResources(), R.drawable.central_carro);
        }
    }
    private File carFile() { return new File(getFilesDir(), "carro-inicio.img"); }

    /* ---------------- tela ---------------- */
    private View buildHome() {
        FrameLayout f = new FrameLayout(this);
        f.addView(stage = new Stage(), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout home = box(true);
        home.setPadding(dp(16), dp(8), dp(16), dp(10));
        f.addView(home, new FrameLayout.LayoutParams(-1, -1));
        home.addView(buildTop(), lp(-1, dp(64), 0));

        LinearLayout mid = box(false);
        LinearLayout a = box(true), b = box(true);
        spdText = card(a, "VELOCIDADE", "km/h", 44, 1.35f); kmText = card(a, "TRAJETO HOJE", "km", 28, 1); voltText = card(a, "BATERIA", "V", 28, 1);
        rpmText = card(b, "GIRO", "rpm", 28, 1); tempText = card(b, "MOTOR", "°C", 28, 1); kmlText = card(b, "CONSUMO HOJE", "km/l", 28, 1);
        View hit = new View(this); // tocar no carro abre o Painel
        hit.setContentDescription("Abrir o Painel do carro"); hit.setOnClickListener(v -> openAutoScan("dash"));
        mid.addView(a, lp(dp(196), -1, 0)); mid.addView(hit, lp(0, -1, 1)); mid.addView(b, lp(dp(196), -1, 0));
        home.addView(mid, lp(-1, 0, 1));

        LinearLayout row = box(false);
        for (Slot s : slots) row.addView(buildTile(s), lp(0, -1, 1));
        row.addView(tile(null, "APPS", R.drawable.ic_central_apps, true, v -> openApps(null)), lp(0, -1, .8f));
        LinearLayout.LayoutParams p = lp(-1, dp(52), 0); p.topMargin = dp(12); p.bottomMargin = dp(10);
        home.addView(row, p);
        home.addView(buildBar(), lp(-1, dp(76), 0));
        return f;
    }

    private ImageView glyph(int res, int color) {
        ImageView i = new ImageView(this); i.setImageResource(res); i.setColorFilter(color); return i;
    }

    private View buildTop() {
        LinearLayout top = box(false); top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout l = box(false); l.setGravity(Gravity.CENTER_VERTICAL);
        TextView n = text("AUTO", 24, TEXT, true); n.setTypeface(Typeface.create("sans-serif-black", Typeface.ITALIC)); l.addView(n);
        n = text("SCAN", 24, accent, true); n.setTypeface(Typeface.create("sans-serif-black", Typeface.ITALIC)); n.setPadding(0, 0, dp(18), 0); l.addView(n);
        wifiIcon = glyph(R.drawable.ic_central_wifi, MUTED); btIcon = glyph(R.drawable.ic_central_bluetooth, MUTED);
        l.addView(status(wifiIcon, "Wi-Fi", Settings.ACTION_WIFI_SETTINGS)); l.addView(status(btIcon, "Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS));
        top.addView(l, lp(0, -1, 1));

        LinearLayout c = box(true); c.setGravity(Gravity.CENTER);
        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("HH:mm"); clock.setFormat24Hour("HH:mm"); clock.setTextSize(40); clock.setTextColor(TEXT); clock.setIncludeFontPadding(false);
        clock.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); clock.setGravity(Gravity.CENTER);
        c.addView(clock);
        TextClock date = new TextClock(this);
        date.setFormat12Hour("EEEE, d 'de' MMMM"); date.setFormat24Hour("EEEE, d 'de' MMMM"); date.setTextSize(14); date.setTextColor(0xFFC4C9D2); date.setGravity(Gravity.CENTER);
        c.addView(date);
        top.addView(c);

        LinearLayout r = box(false); r.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        r.addView(pill("Meu carro", R.drawable.ic_central_carro, "dash")); View v = pill("Viagens", R.drawable.ic_central_viagens, "trip");
        LinearLayout.LayoutParams p = lp(-2, dp(50), 0); p.leftMargin = dp(8); r.addView(v, p);
        top.addView(r, lp(0, -1, 1));
        return top;
    }

    private View status(ImageView i, String s, String action) {
        LinearLayout b = box(true); b.setGravity(Gravity.CENTER); b.setMinimumWidth(dp(64)); b.setBackground(press(new android.graphics.drawable.ColorDrawable(0)));
        b.addView(i, lp(dp(24), dp(24), 0)); TextView t = text(s, 13, 0xFFC4C9D2, false); t.setGravity(Gravity.CENTER); b.addView(t);
        b.setOnClickListener(v -> start(new Intent(action), "Não consegui abrir as configurações."));
        b.setLayoutParams(lp(-2, -1, 0));
        return b;
    }

    private View pill(String s, int icon, String tab) {
        LinearLayout b = box(false); b.setGravity(Gravity.CENTER); b.setPadding(dp(14), 0, dp(16), 0);
        b.setBackground(press(glass(12, shade(accent, .10f), alpha(accent, 130)))); b.setOnClickListener(v -> openAutoScan(tab));
        b.addView(glyph(icon, accent), lp(dp(24), dp(24), 0));
        TextView t = text(s, 16, TEXT, true); t.setPadding(dp(8), 0, 0, 0); b.addView(t);
        b.setLayoutParams(lp(-2, dp(50), 0));
        return b;
    }

    private TextView card(LinearLayout col, String name, String unit, float size, float weight) {
        LinearLayout b = box(true); b.setGravity(Gravity.CENTER_VERTICAL); b.setPadding(dp(16), dp(4), dp(10), dp(4));
        b.setBackground(press(glass(16, alpha(shade(accent, .07f), 215), alpha(accent, 85)))); b.setOnClickListener(v -> openAutoScan("dash"));
        TextView n = text(name, 13, 0xFFAEB6C2, true); n.setLetterSpacing(.08f); b.addView(n);
        LinearLayout r = box(false);
        TextView v = text("--", size, TEXT, true); v.setSingleLine(); v.setIncludeFontPadding(false);
        r.addView(v);
        TextView u = text(unit, size > 40 ? 20 : 16, accent, true); u.setPadding(dp(8), 0, 0, 0); r.addView(u);
        b.addView(r);
        LinearLayout.LayoutParams p = lp(-1, 0, weight); p.topMargin = dp(10);
        col.addView(b, p);
        return v;
    }

    private View tile(Slot s, String name, int icon, boolean solid, View.OnClickListener on) {
        LinearLayout t = box(false);
        t.setGravity(Gravity.CENTER); t.setBackground(press(new Slant(solid))); t.setPadding(dp(16), 0, dp(14), 0); t.setOnClickListener(on);
        int ink = solid ? 0xFF04121C : TEXT;
        ImageView i = solid ? glyph(icon, ink) : new ImageView(this);
        t.addView(i, lp(dp(26), dp(26), 0));
        TextView x = text(name, 14, ink, true); x.setPadding(dp(7), 0, 0, 0); x.setSingleLine(); x.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(x);
        if (s != null) { s.icon = i; s.text = x; }
        return t;
    }

    private View buildTile(Slot s) {
        View t = tile(s, s.name, 0, false, v -> { if (s.app != null) open(s.app); else if (s.store != null) install(s); else openApps(s); });
        t.setOnLongClickListener(v -> { openApps(s); return true; });
        return t;
    }

    private void paintSlots() {
        for (int i = 0; i < slots.length; i++) {
            Slot s = slots[i];
            boolean own = s.app != null && prefs.contains("slot" + i); // escolhido pelo dono: mostra o nome do app
            s.text.setText((own ? s.app.label : s.name).toUpperCase(new Locale("pt", "BR")));
            s.text.setTextColor(s.app != null ? TEXT : MUTED);
            if (s.app != null) s.icon.setImageBitmap(s.app.icon); else s.icon.setImageResource(R.drawable.ic_central_mais);
        }
    }

    /* ---------------- barra de baixo ---------------- */
    private View buildBar() {
        LinearLayout b = box(false); b.setGravity(Gravity.CENTER_VERTICAL); b.setPadding(dp(8), dp(7), dp(8), dp(7));
        b.setBackground(glass(16, alpha(shade(accent, .06f), 235), 0x26FFFFFF));
        b.addView(key("Vol −", R.drawable.ic_central_vol_menos, false, v -> volume(-1)));
        b.addView(key("Vol +", R.drawable.ic_central_vol_mais, false, v -> volume(1)));

        LinearLayout m = box(false); m.setGravity(Gravity.CENTER_VERTICAL); m.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); m.setOnClickListener(v -> openPlayer());
        art = glyph(R.drawable.ic_central_musica, accent); art.setBackground(glass(10, shade(accent, .22f), 0)); art.setClipToOutline(true); art.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams p = lp(dp(56), dp(56), 0); p.leftMargin = dp(4); m.addView(art, p);
        LinearLayout tx = box(true); tx.setPadding(dp(12), 0, dp(8), 0);
        songText = text("", 17, TEXT, true); artistText = text("", 14, 0xFFAEB6C2, false);
        for (TextView t : new TextView[] { songText, artistText }) { t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); tx.addView(t); }
        m.addView(tx, lp(0, -2, 1));
        b.addView(m, lp(0, -1, 1));

        b.addView(key("Anterior", R.drawable.ic_central_anterior, false, v -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)));
        View play = key("Tocar", R.drawable.ic_central_tocar, true, v -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        playIcon = (ImageView) ((LinearLayout) play).getChildAt(0); playText = (TextView) ((LinearLayout) play).getChildAt(1);
        b.addView(play);
        b.addView(key("Próxima", R.drawable.ic_central_proxima, false, v -> media(KeyEvent.KEYCODE_MEDIA_NEXT)));

        LinearLayout o = box(false); o.setGravity(Gravity.CENTER); o.setPadding(dp(12), 0, dp(12), 0); o.setOnClickListener(v -> openAutoScan("dash"));
        obdIcon = glyph(R.drawable.ic_central_obd, accent); o.addView(obdIcon, lp(dp(24), dp(24), 0));
        stText = text("", 15, TEXT, true); stText.setGravity(Gravity.CENTER); stText.setLines(2); stText.setPadding(dp(8), 0, 0, 0); o.addView(stText);
        o.setBackground(press(glass(12, shade(accent, .26f), accent)));
        p = lp(dp(144), -1, 0); p.leftMargin = dp(12); p.rightMargin = dp(4); b.addView(o, p);
        b.addView(key("Brilho", R.drawable.ic_central_brilho, false, v -> brightness()));
        b.addView(key("Ajustes", R.drawable.ic_central_ajustes, false, v -> openSettings()));
        return b;
    }

    private View key(String s, int icon, boolean strong, View.OnClickListener on) {
        LinearLayout b = box(true); b.setGravity(Gravity.CENTER); b.setOnClickListener(on);
        b.setBackground(press(glass(12, strong ? shade(accent, .34f) : 0xFF1A2230, strong ? accent : 0x1FFFFFFF)));
        b.addView(glyph(icon, TEXT), lp(dp(26), dp(26), 0));
        TextView t = text(s, 13, TEXT, true); t.setSingleLine(); t.setGravity(Gravity.CENTER); b.addView(t);
        LinearLayout.LayoutParams p = lp(dp(66), -1, 0); p.leftMargin = p.rightMargin = dp(4); b.setLayoutParams(p);
        return b;
    }

    private AudioManager audio() { return (AudioManager) getSystemService(AUDIO_SERVICE); }
    private void volume(int d) { try { audio().adjustStreamVolume(AudioManager.STREAM_MUSIC, d, AudioManager.FLAG_SHOW_UI); } catch (Exception e) { toast("Esta central não deixou mudar o volume por aqui."); } }

    /** Três níveis de brilho, em rodízio. Na primeira vez o Android pede a permissão. */
    private void brightness() {
        if (!Settings.System.canWrite(this)) { toast("Permita “modificar configurações” para o botão de brilho funcionar."); start(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName())), "Esta central não oferece essa permissão."); return; }
        try {
            int b = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 255), n = b > 200 ? 130 : b > 90 ? 40 : 255;
            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, n);
            toast(n == 255 ? "Brilho alto" : n == 130 ? "Brilho médio" : "Brilho baixo");
        } catch (Exception e) { toast("Esta central não deixou mudar o brilho por aqui."); }
    }

    /* ---------------- música que está tocando ---------------- */
    private MediaSessionManager sessions; private MediaController player;
    private final MediaSessionManager.OnActiveSessionsChangedListener onSessions = this::pickPlayer;
    private final MediaController.Callback onPlayer = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { paintMusic(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { paintMusic(); }
        @Override public void onSessionDestroyed() { pickPlayer(null); }
    };

    private boolean canSeeMusic() { String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners"); return s != null && s.contains(getPackageName() + "/"); }

    private void startMusic() {
        if (canSeeMusic()) try {
            sessions = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, MediaAccess.class);
            sessions.addOnActiveSessionsChangedListener(onSessions, me, main);
            pickPlayer(sessions.getActiveSessions(me));
            return;
        } catch (Exception ignored) { sessions = null; }
        paintMusic();
    }
    private void stopMusic() {
        if (sessions != null) try { sessions.removeOnActiveSessionsChangedListener(onSessions); } catch (Exception ignored) {}
        sessions = null;
        if (player != null) player.unregisterCallback(onPlayer);
        player = null;
    }
    private void pickPlayer(List<MediaController> l) {
        if (player != null) player.unregisterCallback(onPlayer);
        player = null;
        if (l != null) for (MediaController c : l) if (player == null || (playing(c) && !playing(player))) player = c;
        if (player != null) player.registerCallback(onPlayer, main);
        paintMusic();
    }
    private static boolean playing(MediaController c) { PlaybackState s = c.getPlaybackState(); return s != null && s.getState() == PlaybackState.STATE_PLAYING; }

    private void paintMusic() {
        MediaMetadata m = player == null ? null : player.getMetadata();
        String t = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE), a = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        boolean low = ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).isLowRamDevice(); // nesses aparelhos o Android não oferece o acesso
        songText.setText(!TextUtils.isEmpty(t) ? t : "Nenhuma música tocando");
        artistText.setText(!TextUtils.isEmpty(t) ? (a == null ? "" : a) : canSeeMusic() || low ? "Toque para abrir o player" : "Toque para mostrar aqui");
        boolean on = player != null && playing(player);
        playIcon.setImageResource(on ? R.drawable.ic_central_pausar : R.drawable.ic_central_tocar); playText.setText(on ? "Pausar" : "Tocar");
        Bitmap b = m == null ? null : m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null && m != null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b != null) { art.clearColorFilter(); art.setImageBitmap(Bitmap.createScaledBitmap(b, dp(56), dp(56), true)); }
        else { art.setImageResource(R.drawable.ic_central_musica); art.setColorFilter(accent); }
    }

    private void media(int key) {
        if (player != null) {
            MediaController.TransportControls t = player.getTransportControls();
            if (key == KeyEvent.KEYCODE_MEDIA_NEXT) t.skipToNext(); else if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS) t.skipToPrevious(); else if (playing(player)) t.pause(); else t.play();
            return;
        }
        audio().dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key)); audio().dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
    }

    private void openPlayer() {
        if (player != null) { Intent i = getPackageManager().getLaunchIntentForPackage(player.getPackageName()); if (i != null) { start(i, "Não consegui abrir o player."); return; } }
        else if (!canSeeMusic() && !((ActivityManager) getSystemService(ACTIVITY_SERVICE)).isLowRamDevice()) {
            toast("Ligue “AutoScan: música na tela inicial”. Ele só lê a música, não as notificações.");
            start(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), "Esta central não oferece esse acesso. Os botões de música continuam funcionando."); return;
        }
        for (Slot s : slots) if ("music".equals(s.word)) { if (s.app != null) open(s.app); else openApps(s); }
    }

    /* ---------------- números do carro ---------------- */
    private int beat = 0;
    private void paintStatus() { // Wi-Fi e Bluetooth mudam pouco: basta olhar a cada 5 segundos
        if (beat++ % 5 != 0) return;
        boolean net = false, bt = false;
        try { NetworkInfo n = ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).getActiveNetworkInfo(); net = n != null && n.isConnected(); } catch (Exception ignored) {}
        try { BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter(); bt = a != null && a.isEnabled(); } catch (Exception ignored) {}
        wifiIcon.setColorFilter(net ? accent : 0xFF66707E); btIcon.setColorFilter(bt ? accent : 0xFF66707E);
    }

    private void paintCar() {
        ObdPlugin.Live l = ObdPlugin.live();
        String st = !l.on ? "Conectar\nOBD2" : l.down ? "Reconectando\nscanner" : l.waiting ? "Aguardando\nignição" : l.rpm == null ? "OBD2\nconectado" : "Lendo\no carro";
        String[] v = { num(l.spd, 0), num(l.km, 1), num(l.volt, 1), num(l.rpm, 0), num(l.temp, 0), num(l.kml, 1) };
        String all = st + TextUtils.join("|", v);
        if (all.equals(painted)) return; // nada mudou: não redesenha
        painted = all;
        stText.setText(st); obdIcon.setColorFilter(l.down || l.waiting ? WARN : accent);
        TextView[] t = { spdText, kmText, voltText, rpmText, tempText, kmlText };
        for (int i = 0; i < t.length; i++) t[i].setText(v[i]);
        tempText.setTextColor(l.temp != null && l.temp >= 105 ? 0xFFFF5A5A : TEXT);
    }

    private static String num(Double v, int dec) { return v == null ? "--" : String.format(new Locale("pt", "BR"), "%." + dec + "f", v); }

    /* ---------------- apps instalados ---------------- */
    private void loadApps() {
        if (io.isShutdown()) return;
        io.execute(() -> {
            PackageManager pm = getPackageManager();
            List<App> out = new ArrayList<>();
            int px = dp(72);
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                App a = new App();
                a.pkg = r.activityInfo.packageName; a.cls = r.activityInfo.name;
                a.system = (r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                CharSequence n = r.loadLabel(pm); a.label = n == null ? a.pkg : n.toString();
                // guarda o ícone já no tamanho da tela: os originais podem ocupar vários MB
                try {
                    Drawable d = r.loadIcon(pm);
                    a.icon = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
                    d.setBounds(0, 0, px, px); d.draw(new Canvas(a.icon));
                } catch (Exception | OutOfMemoryError ignored) {}
                out.add(a);
            }
            Collator col = Collator.getInstance(new Locale("pt", "BR"));
            Collections.sort(out, (x, y) -> col.compare(x.label, y.label));
            String web = browserPkg(pm);
            main.post(() -> {
                apps = out;
                for (int i = 0; i < slots.length; i++) slots[i].app = resolve(slots[i], prefs.getString("slot" + i, null), web);
                paintSlots();
                if (adapter != null) adapter.notifyDataSetChanged();
            });
        });
    }

    private static String browserPkg(PackageManager pm) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo d = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        if (d != null && !"android".equals(d.activityInfo.packageName)) return d.activityInfo.packageName;
        List<ResolveInfo> l = pm.queryIntentActivities(i, 0);
        return l.isEmpty() ? null : l.get(0).activityInfo.packageName;
    }

    private App resolve(Slot s, String saved, String web) {
        if (saved != null) for (App a : apps) if (a.id().equals(saved)) return a;
        for (String p : s.pkgs) for (App a : apps) if (a.pkg.equals(p)) return a;
        if ("browser".equals(s.word) && web != null) for (App a : apps) if (a.pkg.equals(web)) return a;
        if (s.word != null) for (App a : apps) if (a.pkg.toLowerCase(Locale.ROOT).contains(s.word)) return a;
        return null;
    }

    private void start(Intent i, String err) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { toast(err); }
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private void open(App a) {
        start(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(new ComponentName(a.pkg, a.cls))
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), "Não consegui abrir " + a.label + ".");
    }

    private void openAutoScan(String tab) { start(new Intent(this, MainActivity.class).putExtra("tab", tab), "Não consegui abrir o AutoScan."); }

    private void install(Slot s) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + s.store)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { toast("Esta central não tem Play Store. Instale o " + s.name + " pelo arquivo APK e ele aparece aqui."); }
    }

    /** Opcional: abre o AutoScan uma vez a cada partida da central. */
    private void openOnBoot() {
        if (!prefs.getBoolean("autoOpen", false)) return;
        int n = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        if (n == prefs.getInt("boot", -1)) return;
        prefs.edit().putInt("boot", n).apply();
        main.postDelayed(() -> openAutoScan("dash"), 1500);
    }

    /* ---------------- painéis ---------------- */
    private void closePanel() { if (panel != null) { root.removeView(panel); panel = null; adapter = null; } }

    private LinearLayout openPanel(String title) {
        closePanel();
        LinearLayout p = box(true);
        p.setBackgroundColor(0xFF0A0A0A); p.setClickable(true); p.setPadding(dp(20), dp(12), dp(20), 0);
        LinearLayout h = box(false); h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(text(title, 24, TEXT, true), lp(0, -2, 1));
        TextView x = text("Fechar", 18, TEXT, true);
        x.setGravity(Gravity.CENTER); x.setBackground(card(true)); x.setPadding(dp(24), 0, dp(24), 0); x.setOnClickListener(v -> closePanel());
        h.addView(x, lp(-2, dp(56), 0));
        p.addView(h);
        root.addView(p, new FrameLayout.LayoutParams(-1, -1));
        panel = p;
        return p;
    }

    /** target: botão da tela inicial que vai receber o app escolhido; null só abre os apps. */
    private void openApps(Slot target) {
        LinearLayout p = openPanel(target == null ? "Todos os apps" : "Escolha o app para “" + target.name + "”");
        GridView g = new GridView(this);
        g.setNumColumns(GridView.AUTO_FIT); g.setColumnWidth(dp(136)); g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        g.setVerticalSpacing(dp(8)); g.setPadding(0, dp(12), 0, dp(12)); g.setClipToPadding(false);
        g.setAdapter(adapter = new AppsAdapter());
        g.setOnItemClickListener((a, v, i, id) -> { App app = apps.get(i); if (target == null) open(app); else pin(target, app); });
        g.setOnItemLongClickListener((a, v, i, id) -> { appMenu(apps.get(i)); return true; });
        p.addView(g, lp(-1, 0, 1));
    }

    private void pin(Slot s, App a) {
        for (int i = 0; i < slots.length; i++) if (slots[i] == s) prefs.edit().putString("slot" + i, a.id()).apply();
        s.app = a; paintSlots(); closePanel();
    }

    private void appMenu(App a) {
        List<String> names = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
        names.add("Colocar na tela inicial"); acts.add(() -> {
            String[] n = new String[slots.length];
            for (int i = 0; i < n.length; i++) n[i] = "No lugar de " + (slots[i].app != null ? slots[i].app.label : slots[i].name);
            new AlertDialog.Builder(this).setTitle(a.label).setItems(n, (d, i) -> pin(slots[i], a)).show();
        });
        names.add("Detalhes (parar, desativar, limpar)"); acts.add(() -> details(a.pkg));
        if (!a.system && !a.pkg.equals(getPackageName())) { names.add("Desinstalar"); acts.add(() -> start(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)), "Não consegui desinstalar.")); }
        new AlertDialog.Builder(this).setTitle(a.label).setItems(names.toArray(new String[0]), (d, i) -> acts.get(i).run()).show();
    }

    private void details(String pkg) { start(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)), "Não consegui abrir os detalhes."); }

    private final class AppsAdapter extends BaseAdapter {
        @Override public int getCount() { return apps.size(); }
        @Override public Object getItem(int i) { return apps.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup g) {
            LinearLayout b = (LinearLayout) v;
            if (b == null) {
                b = box(true); b.setGravity(Gravity.CENTER_HORIZONTAL); b.setPadding(dp(6), dp(12), dp(6), dp(8));
                b.addView(new ImageView(HomeActivity.this), lp(dp(60), dp(60), 0));
                TextView t = text("", 16, TEXT, false); t.setGravity(Gravity.CENTER); t.setLines(2); t.setEllipsize(TextUtils.TruncateAt.END); t.setPadding(0, dp(6), 0, 0);
                b.addView(t);
            }
            ((ImageView) b.getChildAt(0)).setImageBitmap(apps.get(i).icon);
            ((TextView) b.getChildAt(1)).setText(apps.get(i).label);
            return b;
        }
    }

    /* ---------------- ajustes ---------------- */
    private TextView item(LinearLayout l, String title, String sub, Runnable on) {
        LinearLayout b = box(true);
        b.setBackground(card(on != null)); b.setPadding(dp(20), dp(14), dp(20), dp(14)); b.setMinimumHeight(dp(64)); b.setGravity(Gravity.CENTER_VERTICAL);
        if (on != null) b.setOnClickListener(v -> on.run());
        b.addView(text(title, 18, TEXT, true));
        TextView s = text(sub, 16, MUTED, false); s.setPadding(0, dp(2), 0, 0);
        b.addView(s);
        LinearLayout.LayoutParams p = lp(-1, -2, 0); p.topMargin = dp(12);
        l.addView(b, p);
        return s;
    }

    private void openSettings() {
        LinearLayout p = openPanel("Ajustes");
        ScrollView sc = new ScrollView(this);
        LinearLayout l = box(true); l.setPadding(0, 0, 0, dp(20));
        sc.addView(l); p.addView(sc, lp(-1, 0, 1));

        for (ResolveInfo h : otherHomes()) {
            ActivityInfo ai = h.activityInfo;
            item(l, "Abrir a tela original: " + h.loadLabel(getPackageManager()), "Abre agora, sem mudar o padrão. O botão Início volta para cá.",
                () -> start(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(new ComponentName(ai.packageName, ai.name)), "Não consegui abrir a tela original."));
        }
        item(l, "Trocar a tela inicial padrão", "Escolha entre o AutoScan Launcher e a tela original da central.", this::chooseHome);
        item(l, "Cor da tela inicial", THEME_NAMES[prefs.getInt("theme", 0) % THEMES.length] + ". Toque para trocar.", () -> {
            prefs.edit().putInt("theme", (prefs.getInt("theme", 0) + 1) % THEMES.length).apply();
            accent = THEMES[prefs.getInt("theme", 0)]; stopMusic();
            root.removeAllViews(); panel = null; painted = ""; beat = 0; root.addView(buildHome()); paintSlots(); paintCar(); paintStatus(); startMusic(); openSettings();
        });
        TextView[] mem = new TextView[1];
        mem[0] = item(l, "Liberar memória", memText(), () -> freeMemory(mem[0]));
        TextView[] auto = new TextView[1];
        auto[0] = item(l, "Abrir o AutoScan quando a central ligar", autoText(), () -> {
            prefs.edit().putBoolean("autoOpen", !prefs.getBoolean("autoOpen", false)).putInt("boot", Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 0)).apply();
            auto[0].setText(autoText());
        });
        item(l, "Configurações do Android", "Wi-Fi, Bluetooth, som e aplicativos.", () -> start(new Intent(Settings.ACTION_SETTINGS), "Não consegui abrir as configurações."));
        item(l, "Sobre esta central", about(), null);
    }

    private String autoText() { return prefs.getBoolean("autoOpen", false) ? "Ligado" : "Desligado"; }

    private List<ResolveInfo> otherHomes() {
        List<ResolveInfo> out = new ArrayList<>();
        for (ResolveInfo r : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0))
            // a tela de emergência das Configurações também se declara como início
            if (!r.activityInfo.packageName.equals(getPackageName()) && !r.activityInfo.packageName.equals("com.android.settings")) out.add(r);
        return out;
    }

    @SuppressWarnings("deprecation")
    private void chooseHome() {
        if (Build.VERSION.SDK_INT < 29) {
            // esquece a escolha "Sempre" e o Android pergunta de novo qual tela usar
            try { getPackageManager().clearPackagePreferredActivities(getPackageName()); } catch (Exception ignored) {}
            start(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), "Aperte o botão Início para escolher.");
            return;
        }
        try { startActivity(new Intent(Settings.ACTION_HOME_SETTINGS)); } catch (Exception e) { details(getPackageName()); }
    }

    private ActivityManager.MemoryInfo mem() {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(m);
        return m;
    }
    private static String gb(long b) { return String.format(new Locale("pt", "BR"), "%.1f GB", b / 1073741824.0); }
    private String memText() { ActivityManager.MemoryInfo m = mem(); return gb(m.availMem) + " livres de " + gb(m.totalMem) + ". Fecha os apps parados em segundo plano."; }

    private void freeMemory(TextView out) {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        long before = mem().availMem;
        Set<String> skip = new HashSet<>(); skip.add(getPackageName());
        for (ResolveInfo r : otherHomes()) skip.add(r.activityInfo.packageName);
        // só apps instalados pelo dono; os da central (rádio, câmera, Bluetooth) ficam intocados
        for (App a : apps) if (!a.system && !skip.contains(a.pkg)) am.killBackgroundProcesses(a.pkg);
        main.postDelayed(() -> {
            long d = (mem().availMem - before) / 1048576;
            out.setText(memText() + (d > 0 ? " Liberou " + d + " MB agora." : " Não havia nada a liberar."));
        }, 1200);
    }

    private String about() {
        StatFs f = new StatFs(Environment.getDataDirectory().getPath());
        String wv = "não encontrado";
        try { PackageInfo w = WebView.getCurrentWebViewPackage(); if (w != null) wv = w.versionName + " (" + w.packageName + ")"; } catch (Exception ignored) {}
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return "AutoScan " + ver
            + "\nAndroid anunciado: " + Build.VERSION.RELEASE + " · versão real do sistema: API " + Build.VERSION.SDK_INT
            + "\nModelo: " + Build.MODEL + " · placa " + Build.HARDWARE
            + "\nMemória real: " + gb(mem().totalMem) + " · armazenamento: " + gb(f.getAvailableBytes()) + " livres de " + gb(f.getTotalBytes())
            + "\nTela: " + dm.widthPixels + " x " + dm.heightPixels + " (" + dm.densityDpi + " dpi)"
            + "\nNavegador interno (WebView): " + wv;
    }
}
