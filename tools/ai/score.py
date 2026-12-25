"""Насколько понятно и насколько высоко звучит речь: доля ошибок распознавания, высота, средняя частота спектра."""
import re, sys, wave
import numpy as np

def load(fn):
    w = wave.open(fn); x = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(np.float32) / 32768
    return x, w.getframerate()

def pitch(x, sr):
    out = []
    n = int(sr * .04)
    for i in range(0, len(x) - 2 * n, n // 2):
        f = x[i:i + 2 * n]
        if np.sqrt((f ** 2).mean()) < .02: continue
        f = f - f.mean(); a = f[:n]
        r = np.array([np.dot(a, f[l:l + n]) / (np.linalg.norm(a) * np.linalg.norm(f[l:l + n]) + 1e-9) for l in range(sr // 420, min(n, sr // 60))])
        ok = np.flatnonzero(r > .92 * r.max())
        if r.max() > .6: out.append(sr / (ok[0] + sr // 420))
    return np.array(out) if out else np.array([0.])

def centroid(x, sr):
    n = 512; s = 0
    for i in range(0, len(x) - n, n): s = s + np.abs(np.fft.rfft(x[i:i + n] * np.hanning(n))) ** 2
    f = np.fft.rfftfreq(n, 1 / sr); return float((f * s).sum() / s.sum())

def cer(a, b):
    a, b = (re.sub(r'[^а-я0-9]', '', t.lower().replace('ё', 'е')) for t in (a, b))
    d = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        p, d[0] = d[0], i
        for j, cb in enumerate(b, 1): p, d[j] = d[j], min(d[j] + 1, d[j - 1] + 1, p + (ca != cb))
    return d[-1] / max(1, len(a))

if __name__ == '__main__':
    text = open(sys.argv[1], encoding='utf-8').read()
    try:
        from faster_whisper import WhisperModel
        asr = WhisperModel('small', device='cpu', compute_type='int8', cpu_threads=4)
    except Exception as e:
        print('asr:', e); asr = None
    for fn in sys.argv[2:]:
        x, sr = load(fn); p = pitch(x, sr); c = ''
        if asr:
            y = x if sr == 16000 else np.interp(np.arange(0, len(x), sr / 16000), np.arange(len(x)), np.convolve(x, np.sinc(np.arange(-24, 25) / 3) * np.hanning(49) / 3, 'same')).astype(np.float32)
            got = ' '.join(s.text for s in asr.transcribe(y, language='ru', beam_size=3)[0]); c = f'errors {cer(text, got) * 100:.1f}%'
        print(f'{fn.split("/")[-1]:28s} pitch {np.median(p):5.0f} Hz ({np.percentile(p, 10):.0f}-{np.percentile(p, 90):.0f})  centroid {centroid(x, sr):5.0f} Hz  {c}', flush=True)
