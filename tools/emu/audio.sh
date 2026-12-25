#!/usr/bin/env bash
# Проверка звука, отката, обрезки фото и выбора клиента на настоящем движке Discord (без аккаунта).
# Телефон «с быстрым звуком» изображает файл low_latency.xml. Подробности: DcrSelfTest, DcrEngine.
# nojava=1 — контроль: как вёл себя мод до исправления.
# Использование: audio.sh <apk> <папка для результатов>
set -u
: "${ANDROID_SERIAL:=localhost:5555}"; export ANDROID_SERIAL
APK="$1"; OUT="$2"; mkdir -p "$OUT"; P=com.discord; fail=0
adb root >/dev/null 2>&1; sleep 1; adb connect "$ANDROID_SERIAL" >/dev/null 2>&1
adb logcat -G 16M
adb install -r -g "$APK" 2>&1 | tail -1
adb shell setprop debug.dcr.selftest 1
for mode in control fixed; do
  echo "=================== $mode"
  adb shell am force-stop $P; adb logcat -b all -c
  if [ $mode = control ]; then adb shell setprop debug.dcr.nojava 1; else
    adb shell setprop debug.dcr.nojava 0
    # аккаунт, который сервер переключил на новый клиент
    adb shell "cat > /data/data/$P/shared_prefs/discord_fat_client.xml" <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="launch_client">phoenix</string><string name="rollout_client">phoenix</string><string name="rollout_owner_id">1</string></map>
X
    adb shell "chown \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs/discord_fat_client.xml; chmod 660 /data/data/$P/shared_prefs/discord_fat_client.xml; ls -laZ /data/data/$P/shared_prefs | head -30"
  fi
  adb shell am start -W -n $P/com.discord.main.MainDefault | tail -4
  shot=0
  for i in $(seq 140); do
    sleep 2
    l="$(adb logcat -d -s DCRTEST:I)"
    [ $i = 5 ] && echo "экран: $(adb shell dumpsys window | grep -m1 mCurrentFocus | tr -d '\r')"
    if [ $shot = 0 ] && grep -q "crop screen=" <<<"$l"; then shot=1; sleep 2; adb exec-out screencap -p > "$OUT/$mode-crop.png"; fi
    grep -q " DONE" <<<"$l" && break
  done
  adb logcat -b all -d > "$OUT/$mode.log"
  adb exec-out cat /data/data/$P/files/0recording.ogg > "$OUT/$mode.ogg"
  R="$(adb shell "find /sdcard/ /data/media/0 /data/data/$P/files /data/data/$P/cache -name 'Replay_*.mp4' 2>/dev/null" | tr -d '\r' | sort | tail -1)"
  [ $mode = fixed ] && [ -n "$R" ] && { echo "файл отката: $R"; adb exec-out cat "$R" > "$OUT/replay.mp4"; }
  grep "DCRTEST" "$OUT/$mode.log" | cut -c1-400
  echo "--- мод"; grep -E " DCR +:" "$OUT/$mode.log" | cut -c1-240 | head -40
  echo "--- звук"; grep -iE "OpenSLES|WebRtcAudio|AudioRecord|AudioFlinger.*(record|error)|audio_layer|PhoenixLaunch" "$OUT/$mode.log" | cut -c1-220 | head -30
  echo "--- падения"; grep -E "am_crash|am_anr|Fatal signal|AndroidRuntime" "$OUT/$mode.log" | cut -c1-260 | head -40
  convert "$OUT/$mode-crop.png" -resize 360x -quality 70 "$OUT/$mode.jpg" 2>/dev/null \
    && { echo "IMG-BEGIN $mode"; base64 -w 4000 "$OUT/$mode.jpg"; echo "IMG-END"; }
done
echo "=================== ИТОГ"
need() { if grep DCRTEST "$OUT/fixed.log" | grep -qE "$1"; then echo "OK   $2"; else echo "FAIL $2"; fail=1; fi; }
need "layer=.*androidJavaAudio" "движок открывает звук через Java"
need "mic OK" "микрофон проходит через мод"
need "call=true" "звонок распознан"
need "replay OK" "откат сохранён"
need "crop OK" "обрезка фото работает"
if grep -E "wm_on_(create|resume)|am_on_" "$OUT/fixed.log" | grep -q "com.discord.nativeapp.MainActivity"; then echo "FAIL запустился новый клиент"; fail=1; else echo "OK   остался обычный клиент"; fi
if grep -E "am_crash|am_anr" "$OUT/fixed.log" | grep -q "$P"; then echo "FAIL падение Discord"; fail=1; else echo "OK   без падений"; fi
python3 "$(dirname "$0")/tones.py" "$OUT/fixed.ogg" || fail=1
python3 "$(dirname "$0")/clicks.py" "$OUT/replay.mp4" || fail=1
need "processing sound: .*mode=2 objects=[1-9]" "шумоподавление Discord на паузе, пока играет звук"
need "processing after: .*mode=0" "и возвращается после"
need "picture OK .*Minecraft" "иконка игры находится сама"
need "ai OK" "ИИ голос скачался, загрузился и озвучивает"
need "rest ready=true status=40[0-9]" "запрос картинки доходит до Discord (без входа — отказ)"
echo "контроль: $(grep DCRTEST "$OUT/control.log" | grep -oE "layer=.*|mic (OK|FAIL)|replay (OK|FAIL).*" | tr '\n' ';')"
exit $fail
