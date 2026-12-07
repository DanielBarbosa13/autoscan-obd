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
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.FileProvider;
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
import java.util.HashMap;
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
    private PluginCall pendingConnect;

    // SPP
    private BluetoothSocket socket;
    private OutputStream out;
    private Thread reader;

    private volatile boolean closing = false;

    @Override
    public void load() {
        BluetoothManager bm = (BluetoothManager) getContext().getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
    }

    /* ---------------- permissões ---------------- */
    private String permAlias() { return Build.VERSION.SDK_INT >= 31 ? "bt" : "loc"; }

    @PluginMethod
    public void requestPerms(PluginCall call) {
        if (getPermissionState(permAlias()) == PermissionState.GRANTED) { askNotif(call); return; }
        requestPermissionForAlias(permAlias(), call, "permsCb");
    }

    @PermissionCallback
    private void permsCb(PluginCall call) {
        if (getPermissionState(permAlias()) != PermissionState.GRANTED) {
            call.reject("Sem permissão de Bluetooth. Permita “Dispositivos próximos” para o AutoScan nas configurações do Android.", "NO_PERMISSION");
            return;
        }
        askNotif(call);
    }

    private void askNotif(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notif") != PermissionState.GRANTED) {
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
        r.put("service", ObdService.isRunning());
        r.put("sdk", Build.VERSION.SDK_INT);
        r.put("model", Build.MANUFACTURER + " " + Build.MODEL);
        r.put("android", Build.VERSION.RELEASE);
        call.resolve(r);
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
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { call.reject("Não consegui iniciar a busca BLE.", "SCAN"); return; }
        final Map<String, Boolean> seen = new HashMap<>();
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
            }
        };
        ScanSettings st = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanner.startScan(null, st, scanCb);
        int ms = call.getInt("ms", 10000);
        main.postDelayed(this::scanStopInternal, ms);
        call.resolve();
    }

    @PluginMethod
    public void scanStop(PluginCall call) { scanStopInternal(); call.resolve(); }

    private void scanStopInternal() {
        try { if (scanner != null && scanCb != null) scanner.stopScan(scanCb); } catch (Exception ignored) {}
        scanCb = null;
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
        if ("spp".equals(type)) connectSpp(dev, call); else connectBle(dev, call);
    }

    private void connectSpp(BluetoothDevice dev, PluginCall call) {
        new Thread(() -> {
            try { adapter.cancelDiscovery(); } catch (Exception ignored) {}
            BluetoothSocket s = null;
            Exception last = null;
            for (int attempt = 0; attempt < 3 && s == null; attempt++) {
                BluetoothSocket t = null;
                try {
                    if (attempt == 0) t = dev.createRfcommSocketToServiceRecord(SPP);
                    else if (attempt == 1) t = dev.createInsecureRfcommSocketToServiceRecord(SPP);
                    else { Method m = dev.getClass().getMethod("createRfcommSocket", int.class); t = (BluetoothSocket) m.invoke(dev, 1); }
                    t.connect();
                    s = t;
                } catch (Exception e) {
                    last = e;
                    try { if (t != null) t.close(); } catch (Exception ignored) {}
                }
            }
            if (s == null) {
                call.reject("O scanner não aceitou a conexão. Confira se ele está encaixado, com a ignição ligada, e se não está conectado em outro aparelho." + (last != null ? " (" + last.getMessage() + ")" : ""), "CONNECT");
                return;
            }
            try {
                socket = s;
                out = s.getOutputStream();
                final InputStream in = s.getInputStream();
                reader = new Thread(() -> {
                    byte[] buf = new byte[1024];
                    try {
                        while (true) {
                            int n = in.read(buf);
                            if (n < 0) break;
                            if (n > 0) emitData(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                        }
                    } catch (Exception ignored) {}
                    emitClosed("Bluetooth desconectado");
                });
                reader.start();
                JSObject r = new JSObject();
                r.put("link", "Bluetooth comum (" + (dev.getName() == null ? dev.getAddress() : dev.getName()) + ")");
                call.resolve(r);
            } catch (Exception e) {
                call.reject("Falha ao abrir o canal com o scanner: " + e.getMessage(), "CONNECT");
            }
        }).start();
    }

    private void connectBle(BluetoothDevice dev, PluginCall call) {
        pendingConnect = call;
        wQueue.clear(); writing = false; wChar = null; nChar = null;
        main.postDelayed(() -> {
            if (pendingConnect == call) {
                pendingConnect = null;
                closeInternal();
                call.reject("O scanner não respondeu em 15 segundos. Confira se ele está ligado e perto do celular, e se não está conectado em outro aparelho.", "TIMEOUT");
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
                    PluginCall c = pendingConnect; pendingConnect = null;
                    c.reject("O scanner recusou a conexão (código " + status + "). Normalmente ele está conectado em outro aparelho, ou precisa ser tirado e encaixado de novo.", "CONNECT");
                } else emitClosed("Bluetooth LE desconectado");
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
        PluginCall c = pendingConnect; pendingConnect = null;
        BluetoothDevice d = g.getDevice();
        JSObject r = new JSObject();
        r.put("link", "Bluetooth LE (" + (d.getName() == null ? d.getAddress() : d.getName()) + ")");
        c.resolve(r);
    }

    private void failConnect(String m) {
        if (pendingConnect != null) { PluginCall c = pendingConnect; pendingConnect = null; c.reject(m, "NO_CHANNEL"); }
        closeInternal();
    }

    /* ---------------- envio de dados ---------------- */
    @PluginMethod
    public void write(PluginCall call) {
        String data = call.getString("data", "");
        byte[] b = data.getBytes(StandardCharsets.ISO_8859_1);
        if (socket != null && out != null) {
            try { out.write(b); out.flush(); call.resolve(); }
            catch (Exception e) { call.reject("Falha ao enviar: " + e.getMessage()); emitClosed("Bluetooth desconectado"); }
            return;
        }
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
            call.resolve();
            return;
        }
        call.reject("Não conectado.", "NOT_CONNECTED");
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
    public void disconnect(PluginCall call) { closing = true; closeInternal(); call.resolve(); }

    private void closeInternal() {
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        gatt = null; wChar = null; nChar = null; wQueue.clear(); writing = false;
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null; out = null;
    }

    private void emitData(String s) {
        JSObject o = new JSObject(); o.put("data", s);
        notifyListeners("data", o);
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
        try {
            File dir = new File(getContext().getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, name);
            try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(text.getBytes(StandardCharsets.UTF_8)); }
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
        closing = true;
        scanStopInternal();
        closeInternal();
        ObdService.stop(getContext());
    }
}
