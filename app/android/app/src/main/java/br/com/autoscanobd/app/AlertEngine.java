package br.com.autoscanobd.app;

import java.text.NumberFormat;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Regras de alerta usadas enquanto o app está em segundo plano.
 * São as mesmas regras do JavaScript (seção ALERTAS DE ANOMALIA do index.html):
 * mudou uma, mude a outra.
 */
class AlertEngine {
    interface Out { void fire(String id, String lvl, String title, String text); }

    private static class St { long since, last; boolean active; }

    private final Map<String, St> st = new HashMap<>();
    private final JSONObject cfg;
    private long runSince, offAt;
    Boolean milOn;
    final JSONArray fired = new JSONArray();
    private final NumberFormat nf0, nf1;

    AlertEngine(JSONObject cfg, JSONObject state) {
        this.cfg = cfg == null ? new JSONObject() : cfg;
        Locale br = new Locale("pt", "BR");
        nf0 = NumberFormat.getInstance(br); nf0.setMaximumFractionDigits(0);
        nf1 = NumberFormat.getInstance(br); nf1.setMaximumFractionDigits(1); nf1.setMinimumFractionDigits(1);
        if (state != null) {
            JSONObject s = state.optJSONObject("st");
            if (s != null) {
                for (Iterator<String> it = s.keys(); it.hasNext(); ) {
                    String k = it.next(); JSONObject o = s.optJSONObject(k); if (o == null) continue;
                    St x = new St(); x.active = o.optBoolean("active", false); x.last = o.optLong("last", 0); st.put(k, x);
                }
            }
            runSince = state.optLong("runSince", 0);
            if (state.has("milOn") && !state.isNull("milOn")) milOn = state.optBoolean("milOn");
        }
    }

    boolean on() { return cfg.optBoolean("on", true); }
    private double c(String k, double d) { return cfg.optDouble(k, d); }
    private String f0(double v) { return nf0.format(v); }
    private String f1(double v) { return nf1.format(v); }

    JSONObject state() {
        JSONObject r = new JSONObject();
        try {
            JSONObject s = new JSONObject();
            for (Map.Entry<String, St> e : st.entrySet()) s.put(e.getKey(), new JSONObject().put("active", e.getValue().active).put("last", e.getValue().last));
            r.put("st", s); r.put("runSince", runSince); r.put("milOn", milOn == null ? JSONObject.NULL : milOn);
        } catch (Exception ignored) {}
        return r;
    }

    private void rule(long now, String id, boolean cond, int hold, int every, int gap, String lvl, String title, String text, Out out) {
        St s = st.get(id); if (s == null) { s = new St(); st.put(id, s); }
        if (!cond) { s.since = 0; s.active = false; return; }
        if (s.since == 0) s.since = now;
        if ((now - s.since) / 1000.0 < hold) return;
        boolean due = s.active ? (every > 0 && now - s.last >= every * 1000L) : now - s.last >= gap * 1000L;
        if (due) { s.active = true; s.last = now; emit(now, id, lvl, title, text, out); }
    }

    void emit(long now, String id, String lvl, String title, String text, Out out) {
        try { fired.put(new JSONObject().put("t", now).put("id", id).put("lvl", lvl).put("title", title).put("text", text)); } catch (Exception ignored) {}
        out.fire(id, lvl, title, text);
    }

    void tick(long now, Double t, Double rpm, Double spd, Double e, Double stft, Double ltft, Double fuel, Double tps, Out out) {
        if (!on()) return;
        if (rpm != null && rpm > 500) { if (runSince == 0) runSince = now; offAt = 0; }
        else if (rpm != null) { if (offAt == 0) offAt = now; else if (now - offAt > 60000) runSince = 0; }
        double run = runSince > 0 ? (now - runSince) / 1000.0 : 0;
        double r = rpm == null ? 0 : rpm;

        double tc = c("tempCrit", 110), tw = c("tempWarn", 105);
        boolean crit = tc > 0 && t != null && t >= tc;
        rule(now, "tempCrit", crit, 3, 60, 120, "bad", "Motor superaquecido",
                t == null ? "" : "Perigo! Motor superaquecido, " + f0(t) + " graus. Encoste em local seguro e desligue o motor.", out);
        rule(now, "tempWarn", tw > 0 && t != null && t >= tw && !crit, 5, 300, 120, "warn", "Motor esquentando",
                t == null ? "" : "Atenção: temperatura do motor em " + f0(t) + " graus, acima do normal.", out);

        double vl = c("voltLow", 12.8), vh = c("voltHigh", 15.2);
        rule(now, "voltLow", vl > 0 && e != null && r > 600 && run > 30 && e < vl, 20, 600, 120, "warn", "Bateria não está carregando",
                e == null ? "" : "Atenção: bateria em " + f1(e) + " volts com o motor ligado. O alternador pode não estar carregando.", out);
        rule(now, "voltHigh", vh > 0 && e != null && e > vh, 10, 600, 120, "warn", "Tensão elétrica alta",
                e == null ? "" : "Atenção: tensão elétrica em " + f1(e) + " volts, acima do normal. Verifique o regulador do alternador.", out);

        double rm = c("rpmMax", 5500);
        rule(now, "rpm", rm > 0 && rpm != null && rpm > rm, 2, 60, 120, "warn", "Rotação alta",
                "Rotação alta: " + f0(Math.round(r / 100) * 100) + " giros.", out);

        double sm = c("spdMax", 0);
        rule(now, "spd", sm > 0 && spd != null && spd > sm, 3, 120, 120, "warn", "Velocidade alta",
                "Velocidade acima de " + f0(sm) + " quilômetros por hora.", out);

        double tm = c("trimMax", 25);
        double tot = (stft == null ? 0 : stft) + (ltft == null ? 0 : ltft);
        rule(now, "trim", tm > 0 && stft != null && ltft != null && r > 600 && t != null && t > 70 && Math.abs(tot) > tm, 60, 1800, 120, "warn", "Mistura fora do normal",
                tot > 0 ? "Atenção: mistura pobre. A central está colocando " + f0(tot) + " por cento a mais de combustível. Verifique entrada falsa de ar, bicos e pressão de combustível."
                        : "Atenção: mistura rica. A central está tirando " + f0(-tot) + " por cento de combustível. Verifique bicos vazando, sonda lambda e cânister.", out);

        double im = c("idleMax", 1300);
        rule(now, "idle", im > 0 && spd != null && spd == 0 && t != null && t > 80 && rpm != null && rpm > im && (tps == null || tps < 20) && run > 120, 20, 900, 120, "warn", "Marcha lenta alta",
                "Marcha lenta alta: " + f0(Math.round(r / 10) * 10) + " giros com o carro parado. Pode ser entrada falsa de ar ou corpo de borboleta sujo.", out);

        double fl = c("fuelLow", 10);
        rule(now, "fuel", fl > 0 && fuel != null && r > 300 && fuel < fl, 30, 1800, 120, "warn", "Combustível na reserva",
                fuel == null ? "" : "Combustível na reserva: " + f0(fuel) + " por cento no tanque.", out);

        double cm = c("coldMin", 15);
        rule(now, "cold", cm > 0 && t != null && run > cm * 60 && t < 70, 30, 0, 3600, "warn", "Motor não aquece",
                t == null ? "" : "O motor está ligado há mais de " + f0(cm) + " minutos e continua frio, em " + f0(t) + " graus. Pode ser a válvula termostática.", out);
    }

    void mil(long now, boolean on, int n, Out out) {
        if (Boolean.FALSE.equals(milOn) && on && on())
            emit(now, "mil", "bad", "Luz de injeção acesa", "A luz de injeção acendeu. A central registrou " + n + (n == 1 ? " falha" : " falhas") + ". Veja a aba Falhas.", out);
        milOn = on;
    }

    void lost(long now, Double lastSpd, Out out) {
        if (on() && lastSpd != null && lastSpd > 5)
            emit(now, "lost", "warn", "Carro parou de responder", "Atenção: o scanner parou de receber dados do carro em movimento. Confira o encaixe do adaptador.", out);
    }
}
