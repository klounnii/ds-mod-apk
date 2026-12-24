#!/usr/bin/env bash
# Ставит APK на эмулятор, запускает и проверяет, что приложение не падает.
# Использование: test.sh <папка с apk> <папка для результатов>
set -u
APKS="$1"; OUT="$2"; mkdir -p "$OUT"
PKG=com.klounnii.discord
adb wait-for-device
echo "SDK $(adb shell getprop ro.build.version.sdk) ABI $(adb shell getprop ro.product.cpu.abilist)" | tee "$OUT/summary.txt"
adb shell settings put global hide_error_dialogs 0
fail=0
for apk in "$APKS"/*.apk; do
  n="$(basename "$apk" .apk)"
  echo "=================== $n"
  adb uninstall $PKG >/dev/null 2>&1
  adb logcat -b all -c; adb logcat -G 16M
  r="$(adb install -g "$apk" 2>&1 | tail -3)"; echo "install: $r"
  if ! echo "$r" | grep -q Success; then echo "$n INSTALL_FAILED $r" >> "$OUT/summary.txt"; fail=1; continue; fi
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 2>&1 | tail -1
  p0=""; same=1
  for t in 10 25 45 70; do
    sleep $([ $t = 10 ] && echo 10 || ([ $t = 25 ] && echo 15 || ([ $t = 45 ] && echo 20 || echo 25)))
    p="$(adb shell pidof $PKG | tr -d '\r')"
    [ -z "$p0" ] && p0="$p"
    [ -n "$p" ] && [ "$p" = "$p0" ] || same=0
    adb exec-out screencap -p > "$OUT/$n-$t.png"
    echo "t=$t pid=$p focus=$(adb shell dumpsys window | grep -m1 mCurrentFocus | tr -d '\r')"
  done
  adb logcat -b all -d > "$OUT/$n.log"
  crashes=$(grep -cE "FATAL EXCEPTION|Fatal signal|Process: $PKG|am_crash" "$OUT/$n.log")
  if [ $same = 1 ] && [ "$crashes" = 0 ]; then echo "$n OK" >> "$OUT/summary.txt"
  else echo "$n CRASH (pid стабилен: $same, строк о падении: $crashes)" >> "$OUT/summary.txt"; fail=1; fi
  grep -E -A45 "FATAL EXCEPTION|Fatal signal|am_crash|\*\*\* \*\*\*" "$OUT/$n.log" | head -150
  echo "--- LSPatch / модуль"
  grep -E "LSPatch|LSPosed|DCR|DcrLog|Kettu|Revenge|Xposed" "$OUT/$n.log" | head -60
done
echo "=================== ИТОГ"; cat "$OUT/summary.txt"
exit $fail
