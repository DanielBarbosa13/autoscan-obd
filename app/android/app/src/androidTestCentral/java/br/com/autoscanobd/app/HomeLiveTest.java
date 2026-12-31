package br.com.autoscanobd.app;

import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;

/** A tela inicial mostra os números que o leitor nativo do AutoScan está lendo (leitor preenchido à mão, sem scanner). */
@RunWith(AndroidJUnit4.class)
public class HomeLiveTest {
    private static Field field(String n) throws Exception { Field f = ObdPlugin.class.getDeclaredField(n); f.setAccessible(true); return f; }

    @SuppressWarnings("unchecked")
    private static void put(ObdPlugin p, String id, double v) throws Exception {
        ((Map<String, double[]>) field("bgVals").get(p)).put(id, new double[] { v, System.currentTimeMillis() + 20000 });
    }

    private static void live(ObdPlugin p) throws Exception {
        put(p, "0C", 2150); put(p, "0D", 62); put(p, "05", 91); put(p, "42", 14.1); put(p, "06", 2.3); put(p, "07", 1.6);
    }

    private static String texts(View v) {
        if (v instanceof TextView) return ((TextView) v).getText() + "\n";
        StringBuilder b = new StringBuilder();
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) b.append(texts(((ViewGroup) v).getChildAt(i)));
        return b.toString();
    }

    @Test
    public void mostraLeituraAoVivo() throws Exception {
        Instrumentation in = InstrumentationRegistry.getInstrumentation();
        Context c = in.getTargetContext();
        ObdPlugin[] p = new ObdPlugin[1];
        in.runOnMainSync(() -> p[0] = new ObdPlugin());
        field("bg").setBoolean(p[0], true);
        live(p[0]);
        c.getSharedPreferences("central", Context.MODE_PRIVATE).edit().clear().putString("carName", "Toyota Etios 2015").putInt("eth", 62).commit();
        ObdPlugin.homeAlert(c, "voltLow", "warn", "Bateria não está carregando", "Atenção: bateria em 12,4 volts com o motor ligado.");
        ObdPlugin.homeAlert(c, "tempWarn", "warn", "Motor esquentando", "Atenção: temperatura do motor em 106 graus, acima do normal.");
        ObdPlugin.homeAlert(c, "tempWarn", "warn", "Motor esquentando", "Atenção: temperatura do motor em 107 graus, acima do normal.");
        ObdPlugin.homeFaults(c, 1, true, "P0136"); ObdPlugin.homeFaults(c, 1, true, null); // a contagem igual não apaga o código já lido
        // 20 km que a tela já tinha somado + 3,4 km do leitor nativo, com 2 litros no total
        field("bgCfg").set(p[0], new com.getcapacitor.JSObject().put("dayKm", 20.0).put("dayL", 1.5).put("k", 1.0));
        field("tKm").setDouble(p[0], 3.4); field("tRawL").setDouble(p[0], 0.5);
        ObdPlugin.cur = p[0];
        Activity a = in.startActivitySync(new Intent(c, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        String t = texts(a.getWindow().getDecorView());
        assertTrue(t, t.contains("Conectar OBD2")); // sem o serviço ligado não mostra número velho
        in.runOnMainSync(() -> ObdService.start(a, "teste", "teste"));
        for (int i = 0; i < 20; i++) { // valores sempre frescos: em máquina lenta a tela pode demorar a abrir
            live(p[0]); Thread.sleep(1500);
            t = texts(a.getWindow().getDecorView());
            if (t.contains("Lendo o carro") && t.contains("\n2150\n") && t.contains("Mistura normal")) break;
        }
        assertTrue(t, t.contains("Lendo o carro") && t.contains("\n62\n") && t.contains("\n91\n") && t.contains("\n14,1\n") && t.contains("\n2150\n") && t.contains("\n23,4\n") && t.contains("\n11,7\n"));
        assertTrue(t, t.contains("Toyota Etios 2015") && t.contains("Mistura normal\n+4% · etanol 62%") && t.contains("Motor esquentando\nagora · mais 1") && t.contains("1 falha\nP0136"));
        int seg = Integer.parseInt(InstrumentationRegistry.getArguments().getString("segura", "8"));
        for (int i = 0; i < seg; i++) { live(p[0]); Thread.sleep(1000); } // tempo para a captura de tela feita de fora
        field("linkDown").setBoolean(p[0], true);
        Thread.sleep(1500);
        t = texts(a.getWindow().getDecorView());
        assertTrue(t, t.contains("Reconectando") && !t.contains("\n91\n"));
        ObdService.stop(a); ObdPlugin.cur = null;
    }
}
