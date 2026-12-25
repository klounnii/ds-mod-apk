package com.dcr.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;

import com.dcr.core.DcrPcm;
import com.dcr.core.DcrRingBuffer;
import com.dcr.core.DcrWavWriter;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Движок записи (порт DCRRecorderEngine.m + «Откат» из iOS-версии).
 *
 * Аудио-насос: каждые 10 мс забирает звук собеседников и микрофона из хуков, микширует и раздаёт
 * потребителям (WAV-запись и AAC-энкодер видео-сессии).
 *
 * Видео-сессия: кадр «как на ПК» (DcrCallCanvas: участники, демки, часы) -> H.264 + AAC. Закодированный поток пишется сразу
 * в несколько приёмников: ручная запись «Записать звонок» и кольцо 30-секундных сегментов «Отката»,
 * которое пишется само во время звонка. «Сохранить» склеивает последние N минут в один MP4.
 */
final class DcrRecorderEngine {
    static final int MODE_NONE = 0;
    static final int MODE_VOICE = 1;
    static final int MODE_SCREEN = 2;

    private static final int CHUNK_FRAMES = 960; // 20 мс
    private static final int CHUNK_SAMPLES = CHUNK_FRAMES * DcrPcm.TARGET_CHANNELS;
    /** Запас звука, из которого рекордер читает непрерывно; картинка сдвигается на столько же. */
    private static final int AUDIO_LATENCY_FRAMES = DcrPcm.TARGET_SAMPLE_RATE / 10; // 100 мс
    private static final long AUDIO_LATENCY_US = 1_000_000L * AUDIO_LATENCY_FRAMES / DcrPcm.TARGET_SAMPLE_RATE;
    private static final int AAC_FRAME = 1024;
    private static final int VIDEO_FPS = 20;
    /** Кадр «как на ПК»: одинаковый на любом телефоне. */
    private static final int VIDEO_W = 1280, VIDEO_H = 720;
    private static final int VIDEO_BITRATE = 3_000_000;
    private static final long SEGMENT_US = 30_000_000L;
    private static final long CALL_END_GRACE_MS = 8_000L;

    interface StartCallback { void done(String error); }

    interface StopCallback { void done(DcrRecordingStore.Item item, String error); }

    private static final DcrRecorderEngine INSTANCE = new DcrRecorderEngine();

    static DcrRecorderEngine get() { return INSTANCE; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private Context app;

    /* ---------------- ручная запись ---------------- */
    private volatile int mode = MODE_NONE;
    private volatile long startElapsedMs;
    private volatile String activeFileName;
    volatile boolean includeMicrophone = true;
    volatile boolean noiseGateOn = true;
    private final com.dcr.core.DcrNoiseGate noiseGate = new com.dcr.core.DcrNoiseGate(DcrPcm.TARGET_SAMPLE_RATE);
    private File currentFile;
    private final DcrWavWriter wav = new DcrWavWriter();
    private long wavTicks;
    private MuxSink manualSink;
    private boolean manualSinkWanted;

    /* ---------------- аудио-насос ---------------- */
    private boolean pumpActive;
    private long pumpStartNs;
    private long pumpWritten;
    private final com.dcr.core.DcrMixSource remoteSrc =
            new com.dcr.core.DcrMixSource(DcrAudioHook.remoteRing(), AUDIO_LATENCY_FRAMES);
    private final com.dcr.core.DcrMixSource micSrc =
            new com.dcr.core.DcrMixSource(DcrAudioHook.micRing(), AUDIO_LATENCY_FRAMES);
    private final short[] remoteBuf = new short[CHUNK_SAMPLES];
    private final short[] micBuf = new short[CHUNK_SAMPLES];
    private final short[] mixedBuf = new short[CHUNK_SAMPLES];

    /* ---------------- видео-сессия ---------------- */
    private volatile boolean sessionActive;
    private MediaCodec videoEnc, audioEnc;
    private Surface inputSurface;
    private MediaFormat videoFormat, audioFormat;
    private final DcrRingBuffer aacFifo = new DcrRingBuffer(1 << 20); // ~11 c: энкодер может задуматься
    private final short[] fifoBuf = new short[AAC_FRAME * DcrPcm.TARGET_CHANNELS];
    private long aacFrames, aacPackets;
    private long sessionStartNs;
    private int videoW, videoH;
    private volatile boolean frameInFlight;
    private long lastDrawMs;
    private final DcrCallCanvas canvas = new DcrCallCanvas();
    private long firstPostNs;
    private long videoPtsOffsetUs = Long.MIN_VALUE;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final MediaCodec.BufferInfo outInfo = new MediaCodec.BufferInfo();

    /* ---------------- Откат ---------------- */
    private volatile boolean replayRecording;
    private MuxSink replayCur;
    private final ArrayList<Segment> segments = new ArrayList<>();
    private volatile long replayAvailableUs;
    private volatile boolean replaySaving;
    private volatile float saveProgress;
    private long lastCallSeenMs;
    private volatile long callStartMs;
    private final LevelTrack levels = new LevelTrack();

    /**
     * Громкость звонка, одно значение в секунду — для полоски-таймлайна «Отката»:
     * где говорили, где было тихо. Повторяет DCRLevelTrack из iOS-версии.
     */
    private static final class LevelTrack {
        static final int CAP = 6 * 3600 + 120;    /* секунд истории (чуть больше максимума отката) */
        private final byte[] sec = new byte[CAP];
        private long total;                       /* секунд записано с последнего сброса */
        private int accN;                         /* сэмплов в недописанной секунде */
        private float accPeak;                    /* самый громкий блок в ней */

        synchronized void reset() {
            java.util.Arrays.fill(sec, (byte) 0);
            total = 0;
            accN = 0;
            accPeak = 0;
        }

        /** Добавляет `frames` стерео-кадров; peak берётся по обоим каналам. */
        synchronized void push(short[] stereo, int frames, int rate) {
            for (int i = 0; i < frames; i++) {
                int l = stereo[i * 2];
                int rr = stereo[i * 2 + 1];
                float a = Math.max(Math.abs(l), Math.abs(rr)) / 32768f;
                if (a > accPeak) accPeak = a;
                if (++accN >= rate) commit();
            }
        }

        /** Добавляет `frames` кадров тишины: пауза в звонке сохраняет реальную длину. */
        synchronized void pushSilence(int frames, int rate) {
            for (int i = 0; i < frames; i++) if (++accN >= rate) commit();
        }

        private void commit() {
            /* лёгкая кривая, чтобы тихая речь была видна */
            float v = (float) Math.sqrt(Math.min(1f, accPeak * 1.4f));
            sec[(int) (total % CAP)] = (byte) Math.max(0, Math.min(255, Math.round(v * 255)));
            total++;
            accN = 0;
            accPeak = 0;
        }

        synchronized double seconds() { return total; }

        /** `n` столбиков по `step` секунд, первый с `from` (секунды с начала), значения 0..1. */
        synchronized void bars(double from, double step, float[] out, int n) {
            for (int i = 0; i < n; i++) {
                double s0 = from + i * step, s1 = s0 + step;
                int a = (int) Math.floor(s0), b = (int) Math.ceil(s1);
                float peak = 0;
                int cnt = 0;
                for (int s = a; s < b; s++) {
                    if (s < 0 || s >= total || s < total - CAP) continue;
                    peak = Math.max(peak, (sec[(int) (s % CAP)] & 0xFF) / 255f);
                    cnt++;
                }
                out[i] = cnt > 0 ? peak : 0;
            }
        }
    }

    private static final class Segment {
        final File file;
        final long durUs;
        /** Время первых кадров на общей шкале сессии: по ним сегменты стыкуются без пропусков. */
        final long videoUs, audioUs, endUs;

        Segment(File f, long dur) {
            file = f;
            durUs = endUs = dur;
            videoUs = audioUs = 0;
        }

        Segment(MuxSink s) {
            file = s.file;
            durUs = s.durationUs();
            videoUs = s.firstVideoUs;
            audioUs = s.firstAudioUs;
            endUs = s.lastUs;
        }
    }

    /** Один MP4-приёмник. Начинает писать с ближайшего ключевого кадра. */
    private static final class MuxSink {
        final File file;
        final MediaMuxer mux;
        final int vt, at;
        final MediaCodec.BufferInfo tmp = new MediaCodec.BufferInfo();
        /** Сегмент «Отката»: звук, чуть отставший от ключевого кадра, тоже сохраняется (иначе — щелчок на стыке). */
        final boolean segment;
        boolean gotKey;
        long baseUs, firstVideoUs, firstAudioUs = -1, lastUs;
        int videoSamples;

        MuxSink(File file, MediaFormat v, MediaFormat a, boolean segment) throws Exception {
            this.file = file;
            this.segment = segment;
            mux = new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            vt = mux.addTrack(v);
            at = mux.addTrack(a);
            mux.start();
        }

        void write(boolean video, ByteBuffer buf, MediaCodec.BufferInfo src) {
            if (!gotKey) {
                if (!video || (src.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) return;
                gotKey = true;
                firstVideoUs = lastUs = src.presentationTimeUs;
                baseUs = segment ? firstVideoUs - 1_000_000L : firstVideoUs;
            }
            long pts = src.presentationTimeUs - baseUs;
            if (pts < 0) return;
            tmp.set(src.offset, src.size, pts, src.flags);
            mux.writeSampleData(video ? vt : at, buf, tmp);
            if (src.presentationTimeUs > lastUs) lastUs = src.presentationTimeUs;
            if (video) videoSamples++;
            else if (firstAudioUs < 0) firstAudioUs = src.presentationTimeUs;
        }

        long durationUs() {
            return gotKey ? lastUs - firstVideoUs : 0;
        }

        /** @return true, если файл валиден. */
        boolean finish() {
            boolean ok = false;
            try {
                if (gotKey && videoSamples > 0) {
                    mux.stop();
                    ok = true;
                }
            } catch (Throwable t) {
                DcrLog.e("muxer stop", t);
            }
            try {
                mux.release();
            } catch (Throwable ignored) {
                // уже освобождён
            }
            return ok;
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                onTick();
            } catch (Throwable t) {
                DcrLog.e("tick", t);
            }
            worker.postDelayed(this, 10);
        }
    };

    private final Runnable captureRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive) return;
            try {
                captureFrame();
            } catch (Throwable t) {
                frameInFlight = false;
                DcrLog.e("capture", t);
            }
            main.postDelayed(this, 1000 / VIDEO_FPS);
        }
    };

    private DcrRecorderEngine() {
        HandlerThread t = new HandlerThread("dcr-worker");
        t.start();
        worker = new Handler(t.getLooper());
    }

    /** Запускается один раз при старте Discord. */
    void init(Context ctx) {
        worker.post(() -> {
            if (app != null) return;
            app = ctx.getApplicationContext();
            includeMicrophone = DcrPrefs.includeMic();
            noiseGateOn = DcrPrefs.noiseGate();
            cleanupReplayDir();
            worker.post(tick);
        });
    }

    /* =============================== публичное состояние =============================== */

    int activeMode() { return mode; }

    boolean isRecording() { return mode != MODE_NONE; }

    long elapsedSeconds() {
        return mode == MODE_NONE ? 0 : (SystemClock.elapsedRealtime() - startElapsedMs) / 1000L;
    }

    String activeFileName() { return activeFileName; }

    boolean isReplayRecording() { return replayRecording; }

    boolean isReplaySaving() { return replaySaving; }

    /** Сколько секунд «Отката» уже накоплено. */
    long replayAvailableSec() { return replayAvailableUs / 1_000_000L; }

    /** Часы звонка: секунды с начала «Отката» (растут и когда буфер уже полный). */
    double replayClockSec() { return levels.seconds(); }

    /** `n` столбиков громкости по `step` секунд, первый с `from` (секунды с начала отката). */
    void replayLevels(float[] out, int n, double from, double step) { levels.bars(from, step, out, n); }

    /** Секунды с начала текущего звонка (0 — не в войсе). */
    long callSeconds() {
        long s = callStartMs;
        return s == 0 ? 0 : (SystemClock.elapsedRealtime() - s) / 1000L;
    }

    private static String makeName(String prefix, String ext) {
        return prefix + "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + "." + ext;
    }

    private void postStart(StartCallback cb, String err) {
        main.post(() -> { if (cb != null) cb.done(err); });
    }

    private void postStop(StopCallback cb, DcrRecordingStore.Item item, String err) {
        main.post(() -> { if (cb != null) cb.done(item, err); });
    }

    /* =================================== цикл =================================== */

    private void onTick() {
        if (app == null) return;
        boolean call = DcrAudioHook.isCallActive();
        long nowMs = SystemClock.elapsedRealtime();
        if (call) {
            if (callStartMs == 0) callStartMs = nowMs;
            lastCallSeenMs = nowMs;
        } else if (callStartMs != 0 && nowMs - lastCallSeenMs > CALL_END_GRACE_MS) {
            callStartMs = 0;
        }

        // «Откат» пишется сам, пока идёт звонок.
        boolean wantReplay = DcrPrefs.replayEnabled() && callStartMs != 0;
        if (wantReplay && !replayRecording) startReplay();
        else if (!wantReplay && replayRecording) stopReplay();

        boolean wantSession = replayRecording || mode == MODE_SCREEN;
        if (wantSession && !sessionActive) startSession();
        else if (!wantSession && sessionActive) stopSession();

        boolean wantPump = mode != MODE_NONE || sessionActive;
        if (wantPump && !pumpActive) startPump();
        else if (!wantPump && pumpActive) stopPump();

        if (pumpActive) pump();
        if (sessionActive) {
            feedAac();
            drainEncoder(audioEnc, false);
            drainEncoder(videoEnc, true);
        }
        if (mode == MODE_VOICE && ++wavTicks % 100 == 0) wav.flushHeader();
    }

    /* ================================ аудио-насос ================================ */

    private void startPump() {
        DcrAudioHook.setRecordingActive(true);
        remoteSrc.reset();
        micSrc.reset();
        pumpStartNs = System.nanoTime();
        pumpWritten = 0;
        pumpActive = true;
    }

    private void stopPump() {
        pumpActive = false;
        DcrAudioHook.setRecordingActive(false);
    }

    /** Микширует звук и раздаёт потребителям строго по часам; где звука нет — тишина. */
    private void pump() {
        long target = (System.nanoTime() - pumpStartNs) * DcrPcm.TARGET_SAMPLE_RATE / 1_000_000_000L;
        for (int guard = 0; guard < 256 && target - pumpWritten >= CHUNK_FRAMES; guard++) {
            long behind = target - pumpWritten - CHUNK_FRAMES;
            boolean r = remoteSrc.pull(remoteBuf, CHUNK_FRAMES, behind);
            boolean m = micSrc.pull(micBuf, CHUNK_FRAMES, behind);
            if (m && noiseGateOn) noiseGate.processStereo(micBuf, 0, CHUNK_FRAMES);
            DcrPcm.mix(remoteBuf, CHUNK_SAMPLES, micBuf, CHUNK_SAMPLES, includeMicrophone, mixedBuf, CHUNK_SAMPLES);
            if (mode == MODE_VOICE) wav.writeSamples(mixedBuf, 0, CHUNK_SAMPLES);
            if (sessionActive) aacFifo.write(mixedBuf, 0, CHUNK_SAMPLES);
            if (replayRecording) {
                if (r || m) levels.push(mixedBuf, CHUNK_FRAMES, DcrPcm.TARGET_SAMPLE_RATE);
                else levels.pushSilence(CHUNK_FRAMES, DcrPcm.TARGET_SAMPLE_RATE);
            }
            pumpWritten += CHUNK_FRAMES;
        }
    }

    /* ============================ ручная запись: WAV ============================ */

    void startVoice(Context ctx, StartCallback cb) {
        worker.post(() -> {
            if (mode != MODE_NONE) { postStart(cb, "Запись уже идёт"); return; }
            File f = new File(DcrRecordingStore.privateDir(app), makeName("Voice", "wav"));
            if (!wav.open(f, DcrPcm.TARGET_SAMPLE_RATE, DcrPcm.TARGET_CHANNELS)) {
                postStart(cb, "Не удалось создать WAV-файл");
                return;
            }
            currentFile = f;
            activeFileName = f.getName();
            wavTicks = 0;
            startElapsedMs = SystemClock.elapsedRealtime();
            mode = MODE_VOICE;
            if (!pumpActive) startPump();
            DcrLog.i("запись войса (WAV) начата");
            postStart(cb, null);
        });
    }

    /* ============================ ручная запись: MP4 ============================ */

    void startScreen(Activity activity, StartCallback cb) {
        worker.post(() -> {
            if (mode != MODE_NONE) { postStart(cb, "Запись уже идёт"); return; }
            if (!sessionActive && !startSession()) {
                postStart(cb, "Не удалось запустить H.264/AAC-энкодер (см. Ещё → Логи)");
                return;
            }
            File f = new File(DcrRecordingStore.privateDir(app), makeName("Call", "mp4"));
            currentFile = f;
            activeFileName = f.getName();
            manualSinkWanted = true;
            manualSink = null;
            requestKeyFrame();
            startElapsedMs = SystemClock.elapsedRealtime();
            mode = MODE_SCREEN;
            if (!pumpActive) startPump();
            DcrLog.i("запись звонка (MP4) начата");
            postStart(cb, null);
        });
    }

    void stop(StopCallback cb) {
        worker.post(() -> {
            int m = mode;
            if (m == MODE_NONE) { postStop(cb, null, "Запись не активна"); return; }
            File f = currentFile;
            String err = null;
            if (m == MODE_VOICE) {
                pump();
                if (!wav.close()) err = "Не удалось дописать WAV-файл";
            } else {
                if (sessionActive) {
                    pump();
                    feedAac();
                    drainEncoder(audioEnc, false);
                    drainEncoder(videoEnc, true);
                }
                MuxSink s = manualSink;
                manualSink = null;
                manualSinkWanted = false;
                if (s == null || !s.finish()) err = "Не удалось снять ни одного кадра — открой Discord и попробуй ещё раз";
            }
            mode = MODE_NONE;
            currentFile = null;
            activeFileName = null;
            if (err != null) {
                if (f != null && m == MODE_SCREEN) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                DcrLog.i("остановка: " + err);
                postStop(cb, null, err);
                return;
            }
            DcrRecordingStore.Item item = DcrRecordingStore.export(app, f);
            DcrLog.i("сохранено: " + item.name);
            postStop(cb, item, null);
        });
    }

    /* ================================ видео-сессия ================================ */

    private boolean startSession() {
        final int w = VIDEO_W, h = VIDEO_H;
        try {
            MediaFormat vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            vf.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            vf.setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE);
            vf.setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS);
            vf.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            videoEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            videoEnc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = videoEnc.createInputSurface();
            videoEnc.start();

            MediaFormat af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,
                    DcrPcm.TARGET_SAMPLE_RATE, DcrPcm.TARGET_CHANNELS);
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            af.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
            af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AAC_FRAME * DcrPcm.TARGET_CHANNELS * 2);
            audioEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            audioEnc.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            audioEnc.start();
        } catch (Throwable t) {
            DcrLog.e("запуск энкодера", t);
            releaseSession();
            return false;
        }
        videoW = w;
        videoH = h;
        videoFormat = null;
        audioFormat = null;
        aacFifo.reset();
        aacFrames = 0;
        aacPackets = 0;
        firstPostNs = 0;
        videoPtsOffsetUs = Long.MIN_VALUE;
        frameInFlight = false;
        sessionStartNs = System.nanoTime();
        sessionActive = true;
        main.post(() -> {
            main.removeCallbacks(captureRunnable);
            main.post(captureRunnable);
        });
        DcrLog.i("видео-сессия " + w + "x" + h + " запущена");
        return true;
    }

    private void stopSession() {
        sessionActive = false;
        main.post(() -> main.removeCallbacks(captureRunnable));
        if (manualSink != null) {
            manualSink.finish();
            manualSink = null;
        }
        releaseSession();
        DcrLog.i("видео-сессия остановлена");
    }

    private void releaseSession() {
        if (videoEnc != null) {
            try { videoEnc.stop(); } catch (Throwable ignored) { }
            try { videoEnc.release(); } catch (Throwable ignored) { }
        }
        if (audioEnc != null) {
            try { audioEnc.stop(); } catch (Throwable ignored) { }
            try { audioEnc.release(); } catch (Throwable ignored) { }
        }
        if (inputSurface != null) {
            try { inputSurface.release(); } catch (Throwable ignored) { }
        }
        videoEnc = null;
        audioEnc = null;
        inputSurface = null;
    }

    private void requestKeyFrame() {
        if (videoEnc == null) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            videoEnc.setParameters(b);
        } catch (Throwable ignored) {
            // ключевой кадр всё равно придёт по интервалу (2 c)
        }
    }

    /** Главный поток: снимаем открытые демки и камеры, остальное рисует рабочий поток. */
    private void captureFrame() {
        if (frameInFlight) return;
        frameInFlight = true;
        boolean picture = DcrPrefs.replayVideo() || mode == MODE_SCREEN;
        if (picture && DcrOverlay.resumedActivity() != null) DcrVideoGrab.grab();
        // без видео картинка меняется редко, а без «Отката с видео» она не нужна вовсе — бережём батарею
        long now = SystemClock.elapsedRealtime();
        if (now - lastDrawMs < (!picture ? 900 : DcrVideoGrab.recentVideo() ? 0 : 95)) {
            frameInFlight = false;
            return;
        }
        lastDrawMs = now;
        worker.post(() -> {
            try {
                drawFrame();
            } finally {
                frameInFlight = false;
            }
        });
    }

    /** Рабочий поток: кадр «как на ПК» во входную поверхность энкодера. */
    private void drawFrame() {
        if (!sessionActive || inputSurface == null) return;
        try {
            Canvas c = inputSurface.lockHardwareCanvas();
            try {
                canvas.draw(c, videoW, videoH, includeMicrophone);
            } finally {
                inputSurface.unlockCanvasAndPost(c);
            }
            if (firstPostNs == 0) firstPostNs = System.nanoTime();
        } catch (Throwable t) {
            DcrLog.e("drawFrame", t);
        }
    }

    /** Сколько демок и камер сейчас в кадре записи. */
    int videosInFrame() { return canvas.videosDrawn; }

    /** Доля склейки отката 0..1 (−1 — не сохраняем). */
    float saveProgress() { return replaySaving ? saveProgress : -1f; }

    /** Кормит AAC-энкодер из очереди насоса. */
    private void feedAac() {
        if (audioEnc == null) return;
        for (int guard = 0; guard < 64; guard++) {
            if (aacFifo.availableRead() < fifoBuf.length) break;
            int idx = audioEnc.dequeueInputBuffer(0);
            if (idx < 0) break;
            ByteBuffer in = audioEnc.getInputBuffer(idx);
            if (in == null) break;
            in.clear();
            // ровно один AAC-кадр: на дробных порциях часть энкодеров сбивает метки времени
            int n = aacFifo.read(fifoBuf, 0, fifoBuf.length);
            in.order(ByteOrder.nativeOrder()).asShortBuffer().put(fifoBuf, 0, n);
            long pts = aacFrames * 1_000_000L / DcrPcm.TARGET_SAMPLE_RATE;
            audioEnc.queueInputBuffer(idx, 0, n * 2, pts, 0);
            aacFrames += AAC_FRAME;
        }
    }

    private long normalizeVideoPts(long rawUs) {
        if (videoPtsOffsetUs == Long.MIN_VALUE) {
            long post = firstPostNs != 0 ? firstPostNs : System.nanoTime();
            long expectedUs = (post - sessionStartNs) / 1000L;
            long nominal = sessionStartNs / 1000L;
            videoPtsOffsetUs = Math.abs(rawUs - nominal - expectedUs) < 5_000_000L ? nominal : rawUs - expectedUs;
        }
        return Math.max(0L, rawUs - videoPtsOffsetUs) + AUDIO_LATENCY_US;
    }

    private void drainEncoder(MediaCodec enc, boolean video) {
        if (enc == null) return;
        while (true) {
            int idx;
            try {
                idx = enc.dequeueOutputBuffer(info, 0);
            } catch (IllegalStateException e) {
                return;
            }
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (video) videoFormat = enc.getOutputFormat(); else audioFormat = enc.getOutputFormat();
                continue;
            }
            if (idx < 0) continue;
            ByteBuffer out = enc.getOutputBuffer(idx);
            boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (!config && info.size > 0 && out != null) {
                long pts = video ? normalizeVideoPts(info.presentationTimeUs)
                        : aacPackets++ * AAC_FRAME * 1_000_000L / DcrPcm.TARGET_SAMPLE_RATE; // ровная сетка кадров
                outInfo.set(info.offset, info.size, pts, info.flags & ~MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                dispatch(video, out, outInfo);
            }
            enc.releaseOutputBuffer(idx, false);
        }
    }

    private void dispatch(boolean video, ByteBuffer buf, MediaCodec.BufferInfo bi) {
        if (videoFormat == null || audioFormat == null) return;
        try {
            if (manualSinkWanted && manualSink == null && currentFile != null) {
                manualSink = new MuxSink(currentFile, videoFormat, audioFormat, false);
            }
            if (manualSink != null) manualSink.write(video, buf, bi);
        } catch (Throwable t) {
            DcrLog.e("запись MP4", t);
            manualSinkWanted = false;
            manualSink = null;
        }
        if (replayRecording) replayWrite(video, buf, bi);
    }

    /* ==================================== Откат ==================================== */

    private File replayDir() {
        File d = new File(app.getCacheDir(), "dcr_replay");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private void cleanupReplayDir() {
        File[] files = replayDir().listFiles();
        if (files != null) for (File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
        segments.clear();
        replayAvailableUs = 0;
    }

    private void startReplay() {
        if (!replaySaving) cleanupReplayDir();
        levels.reset();
        replayCur = null;
        replayRecording = true;
        requestKeyFrame();
        DcrLog.i("откат: запись идёт (весь звонок)");
    }

    private void stopReplay() {
        DcrVideoGrab.clear();
        replayRecording = false;
        closeReplaySegment();
        DcrLog.i("откат: звонок закончился, накоплено " + replayAvailableSec() + " c");
    }

    private void replayWrite(boolean video, ByteBuffer buf, MediaCodec.BufferInfo bi) {
        try {
            boolean key = video && (bi.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
            if (replayCur != null && key && replayCur.durationUs() >= SEGMENT_US) closeReplaySegment();
            if (replayCur == null) {
                replayCur = new MuxSink(new File(replayDir(), "seg_" + System.currentTimeMillis() + ".mp4"),
                        videoFormat, audioFormat, true);
            }
            replayCur.write(video, buf, bi);
            updateReplayAvailable();
        } catch (Throwable t) {
            DcrLog.e("откат: сегмент", t);
            replayCur = null;
        }
    }

    private void closeReplaySegment() {
        MuxSink s = replayCur;
        replayCur = null;
        if (s == null) return;
        long dur = s.durationUs();
        if (s.finish() && dur > 0) {
            segments.add(new Segment(s));
        } else {
            //noinspection ResultOfMethodCallIgnored
            s.file.delete();
        }
        pruneSegments();
        updateReplayAvailable();
    }

    private static final long LOW_DISK = 1500L << 20;
    private volatile long replayBytes, replayCapSec = 4 * 3600;

    /** На сколько хватит места: свободное (минус запас 1.5 ГБ) по измеренному расходу; не больше 6 часов. */
    long replayCapacitySec() { return Math.max(replayCapSec, replayAvailableSec()); }

    private void updateCapacity() {
        long total = 0, us = 0;
        for (Segment s : segments) {
            total += s.file.length();
            us += s.durUs;
        }
        replayBytes = total;
        double perSec = us > 60_000_000L ? Math.max(12_000, total / (us / 1e6)) : DcrPrefs.replayVideo() ? 160_000 : 40_000;
        long free = DcrRecordingStore.privateDir(app).getUsableSpace();
        replayCapSec = (long) Math.min(6 * 3600, us / 1e6 + Math.max(0, free - LOW_DISK) / perSec);
    }

    /** Откат хранит весь звонок; старое уходит, только если кончается место (или прошло 6 часов). */
    private void pruneSegments() {
        if (replaySaving) return;
        long total = 0;
        for (Segment s : segments) total += s.durUs;
        boolean low = DcrRecordingStore.privateDir(app).getUsableSpace() < LOW_DISK;
        while (segments.size() > 1 && (total > 6 * 3600_000_000L || low && total > 600_000_000L)) {
            Segment s = segments.remove(0);
            total -= s.durUs;
            //noinspection ResultOfMethodCallIgnored
            s.file.delete();
            low = DcrRecordingStore.privateDir(app).getUsableSpace() < LOW_DISK;
        }
        updateCapacity();
    }

    private void updateReplayAvailable() {
        long total = replayCur != null ? replayCur.durationUs() : 0;
        for (Segment s : segments) total += s.durUs;
        replayAvailableUs = total;
    }

    /** Сохраняет весь «Откат» в один файл. */
    void saveReplay(StopCallback cb) { saveReplay(0, 0, cb); }

    /**
     * Сохраняет кусочек «Отката» в один MP4: длиной {@code lenSec} секунд, который кончается
     * {@code agoSec} секунд назад (0 — у «сейчас»). Так работает перетаскиваемый таймлайн.
     */
    void saveReplay(long lenSec, long agoSec, StopCallback cb) {
        worker.post(() -> {
            if (replaySaving) { postStop(cb, null, "Уже сохраняю…"); return; }
            if (sessionActive) {
                pump();
                feedAac();
                drainEncoder(audioEnc, false);
                drainEncoder(videoEnc, true);
            }
            closeReplaySegment();
            if (replayRecording) requestKeyFrame();
            if (segments.isEmpty()) { postStop(cb, null, "Пока нечего сохранять — откат пишется во время звонка"); return; }
            final List<Segment> snap = new ArrayList<>(segments);
            long total = 0;
            final long[] at = layout(snap);
            total = at[snap.size()];
            long want = lenSec <= 0 ? total : lenSec * 1_000_000L;
            final long endUs = Math.max(0, total - agoSec * 1_000_000L);
            final long startUs = Math.max(0, endUs - want);
            replaySaving = true;
            saveProgress = 0;
            final boolean withVideo = DcrPrefs.replayVideo();
            new Thread(() -> {
                File out = new File(DcrRecordingStore.privateDir(app), makeName("Replay", withVideo ? "mp4" : "m4a"));
                String err = null;
                try {
                    concat(snap, at, startUs, endUs, out, withVideo, p -> saveProgress = p);
                } catch (Throwable t) {
                    DcrLog.e("откат: склейка", t);
                    err = "Не удалось склеить откат: " + t.getMessage();
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                }
                final String fErr = err;
                worker.post(() -> {
                    replaySaving = false;
                    pruneSegments();
                    if (fErr != null) { postStop(cb, null, fErr); return; }
                    new Thread(() -> {
                        DcrRecordingStore.Item item = DcrRecordingStore.export(app, out);
                        DcrLog.i("откат сохранён: " + item.name);
                        postStop(cb, item, null);
                    }, "dcr-export").start();
                });
            }, "dcr-replay-save").start();
        });
    }

    /** Начало каждого сегмента на общей шкале (последний элемент — конец). */
    private static long[] layout(List<Segment> segs) {
        long[] at = new long[segs.size() + 1];
        for (int i = 0; i < segs.size(); i++) {
            Segment s = segs.get(i), n = i + 1 < segs.size() ? segs.get(i + 1) : null;
            long step = n != null ? n.videoUs - s.videoUs : s.durUs;
            // соседние куски одной сессии — точное расстояние; после перезапуска записи — встык
            boolean joined = n == null || Math.abs(n.videoUs - s.endUs) < 2_000_000L;
            at[i + 1] = at[i] + (joined ? step : s.durUs + 50_000L);
        }
        return at;
    }

    /** Склеивает сегменты, оставляя окно [startUs, endUs] времени звонка (с ближайшего ключевого кадра). */
    private static void concat(List<Segment> segs, long[] at0, long startUs, long endUs, File out, boolean withVideo,
                               java.util.function.Consumer<Float> progress) throws Exception {
        long cutUs = Math.max(0, startUs);

        MediaMuxer mux = null;
        int vt = -1, at = -1;
        ByteBuffer buf = ByteBuffer.allocateDirect(4 * 1024 * 1024);
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        long base = -1, lastV = -1, lastA = -1;
        int written = 0;
        try {
            for (int k = 0; k < segs.size(); k++) {
                Segment s = segs.get(k);
                if (at0[k] > endUs) break;                 // дальше — уже за концом окна
                if (at0[k + 1] < cutUs) continue;
                MediaExtractor ex = new MediaExtractor();
                try {
                    ex.setDataSource(s.file.getAbsolutePath());
                    int vi = -1, ai = -1;
                    for (int i = 0; i < ex.getTrackCount(); i++) {
                        String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                        if (mime == null) continue;
                        if (mime.startsWith("video/") && vi < 0) vi = i;
                        if (mime.startsWith("audio/") && ai < 0) ai = i;
                    }
                    if (vi < 0 || ai < 0) continue;
                    if (mux == null) {
                        mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                        if (withVideo) vt = mux.addTrack(ex.getTrackFormat(vi));
                        at = mux.addTrack(ex.getTrackFormat(ai));
                        mux.start();
                    }
                    ex.selectTrack(vi);
                    ex.selectTrack(ai);
                    long firstV = -1, firstA = -1;
                    while (true) {
                        buf.clear();
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) break;
                        boolean isV = ex.getSampleTrackIndex() == vi;
                        boolean sync = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                        long t = ex.getSampleTime();
                        // меткам файла верим только относительно первого кадра дорожки, начало — своё
                        if (isV && firstV < 0) firstV = t;
                        if (!isV && firstA < 0) firstA = t;
                        long g = at0[k] + (isV ? t - firstV : t - firstA + s.audioUs - s.videoUs);
                        if (g > endUs + 200_000L) break;    // за концом окна — на следующий сегмент
                        if (base < 0) {
                            if (g < cutUs || !isV || !sync) { ex.advance(); continue; }
                            base = g;
                        }
                        long pts = g - base;
                        if (isV && progress != null && endUs > base) progress.accept(Math.min(1f, pts / (float) (endUs - base)));
                        if (pts >= 0 && pts > (isV ? lastV : lastA)) {
                            bi.set(0, size, pts, isV && sync ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                            if (!isV || withVideo) mux.writeSampleData(isV ? vt : at, buf, bi);
                            if (isV) lastV = pts; else lastA = pts;
                            written++;
                        }
                        ex.advance();
                    }
                } finally {
                    ex.release();
                }
            }
            if (mux == null || written == 0) throw new IllegalStateException("нет кадров");
            mux.stop();
        } finally {
            if (mux != null) {
                try { mux.release(); } catch (Throwable ignored) { }
            }
        }
    }

    /** Вырезает кусок готовой записи (мс) в новый файл рядом; без пережатия, с ближайшего ключевого кадра. */
    static void trim(File src, long fromMs, long toMs, File out) throws Exception {
        Segment s = new Segment(src, toMs * 1000L);
        concat(java.util.Collections.singletonList(s), new long[]{0, s.durUs + 1_000_000L}, fromMs * 1000L, toMs * 1000L, out, true, null);
    }

    /** Удалить накопленный откат (кнопка в «Ещё»). */
    void clearReplay(Runnable done) {
        worker.post(() -> {
            if (!replaySaving) {
                if (replayCur != null) {
                    replayCur.finish();
                    //noinspection ResultOfMethodCallIgnored
                    replayCur.file.delete();
                    replayCur = null;
                }
                cleanupReplayDir();
                if (replayRecording) requestKeyFrame();
            }
            if (done != null) main.post(done);
        });
    }
}
