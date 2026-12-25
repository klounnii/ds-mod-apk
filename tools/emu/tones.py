#!/usr/bin/env python3
"""Сверяет запись движка Discord с тем, что подавал DcrSelfTest: голос 400 Гц, «Великан», саундпад 2000 Гц."""
import array, math, subprocess, sys

RATE = 16000
raw = subprocess.run(["ffmpeg", "-v", "error", "-i", sys.argv[1], "-f", "s16le", "-ac", "1", "-ar", str(RATE), "-"],
                     stdout=subprocess.PIPE).stdout
x = array.array("h", raw[:len(raw) // 2 * 2])
print(f"запись движка: {len(x) / RATE:.1f} c")


def level(t0, t1, hz):
    """Амплитуда тона hz на отрезке (Гёрцель), в единицах 16-битного сэмпла."""
    s = x[int(t0 * RATE):int(t1 * RATE)]
    if len(s) < RATE:
        return 0.0
    c, a, b = 2 * math.cos(2 * math.pi * hz / RATE), 0.0, 0.0
    for v in s:
        a, b = v + c * a - b, a
    return 2 * math.sqrt(max(0, a * a + b * b - c * a * b)) / len(s)


def peak(t0, t1):
    return max(range(100, 3001, 4), key=lambda hz: level(t0, t0 + 1.0, hz))


bad = 0
def check(ok, text):
    global bad
    bad += not ok
    print(("OK   " if ok else "FAIL ") + text)


voice, giant = peak(1.5, 2.5), peak(5.5, 6.5)
check(abs(voice - 400) < 20, f"голос без эффекта: {voice} Гц (подавали 400)")
check(150 < giant < 330, f"войсмод «Великан» доходит до движка: {giant} Гц (ниже исходных 400)")
before, pad = level(1.5, 2.5, 2000), level(9.5, 10.5, 2000)
check(pad > 1000 and pad > before * 10, f"саундпад доходит до движка: тон 2000 Гц {before:.0f} -> {pad:.0f}")
sys.exit(1 if bad else 0)
