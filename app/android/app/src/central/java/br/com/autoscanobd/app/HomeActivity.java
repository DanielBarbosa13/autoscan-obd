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
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
    private static final int SURFACE = 0xFF111214, LINE = 0x1FFFFFFF, TEXT = 0xFFFAFAFA, MUTED = 0xFFA1A1AA, ACCENT = 0xFF1FC7AE, WARN = 0xFFF59E0B;

    private static final class App { String label, pkg, cls; boolean system; Bitmap icon; String id() { return pkg + "/" + cls; } }

    /** Botão da tela inicial: nome, apps preferidos em ordem, palavra que identifica o app da central e pacote para instalar. */
    private static final class Slot {
        final String name, word, store; final String[] pkgs; App app; ImageView icon; TextView text;
        Slot(String name, String word, String store, String... pkgs) { this.name = name; this.word = word; this.store = store; this.pkgs = pkgs; }
    }
    private final Slot[] slots = {
        new Slot("Waze", null, "com.waze", "com.waze"),
        new Slot("Google Maps", null, "com.google.android.apps.maps", "com.google.android.apps.maps", "com.google.android.apps.mapslite"),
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
    private TextView stText, spdText, tempText, voltText, rpmText;
    private View stDot;
    private BroadcastReceiver pkgRx;
    private String painted = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("central", MODE_PRIVATE);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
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
        @Override public void run() { paintCar(); main.postDelayed(this, 1000); }
    };
    @Override protected void onResume() { super.onResume(); main.removeCallbacks(tick); tick.run(); }
    @Override protected void onPause() { main.removeCallbacks(tick); super.onPause(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closePanel(); } // botão Início
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { closePanel(); } // a tela inicial não fecha

    /* ---------------- desenho ---------------- */
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private Drawable card(boolean press) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(SURFACE); g.setCornerRadius(dp(16)); g.setStroke(Math.max(1, dp(1)), LINE);
        return press ? new RippleDrawable(ColorStateList.valueOf(0x331FC7AE), g, null) : g;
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

    private View buildHome() {
        boolean land = getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT;
        LinearLayout home = box(!land);
        home.setPadding(dp(20), dp(12), dp(20), dp(16));

        LinearLayout left = box(true);
        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("HH:mm"); clock.setFormat24Hour("HH:mm");
        clock.setTextSize(76); clock.setTextColor(TEXT); clock.setIncludeFontPadding(false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        left.addView(clock);
        TextClock date = new TextClock(this);
        String df = "EEEE, d 'de' MMMM";
        date.setFormat12Hour(df); date.setFormat24Hour(df);
        date.setTextSize(18); date.setTextColor(MUTED); date.setPadding(dp(4), dp(4), 0, dp(14));
        left.addView(date);
        left.addView(buildCar(), lp(-1, 0, 1));

        LinearLayout right = box(true);
        for (int r = 0; r < 2; r++) {
            LinearLayout row = box(false);
            for (int c = 0; c < 3; c++) {
                LinearLayout.LayoutParams p = lp(0, -1, 1);
                if (c > 0) p.leftMargin = dp(12);
                row.addView(buildTile(slots[r * 3 + c]), p);
            }
            LinearLayout.LayoutParams p = lp(-1, 0, 1); p.bottomMargin = dp(12);
            right.addView(row, p);
        }
        LinearLayout bar = box(false);
        bar.addView(button("Todos os apps", R.drawable.ic_central_apps, v -> openApps(null)), lp(0, dp(64), 1));
        LinearLayout.LayoutParams p = lp(0, dp(64), 1); p.leftMargin = dp(12);
        bar.addView(button("Ajustes", R.drawable.ic_central_ajustes, v -> openSettings()), p);
        right.addView(bar);

        if (land) {
            home.addView(left, lp(0, -1, 0.38f));
            LinearLayout.LayoutParams q = lp(0, -1, 0.62f); q.leftMargin = dp(20);
            home.addView(right, q);
        } else {
            home.addView(left, lp(-1, 0, 0.45f));
            LinearLayout.LayoutParams q = lp(-1, 0, 0.55f); q.topMargin = dp(16);
            home.addView(right, q);
        }
        return home;
    }

    private View button(String s, int icon, View.OnClickListener on) {
        LinearLayout b = box(false);
        b.setGravity(Gravity.CENTER); b.setBackground(card(true)); b.setOnClickListener(on);
        ImageView i = new ImageView(this); i.setImageResource(icon);
        b.addView(i, lp(dp(24), dp(24), 0));
        TextView t = text(s, 18, TEXT, true); t.setPadding(dp(10), 0, 0, 0);
        b.addView(t);
        return b;
    }

    private View buildCar() {
        LinearLayout c = box(true);
        c.setBackground(card(true)); c.setPadding(dp(20), dp(16), dp(20), dp(16));
        c.setOnClickListener(v -> openAutoScan());
        LinearLayout h = box(false); h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(text("AutoScan OBD", 20, TEXT, true), lp(0, -2, 1));
        stDot = new View(this); h.addView(stDot, lp(dp(10), dp(10), 0));
        c.addView(h);
        stText = text("", 16, MUTED, false); stText.setPadding(0, dp(2), 0, 0); stText.setMaxLines(2);
        c.addView(stText);
        LinearLayout s = box(false); s.setGravity(Gravity.CENTER_VERTICAL);
        spdText = text("–", 72, TEXT, false); spdText.setIncludeFontPadding(false);
        spdText.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        s.addView(spdText);
        TextView u = text("km/h", 20, MUTED, false); u.setPadding(dp(10), dp(22), 0, 0);
        s.addView(u);
        c.addView(s, lp(-1, 0, 1));
        LinearLayout m = box(false);
        tempText = metric(m, "Motor"); voltText = metric(m, "Bateria"); rpmText = metric(m, "Giro");
        c.addView(m);
        return c;
    }

    private TextView metric(LinearLayout row, String name) {
        LinearLayout b = box(true);
        TextView v = text("–", 20, TEXT, true); v.setSingleLine();
        b.addView(v); b.addView(text(name, 14, MUTED, false));
        row.addView(b, lp(0, -2, 1));
        return v;
    }

    private View buildTile(Slot s) {
        LinearLayout t = box(true);
        t.setGravity(Gravity.CENTER); t.setBackground(card(true)); t.setPadding(dp(8), dp(8), dp(8), dp(8));
        s.icon = new ImageView(this);
        t.addView(s.icon, lp(dp(72), dp(72), 0));
        s.text = text(s.name, 18, TEXT, true);
        s.text.setGravity(Gravity.CENTER); s.text.setPadding(0, dp(10), 0, 0); s.text.setMaxLines(2); s.text.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(s.text);
        t.setOnClickListener(v -> { if (s.app != null) open(s.app); else if (s.store != null) install(s); else openApps(s); });
        t.setOnLongClickListener(v -> { openApps(s); return true; });
        return t;
    }

    private void paintSlots() {
        for (Slot s : slots) {
            if (s.app != null) { s.icon.setImageBitmap(s.app.icon); s.text.setText(s.app.label); s.text.setTextColor(TEXT); }
            else { s.icon.setImageResource(R.drawable.ic_central_mais); s.text.setText((s.store != null ? "Instalar " : "Escolher ") + s.name); s.text.setTextColor(MUTED); }
        }
    }

    private void paintCar() {
        ObdPlugin.Live l = ObdPlugin.live();
        String st = !l.on ? "Desconectado. Toque para abrir e ler o carro." : l.down ? "Reconectando o scanner…" : l.waiting ? "Aguardando a ignição" : l.rpm == null ? "Conectado" : "Lendo o carro";
        String spd = num(l.spd, 0), tmp = num(l.temp, 0), vol = num(l.volt, 1), rpm = num(l.rpm, 0);
        String all = st + spd + "|" + tmp + "|" + vol + "|" + rpm;
        if (all.equals(painted)) return; // nada mudou: não redesenha
        painted = all;
        stText.setText(st);
        GradientDrawable d = new GradientDrawable(); d.setShape(GradientDrawable.OVAL);
        d.setColor(!l.on ? 0xFF52525B : l.down || l.waiting ? WARN : ACCENT);
        stDot.setBackground(d);
        spdText.setText(spd);
        tempText.setText(l.temp == null ? "–" : tmp + " °C"); voltText.setText(l.volt == null ? "–" : vol + " V"); rpmText.setText(rpm);
        tempText.setTextColor(l.temp != null && l.temp >= 105 ? 0xFFEF4444 : TEXT);
    }

    private static String num(Double v, int dec) { return v == null ? "–" : String.format(new Locale("pt", "BR"), "%." + dec + "f", v); }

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

    private void openAutoScan() { start(new Intent(this, MainActivity.class), "Não consegui abrir o AutoScan."); }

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
        main.postDelayed(this::openAutoScan, 1500);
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
