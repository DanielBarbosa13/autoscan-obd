package br.com.autoscanobd.app;

import android.os.Build;
import android.os.Bundle;
import android.webkit.WebView;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.SystemBarStyle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(ObdPlugin.class);
        super.onCreate(savedInstanceState);
        SystemBarStyle bar = SystemBarStyle.dark(0xFF0A0A0A); // ícones claros sobre barra escura, igual ao app
        EdgeToEdge.enable(this, bar, bar);
        keepWebViewAwake();
        // Voltar não fecha o app enquanto ele lê o carro: só manda para o fundo.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (ObdService.isRunning()) { moveTaskToBack(true); return; }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
                setEnabled(true);
            }
        });
    }

    // Mantém o JavaScript do app rodando quando outro app (ex.: Uber) está na frente.
    private void keepWebViewAwake() {
        try {
            WebView wv = getBridge().getWebView();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onPause() {
        super.onPause();
        // O Capacitor não pausa os timers, mas garantimos que continuem ativos enquanto a leitura roda.
        try { if (ObdService.isRunning()) getBridge().getWebView().resumeTimers(); } catch (Exception ignored) {}
    }

    @Override
    public void onStop() {
        super.onStop();
        try {
            if (ObdService.isRunning()) {
                WebView wv = getBridge().getWebView();
                wv.onResume();
                wv.resumeTimers();
            }
        } catch (Exception ignored) {}
    }
}
