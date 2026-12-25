package com.dcr.hook;

import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;

import com.dcr.core.DcrPcm;
import com.dcr.core.DcrRingBuffer;
import com.dcr.core.DcrResampler;
import com.dcr.core.DcrVoiceFx;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Android-аналог DCRAudioHook.m.
 *
 * iOS: fishhook на AudioUnitSetProperty / AudioUnitRender (bus 0 = собеседники, bus 1 = микрофон).
 * Android: Xposed-хуки на android.media.AudioTrack.write(...) (звук собеседников, который
 * голосовой движок Discord/WebRTC отдаёт на воспроизведение) и android.media.AudioRecord.read(...)
 * (микрофон — здесь же на лету применяется войсмод и саундпад, до отправки в звонок).
 */
public final class DcrAudioHook {
    private DcrAudioHook() {}

    public static final int SOUNDPAD_MAX_FRAMES = DcrPcm.TARGET_SAMPLE_RATE * 60; // 60 c
    private static final long OWNER_STALE_NS = 500_000_000L;

    /* ----------------------------- статистика ----------------------------- */

    public static final class Stats {
        public boolean hooksInstalled;
        public int hookedMethods;
        public long remoteFramesCaptured;
        public long micFramesCaptured;
        public int lastRemoteSampleRate;
        public int lastMicSampleRate;
        public int lastRemoteChannels;
        public int lastMicChannels;
    }

    private static volatile boolean hooksInstalled;
    private static volatile int hookedMethods;
    private static volatile boolean recordingActive;

    private static final DcrRingBuffer remoteRing = new DcrRingBuffer();
    private static final DcrRingBuffer micRing = new DcrRingBuffer();

    private static final AtomicLong remoteFrames = new AtomicLong();
    private static final AtomicLong micFrames = new AtomicLong();
    private static volatile int lastRemoteSr, lastMicSr, lastRemoteCh, lastMicCh;

    /* Активность звонка и уровни громкости (для «Отката», окна войса и подписи «кто говорит» в видео) */
    private static volatile long lastRemoteVoiceNs, lastRemoteAnyNs, lastMicNs;
    private static volatile float remoteLevel, micLevel;
    private static final long CALL_TIMEOUT_NS = 3_000_000_000L;

    /* ----------------------------- войсмод ----------------------------- */

    private static final DcrVoiceFx voiceFx = new DcrVoiceFx();
    private static volatile int requestedPreset = DcrVoiceFx.PRESET_OFF;

    /* ----------------------------- саундпад ----------------------------- */

    /**
     * Клип, который играет сейчас. Микрофон и динамик читают его каждый своим потоком и со своей позицией,
     * поэтому блокировок нет: раньше поток звука, не получив замок, пропускал кусок — звук рвался.
     */
    private static final class Clip {
        final float[] pcm;                 // 48 кГц моно
        final String name;
        final boolean loop;
        final Tap mic = new Tap(), spk = new Tap();
        volatile boolean stopping;
        volatile long startedNs = System.nanoTime();

        Clip(float[] pcm, String name, boolean loop) {
            this.pcm = pcm;
            this.name = name;
            this.loop = loop;
        }
    }

    /** Одна «игла» на клипе. */
    private static final class Tap {
        int pos, rate, pendingPos, pendingLen;
        DcrResampler rs;
        float[] pending = new float[0], block = new float[480];
        volatile boolean done;
    }

    private static volatile Clip clip;
    private static volatile boolean spInRecording = true;
    private static volatile float spVolume = 1f;
    private static volatile boolean spReplaceMic;
    private static volatile boolean spLocalMonitor = true;

    /* ------------------- выбор «основного» трека/рекордера ------------------- */

    /**
     * В процессе может быть несколько AudioTrack (звонок, видео, звуки интерфейса).
     * Чтобы не перемешивать их в одном кольце, пишем только из одного «владельца»;
     * трек голосовой связи (USAGE_VOICE_COMMUNICATION) имеет приоритет.
     */
    private static final class Owner {
        private int id;
        private long lastNs;
        private boolean voice;

        synchronized boolean accept(Object source, boolean isVoice) {
            int sid = System.identityHashCode(source);
            long now = System.nanoTime();
            if (id == sid && lastNs != 0) {
                lastNs = now;
                voice = isVoice;
                return true;
            }
            boolean stale = lastNs == 0 || now - lastNs > OWNER_STALE_NS;
            if (stale || (isVoice && !voice)) {
                id = sid;
                lastNs = now;
                voice = isVoice;
                return true;
            }
            return false;
        }
    }

    private static final Owner remoteOwner = new Owner();
    private static final Owner micOwner = new Owner();
    private static final Map<AudioTrack, Boolean> voiceTrackCache = new WeakHashMap<>();

    /* ----------------------------- скретч на поток ----------------------------- */

    private static final class Scratch {
        int depth;
        float[] pcm = new float[4096];
        short[] stereo = new short[DcrPcm.MAX_INPUT_FRAMES * 2 * 4];
        float[] soundpad = new float[4096];
        float[] voice = new float[0];

        float[] pcm(int n) {
            if (pcm.length < n) pcm = new float[n];
            return pcm;
        }

        float[] soundpad(int n) {
            if (soundpad.length < n) soundpad = new float[n];
            return soundpad;
        }
    }

    private static final ThreadLocal<Scratch> scratch = new ThreadLocal<Scratch>() {
        @Override
        protected Scratch initialValue() {
            return new Scratch();
        }
    };

    /* ----------------------------- установка хуков ----------------------------- */

    public static synchronized boolean install() {
        if (hooksInstalled) return true;
        int count = 0;

        XC_MethodHook trackHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Scratch s = scratch.get();
                s.depth++;
                // Внутренние перегрузки write() вызывают друг друга — обрабатываем только внешний вызов.
                if (s.depth != 1) return;
                try {
                    onTrackWrite((AudioTrack) param.thisObject, param.args, s);
                } catch (Throwable t) {
                    DcrLog.e("AudioTrack hook", t);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Scratch s = scratch.get();
                if (s.depth > 0) s.depth--;
            }
        };

        XC_MethodHook recordHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                scratch.get().depth++;
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Scratch s = scratch.get();
                try {
                    if (s.depth == 1 && !param.hasThrowable()) {
                        Object res = param.getResult();
                        if (res instanceof Integer) {
                            onRecordRead((AudioRecord) param.thisObject, param.args, (Integer) res, s);
                        }
                    }
                } catch (Throwable t) {
                    DcrLog.e("AudioRecord hook", t);
                } finally {
                    if (s.depth > 0) s.depth--;
                }
            }
        };

        Class<?>[][] trackSigs = {
                {byte[].class, int.class, int.class},
                {byte[].class, int.class, int.class, int.class},
                {short[].class, int.class, int.class},
                {short[].class, int.class, int.class, int.class},
                {float[].class, int.class, int.class, int.class},
                {ByteBuffer.class, int.class, int.class},
                {ByteBuffer.class, int.class, int.class, long.class},
        };
        for (Class<?>[] sig : trackSigs) count += hook(AudioTrack.class, "write", sig, trackHook);

        Class<?>[][] recordSigs = {
                {byte[].class, int.class, int.class},
                {byte[].class, int.class, int.class, int.class},
                {short[].class, int.class, int.class},
                {short[].class, int.class, int.class, int.class},
                {float[].class, int.class, int.class, int.class},
                {ByteBuffer.class, int.class},
                {ByteBuffer.class, int.class, int.class},
        };
        for (Class<?>[] sig : recordSigs) count += hook(AudioRecord.class, "read", sig, recordHook);

        hookedMethods = count;
        hooksInstalled = count > 0;
        DcrLog.i("audio hooks installed: " + count + " methods");
        return hooksInstalled;
    }

    private static int hook(Class<?> cls, String name, Class<?>[] sig, XC_MethodHook cb) {
        try {
            Method m = cls.getDeclaredMethod(name, sig);
            XposedBridge.hookMethod(m, cb);
            return 1;
        } catch (NoSuchMethodException ignored) {
            return 0;
        } catch (Throwable t) {
            DcrLog.e("hook " + cls.getSimpleName() + "." + name, t);
            return 0;
        }
    }

    /* ----------------------------- звук собеседников ----------------------------- */

    private static boolean isVoiceTrack(AudioTrack t) {
        synchronized (voiceTrackCache) {
            Boolean cached = voiceTrackCache.get(t);
            if (cached != null) return cached;
        }
        boolean voice = false;
        try {
            AudioAttributes attrs = null;
            if (Build.VERSION.SDK_INT >= 33) {
                attrs = t.getAudioAttributes();
            } else {
                Field f = AudioTrack.class.getDeclaredField("mAttributes");
                f.setAccessible(true);
                attrs = (AudioAttributes) f.get(t);
            }
            if (attrs != null) {
                voice = attrs.getUsage() == AudioAttributes.USAGE_VOICE_COMMUNICATION;
            } else {
                voice = t.getStreamType() == AudioManager.STREAM_VOICE_CALL;
            }
        } catch (Throwable ignored) {
            try {
                voice = t.getStreamType() == AudioManager.STREAM_VOICE_CALL;
            } catch (Throwable ignored2) {
                // оставляем false
            }
        }
        synchronized (voiceTrackCache) {
            voiceTrackCache.put(t, voice);
        }
        return voice;
    }

    private static void onTrackWrite(AudioTrack track, Object[] args, Scratch s) {
        if (Boolean.TRUE.equals(ownTrack.get())) return;
        if (args == null || args.length < 2 || args[0] == null) return;
        int rate = track.getSampleRate();
        int ch = track.getChannelCount();
        int enc = track.getAudioFormat();

        Object data = args[0];
        int offset;
        int samples;
        if (data instanceof byte[]) {
            int bps = DcrPcm.bytesPerSample(enc);
            if (bps == 0) return;
            offset = (Integer) args[1];
            samples = (Integer) args[2] / bps;
        } else if (data instanceof short[]) {
            enc = DcrPcm.ENCODING_PCM_16BIT;
            offset = (Integer) args[1];
            samples = (Integer) args[2];
        } else if (data instanceof float[]) {
            enc = DcrPcm.ENCODING_PCM_FLOAT;
            offset = (Integer) args[1];
            samples = (Integer) args[2];
        } else if (data instanceof ByteBuffer) {
            int bps = DcrPcm.bytesPerSample(enc);
            if (bps == 0) return;
            offset = ((ByteBuffer) data).position();
            samples = (Integer) args[1] / bps;
        } else {
            return;
        }
        if (!DcrPcm.isFormatSupported(rate, ch, enc)) return;
        int frames = samples / ch;
        if (frames <= 0 || frames > DcrPcm.MAX_INPUT_FRAMES) return;
        if (!remoteOwner.accept(track, isVoiceTrack(track))) return;

        int n = frames * ch;
        float[] pcm = s.pcm(n);
        if (!readPcm(data, offset, n, enc, pcm)) return;

        long now = System.nanoTime();
        lastRemoteAnyNs = now;
        settleClip(clip);
        if (isVoiceTrack(track)) lastRemoteVoiceNs = now;
        remoteLevel = rms(pcm, n);

        pushToRing(pcm, frames, rate, ch, s, remoteRing, remoteFrames, true);

        // Локальный мониторинг саундпада: подмешиваем клип в динамик после захвата,
        // чтобы в записи он не задвоился (он уже есть в канале микрофона).
        if (clip != null && spLocalMonitor) {
            float[] sp = s.soundpad(frames);
            int got = pullSoundpad(sp, frames, rate, true);
            if (got > 0) {
                DcrVoiceFx.addMonoToInterleaved(pcm, frames, ch, sp, got, 0.45f);
                writePcm(pcm, n, data, offset, enc);
            }
        }
        Cue q = cue;
        if (q != null) {
            q.mix(pcm, frames, ch, rate);
            writePcm(pcm, n, data, offset, enc);
            if (q.done) cue = null;
        }
    }

    /* ------------- звук входа и выхода: слышишь только ты, в запись не попадает ------------- */

    private static final class Cue {
        final float[] pcm;
        double pos;
        volatile boolean done;

        Cue(float[] pcm) { this.pcm = pcm; }

        void mix(float[] out, int frames, int ch, int rate) {
            double step = DcrPcm.TARGET_SAMPLE_RATE / (double) rate;
            for (int i = 0; i < frames; i++, pos += step) {
                int k = (int) pos;
                if (k + 1 >= pcm.length) {
                    done = true;
                    return;
                }
                float f = (float) (pos - k), v = pcm[k] + (pcm[k + 1] - pcm[k]) * f;
                for (int c = 0; c < ch; c++) out[i * ch + c] = DcrPcm.clamp(out[i * ch + c] + v);
            }
        }
    }

    private static volatile Cue cue;

    /** Проиграть короткий звук себе в наушники: в звонке — внутри потока Discord, иначе отдельно. */
    static void playCue(float[] mono48k) {
        if (isRemoteActive()) {
            cue = new Cue(mono48k);
            return;
        }
        new Thread(() -> {
            try {
                short[] pcm = new short[mono48k.length];
                for (int i = 0; i < pcm.length; i++) pcm[i] = DcrPcm.floatToI16(mono48k[i]);
                AudioTrack t = new AudioTrack(new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build(),
                        new android.media.AudioFormat.Builder().setSampleRate(DcrPcm.TARGET_SAMPLE_RATE)
                                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build(),
                        pcm.length * 2, AudioTrack.MODE_STATIC, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE);
                ownTrack.set(true);
                t.write(pcm, 0, pcm.length);
                ownTrack.set(false);
                t.play();
                Thread.sleep(pcm.length * 1000L / DcrPcm.TARGET_SAMPLE_RATE + 200);
                t.release();
            } catch (Throwable e) {
                DcrLog.e("cue", e);
            }
        }, "dcr-cue").start();
    }

    /** Свои дорожки мод не перехватывает. */
    private static final ThreadLocal<Boolean> ownTrack = new ThreadLocal<>();

    /* ----------------------------- микрофон ----------------------------- */

    private static void onRecordRead(AudioRecord rec, Object[] args, int result, Scratch s) {
        if (result <= 0 || args == null || args.length < 1 || args[0] == null) return;
        int rate = rec.getSampleRate();
        int ch = rec.getChannelCount();
        int enc = rec.getAudioFormat();

        Object data = args[0];
        int offset;
        int samples;
        if (data instanceof byte[]) {
            int bps = DcrPcm.bytesPerSample(enc);
            if (bps == 0) return;
            offset = (Integer) args[1];
            samples = result / bps;
        } else if (data instanceof short[]) {
            enc = DcrPcm.ENCODING_PCM_16BIT;
            offset = (Integer) args[1];
            samples = result;
        } else if (data instanceof float[]) {
            enc = DcrPcm.ENCODING_PCM_FLOAT;
            offset = (Integer) args[1];
            samples = result;
        } else if (data instanceof ByteBuffer) {
            int bps = DcrPcm.bytesPerSample(enc);
            if (bps == 0) return;
            offset = ((ByteBuffer) data).position();
            samples = result / bps;
        } else {
            return;
        }
        if (!DcrPcm.isFormatSupported(rate, ch, enc)) return;
        int frames = samples / ch;
        if (frames <= 0 || frames > DcrPcm.MAX_INPUT_FRAMES) return;
        // звук демонстрации экрана тоже читается через AudioRecord — это не микрофон
        if (rec.getAudioSource() == MediaRecorder.AudioSource.REMOTE_SUBMIX) return;
        if (!micOwner.accept(rec, true)) return;

        int n = frames * ch;
        float[] pcm = s.pcm(n);
        if (!readPcm(data, offset, n, enc, pcm)) return;

        boolean ai = DcrAiVoice.isOn();
        if (ai) {
            if (s.voice.length < frames) s.voice = new float[frames];
            DcrAiVoice.process(pcm, frames, ch, rate, s.voice);
        }
        int preset = requestedPreset;
        boolean spActive = clip != null;
        if (preset != DcrVoiceFx.PRESET_OFF || spActive || voiceFx.settling()) {
            voiceFx.configure(preset, rate);
            float[] sp = null;
            int got = 0;
            boolean clean = !spInRecording && (spActive || voiceFx.settling());
            if (clean && s.voice.length < frames) s.voice = new float[frames];
            voiceFx.voiceOnly = clean ? s.voice : null;
            if (spActive) {
                sp = s.soundpad(frames);
                got = pullSoundpad(sp, frames, rate, false);
            }
            voiceFx.processInterleaved(pcm, frames, ch, true, sp, got, spReplaceMic, 0.85f);
            writePcm(pcm, n, data, offset, enc);
            ai = false;             // уже записано
            if (clean) {            // в войсе звук слышно, в запись и откат идёт только голос
                lastMicNs = System.nanoTime();
                micLevel = rms(s.voice, frames);
                pushToRing(s.voice, frames, rate, 1, s, micRing, micFrames, false);
                return;
            }
        }

        if (ai) writePcm(pcm, n, data, offset, enc);
        lastMicNs = System.nanoTime();
        micLevel = rms(pcm, n);
        pushToRing(pcm, frames, rate, ch, s, micRing, micFrames, false);
    }

    private static float rms(float[] pcm, int n) {
        if (n <= 0) return 0f;
        double acc = 0;
        int step = n > 2048 ? 4 : 1;
        int cnt = 0;
        for (int i = 0; i < n; i += step) {
            acc += pcm[i] * pcm[i];
            cnt++;
        }
        return (float) Math.sqrt(acc / Math.max(1, cnt));
    }

    /* ----------------------------- общие хелперы ----------------------------- */

    private static boolean readPcm(Object data, int offset, int n, int enc, float[] dst) {
        if (data instanceof byte[]) {
            byte[] b = (byte[]) data;
            if (offset < 0 || offset + n * DcrPcm.bytesPerSample(enc) > b.length) return false;
            DcrPcm.read(b, offset, n, enc, dst);
        } else if (data instanceof short[]) {
            short[] a = (short[]) data;
            if (offset < 0 || offset + n > a.length) return false;
            DcrPcm.read(a, offset, n, dst);
        } else if (data instanceof float[]) {
            float[] a = (float[]) data;
            if (offset < 0 || offset + n > a.length) return false;
            DcrPcm.read(a, offset, n, dst);
        } else {
            ByteBuffer bb = (ByteBuffer) data;
            if (offset < 0 || offset + n * DcrPcm.bytesPerSample(enc) > bb.limit()) return false;
            DcrPcm.read(bb, offset, n, enc, dst);
        }
        return true;
    }

    private static void writePcm(float[] src, int n, Object data, int offset, int enc) {
        try {
            if (data instanceof byte[]) {
                DcrPcm.write(src, n, (byte[]) data, offset, enc);
            } else if (data instanceof short[]) {
                DcrPcm.write(src, n, (short[]) data, offset);
            } else if (data instanceof float[]) {
                DcrPcm.write(src, n, (float[]) data, offset);
            } else if (data instanceof ByteBuffer && !((ByteBuffer) data).isReadOnly()) {
                DcrPcm.write(src, n, (ByteBuffer) data, offset, enc);
            }
        } catch (RuntimeException e) {
            DcrLog.e("writePcm", e);
        }
    }

    /** Перевод потока в 48 кГц стерео с памятью между порциями: без неё на каждом стыке слышен щелчок. */
    private static final class Conv {
        private int rate;
        private DcrResampler rs;
        private float[] st = new float[0], up = new float[0];

        synchronized int run(float[] pcm, int frames, int rate, int ch, Scratch s) {
            if (rate == DcrPcm.TARGET_SAMPLE_RATE) {
                return DcrPcm.toStereo48k(pcm, frames, rate, ch, s.stereo, s.stereo.length / 2);
            }
            if (rs == null || this.rate != rate) {
                this.rate = rate;
                rs = new DcrResampler(rate, DcrPcm.TARGET_SAMPLE_RATE, 2);
            }
            if (st.length < frames * 2) st = new float[frames * 2];
            int r = ch >= 2 ? 1 : 0;
            for (int i = 0; i < frames; i++) {
                st[i * 2] = pcm[i * ch];
                st[i * 2 + 1] = pcm[i * ch + r];
            }
            int cap = rs.maxOutput(frames) * 2;
            if (up.length < cap) up = new float[cap];
            int n = rs.process(st, frames, up);
            if (s.stereo.length < n * 2) s.stereo = new short[n * 2];
            for (int i = 0; i < n * 2; i++) s.stereo[i] = DcrPcm.floatToI16(up[i]);
            return n;
        }
    }

    private static final Conv remoteConv = new Conv(), micConv = new Conv();

    private static void pushToRing(float[] pcm, int frames, int rate, int ch, Scratch s,
                                   DcrRingBuffer ring, AtomicLong counter, boolean remote) {
        if (remote) {
            lastRemoteSr = rate;
            lastRemoteCh = ch;
        } else {
            lastMicSr = rate;
            lastMicCh = ch;
        }
        counter.addAndGet((long) frames * DcrPcm.TARGET_SAMPLE_RATE / rate);
        if (!recordingActive) return;
        int n = (remote ? remoteConv : micConv).run(pcm, frames, rate, ch, s);
        if (n > 0) ring.write(s.stereo, 0, n * DcrPcm.TARGET_CHANNELS);
    }

    /** Отдаёт моно-кусок саундпада под частоту потока. Вызывается только «своим» аудио-потоком. */
    private static int pullSoundpad(float[] out, int frames, int rate, boolean speaker) {
        Clip c = clip;
        if (c == null) return 0;
        Tap t = speaker ? c.spk : c.mic;
        if (t.done) return 0;
        boolean stop = c.stopping;
        if (t.rate != rate) {
            t.rate = rate;
            t.rs = rate == DcrPcm.TARGET_SAMPLE_RATE ? null : new DcrResampler(DcrPcm.TARGET_SAMPLE_RATE, rate, 1);
            t.pendingLen = 0;
            t.pendingPos = 0;
        }
        int n = 0;
        while (n < frames) {
            if (t.rs == null) {
                int k = Math.min(frames - n, c.pcm.length - t.pos);
                if (k > 0) System.arraycopy(c.pcm, t.pos, out, n, k);
                t.pos += Math.max(0, k);
                n += Math.max(0, k);
                if (t.pos >= c.pcm.length && !rewind(c, t)) break;
                continue;
            }
            if (t.pendingPos >= t.pendingLen) {
                int k = Math.min(t.block.length, c.pcm.length - t.pos);
                if (k <= 0) {
                    if (rewind(c, t)) continue;
                    break;
                }
                System.arraycopy(c.pcm, t.pos, t.block, 0, k);
                t.pos += k;
                if (t.pending.length < t.rs.maxOutput(t.block.length)) t.pending = new float[t.rs.maxOutput(t.block.length)];
                t.pendingLen = t.rs.process(t.block, k, t.pending);
                t.pendingPos = 0;
                continue;
            }
            int k = Math.min(frames - n, t.pendingLen - t.pendingPos);
            System.arraycopy(t.pending, t.pendingPos, out, n, k);
            t.pendingPos += k;
            n += k;
        }
        float v = spVolume;
        for (int i = 0; i < n; i++) {
            float x = out[i] * (stop ? v * (n - i) / n : v);      // «Стоп» — без щелчка
            out[i] = v > 1f ? DcrPcm.softLimit(x) : x;
        }
        if (stop || n < frames) {
            t.done = true;
            settleClip(c);
        }
        return n;
    }

    private static boolean rewind(Clip c, Tap t) {
        if (!c.loop) return false;
        t.pos = 0;
        return true;
    }

    /** Клип закончился, когда его доиграли и в микрофон, и себе; замолчавший поток не ждём. */
    private static void settleClip(Clip c) {
        if (c == null || clip != c) return;
        long now = System.nanoTime();
        boolean grace = now - c.startedNs < 1_500_000_000L;
        boolean micGone = !grace && now - lastMicNs > 1_500_000_000L;
        boolean spkGone = !spLocalMonitor || (!grace && now - lastRemoteAnyNs > 1_500_000_000L);
        if ((c.mic.done || micGone) && (c.spk.done || spkGone)) {
            clip = null;
            DcrEngine.refreshProcessing(300);
        }
    }

    /* ----------------------------- публичный API ----------------------------- */

    public static void setRecordingActive(boolean active) {
        if (active) {
            remoteRing.reset();
            micRing.reset();
        }
        recordingActive = active;
    }

    public static boolean isRecordingActive() {
        return recordingActive;
    }

    public static DcrRingBuffer remoteRing() {
        return remoteRing;
    }

    public static DcrRingBuffer micRing() {
        return micRing;
    }

    public static void resetSessionCounters() {
        remoteFrames.set(0);
        micFrames.set(0);
    }

    public static Stats getStats() {
        Stats st = new Stats();
        st.hooksInstalled = hooksInstalled;
        st.hookedMethods = hookedMethods;
        st.remoteFramesCaptured = remoteFrames.get();
        st.micFramesCaptured = micFrames.get();
        st.lastRemoteSampleRate = lastRemoteSr;
        st.lastMicSampleRate = lastMicSr;
        st.lastRemoteChannels = lastRemoteCh;
        st.lastMicChannels = lastMicCh;
        return st;
    }

    /** Идёт ли звонок: голосовой трек Discord пишет звук (или звук + микрофон одновременно). */
    public static boolean isCallActive() {
        long now = System.nanoTime();
        boolean voice = lastRemoteVoiceNs != 0 && now - lastRemoteVoiceNs < CALL_TIMEOUT_NS;
        boolean any = lastRemoteAnyNs != 0 && now - lastRemoteAnyNs < CALL_TIMEOUT_NS;
        boolean mic = lastMicNs != 0 && now - lastMicNs < CALL_TIMEOUT_NS;
        return voice || (any && mic);
    }

    /** Discord сейчас воспроизводит звук (кто-то в канале). */
    public static boolean isRemoteActive() {
        return lastRemoteAnyNs != 0 && System.nanoTime() - lastRemoteAnyNs < CALL_TIMEOUT_NS;
    }

    /** Discord сейчас читает микрофон. */
    public static boolean isMicActive() {
        return lastMicNs != 0 && System.nanoTime() - lastMicNs < CALL_TIMEOUT_NS;
    }

    public static boolean isRemoteSpeaking() {
        return isCallActive() && System.nanoTime() - lastRemoteAnyNs < 400_000_000L && remoteLevel > 0.015f;
    }

    public static boolean isMicSpeaking() {
        return System.nanoTime() - lastMicNs < 400_000_000L && micLevel > 0.015f;
    }

    public static void setVoiceFxPreset(int preset) {
        if (preset < 0 || preset >= DcrVoiceFx.PRESET_COUNT) preset = DcrVoiceFx.PRESET_OFF;
        requestedPreset = preset;
        DcrEngine.refreshProcessing(0);
    }

    public static int getVoiceFxPreset() {
        return requestedPreset;
    }

    public static void setSoundpadReplaceMic(boolean replace) {
        spReplaceMic = replace;
    }

    public static boolean getSoundpadReplaceMic() {
        return spReplaceMic;
    }

    public static void setSoundpadLocalMonitor(boolean monitor) {
        spLocalMonitor = monitor;
    }

    public static boolean getSoundpadLocalMonitor() {
        return spLocalMonitor;
    }

    public static void stopSoundpad() {
        Clip c = clip;
        if (c == null) return;
        c.stopping = true;
        if (!isMicActive() && !isRemoteActive()) {
            clip = null;
            DcrEngine.refreshProcessing(300);
        }
    }

    public static boolean isSoundpadPlaying() {
        return soundpadName() != null;
    }

    /** Имя файла, который сейчас играет, или null. */
    public static String soundpadName() {
        Clip c = clip;
        settleClip(c);
        return c != null && clip == c && !c.stopping ? c.name : null;
    }

    /** Слышно ли звуки саундпада в записи и откате (в войсе они слышны всегда). */
    public static void setSoundpadInRecording(boolean on) { spInRecording = on; }

    public static boolean getSoundpadInRecording() { return spInRecording; }

    /** Общая громкость саундпада: 0..2 (выше 100% — с мягким ограничителем). */
    public static void setSoundpadVolume(float v) { spVolume = Math.max(0f, Math.min(2f, v)); }

    public static float getSoundpadVolume() { return spVolume; }

    /** Одинаковая громкость у всех звуков (как в iOS), пики убирает ограничитель — без хрипа. */
    static void normalize(float[] x) {
        float gain = DcrPcm.loudnessGain(x, DcrPcm.TARGET_SAMPLE_RATE, 0.22f, 32f);
        for (int i = 0; i < x.length; i++) x[i] *= gain;
        DcrPcm.limit(x, DcrPcm.TARGET_SAMPLE_RATE, 0.95f);
        // короткие края: файл, обрезанный посреди волны, иначе щёлкает
        int fade = Math.min(x.length / 2, DcrPcm.TARGET_SAMPLE_RATE / 200);
        for (int i = 0; i < fade; i++) {
            x[i] *= i / (float) fade;
            x[x.length - 1 - i] *= i / (float) fade;
        }
    }

    /** Декодирует файл (MP3/WAV/M4A/OGG/...) в 48 кГц моно и запускает его в микрофон. Не вызывать из UI-потока. */
    public static void playSoundpadFile(File file) throws Exception {
        playSoundpadFile(file, 1f, true, false);
    }

    /** gain 0..4 — громкость именно этого звука, norm — выровнять с остальными, loop — по кругу. */
    static void playSoundpadFile(File file, float gain, boolean norm, boolean loop) throws Exception {
        if (!isMicActive() && !isRemoteActive()) {
            throw new IllegalStateException("Звук слышно только в звонке — сначала зайди в голосовой канал.");
        }
        float[] decoded = DcrSoundpadDecoder.decodeToMono48k(file, SOUNDPAD_MAX_FRAMES);
        if (decoded.length == 0) throw new IllegalStateException("Файл не содержит аудио");
        if (norm) normalize(decoded);
        if (gain != 1f) {
            for (int i = 0; i < decoded.length; i++) decoded[i] *= gain;
        }
        if (gain > 1f || !norm) DcrPcm.limit(decoded, DcrPcm.TARGET_SAMPLE_RATE, 0.95f);
        clip = new Clip(decoded, file.getName(), loop);
        DcrEngine.refreshProcessing(0);
    }
}
