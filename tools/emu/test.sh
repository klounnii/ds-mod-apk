#!/usr/bin/env bash
# Ставит APK на Android (arm64), запускает и проверяет, что приложение не падает.
# 1-control — тот же Discord без LSPatch: если падает и он, дело не в моде.
# Использование: ROUNDS=3 test.sh <папка с apk> <папка для результатов>
set -u
: "${ANDROID_SERIAL:=localhost:5555}"; export ANDROID_SERIAL
APKS="$1"; OUT="$2"; mkdir -p "$OUT"
echo "SDK $(adb shell getprop ro.build.version.sdk) ABI $(adb shell getprop ro.product.cpu.abilist)" | tee "$OUT/summary.txt"
fail=0
for round in $(seq "${ROUNDS:-1}"); do for apk in "$APKS"/*.apk; do
  n="$(basename "$apk" .apk)-$round"
  echo "=================== $n"
  for p in com.discord com.klounnii.discord; do adb uninstall $p >/dev/null 2>&1; done
  adb logcat -G 16M; adb logcat -b all -c
  r="$(adb install -g "$apk" 2>&1 | tail -3)"; echo "install: $r"
  if ! echo "$r" | grep -q Success; then echo "$n INSTALL_FAILED $r" >> "$OUT/summary.txt"; fail=1; continue; fi
  PKG="$(adb shell pm list packages | tr -d '\r' | sed -n 's/^package:\(com\.\(klounnii\.\)\?discord\)$/\1/p' | head -1)"
  dpi0=0; [ -n "${DPI_LOG:-}" ] && dpi0=$(cat "$DPI_LOG" 2>/dev/null | wc -l)
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/com.discord.main.MainDefault" 2>&1
  p0=""; same=1; t=0
  for d in ${DELAYS:-10 15 15}; do
    sleep $d; t=$((t + d))
    p="$(adb shell pidof "$PKG" | tr -d '\r')"
    [ -z "$p0" ] && p0="$p"
    [ -n "$p" ] && [ "$p" = "$p0" ] || same=0
    adb exec-out screencap -p > "$OUT/$n-$t.png"
    echo "t=$t pkg=$PKG pid=$p focus=$(adb shell dumpsys window | grep -m1 mCurrentFocus | tr -d '\r')"
  done
  adb logcat -b all -d > "$OUT/$n.log"
  crashes=$(grep -E "am_crash|am_anr" "$OUT/$n.log" | grep -cF ",$PKG,")
  if ! grep -qE "am_proc_start.*$PKG|Start proc.*$PKG" "$OUT/$n.log"; then echo "$n НЕ ЗАПУСКАЛСЯ (проблема теста)" >> "$OUT/summary.txt"; fail=1
  elif [ $same = 1 ] && [ "$crashes" = 0 ]; then echo "$n OK" >> "$OUT/summary.txt"
  else echo "$n CRASH (pid стабилен: $same, строк о падении: $crashes)" >> "$OUT/summary.txt"; fail=1; fi
  if [ -n "${DPI_LOG:-}" ]; then
    tail -n +$((dpi0 + 1)) "$DPI_LOG" > "$OUT/$n.dpi"
    echo "--- блокировка"; sort "$OUT/$n.dpi" | uniq -c
    pass=$(grep -c '^PASS' "$OUT/$n.dpi"); block=$(grep -c '^BLOCK' "$OUT/$n.dpi")
    echo "$n   к Discord прошло: $pass, заблокировано: $block" >> "$OUT/summary.txt"
    # обычный Discord обязан быть заблокирован, мод - обязан пройти
    case "$n" in 1-control*) [ "$pass" = 0 ] && [ "$block" -gt 0 ] || fail=1 ;; *) [ "$pass" -gt 0 ] || fail=1 ;; esac
  fi
  echo "--- падения"
  grep -E "AndroidRuntime|am_crash|am_anr|am_proc_died|am_kill|Fatal signal| F DEBUG" "$OUT/$n.log" | head -130
  echo "--- abort"
  grep -E "runtime\.cc|Abort message|abort_message|JNI DETECTED|Check failed|lowmemorykiller| F libc| F com\.discord" "$OUT/$n.log" | awk '!seen[substr($0,32)]++' | cut -c1-300 | head -160
  echo "--- исключения"
  grep -E "Exception|Error:|Caused by" "$OUT/$n.log" | grep -E " $p0 |ReactNative|discord" | cut -c1-260 | awk '!s[substr($0,32)]++' | head -40
  echo "--- LSPatch / модули / ReactNative"
  grep -E "LSPatch|LSPosed|LSPlant|DCR|Kettu|Revenge|Xposed|ReactNativeJS|SoLoader|Resources\\\$NotFound" "$OUT/$n.log" | cut -c1-260 | head -90
  # картинка в лог (артефакты доступны не отовсюду)
  convert "$OUT/$n-$t.png" -resize 400x -quality 70 "$OUT/$n.jpg" 2>/dev/null \
    && { echo "IMG-BEGIN $n"; base64 -w 4000 "$OUT/$n.jpg"; echo "IMG-END"; }
done; done
echo "=================== ИТОГ"; cat "$OUT/summary.txt"
exit $fail
# режимы сети задаёт emu-test.yml (open / drop / dpi)
