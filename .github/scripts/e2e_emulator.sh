#!/usr/bin/env bash
# Corre dentro del emulador ya iniciado: instala el APK, ejecuta la prueba de punta a punta y baja capturas.
set -x
APP=com.homeintelligence.app
adb wait-for-device
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
# el emulador recién arrancado tarda en estabilizarse; se cierran avisos del sistema
sleep 60
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS || true
adb shell settings put global hide_error_dialogs 1 || true
adb install -r -g android/app/build/outputs/apk/debug/app-universal-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r -e serverUrl 10.0.2.2:8765 -e photos 8 \
  -e class $APP.EndToEndTest $APP.test/androidx.test.runner.AndroidJUnitRunner | tee e2e-instrument.txt
# La cámara virtual del emulador a veces no entrega cuadros en el primer intento: se reintenta una vez (queda en el registro).
if ! grep -q "OK (1 test)" e2e-instrument.txt; then
  echo "reintento de la prueba de fotos (cámara virtual del emulador)"
  cp e2e-instrument.txt e2e-instrument-intento1.txt
  adb shell am force-stop $APP; sleep 20
  adb shell am instrument -w -r -e serverUrl 10.0.2.2:8765 -e photos 8 \
    -e class $APP.EndToEndTest $APP.test/androidx.test.runner.AndroidJUnitRunner | tee e2e-instrument.txt
fi
# 0.3: escaneo en vivo, EXPLORE y reapertura, sin red (sin PC ni internet)
adb shell svc wifi disable || true
adb shell svc data disable || true
adb shell am instrument -w -r -e class $APP.LiveScanTest $APP.test/androidx.test.runner.AndroidJUnitRunner | tee live-instrument.txt
adb shell svc wifi enable || true
mkdir -p screens
adb pull /sdcard/Android/data/$APP/files/screens/. screens/ || true
adb shell ls -R /sdcard/Download || true
adb logcat -d -t 6000 > logcat.txt || true
grep -q "OK (1 test)" e2e-instrument.txt && grep -q "OK (1 test)" live-instrument.txt
