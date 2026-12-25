#!/usr/bin/env python3
"""Ищет треск в сохранённом откате: в тесте звучат только ровные тоны, поэтому всё выше 5 кГц — щелчки."""
import array, math, subprocess, sys

RATE = 48000
def pcm(*flt):
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", sys.argv[1], "-vn", *flt, "-f", "s16le", "-ac", "1", "-ar", str(RATE), "-"],
                         stdout=subprocess.PIPE).stdout
    return array.array("h", raw[:len(raw) // 2 * 2])

def rms(x, w=RATE // 100):
    return [math.sqrt(sum(v * v for v in x[i:i + w]) / w) for i in range(0, len(x) - w, w)]

full, high = rms(pcm()), rms(pcm("-af", "highpass=f=5000,highpass=f=5000,highpass=f=5000"))
if len(full) < 300:
    print(f"FAIL откат: звука всего {len(full) / 100:.1f} c"); sys.exit(1)
loud = [i for i, v in enumerate(full) if v > 500]
clicks = [i for i in loud if high[i] > 40]
holes = [i for i in range(loud[0], loud[-1]) if full[i] < 50] if loud else []
per_sec = len(clicks) / max(1, len(loud) / 100)
print(f"откат: {len(full) / 100:.1f} c, со звуком {len(loud) / 100:.1f} c, щелчков {len(clicks)} ({per_sec:.2f} в секунду), "
      f"дыр {len(holes) * 10} мс, моменты: {[i / 100 for i in clicks[:20]]}")
print("слышимость верхов, максимум:", round(max(high)), "среднее:", round(sum(high) / len(high), 1))
ok = loud and per_sec < 0.6
print(("OK   " if ok else "FAIL ") + "откат без треска")
sys.exit(0 if ok else 1)
