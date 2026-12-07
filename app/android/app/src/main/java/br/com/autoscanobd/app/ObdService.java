package br.com.autoscanobd.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

/** Serviço em primeiro plano: mantém o app vivo (e a conexão com o scanner) enquanto outro app está na tela. */
public class ObdService extends Service {
    static final String CH = "autoscan_leitura";
    static final int ID = 1001;
    private static volatile boolean running = false;
    private static String title = "AutoScan lendo o carro";
    private static String text = "Conectado ao scanner";
    private PowerManager.WakeLock wake;

    public static boolean isRunning() { return running; }

    public static void start(Context c, String t, String x) {
        if (t != null) title = t;
        if (x != null) text = x;
        Intent i = new Intent(c, ObdService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void update(Context c, String t, String x) {
        if (t != null) title = t;
        if (x != null) text = x;
        if (!running) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        nm.notify(ID, build(c));
    }

    public static void stop(Context c) { c.stopService(new Intent(c, ObdService.class)); }

    static Notification build(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CH) == null) {
                NotificationChannel ch = new NotificationChannel(CH, "Leitura do carro", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Aparece enquanto o AutoScan está conectado ao scanner");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
        Intent open = new Intent(c, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent pi = PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int icon = c.getResources().getIdentifier("ic_stat_autoscan", "drawable", c.getPackageName());
        if (icon == 0) icon = c.getApplicationInfo().icon;
        return new NotificationCompat.Builder(c, CH)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(icon)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = build(this);
        int type = Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0;
        try {
            ServiceCompat.startForeground(this, ID, n, type);
        } catch (Exception e) {
            // sem permissão de Bluetooth concedida ainda: tenta sem tipo (Android antigo) ou desiste
            try { startForeground(ID, n); } catch (Exception ignored) { stopSelf(); return START_NOT_STICKY; }
        }
        running = true;
        if (wake == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoScan:leitura");
            wake.setReferenceCounted(false);
            wake.acquire(12 * 60 * 60 * 1000L); // no máximo 12 h
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception ignored) {}
        wake = null;
        super.onDestroy();
    }

    @Override
    public void onTimeout(int startId, int fgsType) { stopSelf(); }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
