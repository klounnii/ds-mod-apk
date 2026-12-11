package com.dcr.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.View;
import android.view.Window;

import com.dcr.core.DcrPcm;
import com.dcr.core.DcrRingBuffer;
import com.dcr.core.DcrWavWriter;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/**
 * Порт DCRRecorderEngine.m.
 *  - «Войс» (WAV 48 кГц стерео): собеседники + твой микрофон из хуков AudioTrack/AudioRecord.
 *  - «Экран + войс» (MP4 H.264 + AAC): кадры окна Discord снимаются внутри процесса через PixelCopy
 *    (без MediaProjection и системного диалога — как iOS-версия рисует UIWindow без ReplayKit),
 *    звук звонка подмешивается из тех же хуков.
 */
final class DcrRecorderEngine {
    static final int MODE_NONE = 0;
    static final int MODE_VOICE = 1;
    static final int MODE_SCREEN = 2;

    private static final int CHUNK_FRAMES = 960; // 20 мс при 48 кГц
    private static final int CHUNK_SAMPLES = CHUNK_FRAMES * DcrPcm.TARGET_CHANNELS;
    private static final int VIDEO_FPS = 20;
    private static final int VIDEO_MAX_SIDE = 1280;
    private static final long AUDIO_LATENCY_FRAMES = DcrPcm.TARGET_SAMPLE_RATE / 10; // 100 мс

    interface StartCallback {
        void done(String error);
    }

    interface StopCallback {
        void done(DcrRecordingStore.Item item, String error);
    }

    private static final DcrRecorderEngine INSTANCE = new DcrRecorderEngine();

    static DcrRecorderEngine get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;

    private volatile int mode = MODE_NONE;
    private volatile long startElapsedMs;
    private volatile String activeFileName;
    volatile boolean includeMicrophone = true;

    private Context appContext;
    private File currentFile;
    private final DcrWavWriter wav = new DcrWavWriter();
    private long tickCounter;

    private final short[] remoteBuf = new short[CHUNK_SAMPLES];
    private final short[] micBuf = new short[CHUNK_SAMPLES];
    private final short[] mixedBuf = new short[CHUNK_SAMPLES];

    /* Экран + войс */
    private MediaCodec videoEnc;
    private MediaCodec audioEnc;
    private Surface inputSurface;
    private MediaMuxer muxer;
    private int videoTrack = -1;
    private int audioTrack = -1;
    private boolean muxerStarted;
    private final ArrayList<Pending> pending = new ArrayList<>();
    private long startNanos;
    private long writtenAudioFrames;
    private int videoW, videoH;
    private volatile boolean frameInFlight;
    private Bitmap captureBitmap;
    private volatile long firstPostNs;
    private long videoPtsOffsetUs = Long.MIN_VALUE;
    private boolean audioInputDone, audioOutDone, videoOutDone;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private static final class Pending {
        final boolean video;
        final byte[] data;
        final MediaCodec.BufferInfo info;

        Pending(boolean video, byte[] data, MediaCodec.BufferInfo info) {
            this.video = video;
            this.data = data;
            this.info = info;
        }
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                if (mode == MODE_VOICE) {
                    drainAudioToWav();
                } else if (mode == MODE_SCREEN) {
                    feedAudio(false);
                    drainEncoder(audioEnc, false, 0);
                    drainEncoder(videoEnc, true, 0);
                }
            } catch (Throwable t) {
                DcrLog.e("poll", t);
            }
            if (mode != MODE_NONE) worker.postDelayed(this, 10);
        }
    };

    private final Runnable captureRunnable = new Runnable() {
        @Override
        public void run() {
            if (mode != MODE_SCREEN) return;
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

    int activeMode() {
        return mode;
    }

    boolean isRecording() {
        return mode != MODE_NONE;
    }

    long elapsedSeconds() {
        if (mode == MODE_NONE) return 0;
        return (SystemClock.elapsedRealtime() - startElapsedMs) / 1000L;
    }

    String activeFileName() {
        return activeFileName;
    }

    private static String makeName(String prefix, String ext) {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        return prefix + "_" + stamp + "." + ext;
    }

    private void postStart(StartCallback cb, String error) {
        main.post(() -> {
            if (cb != null) cb.done(error);
        });
    }

    private void postStop(StopCallback cb, DcrRecordingStore.Item item, String error) {
        main.post(() -> {
            if (cb != null) cb.done(item, error);
        });
    }

    /* ============================ Только войс (WAV) ============================ */

    void startVoice(Context ctx, StartCallback cb) {
        final Context app = ctx.getApplicationContext();
        worker.post(() -> {
            if (mode != MODE_NONE) {
                postStart(cb, "Запись уже идёт");
                return;
            }
            File f = new File(DcrRecordingStore.privateDir(app), makeName("Voice", "wav"));
            if (!wav.open(f, DcrPcm.TARGET_SAMPLE_RATE, DcrPcm.TARGET_CHANNELS)) {
                postStart(cb, "Не удалось создать WAV-файл");
                return;
            }
            appContext = app;
            currentFile = f;
            activeFileName = f.getName();
            tickCounter = 0;
            startElapsedMs = SystemClock.elapsedRealtime();
            mode = MODE_VOICE;
            DcrAudioHook.setRecordingActive(true);
            worker.removeCallbacks(pollRunnable);
            worker.postDelayed(pollRunnable, 10);
            postStart(cb, null);
        });
    }

    private void drainAudioToWav() {
        DcrRingBuffer r = DcrAudioHook.remoteRing();
        DcrRingBuffer m = DcrAudioHook.micRing();
        while (true) {
            int availMax = Math.max(r.availableRead(), m.availableRead());
            if (availMax < CHUNK_SAMPLES) break;
            int nR = r.read(remoteBuf, 0, CHUNK_SAMPLES);
            int nM = m.read(micBuf, 0, CHUNK_SAMPLES);
            int n = Math.max(nR, nM);
            if (n == 0) break;
            DcrPcm.mix(remoteBuf, nR, micBuf, nM, includeMicrophone, mixedBuf, n);
            wav.writeSamples(mixedBuf, 0, n);
        }
        if (++tickCounter % 100 == 0) wav.flushHeader();
    }

    /** Добирает остаток (меньше одного чанка) при остановке. */
    private void drainAudioTailToWav() {
        drainAudioToWav();
        DcrRingBuffer r = DcrAudioHook.remoteRing();
        DcrRingBuffer m = DcrAudioHook.micRing();
        int nR = r.read(remoteBuf, 0, CHUNK_SAMPLES);
        int nM = m.read(micBuf, 0, CHUNK_SAMPLES);
        int n = Math.max(nR, nM);
        if (n > 0) {
            DcrPcm.mix(remoteBuf, nR, micBuf, nM, includeMicrophone, mixedBuf, n);
            wav.writeSamples(mixedBuf, 0, n);
        }
    }

    /* ======================= Экран + войс (PixelCopy + MediaCodec) ======================= */

    void startScreen(Activity activity, StartCallback cb) {
        main.post(() -> {
            if (activity == null || activity.isFinishing()) {
                if (cb != null) cb.done("Окно Discord не найдено");
                return;
            }
            View decor = activity.getWindow().getDecorView();
            int w = decor.getWidth();
            int h = decor.getHeight();
            if (w <= 0 || h <= 0) {
                DisplayMetrics dm = activity.getResources().getDisplayMetrics();
                w = dm.widthPixels;
                h = dm.heightPixels;
            }
            int longSide = Math.max(w, h);
            if (longSide > VIDEO_MAX_SIDE) {
                double k = (double) VIDEO_MAX_SIDE / longSide;
                w = (int) Math.round(w * k);
                h = (int) Math.round(h * k);
            }
            // Многие аппаратные H.264-энкодеры требуют кратности 16.
            w = Math.max(160, (w / 16) * 16);
            h = Math.max(160, (h / 16) * 16);
            final int vw = w;
            final int vh = h;
            final Context app = activity.getApplicationContext();

            worker.post(() -> {
                if (mode != MODE_NONE) {
                    postStart(cb, "Запись уже идёт");
                    return;
                }
                File f = new File(DcrRecordingStore.privateDir(app), makeName("Screen", "mp4"));
                try {
                    setupScreenPipeline(f, vw, vh);
                } catch (Throwable t) {
                    DcrLog.e("setup MP4", t);
                    releaseScreen();
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    postStart(cb, "Не удалось запустить H.264/AAC-энкодер: " + t.getMessage());
                    return;
                }
                appContext = app;
                currentFile = f;
                activeFileName = f.getName();
                startElapsedMs = SystemClock.elapsedRealtime();
                mode = MODE_SCREEN;
                DcrAudioHook.setRecordingActive(true);
                worker.removeCallbacks(pollRunnable);
                worker.postDelayed(pollRunnable, 10);
                main.post(() -> {
                    main.removeCallbacks(captureRunnable);
                    main.post(captureRunnable);
                    if (cb != null) cb.done(null);
                });
            });
        });
    }

    private void setupScreenPipeline(File out, int w, int h) throws Exception {
        MediaFormat vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
        vf.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        vf.setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000);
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
        af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_SAMPLES * 2 * 4);
        audioEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        audioEnc.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        audioEnc.start();

        muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        videoTrack = -1;
        audioTrack = -1;
        muxerStarted = false;
        pending.clear();
        videoW = w;
        videoH = h;
        writtenAudioFrames = 0;
        firstPostNs = 0;
        videoPtsOffsetUs = Long.MIN_VALUE;
        audioInputDone = audioOutDone = videoOutDone = false;
        frameInFlight = false;
        captureBitmap = null;
        startNanos = System.nanoTime();
    }

    /** Главный поток: снимает текущее окно Discord в bitmap (без нашей плавающей кнопки — она в отдельном окне). */
    private void captureFrame() {
        if (frameInFlight) return;
        Activity a = DcrOverlay.currentActivity();
        if (a == null) return;
        final Window win = a.getWindow();
        View decor = win.peekDecorView();
        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0 || !decor.isAttachedToWindow()) return;

        int dw = decor.getWidth();
        int dh = decor.getHeight();
        float scale = Math.min((float) videoW / dw, (float) videoH / dh);
        int bw = Math.max(2, Math.round(dw * scale));
        int bh = Math.max(2, Math.round(dh * scale));
        if (captureBitmap == null || captureBitmap.getWidth() != bw || captureBitmap.getHeight() != bh) {
            captureBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        }
        final Bitmap bmp = captureBitmap;
        frameInFlight = true;

        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PixelCopy.request(win, bmp, result -> {
                    if (result == PixelCopy.SUCCESS) drawFrame(bmp);
                    frameInFlight = false;
                }, worker);
            } catch (IllegalArgumentException e) {
                frameInFlight = false; // окно ещё не готово
            }
        } else {
            Canvas c = new Canvas(bmp);
            c.scale((float) bw / dw, (float) bh / dh);
            decor.draw(c);
            worker.post(() -> {
                drawFrame(bmp);
                frameInFlight = false;
            });
        }
    }

    /** Рабочий поток: рисует кадр во входную поверхность H.264-энкодера (по центру, с чёрными полями). */
    private void drawFrame(Bitmap bmp) {
        if (mode != MODE_SCREEN || inputSurface == null) return;
        try {
            Canvas c = inputSurface.lockHardwareCanvas();
            try {
                c.drawColor(Color.BLACK);
                c.drawBitmap(bmp, (videoW - bmp.getWidth()) / 2f, (videoH - bmp.getHeight()) / 2f, paint);
            } finally {
                inputSurface.unlockCanvasAndPost(c);
            }
            if (firstPostNs == 0) firstPostNs = System.nanoTime();
        } catch (Throwable t) {
            DcrLog.e("drawFrame", t);
        }
    }

    /**
     * Кормит AAC-энкодер миксом собеседников и микрофона. Если звука нет (никто не в войсе),
     * добивает тишиной по реальному времени, чтобы видео и звук не разъезжались.
     */
    private void feedAudio(boolean flush) {
        if (audioEnc == null || audioInputDone) return;
        DcrRingBuffer r = DcrAudioHook.remoteRing();
        DcrRingBuffer m = DcrAudioHook.micRing();
        long elapsedFrames = (System.nanoTime() - startNanos) * DcrPcm.TARGET_SAMPLE_RATE / 1_000_000_000L;
        long target = flush ? elapsedFrames : elapsedFrames - AUDIO_LATENCY_FRAMES;

        for (int guard = 0; guard < 64; guard++) {
            int availFrames = Math.max(r.availableRead(), m.availableRead()) / DcrPcm.TARGET_CHANNELS;
            long behind = target - writtenAudioFrames;
            int frames;
            if (availFrames >= CHUNK_FRAMES || behind >= CHUNK_FRAMES) {
                frames = CHUNK_FRAMES;
            } else if (flush && availFrames > 0) {
                frames = availFrames;
            } else {
                break;
            }

            int idx = audioEnc.dequeueInputBuffer(0);
            if (idx < 0) break;
            ByteBuffer in = audioEnc.getInputBuffer(idx);
            if (in == null) break;
            in.clear();
            frames = Math.min(frames, in.capacity() / (DcrPcm.TARGET_CHANNELS * 2));
            int samples = frames * DcrPcm.TARGET_CHANNELS;

            int nR = r.read(remoteBuf, 0, samples);
            int nM = m.read(micBuf, 0, samples);
            DcrPcm.mix(remoteBuf, nR, micBuf, nM, includeMicrophone, mixedBuf, samples);
            in.order(ByteOrder.nativeOrder()).asShortBuffer().put(mixedBuf, 0, samples);

            long pts = writtenAudioFrames * 1_000_000L / DcrPcm.TARGET_SAMPLE_RATE;
            audioEnc.queueInputBuffer(idx, 0, samples * 2, pts, 0);
            writtenAudioFrames += frames;
        }
    }

    private long normalizeVideoPts(long rawUs) {
        if (videoPtsOffsetUs == Long.MIN_VALUE) {
            long post = firstPostNs != 0 ? firstPostNs : System.nanoTime();
            long expectedUs = (post - startNanos) / 1000L;
            long nominal = startNanos / 1000L;
            // Обычно таймстемпы поверхности = System.nanoTime(); если нет — привязываемся к первому кадру.
            videoPtsOffsetUs = Math.abs(rawUs - nominal - expectedUs) < 5_000_000L ? nominal : rawUs - expectedUs;
        }
        return Math.max(0L, rawUs - videoPtsOffsetUs);
    }

    private void drainEncoder(MediaCodec enc, boolean video, long timeoutUs) {
        if (enc == null) return;
        if (video ? videoOutDone : audioOutDone) return;
        while (true) {
            int idx;
            try {
                idx = enc.dequeueOutputBuffer(info, timeoutUs);
            } catch (IllegalStateException e) {
                return;
            }
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = enc.getOutputFormat();
                if (video && videoTrack < 0) videoTrack = muxer.addTrack(f);
                if (!video && audioTrack < 0) audioTrack = muxer.addTrack(f);
                maybeStartMuxer();
                continue;
            }
            if (idx < 0) continue;

            ByteBuffer out = enc.getOutputBuffer(idx);
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (!config && info.size > 0 && out != null) {
                long pts = video ? normalizeVideoPts(info.presentationTimeUs) : info.presentationTimeUs;
                MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                bi.set(0, info.size, pts, info.flags & ~MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                out.position(info.offset);
                out.limit(info.offset + info.size);
                if (muxerStarted) {
                    muxer.writeSampleData(video ? videoTrack : audioTrack, out.slice(), bi);
                } else if (pending.size() < 4000) {
                    byte[] copy = new byte[info.size];
                    out.get(copy);
                    pending.add(new Pending(video, copy, bi));
                }
            }
            enc.releaseOutputBuffer(idx, false);
            if (eos) {
                if (video) videoOutDone = true; else audioOutDone = true;
                return;
            }
        }
    }

    private void maybeStartMuxer() {
        if (muxerStarted || videoTrack < 0 || audioTrack < 0) return;
        muxer.start();
        muxerStarted = true;
        for (Pending p : pending) {
            muxer.writeSampleData(p.video ? videoTrack : audioTrack, ByteBuffer.wrap(p.data), p.info);
        }
        pending.clear();
    }

    /** @return null при успехе, иначе текст ошибки. */
    private String finishScreen() {
        String err = null;
        try {
            feedAudio(true);
            for (int i = 0; i < 100 && !audioInputDone; i++) {
                int idx = audioEnc.dequeueInputBuffer(10_000);
                if (idx >= 0) {
                    long pts = writtenAudioFrames * 1_000_000L / DcrPcm.TARGET_SAMPLE_RATE;
                    audioEnc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    audioInputDone = true;
                } else {
                    drainEncoder(audioEnc, false, 0);
                }
            }
            videoEnc.signalEndOfInputStream();
            for (int i = 0; i < 300 && !(videoOutDone && audioOutDone); i++) {
                drainEncoder(videoEnc, true, 10_000);
                drainEncoder(audioEnc, false, 10_000);
            }
            if (muxerStarted) {
                muxer.stop();
            } else {
                err = "Не удалось снять ни одного кадра экрана";
            }
        } catch (Throwable t) {
            DcrLog.e("finish MP4", t);
            err = "Не удалось завершить запись MP4: " + t.getMessage();
        } finally {
            releaseScreen();
        }
        return err;
    }

    private void releaseScreen() {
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
        if (muxer != null) {
            try { muxer.release(); } catch (Throwable ignored) { }
        }
        videoEnc = null;
        audioEnc = null;
        inputSurface = null;
        muxer = null;
        muxerStarted = false;
        pending.clear();
        captureBitmap = null;
    }

    /* ================================ Стоп ================================ */

    void stop(StopCallback cb) {
        main.post(() -> {
            main.removeCallbacks(captureRunnable);
            worker.post(() -> stopOnWorker(cb));
        });
    }

    private void stopOnWorker(StopCallback cb) {
        int m = mode;
        if (m == MODE_NONE) {
            postStop(cb, null, "Запись не активна");
            return;
        }
        DcrAudioHook.setRecordingActive(false);
        worker.removeCallbacks(pollRunnable);
        File f = currentFile;
        String err = null;

        if (m == MODE_VOICE) {
            drainAudioTailToWav();
            if (!wav.close()) err = "Не удалось дописать WAV-файл";
        } else {
            err = finishScreen();
        }

        mode = MODE_NONE;
        currentFile = null;
        activeFileName = null;

        if (err != null) {
            if (m == MODE_SCREEN && f != null) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            postStop(cb, null, err);
            return;
        }
        DcrRecordingStore.Item item = DcrRecordingStore.export(appContext, f);
        postStop(cb, item, null);
    }
}
