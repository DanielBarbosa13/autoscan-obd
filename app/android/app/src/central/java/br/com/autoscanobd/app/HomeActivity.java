package br.com.autoscanobd.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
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
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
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
import android.os.SystemClock;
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
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Tela inicial da multimídia. Feita só com telas nativas do Android, sem WebView nem biblioteca,
 * porque fica sempre na memória de uma central com pouca RAM. O AutoScan completo só abre quando é tocado.
 */
public class HomeActivity extends Activity {
    private static final int TEXT = 0xFFFAFAFA, MUTED = 0xFFC4CCD7, WARN = 0xFFF59E0B, BAD = 0xFFFF5A5A;

    private static final class App { String label, pkg, cls; boolean system; Bitmap icon; String id() { return pkg + "/" + cls; } }

    /** Botão da tela inicial: nome, apps preferidos em ordem, palavra que identifica o app da central e pacote para instalar. */
    private static final class Slot {
        final String name, word, store; final String[] pkgs; final int glyph; App app; ImageView icon; TextView text;
        Slot(String name, int glyph, String word, String store, String... pkgs) { this.glyph = glyph; this.name = name; this.word = word; this.store = store; this.pkgs = pkgs; }
    }
    private final Slot[] slots = {
        new Slot("Waze", R.drawable.ic_central_navegar, null, "com.waze", "com.waze"),
        new Slot("Maps", R.drawable.ic_central_local, null, "com.google.android.apps.maps", "com.google.android.apps.maps", "com.google.android.apps.mapslite"),
        new Slot("Navegador", R.drawable.ic_central_globo, "browser", "com.android.chrome", "com.android.chrome", "org.mozilla.firefox"),
        new Slot("Rádio", R.drawable.ic_central_radio, "radio", null, "com.jancar.radio"),
        new Slot("Música", R.drawable.ic_central_musica, "music", null, "com.spotify.music", "com.jancar.music"),
        new Slot("Bluetooth", R.drawable.ic_central_bluetooth, "bluetooth", null, "com.jancar.bluetooth"),
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private List<App> apps = new ArrayList<>();
    private SharedPreferences prefs;
    private FrameLayout root;
    private View panel;          // lista de apps ou ajustes, por cima da tela inicial
    private AppsAdapter adapter;
    private CarView car;
    private MapaView map;
    private RpmBar rpmBar;
    private TextView stText, spdText, srcText, kmText, voltText, rpmText, tempText, kmlText, songText, artistText, mapText, navText, ramText, diskText, mixText, mixInfo, nameText, faultText, faultCodes, alertTitle, alertInfo;
    private ImageView wifiIcon, obdIcon, art, playIcon, alertIcon, faultIcon;
    private ProgressBar songBar, ramBar, diskBar;
    private SeekBar volBar;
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
        io.shutdownNow(); car.close(); map.close();
        super.onDestroy();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { paintCar(); paintStatus(); paintMap(); paintVolume(); paintSong(); main.postDelayed(this, 1000); }
    };
    @Override protected void onResume() { super.onResume(); main.removeCallbacks(tick); beat = 0; car.refresh(); startGps(); tick.run(); startMusic(); }
    @Override protected void onPause() { main.removeCallbacks(tick); stopMusic(); stopGps(); super.onPause(); }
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
    private static final int[] THEMES = { 0xFF1FC7AE, 0xFF4DA3FF, 0xFFFF8A3D, 0xFFFF5A5A };
    private static final String[] THEME_NAMES = { "Verde-água", "Azul", "Laranja", "Vermelho" };
    private int accent;
    private static int alpha(int c, int a) { return (c & 0xFFFFFF) | a << 24; }
    private Drawable press(Drawable d) { return new RippleDrawable(ColorStateList.valueOf(alpha(accent, 90)), d, null); }
    private Drawable glass(float radius, int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(radius)); if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    /* ---------------- tela ---------------- */
    private static final int BG = 0xFF0B0D10, CARD = 0xFF15191E, KEY = 0xFF20262D, SOFT = 0xFFC4CCD7, DIM = 0xFF97A2B0, STRONG = 0xFF36404C;

    /** Trilho de atalhos à esquerda; carro e mapa em cima; leitura do carro, música e sistema embaixo. */
    private View buildHome() {
        LinearLayout home = box(false); home.setBackgroundColor(BG);
        home.addView(buildRail(), lp(dp(88), -1, 0));
        LinearLayout main = box(true); main.setPadding(0, dp(12), dp(12), dp(12));
        LinearLayout top = box(false);
        top.addView(buildCar(), lp(0, -1, 1.25f));
        LinearLayout.LayoutParams p = lp(0, -1, 1); p.leftMargin = dp(12); top.addView(buildMap(), p);
        main.addView(top, lp(-1, 0, 1));
        LinearLayout low = box(false);
        low.addView(buildReadings(), lp(0, -1, 1));
        p = lp(0, -1, 1.3f); p.leftMargin = p.rightMargin = dp(12); low.addView(buildMusic(), p);
        low.addView(buildSystem(), lp(0, -1, 1));
        p = lp(-1, dp(168), 0); p.topMargin = dp(12); main.addView(low, p);
        home.addView(main, lp(0, -1, 1));
        return home;
    }

    private ImageView glyph(int res, int color) { ImageView i = new ImageView(this); i.setImageResource(res); i.setColorFilter(color); return i; }
    private LinearLayout block() { LinearLayout b = box(true); b.setBackground(glass(20, CARD, 0)); b.setPadding(dp(14), dp(12), dp(14), dp(12)); return b; }
    private TextView label(String s) { return text(s, 13, SOFT, false); }

    /* ---------------- trilho de atalhos ---------------- */
    private View buildRail() {
        LinearLayout r = box(true); r.setGravity(Gravity.CENTER_HORIZONTAL); r.setPadding(0, dp(10), 0, dp(8));
        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("HH:mm"); clock.setFormat24Hour("HH:mm"); clock.setTextSize(27); clock.setTextColor(TEXT); clock.setIncludeFontPadding(false);
        clock.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); r.addView(clock, lp(-2, -2, 0));
        TextClock date = new TextClock(this);
        date.setFormat12Hour("EEE, d MMM"); date.setFormat24Hour("EEE, d MMM"); date.setTextSize(12); date.setTextColor(SOFT); date.setPadding(0, dp(2), 0, dp(4)); r.addView(date, lp(-2, -2, 0));
        for (Slot s : slots) {
            s.icon = new ImageView(this); s.text = text(s.name, 12, SOFT, false);
            View t = railItem(s.icon, s.text, v -> { if (s.app != null) open(s.app); else if (s.store != null) install(s); else openApps(s); });
            t.setOnLongClickListener(v -> { openApps(s); return true; });
            r.addView(t, lp(-1, 0, 1));
        }
        ImageView i = glyph(R.drawable.ic_central_apps, TEXT); i.setPadding(dp(9), dp(9), dp(9), dp(9)); i.setBackground(glass(13, KEY, 0));
        r.addView(railItem(i, text("Apps", 12, SOFT, false), v -> openApps(null)), lp(-1, 0, 1));
        return r;
    }

    private View railItem(ImageView i, TextView t, View.OnClickListener on) {
        LinearLayout b = box(true) ;
        b.setGravity(Gravity.CENTER); b.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); b.setOnClickListener(on);
        b.addView(i, lp(dp(42), dp(42), 0));
        t.setGravity(Gravity.CENTER); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); t.setIncludeFontPadding(false); t.setPadding(dp(4), dp(4), dp(4), 0); b.addView(t);
        // em telas baixas fica só o ícone
        b.addOnLayoutChangeListener((v, l, tp, r, bt, a1, a2, a3, a4) -> { int want = bt - tp < dp(60) ? View.GONE : View.VISIBLE; if (t.getVisibility() != want) b.post(() -> t.setVisibility(want)); });
        return b;
    }

    private void paintSlots() {
        for (int i = 0; i < slots.length; i++) {
            Slot s = slots[i];
            boolean own = s.app != null && prefs.contains("slot" + i); // escolhido pelo dono: mostra o nome do app
            s.text.setText(own ? s.app.label : s.name);
            // todos os atalhos com o mesmo desenho; só um app de outro tipo escolhido pelo dono usa o ícone dele, em cinza
            boolean other = own && s.app.icon != null && !Arrays.asList(s.pkgs).contains(s.app.pkg);
            int pad = dp(other ? 7 : 9); s.icon.setPadding(pad, pad, pad, pad); s.icon.setBackground(glass(13, KEY, 0));
            if (other) { ColorMatrix g = new ColorMatrix(); g.setSaturation(0); s.icon.setImageBitmap(s.app.icon); s.icon.setColorFilter(new ColorMatrixColorFilter(g)); }
            else { s.icon.setImageResource(s.glyph); s.icon.setColorFilter(s.app != null ? TEXT : DIM); } // apagado: ainda não instalado
        }
        if (navText != null) { App a = navApp(); navText.setText(a == null ? "Instalar Waze" : "Abrir " + a.label); }
    }

    /* ---------------- carro, velocidade e giro ---------------- */
    private View buildCar() {
        FrameLayout f = new FrameLayout(this);
        if (car != null) car.close();
        car = new CarView(this, prefs, new File(getFilesDir(), "carro-inicio.img"));
        car.setContentDescription("Seu carro em 3D. Arraste para girar, toque para abrir o Painel."); car.setOnClickListener(v -> openAutoScan("dash"));
        f.addView(car, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout s = box(true); s.setPadding(dp(10), dp(2), 0, 0);
        LinearLayout r = box(false); r.setGravity(Gravity.BOTTOM);
        spdText = text("--", 64, TEXT, true); spdText.setIncludeFontPadding(false); spdText.setLetterSpacing(-.03f); r.addView(spdText);
        LinearLayout u = box(true); u.setPadding(dp(8), 0, 0, dp(8)); u.addView(text("km/h", 17, TEXT, true)); u.addView(srcText = text("", 12, accent, true)); r.addView(u);
        s.addView(r, lp(-2, -2, 0));
        LinearLayout g = box(false); g.setGravity(Gravity.CENTER_VERTICAL);
        g.addView(rpmBar = new RpmBar(), lp(dp(150), dp(10), 0));
        rpmText = text("--", 16, TEXT, true); rpmText.setPadding(dp(10), 0, dp(4), 0); g.addView(rpmText); g.addView(label("rpm"));
        s.addView(g, lp(-2, -2, 0));
        LinearLayout x = box(false); x.setPadding(0, dp(8), 0, dp(6)); x.setOnClickListener(v -> openAutoScan("live"));
        x.addView(mixText = text("", 15, TEXT, true)); x.addView(mixInfo = label("")); mixInfo.setSingleLine(); mixInfo.setPadding(dp(7), 0, 0, 0); mixInfo.setGravity(Gravity.BOTTOM); x.setGravity(Gravity.BOTTOM);
        s.addView(x, lp(-2, -2, 0));

        // alertas que subiram, no espaço à esquerda do carro
        LinearLayout a = box(true); a.setGravity(Gravity.CENTER_VERTICAL); a.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); a.setOnClickListener(v -> openAlerts());
        a.addView(notice(alertIcon = glyph(R.drawable.ic_central_alerta, DIM), "Alertas"), lp(-2, -2, 0));
        alertTitle = text("", 15, TEXT, true); alertTitle.setMaxLines(2); alertTitle.setEllipsize(TextUtils.TruncateAt.END); alertTitle.setPadding(0, dp(4), 0, 0); a.addView(alertTitle);
        alertInfo = text("", 12, SOFT, false); alertInfo.setSingleLine(); a.addView(alertInfo);
        s.addView(a, lp(dp(104), 0, 1));

        LinearLayout q = box(true); q.setGravity(Gravity.BOTTOM); q.setMinimumHeight(dp(48)); q.setPadding(0, dp(4), 0, dp(4)); q.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); q.setOnClickListener(v -> openAutoScan("dtc"));
        q.addView(notice(faultIcon = glyph(R.drawable.ic_central_falha, DIM), "Falhas da central"), lp(-2, -2, 0)); q.addView(faultText = text("", 15, TEXT, true)); faultText.setPadding(0, dp(4), 0, 0);
        faultCodes = text("", 12, SOFT, false); faultCodes.setSingleLine(); faultCodes.setEllipsize(TextUtils.TruncateAt.END); q.addView(faultCodes, lp(dp(120), -2, 0));
        s.addView(q, lp(-2, -2, 0));
        f.addView(s, new FrameLayout.LayoutParams(-2, -1));

        LinearLayout o = box(false); o.setGravity(Gravity.CENTER_VERTICAL); o.setPadding(dp(14), 0, dp(16), 0); o.setBackground(press(glass(24, KEY, 0))); o.setOnClickListener(v -> openAutoScan("dash"));
        o.addView(obdIcon = glyph(R.drawable.ic_central_obd, accent), lp(dp(22), dp(22), 0));
        stText = text("", 15, TEXT, true); stText.setPadding(dp(8), 0, 0, 0); o.addView(stText);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, dp(48), Gravity.TOP | Gravity.END); p.topMargin = dp(4); f.addView(o, p);
        // marca do app, pequena, entre a velocidade e o botão do OBD (em tela estreita fica embaixo do botão); não recebe toque para não atrapalhar o giro do carro
        LinearLayout b = box(false); b.setGravity(Gravity.CENTER_VERTICAL); b.setContentDescription("AutoScan");
        ImageView m = new ImageView(this); m.setImageResource(R.drawable.ic_central_marca); b.addView(m, lp(dp(20), dp(20), 0));
        TextView mt = text("AutoScan", 14, TEXT, true); mt.setPadding(dp(6), 0, 0, 0); b.addView(mt);
        p = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END); p.topMargin = dp(62); p.rightMargin = dp(16); f.addView(b, p);
        f.addOnLayoutChangeListener((v, l1, t1, r1, b1, l0, t0, r0, b0) -> { // reserva lugar para 3 dígitos: a marca não anda quando a velocidade muda
            float from = dp(10) + spdText.getPaint().measureText("188") + u.getWidth(), to = o.getLeft(); boolean fits = to - from >= b.getWidth() + dp(24);
            b.setTranslationX(fits ? (from + to - b.getWidth()) / 2 - b.getLeft() : 0);
            b.setTranslationY(fits ? o.getTop() + (o.getHeight() - b.getHeight()) / 2f - b.getTop() : 0);
        });
        nameText = text("", 18, TEXT, true); nameText.setGravity(Gravity.CENTER); nameText.setSingleLine(); nameText.setEllipsize(TextUtils.TruncateAt.END);
        p = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM); p.leftMargin = dp(134); p.rightMargin = dp(16); p.bottomMargin = dp(8); f.addView(nameText, p);
        return f;
    }

    /** Cabeçalho igual para alertas e falhas: ícone pequeno e nome. A gravidade aparece na cor do ícone e do texto. */
    private View notice(ImageView i, String name) {
        LinearLayout r = box(false); r.setGravity(Gravity.CENTER_VERTICAL); int pad = dp(5); i.setPadding(pad, pad, pad, pad);
        r.addView(i, lp(dp(28), dp(28), 0)); TextView t = label(name); t.setSingleLine(); t.setPadding(dp(8), 0, 0, 0); r.addView(t);
        return r;
    }
    /** 0 = tudo certo, 1 = atenção (fundo suave), 2 = grave (fundo cheio, para chamar mais que a atenção). */
    private void severity(ImageView i, TextView t, int lvl, int calm) {
        i.setBackground(glass(9, lvl == 2 ? BAD : lvl == 1 ? alpha(WARN, 46) : KEY, 0)); i.setColorFilter(lvl == 2 ? 0xFF14100A : lvl == 1 ? WARN : DIM);
        t.setTextColor(lvl == 2 ? BAD : lvl == 1 ? WARN : calm);
    }

    private String extra = "";
    /** Nome do carro, mistura, falhas e alertas. Só redesenha quando algo muda. */
    private void paintExtra(Double mix) {
        int eth = prefs.getInt("eth", 0), n = prefs.getInt("dtcN", -1); String name = prefs.getString("carName", ""), codes = prefs.getString("dtcCodes", ""), al = prefs.getString("alerts", "[]");
        long now = System.currentTimeMillis(), m = mix == null ? 0 : Math.round(mix); boolean mil = prefs.getBoolean("dtcMil", false);
        String all = TextUtils.join("|", new Object[] { name, eth, n, mil, codes, al, mix == null ? "" : "" + m, now / 60000, car.turned() });
        if (all.equals(extra)) return;
        extra = all;
        nameText.setText(name.isEmpty() ? car.turned() ? "" : "Arraste o carro para girar" : name); nameText.setTextColor(name.isEmpty() ? SOFT : TEXT);
        // a central põe combustível a mais quando a mistura está pobre e tira quando está rica
        boolean off = Math.abs(m) > 10;
        mixText.setText(mix == null ? "Mistura --" : !off ? "Mistura normal" : m > 0 ? "Mistura pobre" : "Mistura rica"); mixText.setTextColor(off ? WARN : TEXT);
        mixInfo.setText((mix == null ? "" : (m > 0 ? "+" : "") + m + "%") + (eth > 0 ? (mix == null ? "" : " · ") + "etanol " + eth + "%" : ""));
        faultText.setText(n < 0 ? "Sem leitura" : n == 0 ? "Nenhuma" : n == 1 ? "1 falha" : n + " falhas"); severity(faultIcon, faultText, n > 0 ? mil ? 2 : 1 : 0, n < 0 ? SOFT : TEXT);
        faultCodes.setText(codes); faultCodes.setVisibility(n > 0 && !codes.isEmpty() ? View.VISIBLE : View.GONE);
        JSONArray l = alerts(); JSONObject a = l.optJSONObject(0); boolean bad = false; for (int i = 0; i < l.length(); i++) bad |= "bad".equals(l.optJSONObject(i).optString("lvl"));
        severity(alertIcon, alertTitle, a == null ? 0 : bad ? 2 : 1, SOFT);
        alertTitle.setText(a == null ? "Sem alertas" : a.optString("title"));
        alertInfo.setText(a == null ? "" : ago(a.optLong("t")) + (l.length() > 1 ? " · mais " + (l.length() - 1) : "")); alertInfo.setVisibility(a == null ? View.GONE : View.VISIBLE);
    }

    private JSONArray alerts() { try { return new JSONArray(prefs.getString("alerts", "[]")); } catch (Exception e) { return new JSONArray(); } }
    private static String ago(long t) { long m = Math.max(0, (System.currentTimeMillis() - t) / 60000); return m < 1 ? "agora" : m < 60 ? "há " + m + " min" : m < 1440 ? "há " + m / 60 + " h" : "há " + m / 1440 + (m < 2880 ? " dia" : " dias"); }

    private void openAlerts() {
        LinearLayout p = openPanel("Alertas do carro"); ScrollView sc = new ScrollView(this); LinearLayout l = box(true); l.setPadding(0, 0, 0, dp(20)); sc.addView(l); p.addView(sc, lp(-1, 0, 1));
        JSONArray a = alerts();
        if (a.length() == 0) { item(l, "Nenhum alerta", "Quando o AutoScan perceber algo fora do normal, o aviso aparece aqui e na tela inicial.", null); return; }
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); int n = o.optInt("n", 1); item(l, o.optString("title"), o.optString("text") + "\n" + ago(o.optLong("t")) + (n > 1 ? " · " + n + " vezes" : ""), "mil".equals(o.optString("id")) ? () -> openAutoScan("dtc") : null); }
        item(l, "Dispensar todos", "Some com os alertas da tela inicial. O histórico continua no AutoScan.", () -> { prefs.edit().remove("alerts").apply(); closePanel(); paintCar(); });
    }

    /** Barra de giro: 20 riscos até 6.500 rpm, os últimos em vermelho. Só redesenha quando um risco muda. */
    private final class RpmBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private int on = 0;
        RpmBar() { super(HomeActivity.this); }
        void set(Double rpm) { int n = rpm == null ? 0 : (int) Math.max(0, Math.min(20, Math.round(rpm / 325))); if (n != on) { on = n; invalidate(); } }
        @Override protected void onDraw(Canvas c) {
            float step = getWidth() / 20f;
            for (int i = 0; i < 20; i++) { p.setColor(i < on ? i >= 17 ? BAD : accent : 0xFF2B323B); c.drawRoundRect(i * step, 0, i * step + step * .6f, getHeight(), dp(2), dp(2), p); }
        }
    }

    /* ---------------- mapa ---------------- */
    private View buildMap() {
        FrameLayout f = new FrameLayout(this); f.setBackground(glass(20, 0xFF12161B, 0)); f.setClipToOutline(true);
        if (map != null) map.close();
        String ver = "1"; try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        map = new MapaView(this, ver, prefs.getString("mapUrl", MapaView.URL), prefs.getInt("mapZoom", 16), accent);
        map.setContentDescription("Mapa. Toque para abrir a navegação."); map.setOnClickListener(v -> mapTap());
        f.addView(map, new FrameLayout.LayoutParams(-1, -1));
        if (prefs.contains("lat")) map.place(Double.longBitsToDouble(prefs.getLong("lat", 0)), Double.longBitsToDouble(prefs.getLong("lon", 0)), -1, false);

        mapText = text("", 14, TEXT, true); mapText.setPadding(dp(12), dp(8), dp(12), dp(8)); mapText.setBackground(glass(14, 0xE620262D, 0));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START); p.leftMargin = p.topMargin = dp(12); p.rightMargin = dp(72); f.addView(mapText, p);

        LinearLayout z = box(true);
        for (int d = 1; d >= -1; d -= 2) {
            final int dir = d; ImageView b = glyph(d > 0 ? R.drawable.ic_central_mais_zoom : R.drawable.ic_central_menos_zoom, TEXT);
            b.setPadding(dp(13), dp(13), dp(13), dp(13)); b.setBackground(press(glass(14, 0xE620262D, 0))); b.setContentDescription(d > 0 ? "Aproximar o mapa" : "Afastar o mapa");
            b.setOnClickListener(v -> prefs.edit().putInt("mapZoom", map.zoom(dir)).apply());
            LinearLayout.LayoutParams q = lp(dp(48), dp(48), 0); q.bottomMargin = dp(8); z.addView(b, q);
        }
        p = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END); p.topMargin = p.rightMargin = dp(12); f.addView(z, p);

        LinearLayout n = box(false); n.setGravity(Gravity.CENTER_VERTICAL); n.setPadding(dp(14), 0, dp(18), 0); n.setBackground(press(glass(24, accent, 0))); n.setOnClickListener(v -> openNav());
        n.addView(glyph(R.drawable.ic_central_navegar, 0xFF04120F), lp(dp(22), dp(22), 0));
        navText = text("", 16, 0xFF04120F, true); navText.setPadding(dp(8), 0, 0, 0); n.addView(navText);
        p = new FrameLayout.LayoutParams(-2, dp(48), Gravity.BOTTOM | Gravity.START); p.leftMargin = p.bottomMargin = dp(12); f.addView(n, p);
        return f;
    }

    private App navApp() { return slots[0].app != null ? slots[0].app : slots[1].app; }
    private void openNav() { App a = navApp(); if (a != null) open(a); else install(slots[0]); }

    private LocationManager gps() { return (LocationManager) getSystemService(LOCATION_SERVICE); }
    private boolean canLocate() { return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }
    private boolean locating() { try { return gps().isProviderEnabled(LocationManager.GPS_PROVIDER) || gps().isProviderEnabled(LocationManager.NETWORK_PROVIDER); } catch (Exception e) { return false; } }

    private void mapTap() {
        if (!canLocate()) requestPermissions(new String[] { android.Manifest.permission.ACCESS_FINE_LOCATION }, 7);
        else if (!locating()) start(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), "Não consegui abrir as configurações.");
        else openNav();
    }
    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { super.onRequestPermissionsResult(code, p, r); if (code == 7) { if (canLocate()) startGps(); else if (!shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_FINE_LOCATION)) details(getPackageName()); } }

    private Location fix; private long fixAt; private float course = -1;
    private final LocationListener onFix = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            // a rede é menos precisa: só vale enquanto o GPS não responde
            if (fix != null && LocationManager.GPS_PROVIDER.equals(fix.getProvider()) && !LocationManager.GPS_PROVIDER.equals(l.getProvider()) && System.currentTimeMillis() - fixAt < 15000) return;
            fix = l; fixAt = System.currentTimeMillis();
            if (l.hasSpeed() && l.getSpeed() > 1.5f && l.hasBearing()) course = l.getBearing(); else if (!l.hasSpeed()) course = -1;
            map.place(l.getLatitude(), l.getLongitude(), course, true); paintMap();
        }
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };
    @SuppressWarnings("MissingPermission")
    private void startGps() {
        if (!canLocate()) return;
        gps().removeUpdates(onFix);
        for (String s : new String[] { LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER }) try {
            if (!gps().getAllProviders().contains(s)) continue;
            gps().requestLocationUpdates(s, s.equals(LocationManager.GPS_PROVIDER) ? 1500 : 10000, 0, onFix, Looper.getMainLooper());
            Location l = gps().getLastKnownLocation(s);
            if (l != null && fix == null && !map.placed()) map.place(l.getLatitude(), l.getLongitude(), -1, false);
        } catch (Exception ignored) {}
    }
    private void stopGps() {
        try { gps().removeUpdates(onFix); } catch (Exception ignored) {}
        if (fix != null) prefs.edit().putLong("lat", Double.doubleToRawLongBits(fix.getLatitude())).putLong("lon", Double.doubleToRawLongBits(fix.getLongitude())).apply();
    }
    private boolean fresh() { return fix != null && System.currentTimeMillis() - fixAt < 8000; }

    private void paintMap() {
        String s = !canLocate() ? "Toque para liberar a localização" : !locating() ? "Localização desligada. Toque para ligar" : !fresh() ? "Procurando o GPS…" : map.offline ? "Sem internet: mapa já guardado" : "";
        mapText.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE); mapText.setText(s);
        if (!fresh() && fix != null) map.place(fix.getLatitude(), fix.getLongitude(), -1, false);
    }

    /* ---------------- leitura do OBD ---------------- */
    private View buildReadings() {
        LinearLayout b = block(); b.setPadding(dp(6), dp(6), dp(6), dp(6));
        TextView[] t = new TextView[4]; String[][] n = { { "Motor", "°C", "dash" }, { "Bateria", "V", "dash" }, { "Consumo hoje", "km/l", "trip" }, { "Trajeto hoje", "km", "trip" } };
        for (int i = 0; i < 4; i += 2) {
            LinearLayout r = box(false);
            for (int k = i; k < i + 2; k++) {
                LinearLayout c = box(true); c.setGravity(Gravity.CENTER_VERTICAL); c.setPadding(dp(12), 0, dp(4), 0); final String tab = n[k][2];
                c.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); c.setOnClickListener(v -> openAutoScan(tab));
                TextView l = label(n[k][0]); l.setSingleLine(); c.addView(l);
                LinearLayout v = box(false); t[k] = text("--", 27, TEXT, true); t[k].setSingleLine(); t[k].setIncludeFontPadding(false); v.addView(t[k]);
                TextView u = text(n[k][1], 14, SOFT, false); u.setPadding(dp(5), 0, 0, 0); v.addView(u); c.addView(v);
                r.addView(c, lp(0, -1, 1));
            }
            b.addView(r, lp(-1, 0, 1));
        }
        tempText = t[0]; voltText = t[1]; kmlText = t[2]; kmText = t[3];
        return b;
    }

    /* ---------------- música ---------------- */
    private View buildMusic() {
        LinearLayout b = block();
        LinearLayout m = box(false); m.setGravity(Gravity.CENTER_VERTICAL); m.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); m.setOnClickListener(v -> openPlayer());
        art = glyph(R.drawable.ic_central_musica, SOFT); art.setBackground(glass(12, KEY, 0)); art.setClipToOutline(true); art.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        m.addView(art, lp(dp(60), dp(60), 0));
        LinearLayout tx = box(true); tx.setPadding(dp(14), 0, 0, 0);
        songText = text("", 18, TEXT, true); artistText = text("", 14, SOFT, false);
        for (TextView t : new TextView[] { songText, artistText }) { t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); tx.addView(t); }
        m.addView(tx, lp(0, -2, 1));
        b.addView(m, lp(-1, 0, 1));
        songBar = thin(); LinearLayout.LayoutParams p = lp(-1, dp(4), 0); p.topMargin = dp(8); b.addView(songBar, p);

        LinearLayout k = box(false); k.setGravity(Gravity.CENTER);
        k.addView(round(R.drawable.ic_central_anterior, "Música anterior", false, v -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)));
        playIcon = round(R.drawable.ic_central_tocar, "Tocar ou pausar", true, v -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)); k.addView(playIcon);
        k.addView(round(R.drawable.ic_central_proxima, "Próxima música", false, v -> media(KeyEvent.KEYCODE_MEDIA_NEXT)));
        p = lp(-1, -2, 0); p.topMargin = dp(8); b.addView(k, p);
        return b;
    }

    private ImageView round(int icon, String say, boolean strong, View.OnClickListener on) {
        ImageView i = glyph(icon, TEXT); int pad = dp(strong ? 13 : 12);
        i.setPadding(pad, pad, pad, pad); i.setBackground(press(glass(30, strong ? STRONG : KEY, 0))); i.setContentDescription(say); i.setOnClickListener(on);
        LinearLayout.LayoutParams p = lp(dp(strong ? 76 : 60), dp(50), 0); p.leftMargin = p.rightMargin = dp(8); i.setLayoutParams(p);
        return i;
    }

    private ProgressBar thin() {
        ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); b.setMax(1000);
        android.graphics.drawable.ClipDrawable on = new android.graphics.drawable.ClipDrawable(glass(2, SOFT, 0), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable d = new android.graphics.drawable.LayerDrawable(new Drawable[] { glass(2, 0xFF2B323B, 0), on });
        d.setId(0, android.R.id.background); d.setId(1, android.R.id.progress); b.setProgressDrawable(d);
        return b;
    }

    /* ---------------- volume e sistema ---------------- */
    private View buildSystem() {
        LinearLayout b = block(); b.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout v = box(false); v.setGravity(Gravity.CENTER_VERTICAL);
        v.addView(step(R.drawable.ic_central_vol_menos, "Diminuir o volume", -1), lp(dp(48), dp(48), 0));
        volBar = new SeekBar(this); volBar.setProgressTintList(ColorStateList.valueOf(SOFT)); volBar.setThumbTintList(ColorStateList.valueOf(TEXT)); volBar.setProgressBackgroundTintList(ColorStateList.valueOf(DIM));
        volBar.setContentDescription("Volume"); volBar.setPadding(dp(12), dp(14), dp(12), dp(14)); volBar.setMax(audio().getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int n, boolean user) { if (user) try { audio().setStreamVolume(AudioManager.STREAM_MUSIC, n, 0); } catch (Exception ignored) {} }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { paintVolume(); }
        });
        v.addView(volBar, lp(0, dp(48), 1)); v.addView(step(R.drawable.ic_central_vol_mais, "Aumentar o volume", 1), lp(dp(48), dp(48), 0));
        b.addView(v);

        LinearLayout g = box(false); g.setGravity(Gravity.CENTER_VERTICAL); g.setPadding(dp(4), 0, dp(4), 0);
        ramText = label(""); ramBar = thin(); diskText = label(""); diskBar = thin();
        g.addView(gauge(ramText, ramBar), lp(0, -2, 1)); View w = gauge(diskText, diskBar); LinearLayout.LayoutParams p = lp(0, -2, 1); p.leftMargin = dp(14); g.addView(w, p);
        b.addView(g, lp(-1, 0, 1));

        LinearLayout k = box(false);
        k.addView(small("Limpar", R.drawable.ic_central_memoria, x -> freeMemory(null)), lp(0, -1, 1));
        k.addView(small("Wi-Fi", R.drawable.ic_central_wifi, x -> start(new Intent(Settings.ACTION_WIFI_SETTINGS), "Não consegui abrir as configurações.")), lp(0, -1, 1)); wifiIcon = (ImageView) ((LinearLayout) k.getChildAt(1)).getChildAt(0);
        k.addView(small("Brilho", R.drawable.ic_central_brilho, x -> brightness()), lp(0, -1, 1));
        k.addView(small("Ajustes", R.drawable.ic_central_ajustes, x -> openSettings()), lp(0, -1, 1));
        b.addView(k, lp(-1, dp(48), 0));
        return b;
    }
    private View step(int icon, String say, int d) { ImageView i = glyph(icon, TEXT); i.setPadding(dp(12), dp(12), dp(12), dp(12)); i.setBackground(press(new android.graphics.drawable.ColorDrawable(0))); i.setContentDescription(say); i.setOnClickListener(v -> volume(d)); return i; }
    private View gauge(TextView t, ProgressBar bar) { LinearLayout l = box(true); t.setSingleLine(); l.addView(t); LinearLayout.LayoutParams p = lp(-1, dp(4), 0); p.topMargin = dp(4); l.addView(bar, p); return l; }
    private View small(String s, int icon, View.OnClickListener on) {
        LinearLayout b = box(true); b.setGravity(Gravity.CENTER); b.setOnClickListener(on); b.setBackground(press(new android.graphics.drawable.ColorDrawable(0)));
        b.addView(glyph(icon, TEXT), lp(dp(24), dp(24), 0)); TextView t = text(s, 12, SOFT, false); t.setGravity(Gravity.CENTER); t.setSingleLine(); b.addView(t);
        return b;
    }

    private void paintVolume() { try { if (!volBar.isPressed()) volBar.setProgress(audio().getStreamVolume(AudioManager.STREAM_MUSIC)); } catch (Exception ignored) {} }

    private void paintSystem() {
        ActivityManager.MemoryInfo m = mem(); StatFs f = new StatFs(Environment.getDataDirectory().getPath());
        ramText.setText("Memória " + Math.round(100f * (m.totalMem - m.availMem) / m.totalMem) + "%"); ramBar.setProgress((int) (1000 * (m.totalMem - m.availMem) / m.totalMem));
        diskText.setText(gb(f.getAvailableBytes()) + " livres"); diskBar.setProgress((int) (1000 * (f.getTotalBytes() - f.getAvailableBytes()) / Math.max(1, f.getTotalBytes())));
    }

    private AudioManager audio() { return (AudioManager) getSystemService(AUDIO_SERVICE); }
    private void volume(int d) { try { audio().adjustStreamVolume(AudioManager.STREAM_MUSIC, d, 0); paintVolume(); } catch (Exception e) { toast("Esta central não deixou mudar o volume por aqui."); } }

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
        playIcon.setImageResource(on ? R.drawable.ic_central_pausar : R.drawable.ic_central_tocar); paintSong();
        Bitmap b = m == null ? null : m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null && m != null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b != null) { art.clearColorFilter(); art.setImageBitmap(Bitmap.createScaledBitmap(b, dp(60), dp(60), true)); }
        else { art.setImageResource(R.drawable.ic_central_musica); art.setColorFilter(SOFT); }
    }

    private void paintSong() {
        PlaybackState s = player == null ? null : player.getPlaybackState(); MediaMetadata m = player == null ? null : player.getMetadata();
        long all = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if (s == null || all <= 0) { songBar.setProgress(0); return; }
        long at = s.getPosition() + (s.getState() == PlaybackState.STATE_PLAYING ? (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed()) : 0);
        songBar.setProgress((int) Math.max(0, Math.min(1000, at * 1000 / all)));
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
        boolean net = false;
        try { NetworkInfo n = ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).getActiveNetworkInfo(); net = n != null && n.isConnected(); } catch (Exception ignored) {}
        wifiIcon.setColorFilter(net ? TEXT : DIM); paintSystem();
    }

    private void paintCar() {
        ObdPlugin.Live l = ObdPlugin.live();
        paintExtra(l.mix);
        String st = !l.on ? "Conectar OBD2" : l.down ? "Reconectando" : l.waiting ? "Aguardando ignição" : l.rpm == null ? "OBD2 conectado" : "Lendo o carro";
        boolean sat = l.spd == null && fresh() && fix.hasSpeed(); // sem OBD, a velocidade vem do GPS
        Double spd = sat ? Double.valueOf(fix.getSpeed() * 3.6) : l.spd;
        String src = sat ? "GPS" : l.spd != null ? "OBD2" : "";
        String[] v = { num(spd, 0), num(l.km, 1), num(l.volt, 1), num(l.rpm, 0), num(l.temp, 0), num(l.kml, 1) };
        String all = st + src + TextUtils.join("|", v);
        if (all.equals(painted)) return; // nada mudou: não redesenha
        painted = all;
        stText.setText(st); srcText.setText(src); rpmBar.set(l.rpm); obdIcon.setColorFilter(l.down || l.waiting ? WARN : accent);
        TextView[] t = { spdText, kmText, voltText, rpmText, tempText, kmlText };
        for (int i = 0; i < t.length; i++) t[i].setText(v[i]);
        tempText.setTextColor(l.temp != null && l.temp >= 105 ? BAD : TEXT);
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
            root.removeAllViews(); panel = null; painted = extra = ""; beat = 0; root.addView(buildHome()); paintSlots(); paintCar(); paintStatus(); startGps(); paintMap(); startMusic(); openSettings();
        });
        TextView[] mem = new TextView[1];
        mem[0] = item(l, "Liberar memória", memText(), () -> freeMemory(mem[0]));
        TextView[] auto = new TextView[1];
        auto[0] = item(l, "Abrir o AutoScan quando a central ligar", autoText(), () -> {
            prefs.edit().putBoolean("autoOpen", !prefs.getBoolean("autoOpen", false)).putInt("boot", Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 0)).apply();
            auto[0].setText(autoText());
        });
        item(l, "Configurações do Android", "Wi-Fi, Bluetooth, som, localização e aplicativos.", () -> start(new Intent(Settings.ACTION_SETTINGS), "Não consegui abrir as configurações."));
        item(l, "Sobre o mapa", "Imagens © colaboradores do OpenStreetMap. Toque para avisar um erro no mapa.", () -> start(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/fixthemap")), "Não há navegador para abrir."));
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
            String r = d > 0 ? "Liberou " + d + " MB agora." : "Não havia nada a liberar.";
            if (out == null) { toast(r); paintSystem(); } else out.setText(memText() + " " + r);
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
