"""Мужской или женский голос слышит посторонняя нейросеть: > 0 — женский, < 0 — мужской (разность логитов, среднее по кускам 5 с)."""
import sys
import numpy as np, torch
from transformers import AutoModelForAudioClassification, AutoFeatureExtractor
from score import load

name = 'alefiury/wav2vec2-large-xlsr-53-gender-recognition-librispeech'
fe, m = AutoFeatureExtractor.from_pretrained(name), AutoModelForAudioClassification.from_pretrained(name).eval()
fem = next(i for i, l in m.config.id2label.items() if l.lower().startswith('f'))
torch.set_num_threads(4)
for fn in sys.argv[1:]:
    x, sr = load(fn)
    if sr != 16000:
        x = np.interp(np.arange(0, len(x), sr / 16000), np.arange(len(x)), np.convolve(x, np.sinc(np.arange(-24, 25) / 3) * np.hanning(49) / 3, 'same')).astype(np.float32)
    n = 5 * 16000
    parts = [x[i:i + n] for i in range(0, min(len(x), 5 * n) - n + 1, n)] or [x]
    with torch.no_grad():
        l = m(**fe(parts, sampling_rate=16000, return_tensors='pt')).logits.numpy()
    d = l[:, int(fem)] - l[:, 1 - int(fem)]
    print(f'{fn.split("/")[-1]:32s} female {d.mean():+.2f}  ({(d > 0).sum()}/{len(d)})', flush=True)
