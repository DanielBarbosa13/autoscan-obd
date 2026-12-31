#!/bin/bash
# Testa o launcher num emulador já ligado: instala, vira tela inicial, abre os painéis e o AutoScan, mede a memória.
set -eu
P=br.com.autoscanobd.app; OUT=teste; mkdir -p $OUT; FALHAS=0
# emulador lento: o Android às vezes avisa que a própria barra do sistema travou. Só esse aviso é dispensado, nunca um do AutoScan.
limpa() { adb shell dumpsys window windows | grep mCurrentFocus | grep -q 'Not Responding: com.android' && adb shell input tap 512 362 && sleep 2 || true; }
foto() { sleep "${2:-2}"; limpa; adb exec-out screencap -p > "$OUT/$1.png"; }
foco() { adb shell dumpsys window windows | grep -E 'mCurrentFocus' || true; }
checa() { local f; limpa; f=$(foco); echo "$1: $f"; if ! grep -q "$2" <<<"$f"; then echo "FALHOU: $1"; FALHAS=1; fi; }
toca() { # toca no centro do primeiro item com esse texto ou descrição
  limpa; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml $OUT/ui.xml >/dev/null
  local xy; xy=$(python3 - "$1" $OUT/ui.xml <<'PY'
import re,sys
s=open(sys.argv[2],encoding='utf8').read()
m=re.search(r'(?:text|content-desc)="'+re.escape(sys.argv[1])+r'[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',s)
if m: a,b,c,d=map(int,m.groups()); print((a+c)//2,(b+d)//2)
PY
)
  if [ -z "$xy" ]; then echo "FALHOU: não achei \"$1\" na tela"; FALHAS=1; return; fi
  adb shell input tap $xy
}

adb shell wm size 1024x600; adb shell wm density 160
adb shell settings put system accelerometer_rotation 0
adb shell settings put global hidden_api_policy 1 || true
adb shell settings put global hide_error_dialogs 1
sleep 3
# o Android limita "wm size" ao dobro da tela original: sem isto o teste rodaria em 640x600 sem ninguém notar
adb shell wm size | tail -1 | grep -q 1024x600 || { echo "FALHOU: a tela do emulador não é 1024x600"; adb shell wm size; exit 1; }

# 1. números ao vivo na tela inicial
adb install -r app/android/app/build/outputs/apk/central/debug/app-central-debug.apk
adb install -r app/android/app/build/outputs/apk/androidTest/central/debug/app-central-debug-androidTest.apk
adb shell am instrument -w -e class $P.HomeLiveTest $P.test/androidx.test.runner.AndroidJUnitRunner > $OUT/instrumentado.txt 2>&1 &
T=$!; for i in 1 2 3 4 5 6 7 8; do foto 1-ao-vivo-$i 2; done; wait $T || true
cat $OUT/instrumentado.txt; grep -q 'OK (1 test)' $OUT/instrumentado.txt || FALHAS=1
adb uninstall $P.test; adb uninstall $P

# 2. APK final
adb install -r AutoScan-Launcher.apk
adb logcat -c
adb shell cmd package set-home-activity $P/.HomeActivity
adb shell pm grant $P android.permission.ACCESS_FINE_LOCATION; adb shell settings put secure location_providers_allowed +gps
adb shell input keyevent KEYCODE_HOME; sleep 4; adb emu geo fix -46.6549 -23.5888; foto 2-inicio 8
checa "vira tela inicial" HomeActivity
adb shell am force-stop $P; echo "abertura a frio: $(adb shell am start -W $P/.HomeActivity | grep TotalTime)"; sleep 6
adb shell dumpsys meminfo $P > $OUT/memoria-inicio.txt; grep -E 'TOTAL|WebViews|Activities' $OUT/memoria-inicio.txt || true
# mapa: as imagens foram baixadas de verdade? (no GitHub há internet; no emulador local pode não haver)
adb root >/dev/null 2>&1 || true; sleep 3; N=$(adb shell ls /data/data/$P/cache/mapa 2>/dev/null | grep -c '^16_' || true); echo "imagens do mapa baixadas: $N"
if [ -n "${CI:-}" ] && [ "$N" -lt 4 ]; then echo "FALHOU: o mapa não baixou"; FALHAS=1; fi
# carro gira com o dedo
adb shell input swipe 450 250 220 250 600; foto 2b-carro-girado 4
cmp -s $OUT/2-inicio.png $OUT/2b-carro-girado.png && { echo "FALHOU: o carro não girou"; FALHAS=1; }
toca "Sem alertas"; foto 2c-alertas; toca "Nenhum alerta"; adb shell input keyevent KEYCODE_BACK; sleep 1
toca "Apps"; foto 3-apps
adb shell input keyevent KEYCODE_BACK; sleep 1
toca "Ajustes"; foto 4-ajustes
adb shell input swipe 500 500 500 100; foto 5-ajustes-fim
adb shell input keyevent KEYCODE_HOME; foto 6-volta 2
checa "Início fecha o painel" HomeActivity
toca "Seu carro em 3D"; foto 7a-abrindo 4; foto 7-autoscan 35
checa "toque abre o AutoScan" MainActivity
adb shell dumpsys meminfo $P > $OUT/memoria-autoscan.txt; grep -E 'TOTAL|WebViews' $OUT/memoria-autoscan.txt || true
adb shell input keyevent KEYCODE_HOME; sleep 2
checa "Início volta para o launcher" HomeActivity
toca "Trajeto hoje"; foto 7b-viagens 12
# a primeira leitura só liga a acessibilidade da página; a segunda já traz os textos dela
for i in 1 2; do adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; sleep 2; done
adb shell cat /sdcard/ui.xml | grep -o 'O AutoScan não conseguiu iniciar[^"]*' && { echo "FALHOU: a página do AutoScan deu erro ao abrir"; FALHAS=1; } || true
adb shell cat /sdcard/ui.xml | grep -q 'Iniciar viagem' && echo "Trajeto abre a aba certa" || { echo "FALHOU: Trajeto não abriu a aba"; FALHAS=1; }
adb shell input keyevent KEYCODE_HOME; sleep 2
toca "Ajustes"; sleep 1; toca "Trocar a tela inicial"; foto 8-trocar 3
foco
adb logcat -d > $OUT/log.txt
if grep -A12 'FATAL EXCEPTION' $OUT/log.txt | grep -q "$P"; then echo "FALHOU: o app travou"; grep -A20 'FATAL EXCEPTION' $OUT/log.txt; FALHAS=1; fi
exit $FALHAS
