package br.com.autoscanobd.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.location.LocationManagerCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Ponte entre o app (JavaScript) e o scanner OBD2: Bluetooth LE e Bluetooth comum (SPP). */
@SuppressLint("MissingPermission")
@CapacitorPlugin(
    name = "Obd",
    permissions = {
        @Permission(alias = "bt", strings = { Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT }),
        @Permission(alias = "loc", strings = { Manifest.permission.ACCESS_FINE_LOCATION }),
        @Permission(alias = "notif", strings = { Manifest.permission.POST_NOTIFICATIONS })
    }
)
public class ObdPlugin extends Plugin {
    static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    static final String[] PREFERRED = { "0000fff0", "0000ffe0", "000018f0", "e7810a71" };

    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;

    // BLE
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic wChar, nChar;
    private final ArrayDeque<byte[]> wQueue = new ArrayDeque<>();
    private boolean writing = false;
    // quem espera o fim de uma conexão: uma chamada do JavaScript ou a reconexão nativa
    interface ConnCb { void ok(String link); void fail(String msg, String code); }
    private ConnCb pendingConnect;
    private volatile String lastAddr = null, lastType = "ble";
    private volatile boolean linkDown = false, needInit = false;
    private Thread reThread;

    // SPP
    private BluetoothSocket socket;
    private OutputStream out;
    private Thread reader;

    private volatile boolean closing = false;

    /* ---------------- leitura ao vivo para a tela inicial da central ---------------- */
    static volatile ObdPlugin cur;
    static final class Live { boolean on, waiting, down; Double rpm, spd, temp, volt, km, kml, mix; }

    static Live live() {
        Live l = new Live();
        ObdPlugin p = cur;
        l.on = p != null && ObdService.isRunning();
        if (!l.on) return l;
        l.down = p.linkDown;
        l.waiting = p.bg && p.bgWaiting;
        JSObject c = p.bgCfg;
        if (c != null && c.has("dayKm")) { // trajeto de hoje: o que a tela somou mais o que o leitor nativo somou
            double km = c.optDouble("dayKm", 0) + (p.bg ? p.tKm : 0), lt = (c.optDouble("dayL", 0) + (p.bg ? p.tRawL : 0)) * c.optDouble("k", 1);
            l.km = km;
            if (km > 0.3 && lt > 0.02) l.kml = km / lt;
        }
        if (l.down || l.waiting) return l;
        long now = System.currentTimeMillis();
        l.rpm = p.bgFresh("0C", now, 6000); l.spd = p.bgFresh("0D", now, 6000);
        l.temp = p.bgFresh("05", now, 15000); l.volt = p.bgFresh("42", now, 15000);
        Double st = p.bgFresh("06", now, 15000), lt = p.bgFresh("07", now, 15000);
        if (st != null && lt != null) l.mix = st + lt; // correção total da mistura, em %
        return l;
    }

    @Override
    public void load() {
        cur = this;
        BluetoothManager bm = (BluetoothManager) getContext().getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        ttsInit();
    }

    /* ---------------- voz dos alertas ---------------- */
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private AudioFocusRequest focusReq;
    private int ttsSeq = 0;

    private void ttsInit() {
        try {
            tts = new TextToSpeech(getContext().getApplicationContext(), st -> {
                if (st != TextToSpeech.SUCCESS) return;
                int r = tts.setLanguage(new java.util.Locale("pt", "BR"));
                if (r < 0) tts.setLanguage(java.util.Locale.getDefault());
                tts.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { releaseFocus(); }
                    @Override public void onError(String id) { releaseFocus(); }
                });
                ttsReady = true;
            });
        } catch (Exception ignored) {}
    }

    private void releaseFocus() {
        if (tts != null && tts.isSpeaking()) return;
        AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if (Build.VERSION.SDK_INT >= 26) { if (focusReq != null) am.abandonAudioFocusRequest(focusReq); }
        else am.abandonAudioFocus(null);
    }

    /** Fala o texto por cima do que estiver tocando (a música abaixa enquanto fala). */
    boolean speak(String text) {
        if (tts == null || !ttsReady || text == null || text.isEmpty()) return false;
        AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            if (Build.VERSION.SDK_INT >= 26) {
                focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();
                am.requestAudioFocus(focusReq);
            } else am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        }
        Bundle b = new Bundle();
        b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
        return tts.speak(text, TextToSpeech.QUEUE_ADD, b, "autoscan-" + (ttsSeq++)) == TextToSpeech.SUCCESS;
    }

    @PluginMethod
    public void say(PluginCall call) {
        String text = call.getString("text", "");
        if (!ttsReady) {
            // a voz do Android pode demorar alguns segundos para ficar pronta na primeira vez
            main.postDelayed(() -> { if (speak(text)) call.resolve(); else call.reject("A voz do Android não está disponível. Confira em Configurações > Sistema > Idiomas > Saída de texto para fala."); }, 2500);
            return;
        }
        if (speak(text)) call.resolve(); else call.reject("Não consegui falar o alerta.");
    }

    /* ---------------- permissões ---------------- */
    // Centrais multimídia baratas anunciam um Android mais novo do que o real. Por isso não basta olhar a versão:
    // se a permissão nova não existe no sistema, pedir por ela é negado na hora, sem nenhum aviso na tela.
    private Boolean newBtPerm;
    private boolean usesNewBtPerm() {
        if (newBtPerm == null) {
            boolean ok = Build.VERSION.SDK_INT >= 31;
            if (ok) try { getContext().getPackageManager().getPermissionInfo("android.permission.BLUETOOTH_SCAN", 0); } catch (Exception e) { ok = false; }
            newBtPerm = ok;
        }
        return newBtPerm;
    }
    private String permAlias() { return usesNewBtPerm() ? "bt" : "loc"; }

    private boolean locationOn() {
        try {
            LocationManager lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
            return lm != null && LocationManagerCompat.isLocationEnabled(lm);
        } catch (Exception e) { return false; }
    }

    @PluginMethod
    public void openLocation(PluginCall call) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) { call.reject("Não consegui abrir as configurações de localização."); }
    }

    @PluginMethod
    public void requestPerms(PluginCall call) {
        if (getPermissionState(permAlias()) == PermissionState.GRANTED) { askNotif(call); return; }
        requestPermissionForAlias(permAlias(), call, "permsCb");
    }

    @PermissionCallback
    private void permsCb(PluginCall call) {
        if (getPermissionState(permAlias()) != PermissionState.GRANTED) {
            call.reject("Sem permissão de Bluetooth. Permita “" + (usesNewBtPerm() ? "Dispositivos próximos" : "Localização") + "” para o AutoScan nas configurações do Android.", "NO_PERMISSION");
            return;
        }
        askNotif(call);
    }

    private void askNotif(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && usesNewBtPerm() && getPermissionState("notif") != PermissionState.GRANTED) {
            requestPermissionForAlias("notif", call, "notifCb");
            return;
        }
        status(call);
    }

    @PermissionCallback
    private void notifCb(PluginCall call) { status(call); }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject r = new JSObject();
        r.put("hasBluetooth", adapter != null);
        r.put("enabled", adapter != null && adapter.isEnabled());
        r.put("permission", getPermissionState(permAlias()) == PermissionState.GRANTED);
        r.put("ble", getContext().getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE));
        r.put("needsLocation", !usesNewBtPerm());
        r.put("locationOn", locationOn());
        r.put("service", ObdService.isRunning());
        r.put("central", getContext().getResources().getBoolean(R.bool.central));
        r.put("sdk", Build.VERSION.SDK_INT);
        r.put("model", Build.MANUFACTURER + " " + Build.MODEL);
        r.put("android", Build.VERSION.RELEASE);
        call.resolve(r);
    }

    /* ---------------- tela inicial da central ---------------- */
    // Aba que a tela inicial pediu para abrir (Meu carro, Viagens). Fica guardada até a página terminar de carregar.
    private String wantedTab = "";
    @Override
    protected void handleOnNewIntent(Intent i) { // o Capacitor também chama aqui na abertura do app
        super.handleOnNewIntent(i);
        String t = i == null ? null : i.getStringExtra("tab");
        if (t == null || t.isEmpty()) return;
        i.removeExtra("tab");
        if (hasListeners("openTab")) { JSObject o = new JSObject(); o.put("tab", t); notifyListeners("openTab", o); }
        else wantedTab = t;
    }
    @PluginMethod
    public void launchTab(PluginCall call) { JSObject r = new JSObject(); r.put("tab", wantedTab); wantedTab = ""; call.resolve(r); }

    /** Guarda a imagem do carro do Painel para a tela inicial da central mostrar o mesmo carro. */
    @PluginMethod
    public void homeCar(PluginCall call) {
        try {
            String kind = call.getString("kind", ""); // carro 3D: a tela inicial monta sozinha a partir do modelo e da pintura
            if (!kind.isEmpty()) {
                getContext().getSharedPreferences("central", Context.MODE_PRIVATE).edit().putString("carKind", kind).putInt("carPaint", call.getInt("paint", 0)).apply();
                call.resolve(); return;
            }
            byte[] b = android.util.Base64.decode(call.getString("base64", ""), android.util.Base64.DEFAULT);
            File tmp = new File(getContext().getFilesDir(), "carro-inicio.tmp"), f = new File(getContext().getFilesDir(), "carro-inicio.img");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(b); }
            if (!tmp.renameTo(f)) throw new java.io.IOException("arquivo não pôde ser salvo");
            getContext().getSharedPreferences("central", Context.MODE_PRIVATE).edit()
                    .putString("carKind", "").putBoolean("carCut", call.getBoolean("cut", true)).apply();
            call.resolve();
        } catch (Exception e) { call.reject("Não consegui guardar a imagem do carro: " + e.getMessage()); }
    }

    private static SharedPreferences home(Context c) { return c.getSharedPreferences("central", Context.MODE_PRIVATE); }

    /** Alerta que subiu: fica na tela inicial da central até ser dispensado. O mesmo alerta não ocupa dois lugares. */
    static synchronized void homeAlert(Context c, String id, String lvl, String title, String text) {
        if (!c.getResources().getBoolean(R.bool.central)) return;
        try {
            JSONArray old = new JSONArray(home(c).getString("alerts", "[]")), out = new JSONArray(); int n = 1;
            for (int i = 0; i < old.length(); i++) if (id.equals(old.getJSONObject(i).optString("id"))) n += old.getJSONObject(i).optInt("n", 1);
            out.put(new JSONObject().put("id", id).put("lvl", lvl).put("title", title).put("text", text).put("t", System.currentTimeMillis()).put("n", n));
            for (int i = 0; i < old.length() && out.length() < 12; i++) if (!id.equals(old.getJSONObject(i).optString("id"))) out.put(old.getJSONObject(i));
            home(c).edit().putString("alerts", out.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** Falhas da central do carro. codes = null quando só a quantidade é conhecida. */
    static synchronized void homeFaults(Context c, int n, boolean mil, String codes) {
        if (!c.getResources().getBoolean(R.bool.central)) return;
        SharedPreferences p = home(c); SharedPreferences.Editor e = p.edit().putInt("dtcN", n).putBoolean("dtcMil", mil);
        if (codes != null) e.putString("dtcCodes", codes); else if (n != p.getInt("dtcN", -1)) e.remove("dtcCodes");
        e.apply();
    }

    /** Dados do Painel que a tela inicial mostra: nome do carro, etanol no tanque, falhas e alertas. */
    @PluginMethod
    public void homeInfo(PluginCall call) {
        Context c = getContext(); JSObject d = call.getData();
        if (d.has("name")) {
            String n = d.optString("name"); SharedPreferences p = home(c); SharedPreferences.Editor e = p.edit().putString("carName", n).putInt("eth", d.optInt("eth", 0));
            if (p.contains("carName") && !n.equals(p.getString("carName", ""))) e.remove("dtcN").remove("dtcMil").remove("dtcCodes").remove("alerts"); // outro carro
            e.apply();
        }
        if (d.has("faults")) homeFaults(c, d.optInt("faults"), d.optBoolean("mil"), d.has("codes") ? d.optString("codes") : null);
        if (d.has("alert")) homeAlert(c, d.optString("alert"), d.optString("lvl"), d.optString("title"), d.optString("text"));
        call.resolve();
    }

    @PluginMethod
    public void enableBluetooth(PluginCall call) {
        try {
            Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception ignored) {}
        call.resolve();
    }

    private boolean ready(PluginCall call) {
        if (adapter == null) { call.reject("Este celular não tem Bluetooth.", "NO_BT"); return false; }
        if (getPermissionState(permAlias()) != PermissionState.GRANTED) { call.reject("Sem permissão de Bluetooth.", "NO_PERMISSION"); return false; }
        if (!adapter.isEnabled()) { call.reject("O Bluetooth do celular está desligado.", "BT_OFF"); return false; }
        return true;
    }

    /* ---------------- lista de aparelhos ---------------- */
    @PluginMethod
    public void bonded(PluginCall call) {
        if (!ready(call)) return;
        JSArray arr = new JSArray();
        Set<BluetoothDevice> set = adapter.getBondedDevices();
        if (set != null) for (BluetoothDevice d : set) {
            JSObject o = new JSObject();
            o.put("name", d.getName() == null ? "(sem nome)" : d.getName());
            o.put("address", d.getAddress());
            o.put("type", d.getType() == BluetoothDevice.DEVICE_TYPE_LE ? "ble" : "spp");
            arr.put(o);
        }
        JSObject r = new JSObject(); r.put("devices", arr); call.resolve(r);
    }

    @PluginMethod
    public void scanStart(PluginCall call) {
        if (!ready(call)) return;
        scanStopInternal();
        final int gen = scanGen;
        final Map<String, Boolean> seen = new HashMap<>();
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { startClassic(seen, gen); call.resolve(); return; }
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult res) {
                BluetoothDevice d = res.getDevice();
                String addr = d.getAddress();
                String name = d.getName();
                if (name == null && res.getScanRecord() != null) name = res.getScanRecord().getDeviceName();
                boolean named = name != null && !name.isEmpty();
                Boolean prev = seen.get(addr);
                if (prev != null && (prev || !named)) return;
                seen.put(addr, named);
                JSObject o = new JSObject();
                o.put("name", named ? name : "(sem nome)");
                o.put("address", addr);
                o.put("rssi", res.getRssi());
                o.put("type", "ble");
                notifyListeners("bleDevice", o);
            }
            @Override public void onScanFailed(int code) {
                JSObject o = new JSObject(); o.put("code", code); notifyListeners("scanFailed", o);
                main.post(() -> startClassic(seen, gen));
            }
        };
        ScanSettings st = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try { scanner.startScan(null, st, scanCb); }
        catch (Exception e) { startClassic(seen, gen); call.resolve(); return; }
        int ms = call.getInt("ms", 10000);
        main.postDelayed(() -> startClassic(seen, gen), ms);
        call.resolve();
    }

    @PluginMethod
    public void scanStop(PluginCall call) { scanStopInternal(); call.resolve(); }

    private int scanGen = 0; // cada busca tem um número: a parte atrasada de uma busca antiga não mexe na nova
    private BroadcastReceiver discRx;

    private void stopLe() {
        try { if (scanner != null && scanCb != null) scanner.stopScan(scanCb); } catch (Exception ignored) {}
        scanCb = null;
    }

    private void scanStopInternal() {
        scanGen++;
        stopLe();
        if (discRx != null) {
            try { getContext().unregisterReceiver(discRx); } catch (Exception ignored) {}
            discRx = null;
            try { adapter.cancelDiscovery(); } catch (Exception ignored) {}
        }
    }

    /** Segunda parte da busca: Bluetooth comum. Acha scanners não pareados e serve de reserva quando a busca BLE falha. */
    private void startClassic(Map<String, Boolean> seen, int gen) {
        if (gen != scanGen || discRx != null) return;
        stopLe();
        discRx = new BroadcastReceiver() {
            @SuppressWarnings("deprecation")
            @Override public void onReceive(Context c, Intent i) {
                if (gen != scanGen) return;
                if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(i.getAction())) { classicDone(gen); return; }
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null) return;
                String name = d.getName() != null ? d.getName() : i.getStringExtra(BluetoothDevice.EXTRA_NAME);
                if (name == null || name.isEmpty() || Boolean.TRUE.equals(seen.get(d.getAddress()))) return;
                seen.put(d.getAddress(), true);
                JSObject o = new JSObject();
                o.put("name", name);
                o.put("address", d.getAddress());
                o.put("type", d.getType() == BluetoothDevice.DEVICE_TYPE_LE ? "ble" : "spp");
                notifyListeners("bleDevice", o);
            }
        };
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        boolean ok = false;
        try {
            ContextCompat.registerReceiver(getContext(), discRx, f, ContextCompat.RECEIVER_EXPORTED);
            ok = adapter.startDiscovery();
        } catch (Exception ignored) {}
        if (!ok) { classicDone(gen); return; }
        notifyListeners("scanPhase", new JSObject());
        main.postDelayed(() -> classicDone(gen), 15000); // alguns aparelhos nunca avisam que terminou
    }

    private void classicDone(int gen) {
        if (gen != scanGen) return;
        scanStopInternal();
        notifyListeners("scanDone", new JSObject());
    }

    /* ---------------- conexão ---------------- */
    @PluginMethod
    public void connect(PluginCall call) {
        if (!ready(call)) return;
        String addr = call.getString("address");
        String type = call.getString("type", "ble");
        if (addr == null) { call.reject("Endereço do aparelho não informado."); return; }
        scanStopInternal();
        closeInternal();
        closing = false;
        BluetoothDevice dev;
        try { dev = adapter.getRemoteDevice(addr); } catch (Exception e) { call.reject("Endereço inválido."); return; }
        lastAddr = addr; lastType = type; linkDown = false;
        // O tipo informado pelo Android nem sempre é o certo (aparelho pareado pode vir como "desconhecido"),
        // então, se um caminho falha, tenta o outro. O BLE ganha uma segunda chance: a primeira falha é comum.
        List<String> plan = new ArrayList<>();
        if ("spp".equals(type)) { plan.add("spp"); if (hasBle() && dev.getType() != BluetoothDevice.DEVICE_TYPE_CLASSIC) plan.add("ble"); }
        else { plan.add("ble"); plan.add("ble"); if (dev.getType() != BluetoothDevice.DEVICE_TYPE_LE) plan.add("spp"); }
        tryPlan(call, dev, plan, 0, new java.util.LinkedHashMap<>(), ++connGen);
    }

    private int connGen = 0;
    private boolean hasBle() { return getContext().getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE); }

    private void tryPlan(PluginCall call, BluetoothDevice dev, List<String> plan, int i, Map<String, String> errs, int gen) {
        final String t = plan.get(i);
        JSObject ph = new JSObject(); ph.put("type", t); ph.put("n", i + 1);
        notifyListeners("connPhase", ph);
        ConnCb cb = new ConnCb() {
            public void ok(String link) {
                lastType = t;
                JSObject o = new JSObject(); o.put("link", link); o.put("type", t); call.resolve(o);
            }
            public void fail(String m, String code) {
                errs.put(t, m);
                int k = i + 1;
                // sem resposta ou sem canal: repetir o mesmo caminho não adianta
                if (!"CONNECT".equals(code)) while (k < plan.size() && plan.get(k).equals(t)) k++;
                if (k >= plan.size() || closing || gen != connGen) {
                    StringBuilder b = new StringBuilder();
                    for (Map.Entry<String, String> e : errs.entrySet()) b.append(b.length() > 0 ? " " : "").append("spp".equals(e.getKey()) ? "[Bluetooth comum] " : "[Bluetooth LE] ").append(e.getValue());
                    call.reject(b.toString(), code);
                    return;
                }
                final int next = k;
                main.postDelayed(() -> {
                    if (closing || gen != connGen) { call.reject("Conexão cancelada.", "CANCEL"); return; }
                    closeInternal();
                    tryPlan(call, dev, plan, next, errs, gen);
                }, 800);
            }
        };
        if ("spp".equals(t)) connectSpp(dev, cb); else connectBle(dev, cb);
    }

    /** Scanner Bluetooth comum pede senha, e o Android de algumas centrais não mostra a janela: responde com as senhas de fábrica. */
    private BroadcastReceiver pinHelper(BluetoothDevice dev, int[] attempt) {
        BroadcastReceiver rx = new BroadcastReceiver() {
            @SuppressWarnings("deprecation")
            @Override public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || !d.getAddress().equals(dev.getAddress())) return;
                if (i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1) != BluetoothDevice.PAIRING_VARIANT_PIN) return;
                try { d.setPin((attempt[0] == 0 ? "1234" : "0000").getBytes(StandardCharsets.UTF_8)); } catch (Exception ignored) {}
            }
        };
        try { ContextCompat.registerReceiver(getContext(), rx, new IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST), ContextCompat.RECEIVER_EXPORTED); return rx; }
        catch (Exception e) { return null; }
    }

    /** Pareia antes de abrir o canal, tentando as senhas de fábrica 1234 e 0000. */
    private void pairFirst(BluetoothDevice dev, int[] at) {
        for (int k = 0; k < 2 && !closing && dev.getBondState() != BluetoothDevice.BOND_BONDED; k++) {
            at[0] = k;
            try { if (!dev.createBond()) return; } catch (Exception e) { return; }
            long end = System.currentTimeMillis() + 15000;
            boolean started = false;
            while (System.currentTimeMillis() < end && !closing) {
                int b = dev.getBondState();
                if (b == BluetoothDevice.BOND_BONDED) break;
                if (b == BluetoothDevice.BOND_BONDING) started = true; else if (started) break; // senha recusada
                try { Thread.sleep(200); } catch (InterruptedException ignored) {}
            }
        }
    }

    /** O aparelho anuncia o serviço serial (SPP)? Ajuda a descobrir se foi escolhido o aparelho errado. */
    private static String sppInfo(BluetoothDevice dev) {
        try {
            android.os.ParcelUuid[] u = dev.getUuids();
            if (u == null || u.length == 0) return "não informado";
            for (android.os.ParcelUuid x : u) if (SPP.equals(x.getUuid())) return "sim";
            return "não";
        } catch (Exception e) { return "não informado"; }
    }

    private void connectSpp(BluetoothDevice dev, ConnCb call) {
        new Thread(() -> {
            try { adapter.cancelDiscovery(); } catch (Exception ignored) {}
            BluetoothSocket s = null;
            Exception last = null;
            final int[] at = { 0 };
            BroadcastReceiver pin = dev.getBondState() == BluetoothDevice.BOND_BONDED ? null : pinHelper(dev, at);
            if (pin != null) pairFirst(dev, at);
            final long t0 = System.currentTimeMillis();
            StringBuilder why = new StringBuilder();
            // 4 jeitos de abrir o canal: scanners e centrais baratas costumam aceitar só um deles
            for (int attempt = 0; attempt < 4 && s == null && !closing && System.currentTimeMillis() - t0 < 40000; attempt++) {
                if (attempt > 0) try { Thread.sleep(700); } catch (InterruptedException ignored) {} // o Bluetooth precisa de uma pausa para liberar o canal
                BluetoothSocket t = null;
                try {
                    if (attempt == 0) t = dev.createRfcommSocketToServiceRecord(SPP);
                    else if (attempt == 1) t = dev.createInsecureRfcommSocketToServiceRecord(SPP);
                    else { Method m = dev.getClass().getMethod(attempt == 2 ? "createRfcommSocket" : "createInsecureRfcommSocket", int.class); t = (BluetoothSocket) m.invoke(dev, 1); }
                    t.connect();
                    s = t;
                } catch (Exception e) {
                    last = e;
                    why.append(attempt + 1).append(": ").append(e.getMessage()).append("; ");
                    try { if (t != null) t.close(); } catch (Exception ignored) {}
                }
            }
            if (pin != null) try { getContext().unregisterReceiver(pin); } catch (Exception ignored) {}
            if (s == null) {
                call.fail("O scanner não aceitou a conexão. Confira se ele está encaixado, com a ignição ligada, e se não está conectado em outro aparelho." + (last != null ? " (pareado: " + (dev.getBondState() == BluetoothDevice.BOND_BONDED ? "sim" : "não") + "; serviço serial: " + sppInfo(dev) + "; " + why + ")" : ""), "SPP");
                return;
            }
            final BluetoothSocket sock = s;
            try {
                socket = sock;
                out = sock.getOutputStream();
                final InputStream in = sock.getInputStream();
                reader = new Thread(() -> {
                    byte[] buf = new byte[1024];
                    try {
                        while (true) {
                            int n = in.read(buf);
                            if (n < 0) break;
                            if (n > 0) emitData(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                        }
                    } catch (Exception ignored) {}
                    if (socket == sock) linkLost("Bluetooth desconectado");
                });
                reader.start();
                call.ok("Bluetooth comum (" + (dev.getName() == null ? dev.getAddress() : dev.getName()) + ")");
            } catch (Exception e) {
                call.fail("Falha ao abrir o canal com o scanner: " + e.getMessage(), "CONNECT");
            }
        }).start();
    }

    private void connectBle(BluetoothDevice dev, ConnCb call) {
        pendingConnect = call;
        wQueue.clear(); writing = false; wChar = null; nChar = null;
        main.postDelayed(() -> {
            if (pendingConnect == call) {
                pendingConnect = null;
                closeInternal();
                call.fail("O scanner não respondeu em 15 segundos. Confira se ele está ligado e perto do celular, e se não está conectado em outro aparelho.", "TIMEOUT");
            }
        }, 15000);
        main.post(() -> {
            if (Build.VERSION.SDK_INT >= 23) gatt = dev.connectGatt(getContext(), false, gattCb, BluetoothDevice.TRANSPORT_LE);
            else gatt = dev.connectGatt(getContext(), false, gattCb);
        });
    }

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED) {
                main.postDelayed(() -> { try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); } catch (Exception ignored) {} g.discoverServices(); }, 300);
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                try { g.close(); } catch (Exception ignored) {}
                if (gatt == g) gatt = null;
                if (pendingConnect != null) {
                    ConnCb c = pendingConnect; pendingConnect = null;
                    c.fail("O scanner recusou a conexão (código " + status + "). Normalmente ele está conectado em outro aparelho, ou precisa ser tirado e encaixado de novo.", "CONNECT");
                } else if (gatt == null) linkLost("Bluetooth LE desconectado");
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattCharacteristic w = null, n = null;
            // primeiro os serviços conhecidos dos scanners OBD; depois qualquer um com escrita + notificação
            for (int pass = 0; pass < 2 && (w == null || n == null); pass++) {
                for (BluetoothGattService s : g.getServices()) {
                    String id = s.getUuid().toString().toLowerCase();
                    boolean pref = false;
                    for (String p : PREFERRED) if (id.startsWith(p)) pref = true;
                    if (pass == 0 && !pref) continue;
                    BluetoothGattCharacteristic ww = null, nn = null;
                    for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                        int pr = c.getProperties();
                        if (nn == null && (pr & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) nn = c;
                        if (ww == null && (pr & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) ww = c;
                    }
                    if (ww != null && nn != null) { w = ww; n = nn; break; }
                }
            }
            if (w == null || n == null) {
                failConnect("Não achei o canal de dados deste aparelho BLE. Talvez ele seja Bluetooth comum: pareie nas configurações do Android e escolha “Bluetooth comum”.");
                return;
            }
            wChar = w; nChar = n;
            g.setCharacteristicNotification(n, true);
            BluetoothGattDescriptor d = n.getDescriptor(CCCD);
            if (d != null) {
                byte[] val = (n.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                        ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, val);
                else { d.setValue(val); g.writeDescriptor(d); }
            } else connected(g);
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { connected(g); }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            emitData(new String(value, StandardCharsets.ISO_8859_1));
        }

        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) emitData(new String(c.getValue(), StandardCharsets.ISO_8859_1));
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            main.post(() -> { writing = false; pump(); });
        }
    };

    private void connected(BluetoothGatt g) {
        if (pendingConnect == null) return;
        ConnCb c = pendingConnect; pendingConnect = null;
        BluetoothDevice d = g.getDevice();
        c.ok("Bluetooth LE (" + (d.getName() == null ? d.getAddress() : d.getName()) + ")");
    }

    private void failConnect(String m) {
        if (pendingConnect != null) { ConnCb c = pendingConnect; pendingConnect = null; c.fail(m, "NO_CHANNEL"); }
        closeInternal();
    }

    /* ---------------- envio de dados ---------------- */
    @PluginMethod
    public void write(PluginCall call) {
        if (bg) { call.resolve(); return; } // o leitor nativo está usando o scanner
        try {
            if (!sendRaw(call.getString("data", ""))) { call.reject("Não conectado.", "NOT_CONNECTED"); return; }
            call.resolve();
        } catch (Exception e) { call.reject("Falha ao enviar: " + e.getMessage()); emitClosed("Bluetooth desconectado"); }
    }

    private boolean sendRaw(String data) throws Exception {
        byte[] b = data.getBytes(StandardCharsets.ISO_8859_1);
        if (socket != null && out != null) { synchronized (this) { out.write(b); out.flush(); } return true; }
        if (gatt != null && wChar != null) {
            main.post(() -> {
                for (int i = 0; i < b.length; i += 20) {
                    int len = Math.min(20, b.length - i);
                    byte[] chunk = new byte[len];
                    System.arraycopy(b, i, chunk, 0, len);
                    wQueue.add(chunk);
                }
                pump();
            });
            return true;
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private void pump() {
        if (writing || wQueue.isEmpty() || gatt == null || wChar == null) return;
        byte[] chunk = wQueue.poll();
        boolean noResp = (wChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
        int wt = noResp ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        writing = true;
        boolean ok;
        try {
            if (Build.VERSION.SDK_INT >= 33) ok = gatt.writeCharacteristic(wChar, chunk, wt) == 0;
            else { wChar.setWriteType(wt); wChar.setValue(chunk); ok = gatt.writeCharacteristic(wChar); }
        } catch (Exception e) { ok = false; }
        if (!ok) { writing = false; main.postDelayed(() -> { wQueue.addFirst(chunk); pump(); }, 20); }
        else main.postDelayed(() -> { if (writing) { writing = false; pump(); } }, 500); // segurança se o callback não vier
    }

    @PluginMethod
    public void disconnect(PluginCall call) { closing = true; linkDown = false; lastAddr = null; if (bg) stopBg(); bgCfg = null; closeInternal(); call.resolve(); }

    private void closeInternal() {
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        gatt = null; wChar = null; nChar = null; wQueue.clear(); writing = false;
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null; out = null;
    }

    private void emitData(String s) {
        if (bg) { synchronized (bgLock) { bgBuf.append(s); bgLock.notifyAll(); } return; }
        JSObject o = new JSObject(); o.put("data", s);
        notifyListeners("data", o);
    }

    /* ================= LEITURA NATIVA EM SEGUNDO PLANO =================
       Quando o app sai da tela, o Android congela o JavaScript. Aqui o próprio
       código nativo continua lendo os sensores principais, soma a viagem e
       atualiza a notificação. Quando o app volta, devolve tudo ao JavaScript. */
    private volatile boolean bg = false;
    private final Object bgLock = new Object();
    private final StringBuilder bgBuf = new StringBuilder();
    private Thread bgThread;
    private JSObject bgCfg = null;
    private final Map<String, double[]> bgVals = new java.util.concurrent.ConcurrentHashMap<>();   // id -> {valor, hora}
    private final List<double[]> bgSamples = new ArrayList<>();       // {hora, índice do id, valor}
    private final List<String> bgIds = new ArrayList<>();
    private double tKm, tRawL, tSecs, tIdle, tCut, tMaxRpm; private long tLast;
    private long bgSince; private int bgReads, bgFails; private boolean bgWaiting;
    private AlertEngine bgAl;
    private static final String[] BG_PIDS = { "0C", "0D", "05", "0B", "10", "0F", "44", "11", "04", "06", "07", "42", "2F", "49", "0E", "14", "15", "3C", "2E" };
    // gravação (botão Gravar) continua em segundo plano: uma linha por rodada
    private final List<Object[]> bgRows = new ArrayList<>();
    private List<String> bgRowIds = new ArrayList<>();

    @PluginMethod
    public void bgConfig(PluginCall call) { bgCfg = call.getData(); call.resolve(); }

    @PluginMethod
    public void bgStart(PluginCall call) {
        if (call.getData() != null && call.getData().has("pids")) bgCfg = call.getData();
        startBg();
        call.resolve();
    }

    @PluginMethod
    public void bgStop(PluginCall call) { call.resolve(stopBg()); }

    @PluginMethod
    public void bgStatus(PluginCall call) { JSObject r = new JSObject(); r.put("active", bg); call.resolve(r); }

    @Override
    protected void handleOnStop() {
        super.handleOnStop();
        // rede de segurança: se o JavaScript não passou a leitura a tempo, o nativo assume
        main.postDelayed(() -> {
            if (!bg && bgCfg != null && ObdService.isRunning() && (socket != null || gatt != null || lastAddr != null) && !getActivity().hasWindowFocus()) startBg();
        }, 3000);
    }

    @Override
    protected void handleOnStart() {
        super.handleOnStart();
        notifyListeners("appForeground", new JSObject());
    }

    private synchronized void startBg() {
        boolean down = socket == null && (gatt == null || wChar == null);
        if (bg || bgCfg == null || (down && lastAddr == null)) return;
        bgVals.clear(); bgSamples.clear(); bgIds.clear(); bgRows.clear();
        tKm = tRawL = tSecs = tIdle = tCut = tMaxRpm = 0; tLast = 0;
        bgSince = System.currentTimeMillis(); bgReads = 0; bgFails = 0; bgWaiting = false;
        bgWaiting = bgCfg.optBoolean("waiting", false);
        bgAl = new AlertEngine(bgCfg.optJSONObject("alerts"), bgCfg.optJSONObject("alState"));
        synchronized (bgLock) { bgBuf.setLength(0); }
        bg = true;
        notifyListeners("bgState", new JSObject().put("on", true));
        bgThread = new Thread(this::bgLoop, "AutoScan-bg");
        bgThread.start();
        if (down) startNativeReconnect();
    }

    private synchronized JSObject stopBg() {
        JSObject r = new JSObject();
        boolean was = bg;
        bg = false;
        synchronized (bgLock) { bgLock.notifyAll(); }
        try { if (bgThread != null) bgThread.join(2500); } catch (InterruptedException ignored) {}
        bgThread = null;
        r.put("was", was);
        r.put("link", !linkDown && (socket != null || (gatt != null && wChar != null)));
        if (!was) return r;
        try {
            JSONObject vals = new JSONObject();
            for (Map.Entry<String, double[]> e : bgVals.entrySet()) vals.put(e.getKey(), new JSONArray().put(e.getValue()[0]).put((long) e.getValue()[1]));
            r.put("vals", vals);
            JSONArray ids = new JSONArray(); for (String id : bgIds) ids.put(id);
            r.put("ids", ids);
            JSONArray sm = new JSONArray();
            for (double[] x : bgSamples) sm.put(new JSONArray().put((long) x[0]).put((int) x[1]).put(x[2]));
            r.put("samples", sm);
            JSONObject trip = new JSONObject();
            trip.put("km", tKm); trip.put("rawL", tRawL); trip.put("secs", tSecs); trip.put("idle", tIdle); trip.put("cut", tCut); trip.put("maxRpm", tMaxRpm);
            r.put("trip", trip);
            r.put("since", bgSince); r.put("reads", bgReads); r.put("waiting", bgWaiting);
            if (bgAl != null) { r.put("alerts", bgAl.fired); r.put("alState", bgAl.state()); }
            if (!bgRows.isEmpty()) {
                JSONArray ri = new JSONArray(); for (String id : bgRowIds) ri.put(id);
                JSONArray rows = new JSONArray();
                for (Object[] row : bgRows) { JSONArray a = new JSONArray(); for (Object o : row) a.put(o == null ? JSONObject.NULL : o); rows.put(a); }
                r.put("rowIds", ri); r.put("rows", rows);
            }
        } catch (Exception ignored) {}
        notifyListeners("bgState", new JSObject().put("on", false));
        return r;
    }

    private String bgCmd(String c, long timeout) {
        synchronized (bgLock) { bgBuf.setLength(0); }
        try { if (!sendRaw(c + "\r")) return null; } catch (Exception e) { return null; }
        long end = System.currentTimeMillis() + timeout;
        synchronized (bgLock) {
            while (bg) {
                int i = bgBuf.indexOf(">");
                if (i >= 0) { String raw = bgBuf.substring(0, i); bgBuf.delete(0, i + 1); return raw; }
                long left = end - System.currentTimeMillis();
                if (left <= 0) return null;
                try { bgLock.wait(left); } catch (InterruptedException e) { return null; }
            }
        }
        return null;
    }

    private static int[] bgFind(String raw, String prefix) {
        for (String line : raw.split("[\r\n]+")) {
            String h = line.replaceAll("\\s", "").toUpperCase().replaceFirst("^[0-9A-F]:", "").replace("SEARCHING...", "");
            if (!h.matches("[0-9A-F]+") || !h.startsWith(prefix)) continue;
            String rest = h.substring(prefix.length());
            int[] d = new int[rest.length() / 2];
            for (int i = 0; i < d.length; i++) d[i] = Integer.parseInt(rest.substring(2 * i, 2 * i + 2), 16);
            return d;
        }
        return null;
    }

    private static Double bgDecode(String pid, int[] d) {
        if (d == null || d.length < 1) return null;
        switch (pid) {
            case "0C": return d.length < 2 ? null : (256.0 * d[0] + d[1]) / 4;
            case "0D": case "0B": return (double) d[0];
            case "05": case "0F": return d[0] - 40.0;
            case "10": return d.length < 2 ? null : (256.0 * d[0] + d[1]) / 100;
            case "44": return d.length < 2 ? null : 2 * (256.0 * d[0] + d[1]) / 65536;
            case "11": case "04": case "2F": case "49": case "2E": return d[0] * 100.0 / 255;
            case "0E": return d[0] / 2.0 - 64;
            case "14": case "15": return d[0] / 200.0;
            case "3C": return d.length < 2 ? null : (256.0 * d[0] + d[1]) / 10 - 40;
            case "06": case "07": return (d[0] - 128) * 100.0 / 128;
            case "42": return d.length < 2 ? null : (256.0 * d[0] + d[1]) / 1000;
        }
        return null;
    }

    private void bgPut(String id, double v, long t) {
        bgVals.put(id, new double[] { v, t });
        int ix = bgIds.indexOf(id); if (ix < 0) { bgIds.add(id); ix = bgIds.size() - 1; }
        if (bgSamples.size() >= 6000) bgSamples.remove(0);
        bgSamples.add(new double[] { t, ix, v });
    }

    private Double bgFresh(String id, long now) { return bgFresh(id, now, 4000); }
    private Double bgFresh(String id, long now, long maxAge) { double[] x = bgVals.get(id); return x != null && now - (long) x[1] < maxAge ? x[0] : null; }

    private void bgTick(long now) {
        Double rpm = bgFresh("0C", now), map = bgFresh("0B", now), spd = bgFresh("0D", now), maf = bgFresh("10", now);
        Double iat = bgFresh("0F", now), lam = bgFresh("44", now);
        if (rpm == null || spd == null || (map == null && maf == null)) { tLast = 0; return; }
        double l = lam == null ? 1 : lam, it = iat == null ? 25 : iat;
        double disp = bgCfg.optDouble("disp", 1.496), ve = bgCfg.optDouble("ve", 0.75), apl = bgCfg.optDouble("apl", 9000);
        double lps;
        if (rpm < 300 || l > 1.5) lps = 0;
        else {
            double air = maf != null ? maf : map * disp * ve * (rpm / 120) / (287.05 * (it + 273.15)) * 1000;
            lps = air / (apl * (l > 0.5 ? l : 1));
        }
        if (tLast > 0) {
            double dt = (now - tLast) / 1000.0;
            if (dt > 0 && dt < 15) {
                tKm += spd * dt / 3600; tRawL += lps * dt; tSecs += dt;
                if (spd < 2 && rpm > 300) tIdle += dt;
                if (lps == 0 && rpm > 300) tCut += dt;
            }
        }
        tLast = now; tMaxRpm = Math.max(tMaxRpm, rpm);
    }

    private void bgNotify(long now) {
        Double spd = bgFresh("0D", now), tmp = bgFresh("05", now);
        StringBuilder t = new StringBuilder();
        java.text.NumberFormat nf = java.text.NumberFormat.getInstance(new java.util.Locale("pt", "BR"));
        nf.setMaximumFractionDigits(1); nf.setMinimumFractionDigits(0);
        if (spd != null) t.append(Math.round(spd)).append(" km/h");
        if (tmp != null) t.append(t.length() > 0 ? " · " : "").append(Math.round(tmp)).append(" °C");
        if (bgCfg.optBoolean("trip", false)) {
            double km = bgCfg.optDouble("tripKm", 0) + tKm, L = (bgCfg.optDouble("tripL", 0) + tRawL) * bgCfg.optDouble("k", 1);
            t.append(t.length() > 0 ? " · " : "").append("viagem ").append(nf.format(km)).append(" km");
            if (L > 0.05) t.append(" · ").append(nf.format(km / L)).append(" km/l");
        }
        if (linkDown) { ObdService.update(getContext(), "AutoScan reconectando o scanner", "O Bluetooth do scanner caiu. Tentando de novo sozinho…"); return; }
        ObdService.update(getContext(), bgWaiting ? "AutoScan aguardando o carro" : "AutoScan lendo o carro",
                bgWaiting ? "Ligue a ignição para continuar a leitura" : (t.length() > 0 ? t.toString() : "Lendo em segundo plano"));
    }

    private void bgLoop() {
        List<String> pids = new ArrayList<>();
        JSONArray want = bgCfg.optJSONArray("pids");
        for (String p : BG_PIDS) {
            boolean ok = want == null;
            if (want != null) for (int i = 0; i < want.length(); i++) if (p.equals(want.optString(i))) ok = true;
            if (ok) pids.add(p);
        }
        boolean milOk = bgCfg.optBoolean("mil", false);
        boolean rec = bgCfg.optBoolean("rec", false);
        bgRowIds = new ArrayList<>(pids);
        JSONObject alCfg = bgCfg.optJSONObject("alerts");
        boolean voice = alCfg == null || alCfg.optBoolean("voice", true);
        AlertEngine.Out alOut = (id, lvl, title, text) -> {
            if (voice) main.post(() -> speak(text));
            ObdService.alert(getContext(), id, lvl, title, text);
            homeAlert(getContext(), id, lvl, title, text);
        };
        long lastNotif = 0; int loops = 0, waitTries = 0, deadRounds = 0;
        try { Thread.sleep(300); } catch (InterruptedException ignored) {}
        synchronized (bgLock) { bgBuf.setLength(0); }
        while (bg) {
            long t0 = System.currentTimeMillis();
            if (linkDown) {
                if (t0 - lastNotif > 5000) { bgNotify(t0); lastNotif = t0; }
                sleepBg(1000); continue;
            }
            if (needInit) { needInit = false; waitTries = 0; bgReinit(); }
            if (bgWaiting) {
                // a cada 3 tentativas reinicia o adaptador (alguns travam ou reiniciam na partida do motor)
                if (++waitTries % 3 == 0) bgReinit();
                // tempo longo: no protocolo automático o adaptador pode levar ~10 s procurando o carro
                String r = bgCmd(m22() ? "22000C" : "0100", 12000);
                if (r != null && bgFind(r, m22() ? "62000C" : "4100") != null) { bgWaiting = false; bgFails = 0; waitTries = 0; deadRounds = 0; }
                else { if (t0 - lastNotif > 5000) { bgNotify(t0); lastNotif = t0; } sleepBg(4000); continue; }
            }
            int okRound = 0;
            for (String pid : pids) {
                if (!bg) break;
                String r = bgCmd(req(pid), 2000);
                long now = System.currentTimeMillis();
                if (r == null) {
                    if (++bgFails >= 5) {
                        double[] sp = bgVals.get("0D");
                        if (bgAl != null) bgAl.lost(now, sp != null && now - (long) sp[1] < 15000 ? sp[0] : null, alOut);
                        bgWaiting = true; waitTries = 0; break;
                    }
                    continue;
                }
                bgFails = 0;
                Double v = bgDecode(pid, bgFind(r, rsp(pid)));
                if (v != null) { bgPut(pid, v, now); bgReads++; okRound++; }
            }
            // rodada inteira sem nenhum sensor (NO DATA, CAN ERROR…): carro desligado
            if (!bgWaiting && !pids.isEmpty()) {
                deadRounds = okRound > 0 ? 0 : deadRounds + 1;
                if (deadRounds >= 2) {
                    long n2 = System.currentTimeMillis(); double[] sp = bgVals.get("0D");
                    if (bgAl != null) bgAl.lost(n2, sp != null && n2 - (long) sp[1] < 15000 ? sp[0] : null, alOut);
                    bgWaiting = true; deadRounds = 0; waitTries = 0;
                }
            }
            long now = System.currentTimeMillis();
            if (rec && !bgWaiting && bgRows.size() < 30000) {
                Object[] row = new Object[pids.size() + 1];
                row[0] = now;
                boolean any = false;
                for (int i = 0; i < pids.size(); i++) { Double v = bgFresh(pids.get(i), now, 8000); row[i + 1] = v == null ? null : Math.round(v * 1000) / 1000.0; any |= v != null; }
                if (any) bgRows.add(row);
            }
            bgTick(now); // soma sempre: alimenta a viagem (se aberta) e o trajeto do dia
            if (bgAl != null && !bgWaiting) {
                bgAl.tick(now, bgFresh("05", now, 10000), bgFresh("0C", now), bgFresh("0D", now), bgFresh("42", now, 15000),
                        bgFresh("06", now, 15000), bgFresh("07", now, 15000), bgFresh("2F", now, 60000), bgFresh("11", now), alOut);
                if (milOk && bgAl.on() && loops % 30 == 1) {
                    String mr = bgCmd(req("01"), 2000);
                    int[] d = mr == null ? null : bgFind(mr, rsp("01"));
                    if (d != null && d.length > 0) { bgAl.mil(now, (d[0] & 0x80) != 0, d[0] & 0x7f, alOut); homeFaults(getContext(), d[0] & 0x7f, (d[0] & 0x80) != 0, null); }
                }
            }
            loops++;
            if (now - lastNotif > 5000) { bgNotify(now); lastNotif = now; }
            long wait = 1000 - (System.currentTimeMillis() - t0); // uma rodada por segundo poupa bateria
            if (wait > 0) sleepBg(wait);
        }
    }

    // Carros que recusam o serviço 01 (Fords nacionais antigos): os mesmos sensores saem pelo serviço 22 (0105 vira 220005)
    private boolean m22() { return bgCfg != null && bgCfg.optBoolean("m22", false); }
    private String req(String pid) { return (m22() ? "2200" : "01") + pid; }
    private String rsp(String pid) { return (m22() ? "6200" : "41") + pid; }

    private void bgReinit() {
        bgCmd("ATZ", 6000);
        sleepBg(500);
        String sp = bgCfg != null ? bgCfg.optString("sp", "ATSP0") : "ATSP0";
        for (String c : new String[] { "ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", sp }) { if (!bg || linkDown) return; bgCmd(c, 2500); }
        // comandos extras do carro (endereço direto da central), definidos pela tela
        JSONArray init = bgCfg != null ? bgCfg.optJSONArray("init") : null;
        if (init != null) for (int i = 0; i < init.length(); i++) { if (!bg || linkDown) return; bgCmd(init.optString(i), 2500); }
    }

    private void sleepBg(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (bg && System.currentTimeMillis() < end) { try { Thread.sleep(Math.min(200, end - System.currentTimeMillis() + 1)); } catch (InterruptedException e) { return; } }
    }

    // O Bluetooth caiu sem o usuário pedir (comum na partida do motor: a tensão cai e o scanner reinicia).
    // Com o app fora da tela o JavaScript está congelado, então o próprio nativo reconecta.
    private void linkLost(String why) {
        if (closing) return;
        if (bg && lastAddr != null) startNativeReconnect();
        else emitClosed(why);
    }

    private synchronized void startNativeReconnect() {
        linkDown = true;
        if (reThread != null && reThread.isAlive()) return;
        reThread = new Thread(() -> {
            long t0 = System.currentTimeMillis(); int n = 0;
            while (bg && !closing && linkDown) {
                sleepBg(n == 0 ? 2000 : System.currentTimeMillis() - t0 < 120000 ? 3000 : 15000);
                if (!bg || closing) break;
                n++;
                final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                final boolean[] ok = { false };
                ConnCb cb = new ConnCb() {
                    public void ok(String link) { ok[0] = true; done.countDown(); }
                    public void fail(String m, String code) { done.countDown(); }
                };
                try {
                    closeInternal();
                    BluetoothDevice dev = adapter.getRemoteDevice(lastAddr);
                    if ("spp".equals(lastType)) connectSpp(dev, cb); else connectBle(dev, cb);
                    done.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception ignored) {}
                if (ok[0] && !closing) { linkDown = false; needInit = true; bgWaiting = true; break; }
                if (pendingConnect == cb) { pendingConnect = null; closeInternal(); }
            }
            // a tela voltou com o Bluetooth ainda fora: o JavaScript assume a reconexão
            if (linkDown && !closing && !bg) { linkDown = false; emitClosed("Bluetooth desconectado"); }
        }, "AutoScan-reconnect");
        reThread.start();
    }

    private void emitClosed(String why) {
        if (closing) return;
        JSObject o = new JSObject(); o.put("reason", why);
        notifyListeners("closed", o);
    }

    /* ---------------- serviço em segundo plano ---------------- */
    @PluginMethod
    public void serviceStart(PluginCall call) {
        try { ObdService.start(getContext(), call.getString("title"), call.getString("text")); call.resolve(); }
        catch (Exception e) { call.reject("Não consegui iniciar a leitura em segundo plano: " + e.getMessage()); }
    }

    @PluginMethod
    public void serviceUpdate(PluginCall call) { ObdService.update(getContext(), call.getString("title"), call.getString("text")); call.resolve(); }

    @PluginMethod
    public void serviceStop(PluginCall call) { ObdService.stop(getContext()); call.resolve(); }

    /* ---------------- salvar / compartilhar arquivos ---------------- */
    @PluginMethod
    public void shareFile(PluginCall call) {
        String name = call.getString("name", "autoscan.txt").replaceAll("[^\\w.\\-]+", "_");
        String text = call.getString("text", "");
        String mime = call.getString("mime", "text/plain");
        String b64 = call.getString("base64"); // arquivo binário (PDF)
        try {
            File dir = new File(getContext().getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, name);
            try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(b64 != null ? android.util.Base64.decode(b64, android.util.Base64.DEFAULT) : text.getBytes(StandardCharsets.UTF_8)); }
            Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, name);
            if (call.getBoolean("withText", false)) send.putExtra(Intent.EXTRA_TEXT, text.length() > 3000 ? text.substring(0, 3000) : text);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent ch = Intent.createChooser(send, call.getString("title", "Enviar arquivo"));
            ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(ch);
            call.resolve();
        } catch (Exception e) { call.reject("Não consegui compartilhar: " + e.getMessage()); }
    }

    @Override
    protected void handleOnDestroy() {
        if (cur == this) cur = null;
        closing = true;
        bg = false;
        scanStopInternal();
        closeInternal();
        ObdService.stop(getContext());
        try { if (tts != null) tts.shutdown(); } catch (Exception ignored) {}
        tts = null; ttsReady = false;
    }
}
