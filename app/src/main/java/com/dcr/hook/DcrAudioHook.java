package com.dcr.hook;

import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;

import com.dcr.core.DcrPcm;
import com.dcr.core.DcrRingBuffer;
import com.dcr.core.DcrVoiceFx;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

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

    private static final ReentrantLock spLock = new ReentrantLock();
    private static float[] spSamples;
    private static int spLength;
    private static double spMicPos, spSpkPos;
    private static volatile boolean spPlaying;
    private static volatile boolean spReplaceMic;
    private static volatile boolean spLocalMonitor = true;
    private static volatile String spName;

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
        if (isVoiceTrack(track)) lastRemoteVoiceNs = now;
        remoteLevel = rms(pcm, n);

        pushToRing(pcm, frames, rate, ch, s, remoteRing, remoteFrames, true);

        // Локальный мониторинг саундпада: подмешиваем клип в динамик после захвата,
        // чтобы в записи он не задвоился (он уже есть в канале микрофона).
        if (spPlaying && spLocalMonitor) {
            float[] sp = s.soundpad(frames);
            int got = pullSoundpad(sp, frames, rate, true);
            if (got > 0) {
                DcrVoiceFx.addMonoToInterleaved(pcm, frames, ch, sp, got, 0.45f);
                writePcm(pcm, n, data, offset, enc);
            }
        }
    }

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

        int preset = requestedPreset;
        boolean spActive = spPlaying;
        if (preset != DcrVoiceFx.PRESET_OFF || spActive) {
            voiceFx.configure(preset, rate);
            float[] sp = null;
            int got = 0;
            if (spActive) {
                sp = s.soundpad(frames);
                got = pullSoundpad(sp, frames, rate, false);
            }
            voiceFx.processInterleaved(pcm, frames, ch, true, sp, got, spReplaceMic, 0.85f);
            writePcm(pcm, n, data, offset, enc);
        }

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

    private static void pushToRing(float[] pcm, int frames, int rate, int ch, Scratch s,
                                   DcrRingBuffer ring, AtomicLong counter, boolean remote) {
        int cap = s.stereo.length / 2;
        int outFrames = DcrPcm.toStereo48k(pcm, frames, rate, ch, s.stereo, cap);
        if (outFrames <= 0) return;
        counter.addAndGet(outFrames);
        if (remote) {
            lastRemoteSr = rate;
            lastRemoteCh = ch;
        } else {
            lastMicSr = rate;
            lastMicCh = ch;
        }
        if (recordingActive) ring.write(s.stereo, 0, outFrames * DcrPcm.TARGET_CHANNELS);
    }

    /** Отдаёт моно-кусок саундпада, пересэмплированный под частоту потока; не блокирует аудио-поток. */
    private static int pullSoundpad(float[] out, int maxFrames, int targetRate, boolean speaker) {
        if (out == null || maxFrames <= 0 || targetRate < 8000 || !spPlaying) return 0;
        if (!spLock.tryLock()) return 0;
        int produced = 0;
        try {
            float[] src = spSamples;
            int len = spLength;
            if (src == null || len <= 0) return 0;
            double cursor = speaker ? spSpkPos : spMicPos;
            double step = (double) DcrPcm.TARGET_SAMPLE_RATE / targetRate;
            while (produced < maxFrames) {
                int i0 = (int) cursor;
                if (i0 >= len) break;
                int i1 = i0 + 1 < len ? i0 + 1 : i0;
                float frac = (float) (cursor - i0);
                out[produced++] = src[i0] * (1f - frac) + src[i1] * frac;
                cursor += step;
            }
            if (speaker) spSpkPos = cursor; else spMicPos = cursor;
            boolean micDone = spMicPos >= len;
            boolean spkDone = !spLocalMonitor || spSpkPos >= len;
            if (micDone && spkDone) spPlaying = false;
        } finally {
            spLock.unlock();
        }
        return produced;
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
        spPlaying = false;
    }

    public static boolean isSoundpadPlaying() {
        return spPlaying;
    }

    /** Имя файла, который сейчас играет, или null. */
    public static String soundpadName() {
        return spPlaying ? spName : null;
    }

    /**
     * Выравнивание громкости как в iOS: тихие звуки поднимаются до целевого RMS (до ×32),
     * пики мягко ограничиваются, чтобы не хрипело.
     */
    static void normalize(float[] x) {
        double sum = 0;
        int n = x.length;
        float peak = 0;
        for (float v : x) {
            sum += v * v;
            float a = Math.abs(v);
            if (a > peak) peak = a;
        }
        if (n == 0 || peak <= 1e-6f) return;
        float rms = (float) Math.sqrt(sum / n);
        float gain = 0.18f / Math.max(rms, 1e-6f);
        if (gain > 32f) gain = 32f;
        if (gain < 1f && peak * gain < 0.5f) gain = 1f;
        for (int i = 0; i < n; i++) {
            float v = x[i] * gain;
            float a = Math.abs(v);
            if (a > 0.8f) {
                float over = a - 0.8f;
                a = 0.8f + 0.2f * (over / (over + 0.2f));
                v = v < 0 ? -a : a;
            }
            x[i] = v;
        }
    }

    /** Декодирует файл (MP3/WAV/M4A/OGG/...) в 48 кГц моно и запускает его в микрофон. Не вызывать из UI-потока. */
    public static void playSoundpadFile(File file) throws Exception {
        float[] decoded = DcrSoundpadDecoder.decodeToMono48k(file, SOUNDPAD_MAX_FRAMES);
        if (decoded.length == 0) throw new IllegalStateException("Файл не содержит аудио");
        normalize(decoded);
        spLock.lock();
        try {
            spSamples = decoded;
            spLength = decoded.length;
            spMicPos = 0.0;
            spSpkPos = 0.0;
            spName = file.getName();
            spPlaying = true;
        } finally {
            spLock.unlock();
        }
    }
}
