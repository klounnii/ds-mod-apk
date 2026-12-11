package com.dcr.hook;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.dcr.core.DcrVoiceFx;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static com.dcr.hook.DcrUi.*;

/**
 * Главное меню в стиле iOS-версии: шторка «klounnii» с вкладками Запись / Голос / Звуки / Ещё,
 * карточки «Записать звонок», «В войсе», «Окно войса», «Откат», «Сохранённые записи».
 */
final class DcrSheet {
    private DcrSheet() {}

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int lastTab;
    private static Dialog openMain;
    private static Runnable soundsChanged;

    static final String[] FX_DESC = {
            "обычный голос", "низкий + эхо", "низкий + перегруз", "высокий, гелий",
            "металлический", "как по рации", "многократное эхо", "громко, earrape"};

    /* =============================== каркас шторки =============================== */

    static final class Frame {
        final Activity activity;
        final Dialog dialog;
        final LinearLayout sheet;
        final LinearLayout extra;
        final LinearLayout body;
        final List<Runnable> updaters = new ArrayList<>();
        private final Runnable ticker;

        Frame(Activity a, View tile, String title, String subtitle) {
            activity = a;
            Context c = a;
            dialog = new Dialog(a, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
            sheet = vbox(c);
            float r = dp(c, 28);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(BG);
            bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            sheet.setBackground(bg);
            sheet.setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 18));

            LinearLayout grab = vbox(c);
            View handle = new View(c);
            handle.setBackground(round(0xFF3F4147, dp(c, 3)));
            LinearLayout.LayoutParams hp = lpMargins(dp(c, 40), dp(c, 5), 0, 0, 0, dp(c, 14));
            hp.gravity = Gravity.CENTER_HORIZONTAL;
            grab.addView(handle, hp);

            LinearLayout header = hbox(c);
            if (tile != null) header.addView(tile);
            LinearLayout texts = vbox(c);
            texts.setPadding(tile != null ? dp(c, 12) : dp(c, 4), 0, dp(c, 8), 0);
            TextView t = text(c, title, 21, TEXT, true);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            texts.addView(t);
            if (subtitle != null) {
                TextView s = text(c, subtitle, 13, TEXT2, false);
                s.setPadding(0, dp(c, 5), 0, 0);
                texts.addView(s);
            }
            header.addView(texts, weight(1));
            FrameLayout close = new FrameLayout(c);
            close.setBackground(pressable(round(0xFF2B2D31, dp(c, 18)), dp(c, 18)));
            IconView x = new IconView(c, IconView.CLOSE, 0xFFB5BAC1);
            FrameLayout.LayoutParams xp = new FrameLayout.LayoutParams(dp(c, 14), dp(c, 14), Gravity.CENTER);
            close.addView(x, xp);
            close.setOnClickListener(v -> dialog.dismiss());
            header.addView(close, lp(dp(c, 36), dp(c, 36)));
            grab.addView(header);
            sheet.addView(grab);
            enableSwipeDown(grab);

            extra = vbox(c);
            sheet.addView(extra, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(c, 16), 0, 0));

            int screenH = c.getResources().getDisplayMetrics().heightPixels;
            MaxScroll scroll = new MaxScroll(c, (int) (screenH * 0.72f));
            body = vbox(c);
            body.setPadding(0, dp(c, 4), 0, 0);
            scroll.addView(body);
            sheet.addView(scroll);

            dialog.setContentView(sheet);
            ticker = new Runnable() {
                @Override
                public void run() {
                    if (!dialog.isShowing()) return;
                    runUpdaters();
                    main.postDelayed(this, 500);
                }
            };
        }

        void runUpdaters() {
            for (Runnable u : new ArrayList<>(updaters)) {
                try {
                    u.run();
                } catch (Throwable t) {
                    DcrLog.e("ui update", t);
                }
            }
        }

        void show() {
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setGravity(Gravity.BOTTOM);
                w.setWindowAnimations(android.R.style.Animation_InputMethod);
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setDimAmount(0.55f);
            }
            dialog.setCanceledOnTouchOutside(true);
            try {
                dialog.show();
            } catch (Throwable t) {
                DcrLog.e("sheet show", t);
                return;
            }
            if (w != null) w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            runUpdaters();
            main.postDelayed(ticker, 500);
        }

        void dismiss() {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
                // окно уже снято
            }
        }

        /** Потянуть шторку вниз за «ручку» — закрыть, как в iOS. */
        private void enableSwipeDown(View grab) {
            final float[] downY = new float[1];
            grab.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY[0] = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        sheet.setTranslationY(Math.max(0, e.getRawY() - downY[0]));
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dy = e.getRawY() - downY[0];
                        if (dy > Math.max(dp(activity, 110), sheet.getHeight() * 0.22f)) {
                            dismiss();
                        } else {
                            ValueAnimator an = ValueAnimator.ofFloat(sheet.getTranslationY(), 0);
                            an.setDuration(160);
                            an.addUpdateListener(x -> sheet.setTranslationY((Float) x.getAnimatedValue()));
                            an.start();
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            });
        }
    }

    static String mmss(long sec) {
        if (sec < 0) sec = 0;
        if (sec >= 3600) return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60);
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    private static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    private static Activity top(Activity fallback) {
        Activity a = DcrOverlay.currentActivity();
        return a != null ? a : fallback;
    }

    /* ================================ главное меню ================================ */

    static void show(Activity a) {
        if (a == null || a.isFinishing()) return;
        if (openMain != null && openMain.isShowing()) return;
        Frame f = new Frame(a, tile(a, Color.BLACK, IconView.LOGO, Color.WHITE, 48),
                "klounnii", "запись · голос · звуки · логи");
        openMain = f.dialog;

        // Сегментированные вкладки.
        LinearLayout seg = hbox(a);
        seg.setBackground(round(SEGMENT, dp(a, 16)));
        int sp = dp(a, 4);
        seg.setPadding(sp, sp, sp, sp);
        String[] names = {"Запись", "Голос", "Звуки", "Ещё"};
        int[] icons = {IconView.TARGET, IconView.WAVE, IconView.NOTE, IconView.MORE};
        List<LinearLayout> tabViews = new ArrayList<>();
        List<IconView> tabIcons = new ArrayList<>();
        List<TextView> tabLabels = new ArrayList<>();
        TextView badge = text(a, "", 11, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(round(RED, dp(a, 9)));
        badge.setMinWidth(dp(a, 18));
        badge.setPadding(dp(a, 5), 0, dp(a, 5), 0);
        badge.setVisibility(View.GONE);

        final Runnable[] select = new Runnable[1];
        final int[] current = {lastTab};
        for (int i = 0; i < names.length; i++) {
            FrameLayout cell = new FrameLayout(a);
            LinearLayout tab = hbox(a);
            tab.setGravity(Gravity.CENTER);
            tab.setMinimumHeight(dp(a, 40));
            tab.setPadding(dp(a, 4), dp(a, 8), dp(a, 4), dp(a, 8));
            IconView iv = new IconView(a, icons[i], TEXT);
            tab.addView(iv, lpMargins(dp(a, 15), dp(a, 15), 0, 0, dp(a, 6), 0));
            TextView tl = text(a, names[i], 14, TEXT, true);
            tl.setSingleLine(true);
            tab.addView(tl);
            cell.addView(tab, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i == names.length - 1) {
                FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(a, 18), Gravity.TOP | Gravity.END);
                bp.setMargins(0, -dp(a, 2), dp(a, 2), 0);
                cell.addView(badge, bp);
                cell.setClipChildren(false);
            }
            final int idx = i;
            tab.setOnClickListener(v -> {
                current[0] = idx;
                lastTab = idx;
                select[0].run();
            });
            seg.addView(cell, weight(1));
            tabViews.add(tab);
            tabIcons.add(iv);
            tabLabels.add(tl);
        }
        seg.setClipChildren(false);
        f.extra.addView(seg, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, dp(a, 12)));

        select[0] = () -> {
            for (int i = 0; i < tabViews.size(); i++) {
                boolean on = i == current[0];
                tabViews.get(i).setBackground(on ? round(Color.WHITE, dp(a, 12)) : null);
                tabIcons.get(i).setColor(on ? Color.BLACK : TEXT);
                tabLabels.get(i).setTextColor(on ? Color.BLACK : TEXT);
            }
            f.updaters.clear();
            f.body.removeAllViews();
            soundsChanged = null;
            switch (current[0]) {
                case 1: buildVoiceTab(f); break;
                case 2: buildSoundsTab(f); break;
                case 3: buildMoreTab(f); break;
                default: buildRecordTab(f); break;
            }
            f.runUpdaters();
        };
        select[0].run();

        f.dialog.setOnDismissListener(d -> {
            if (openMain == f.dialog) openMain = null;
            soundsChanged = null;
        });
        f.show();

        // Бейдж «Ещё» — сколько записей сохранено.
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            int n = DcrRecordingStore.list(app, DcrRecorderEngine.get().activeFileName()).size();
            main.post(() -> {
                if (n > 0) {
                    badge.setText(n > 99 ? "99+" : String.valueOf(n));
                    badge.setVisibility(View.VISIBLE);
                }
            });
        }, "dcr-count").start();
    }

    static void onSoundsChanged() {
        if (soundsChanged != null) soundsChanged.run();
    }

    /* ================================ вкладка «Запись» ================================ */

    private static void buildRecordTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        DcrRecorderEngine eng = DcrRecorderEngine.get();

        // Статус: хук / голоса / микрофон.
        LinearLayout chips = hbox(a);
        TextView hook = statusChip(a, "Хук", GREEN);
        TextView voices = statusChip(a, "Голоса —", YELLOW);
        TextView mic = statusChip(a, "Микрофон —", YELLOW);
        chips.addView(hook, lpMargins(-2, -2, 0, 0, dp(a, 8), 0));
        chips.addView(voices, lpMargins(-2, -2, 0, 0, dp(a, 8), 0));
        chips.addView(mic);
        body.addView(chips, lpMargins(-1, -2, 0, 0, 0, dp(a, 12)));
        f.updaters.add(() -> {
            DcrAudioHook.Stats st = DcrAudioHook.getStats();
            setStatus(hook, "Хук", st.hooksInstalled ? GREEN : RED);
            boolean r = DcrAudioHook.isRemoteActive();
            setStatus(voices, r ? "Голоса " + st.lastRemoteSampleRate / 1000 + " кГц" : "Голоса —", r ? GREEN : YELLOW);
            boolean m = DcrAudioHook.isMicActive();
            setStatus(mic, m ? "Микрофон ✓" : "Микрофон —", m ? GREEN : YELLOW);
        });

        // Записать звонок (MP4).
        LinearLayout recCard = card(a);
        Row rec = row(a, tile(a, RED, IconView.RECORD, Color.WHITE, 46), "Записать звонок",
                "MP4 как на ПК: все демки, участники, кто говорит, дата и время", chevron(a));
        recCard.addView(rec.root);
        recCard.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        recCard.setOnClickListener(v -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                stopAndShow(a);
            } else if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                toast(a, "Сейчас идёт запись звука — останови её во вкладке «Ещё»");
            } else {
                eng.startScreen(a, err -> {
                    DcrOverlay.refreshPills();
                    if (err != null) message(top(a), "Не получилось начать запись", err);
                    else toast(a, "Запись пошла — кнопка REC покажет время");
                });
                f.dismiss();
            }
        });
        body.addView(recCard, cardLp(a));
        f.updaters.add(() -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                rec.title.setText("Идёт запись · " + mmss(eng.elapsedSeconds()));
                rec.subtitle.setText("Нажми, чтобы остановить и сохранить MP4");
                rec.title.setTextColor(RED);
            } else {
                rec.title.setText("Записать звонок");
                rec.subtitle.setText("MP4 как на ПК: все демки, участники, кто говорит, дата и время");
                rec.title.setTextColor(TEXT);
            }
        });

        // В войсе.
        body.addView(sectionHeader(a, "В войсе"));
        LinearLayout voiceCard = card(a);
        TextView vTitle = text(a, "", 15, TEXT, true);
        TextView vText = text(a, "", 14, TEXT2, false);
        vText.setLineSpacing(0, 1.15f);
        LinearLayout people = vbox(a);
        TextView pRemote = text(a, "", 14, TEXT, false);
        TextView pMe = text(a, "", 14, TEXT, false);
        people.addView(pRemote, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));
        people.addView(pMe, lpMargins(-1, -2, 0, dp(a, 8), 0, 0));
        voiceCard.addView(vTitle);
        voiceCard.addView(vText);
        voiceCard.addView(people);
        body.addView(voiceCard, cardLp(a));
        f.updaters.add(() -> {
            long cs = eng.callSeconds();
            if (cs <= 0 && !DcrAudioHook.isCallActive()) {
                vTitle.setVisibility(View.GONE);
                people.setVisibility(View.GONE);
                vText.setText("Ты не в войсе. Зайди — тут будет видно, что звонок идёт, сколько он длится и кто сейчас говорит.");
                vText.setTextColor(TEXT2);
            } else {
                vTitle.setVisibility(View.VISIBLE);
                people.setVisibility(View.VISIBLE);
                setStatus(vTitle, "В войсе · " + mmss(cs), GREEN);
                vText.setText("Звук канала и твой микрофон ловятся — откат и запись работают.");
                boolean rs = DcrAudioHook.isRemoteSpeaking();
                boolean ms = DcrAudioHook.isMicSpeaking();
                setStatus(pRemote, "Собеседники — " + (rs ? "говорят" : "тишина"), rs ? GREEN : TEXT3);
                setStatus(pMe, "Ты — " + (ms ? "говоришь" : "молчишь")
                        + (DcrAudioHook.getVoiceFxPreset() != DcrVoiceFx.PRESET_OFF
                        ? " · " + DcrVoiceFx.presetNameRu(DcrAudioHook.getVoiceFxPreset()) : ""), ms ? GREEN : TEXT3);
            }
        });

        // Окно войса.
        LinearLayout winCard = card(a);
        Switch winSw = toggle(a, DcrPrefs.voiceWindow());
        Row win = row(a, tile(a, Color.WHITE, IconView.WINDOW, Color.BLACK, 46), "Окно войса",
                "Откроется само, когда выйдешь из Discord во время звонка", winSw);
        winCard.addView(win.root);
        winSw.setOnCheckedChangeListener((b, on) -> {
            DcrPrefs.setVoiceWindow(on);
            if (on && !DcrVoiceWindow.canDraw(a)) requestOverlayPermission(a);
            f.runUpdaters();
        });
        winCard.setOnClickListener(v -> {
            if (DcrPrefs.voiceWindow() && !DcrVoiceWindow.canDraw(a)) requestOverlayPermission(a);
            else winSw.toggle();
        });
        body.addView(winCard, cardLp(a));
        f.updaters.add(() -> {
            if (DcrPrefs.voiceWindow() && !DcrVoiceWindow.canDraw(a)) {
                win.subtitle.setText("Нужно разрешение «Поверх других окон» — нажми сюда");
                win.subtitle.setTextColor(YELLOW);
            } else {
                win.subtitle.setText("Откроется само, когда выйдешь из Discord во время звонка");
                win.subtitle.setTextColor(TEXT2);
            }
        });

        // Откат.
        body.addView(replayCard(f), cardLp(a));

        // Сохранённые записи.
        body.addView(savedCard(a), cardLp(a));
    }

    static LinearLayout replayCard(Frame f) {
        Activity a = f.activity;
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        LinearLayout card = card(a);
        Row head = row(a, tile(a, YELLOW, IconView.HISTORY, Color.BLACK, 46), "Откат",
                "пишется само во время звонка, до 45 мин · видео как на ПК", null);
        card.addView(head.root);

        LinearLayout sliderRow = hbox(a);
        SeekBar bar = new SeekBar(a);
        bar.setMax(REPLAY_STEPS_LEN - 1);
        bar.setProgressTintList(ColorStateList.valueOf(YELLOW));
        bar.setThumbTintList(ColorStateList.valueOf(YELLOW));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF4E5058));
        sliderRow.addView(bar, weight(1));
        TextView value = text(a, "", 16, YELLOW, true);
        value.setGravity(Gravity.END);
        value.setMinWidth(dp(a, 64));
        sliderRow.addView(value);
        card.addView(sliderRow, lpMargins(-1, -2, -dp(a, 6), dp(a, 14), 0, 0));

        LinearLayout chips = hbox(a);
        List<TextView> chipViews = new ArrayList<>();
        for (int i = 0; i < DcrPrefs.REPLAY_STEPS.length; i++) {
            int m = DcrPrefs.REPLAY_STEPS[i];
            TextView c = text(a, String.valueOf(m), 14, TEXT, true);
            c.setGravity(Gravity.CENTER);
            c.setMinHeight(dp(a, 34));
            LinearLayout.LayoutParams p = weight(1);
            p.setMargins(i == 0 ? 0 : dp(a, 4), 0, i == DcrPrefs.REPLAY_STEPS.length - 1 ? 0 : dp(a, 4), 0);
            chips.addView(c, p);
            chipViews.add(c);
        }
        card.addView(chips, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));

        TextView status = text(a, "", 13, TEXT2, false);
        card.addView(status, lpMargins(-1, -2, dp(a, 2), dp(a, 12), 0, 0));

        LinearLayout save = bigButton(a, IconView.DOWNLOAD, "Пока нечего сохранять", YELLOW, Color.BLACK);
        card.addView(save, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

        Runnable refreshPick = () -> {
            int cur = DcrPrefs.replayMinutes();
            for (int i = 0; i < chipViews.size(); i++) {
                boolean on = DcrPrefs.REPLAY_STEPS[i] == cur;
                TextView c = chipViews.get(i);
                c.setBackground(round(on ? YELLOW : CHIP, dp(a, 12)));
                c.setTextColor(on ? Color.BLACK : TEXT);
                if (on && bar.getProgress() != i) bar.setProgress(i);
            }
            value.setText(cur + " мин");
        };
        for (int i = 0; i < chipViews.size(); i++) {
            final int m = DcrPrefs.REPLAY_STEPS[i];
            chipViews.get(i).setOnClickListener(v -> {
                DcrPrefs.setReplayMinutes(m);
                eng.onReplayMinutesChanged();
                refreshPick.run();
                f.runUpdaters();
            });
        }
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (!user) return;
                DcrPrefs.setReplayMinutes(DcrPrefs.REPLAY_STEPS[Math.max(0, Math.min(p, REPLAY_STEPS_LEN - 1))]);
                refreshPick.run();
            }

            @Override public void onStartTrackingTouch(SeekBar s) { }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                eng.onReplayMinutesChanged();
                f.runUpdaters();
            }
        });
        refreshPick.run();

        save.setOnClickListener(v -> {
            if (eng.isReplaySaving()) return;
            if (eng.replayAvailableSec() <= 0) {
                toast(a, DcrPrefs.replayEnabled()
                        ? "Откат пишется сам во время звонка — зайди в войс"
                        : "Откат выключен — включи во вкладке «Ещё»");
                return;
            }
            eng.saveReplay((item, err) -> {
                Activity t = top(a);
                if (err != null) message(t, "Откат", err);
                else if (item != null) showSaved(t, item);
                f.runUpdaters();
            });
            f.runUpdaters();
        });

        f.updaters.add(() -> {
            long avail = eng.replayAvailableSec();
            long want = DcrPrefs.replayMinutes() * 60L;
            if (!DcrPrefs.replayEnabled()) {
                setStatus(status, "Откат выключен (вкладка «Ещё»)", TEXT3);
            } else if (eng.isReplayRecording()) {
                setStatus(status, "Пишется · накоплено " + mmss(avail) + " из " + mmss(want), RED);
            } else if (avail > 0) {
                setStatus(status, "Звонок закончился · можно сохранить " + mmss(avail), YELLOW);
            } else {
                setStatus(status, "Включится сам, когда зайдёшь в войс", TEXT3);
            }
            String label;
            if (eng.isReplaySaving()) label = "Сохраняю…";
            else if (avail <= 0) label = "Пока нечего сохранять";
            else if (avail >= want) label = "Сохранить последние " + DcrPrefs.replayMinutes() + " мин";
            else label = "Сохранить откат · " + mmss(avail);
            setBigButton(save, label, YELLOW, Color.BLACK);
            save.setAlpha(avail > 0 && !eng.isReplaySaving() ? 1f : 0.6f);
        });
        return card;
    }

    private static final int REPLAY_STEPS_LEN = DcrPrefs.REPLAY_STEPS.length;

    private static LinearLayout savedCard(Activity a) {
        LinearLayout card = card(a);
        Row r = row(a, tile(a, FOLDER_BG, IconView.FOLDER, YELLOW, 46), "Сохранённые записи",
                "Загрузки/" + DcrRecordingStore.FOLDER, chevron(a));
        card.addView(r.root);
        card.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        card.setOnClickListener(v -> showRecordings(a));
        return card;
    }

    private static void requestOverlayPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 23) return;
        toast(a, "Разреши Discord «Поверх других окон»");
        try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + a.getPackageName())));
        } catch (Throwable t) {
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable t2) {
                toast(a, "Открой настройки → Приложения → Discord → Поверх других окон");
            }
        }
    }

    private static void stopAndShow(Activity a) {
        DcrRecorderEngine.get().stop((item, err) -> {
            DcrOverlay.refreshPills();
            Activity t = top(a);
            if (err != null) message(t, "Ошибка остановки", err);
            else if (item != null) showSaved(t, item);
        });
    }

    /* ================================ вкладка «Голос» ================================ */

    private static void buildVoiceTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        body.addView(sectionHeader(a, "Войсмод · эффект на микрофон"));
        List<LinearLayout> cells = new ArrayList<>();
        List<IconView> checks = new ArrayList<>();
        LinearLayout rowL = null;
        for (int p = 0; p < DcrVoiceFx.PRESET_COUNT; p++) {
            if (p % 2 == 0) {
                rowL = hbox(a);
                body.addView(rowL, lpMargins(-1, -2, 0, 0, 0, dp(a, 10)));
            }
            LinearLayout cell = vbox(a);
            cell.setPadding(dp(a, 14), dp(a, 14), dp(a, 14), dp(a, 14));
            LinearLayout top = hbox(a);
            TextView name = text(a, DcrVoiceFx.presetNameRu(p), 15, TEXT, true);
            top.addView(name, weight(1));
            IconView chk = new IconView(a, IconView.CHECK, BLURPLE);
            top.addView(chk, lp(dp(a, 16), dp(a, 16)));
            cell.addView(top);
            TextView d = text(a, FX_DESC[p], 12.5f, TEXT2, false);
            d.setPadding(0, dp(a, 6), 0, 0);
            cell.addView(d);
            final int preset = p;
            cell.setOnClickListener(v -> {
                DcrAudioHook.setVoiceFxPreset(preset);
                DcrPrefs.saveFxPreset(preset);
                DcrOverlay.refreshPills();
                f.runUpdaters();
            });
            LinearLayout.LayoutParams lpc = weight(1);
            lpc.setMargins(p % 2 == 0 ? 0 : dp(a, 5), 0, p % 2 == 0 ? dp(a, 5) : 0, 0);
            rowL.addView(cell, lpc);
            cells.add(cell);
            checks.add(chk);
        }
        f.updaters.add(() -> {
            int cur = DcrAudioHook.getVoiceFxPreset();
            for (int i = 0; i < cells.size(); i++) {
                boolean on = i == cur;
                cells.get(i).setBackground(pressable(roundStroke(on ? 0xFF1E2140 : CARD, dp(a, 18),
                        dp(a, on ? 2 : 1), on ? BLURPLE : CARD_STROKE), dp(a, 18)));
                checks.get(i).setVisibility(on ? View.VISIBLE : View.INVISIBLE);
            }
        });
        LinearLayout note = card(a);
        TextView nt = text(a, "Эффект идёт прямо в твой микрофон в Discord — собеседники слышат изменённый голос. "
                + "Для чистого звука выключи шумоподавление Krisp: Настройки → Голос и видео.", 13, TEXT2, false);
        nt.setLineSpacing(0, 1.15f);
        note.addView(nt);
        body.addView(note, cardLp(a));
    }

    /* ================================ вкладка «Звуки» ================================ */

    private static void buildSoundsTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;

        LinearLayout modes = card(a);
        Switch rep = toggle(a, DcrAudioHook.getSoundpadReplaceMic());
        Row r1 = row(a, null, "Заменять микрофон", "Вкл — слышно только звук. Выкл — звук поверх голоса", rep);
        modes.addView(r1.root);
        View div = new View(a);
        div.setBackgroundColor(CARD_STROKE);
        modes.addView(div, lpMargins(-1, dp(a, 1), 0, dp(a, 12), 0, dp(a, 12)));
        Switch mon = toggle(a, DcrAudioHook.getSoundpadLocalMonitor());
        Row r2 = row(a, null, "Слышать самому", "Звук играет и у тебя в динамике", mon);
        modes.addView(r2.root);
        rep.setOnCheckedChangeListener((b, on) -> {
            DcrAudioHook.setSoundpadReplaceMic(on);
            DcrPrefs.saveSoundpad(on, DcrAudioHook.getSoundpadLocalMonitor());
        });
        mon.setOnCheckedChangeListener((b, on) -> {
            DcrAudioHook.setSoundpadLocalMonitor(on);
            DcrPrefs.saveSoundpad(DcrAudioHook.getSoundpadReplaceMic(), on);
        });
        body.addView(modes, cardLp(a));

        LinearLayout btns = hbox(a);
        LinearLayout add = bigButton(a, IconView.PLUS, "Добавить", BLURPLE, Color.WHITE);
        LinearLayout stop = bigButton(a, IconView.STOP, "Стоп", CHIP, TEXT);
        LinearLayout.LayoutParams l1 = weight(1);
        l1.setMargins(0, 0, dp(a, 5), 0);
        LinearLayout.LayoutParams l2 = weight(1);
        l2.setMargins(dp(a, 5), 0, 0, 0);
        btns.addView(add, l1);
        btns.addView(stop, l2);
        body.addView(btns, lpMargins(-1, -2, 0, 0, 0, dp(a, 4)));
        add.setOnClickListener(v -> DcrOverlay.pickAudio(a));
        stop.setOnClickListener(v -> {
            DcrAudioHook.stopSoundpad();
            f.runUpdaters();
        });
        f.updaters.add(() -> {
            boolean playing = DcrAudioHook.isSoundpadPlaying();
            setBigButton(stop, playing ? "Стоп · играет" : "Стоп", playing ? RED : CHIP, playing ? Color.WHITE : TEXT);
        });

        body.addView(sectionHeader(a, "Твои звуки · нажми — пойдёт в микрофон"));
        LinearLayout list = vbox(a);
        body.addView(list);
        Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                List<File> clips = DcrOverlay.listClips(a);
                if (clips.isEmpty()) {
                    LinearLayout empty = card(a);
                    TextView t = text(a, "Звуков пока нет. Нажми «Добавить» и выбери MP3 / WAV / M4A / OGG — "
                            + "потом жми на звук прямо в звонке.", 14, TEXT2, false);
                    t.setLineSpacing(0, 1.15f);
                    empty.addView(t);
                    list.addView(empty, cardLp(a));
                    return;
                }
                for (File clip : clips) {
                    LinearLayout c = card(a);
                    c.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
                    Row r = row(a, tile(a, 0xFF2B2D52, IconView.PLAY, BLURPLE, 38), clip.getName(),
                            String.format(Locale.US, "%.1f МБ · держи, чтобы удалить", clip.length() / (1024.0 * 1024.0)), null);
                    r.title.setSingleLine(true);
                    r.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    r.title.setTextSize(15);
                    c.addView(r.root);
                    c.setBackground(pressable(roundStroke(CARD, dp(a, 18), dp(a, 1), CARD_STROKE), dp(a, 18)));
                    c.setOnClickListener(v -> new Thread(() -> {
                        try {
                            DcrAudioHook.playSoundpadFile(clip);
                            main.post(f::runUpdaters);
                        } catch (Throwable t) {
                            DcrLog.e("soundpad", t);
                            main.post(() -> message(a, "Не удалось открыть звук",
                                    t.getMessage() != null ? t.getMessage() : "Неподдерживаемый формат"));
                        }
                    }, "dcr-soundpad").start());
                    final Runnable self = this;
                    c.setOnLongClickListener(v -> {
                        confirm(a, "Удалить звук?", clip.getName(), "Удалить", () -> {
                            //noinspection ResultOfMethodCallIgnored
                            clip.delete();
                            self.run();
                        });
                        return true;
                    });
                    list.addView(c, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
                }
            }
        };
        soundsChanged = rebuild;
        rebuild.run();
    }

    /* ================================ вкладка «Ещё» ================================ */

    private static void buildMoreTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        DcrRecorderEngine eng = DcrRecorderEngine.get();

        LinearLayout opts = card(a);
        Switch micSw = toggle(a, eng.includeMicrophone);
        opts.addView(row(a, tile(a, BLURPLE, IconView.MIC, Color.WHITE, 40), "Мой микрофон в записи",
                "Твой голос попадёт в запись и откат", micSw).root);
        micSw.setOnCheckedChangeListener((b, on) -> {
            eng.includeMicrophone = on;
            DcrPrefs.setIncludeMic(on);
        });
        View div = new View(a);
        div.setBackgroundColor(CARD_STROKE);
        opts.addView(div, lpMargins(-1, dp(a, 1), 0, dp(a, 12), 0, dp(a, 12)));
        Switch repSw = toggle(a, DcrPrefs.replayEnabled());
        opts.addView(row(a, tile(a, YELLOW, IconView.HISTORY, Color.BLACK, 40), "Откат во время звонка",
                "Последние минуты звонка всегда можно сохранить", repSw).root);
        repSw.setOnCheckedChangeListener((b, on) -> DcrPrefs.setReplayEnabled(on));
        body.addView(opts, cardLp(a));

        // Только звук (WAV).
        LinearLayout wavCard = card(a);
        Row wav = row(a, tile(a, 0xFF23A55A, IconView.WAVE, Color.WHITE, 40), "Записать только звук",
                "WAV без сжатия: все участники + ты", chevron(a));
        wavCard.addView(wav.root);
        wavCard.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        wavCard.setOnClickListener(v -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                stopAndShow(a);
            } else if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                toast(a, "Сейчас идёт запись видео — останови её на вкладке «Запись»");
            } else {
                eng.startVoice(a, err -> {
                    DcrOverlay.refreshPills();
                    if (err != null) message(top(a), "Не получилось начать запись", err);
                });
            }
        });
        body.addView(wavCard, cardLp(a));
        f.updaters.add(() -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                wav.title.setText("Идёт запись звука · " + mmss(eng.elapsedSeconds()));
                wav.title.setTextColor(RED);
                wav.subtitle.setText("Нажми, чтобы остановить и сохранить WAV");
            } else {
                wav.title.setText("Записать только звук");
                wav.title.setTextColor(TEXT);
                wav.subtitle.setText("WAV без сжатия: все участники + ты");
            }
        });

        body.addView(savedCard(a), cardLp(a));

        LinearLayout clr = card(a);
        clr.addView(row(a, tile(a, 0xFF3A1E20, IconView.TRASH, RED, 40), "Очистить откат",
                "Удалить накопленные минуты звонка", null).root);
        clr.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        clr.setOnClickListener(v -> confirm(a, "Очистить откат?", "Накопленные минуты будут удалены",
                "Очистить", () -> eng.clearReplay(() -> toast(a, "Откат очищен"))));
        body.addView(clr, cardLp(a));

        // Диагностика.
        body.addView(sectionHeader(a, "Диагностика"));
        LinearLayout diag = card(a);
        TextView dt = text(a, "", 12.5f, TEXT2, false);
        dt.setTypeface(Typeface.MONOSPACE);
        dt.setLineSpacing(0, 1.2f);
        diag.addView(dt);
        body.addView(diag, cardLp(a));
        f.updaters.add(() -> {
            DcrAudioHook.Stats st = DcrAudioHook.getStats();
            dt.setText(String.format(Locale.US,
                    "Хук:        %s (%d методов)\nЗвук канала: %s · %d Гц · %d кан\nМикрофон:    %s · %d Гц · %d кан\n"
                            + "Звонок:      %s\nОткат:       %s · %s\nВойсмод:     %s",
                    st.hooksInstalled ? "OK" : "ОШИБКА", st.hookedMethods,
                    DcrAudioHook.isRemoteActive() ? "идёт" : "нет", st.lastRemoteSampleRate, st.lastRemoteChannels,
                    DcrAudioHook.isMicActive() ? "идёт" : "нет", st.lastMicSampleRate, st.lastMicChannels,
                    DcrAudioHook.isCallActive() ? "да · " + mmss(eng.callSeconds()) : "нет",
                    eng.isReplayRecording() ? "пишется" : "ждёт", mmss(eng.replayAvailableSec()),
                    DcrVoiceFx.presetNameRu(DcrAudioHook.getVoiceFxPreset())));
        });

        // Логи.
        LinearLayout logHead = hbox(a);
        logHead.addView(sectionHeader(a, "Логи"), weight(1));
        TextView copy = text(a, "Копировать", 13, BLURPLE, true);
        copy.setPadding(dp(a, 10), dp(a, 8), dp(a, 6), dp(a, 8));
        logHead.addView(copy);
        body.addView(logHead);
        LinearLayout logs = card(a);
        TextView lt = text(a, "", 11, TEXT2, false);
        lt.setTypeface(Typeface.MONOSPACE);
        lt.setTextIsSelectable(true);
        logs.addView(lt);
        body.addView(logs, cardLp(a));
        final int[] lastCount = {-1};
        f.updaters.add(() -> {
            int n = DcrLog.count();
            if (n == lastCount[0]) return;
            lastCount[0] = n;
            List<String> lines = DcrLog.snapshot();
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, lines.size() - 60);
            for (int i = lines.size() - 1; i >= from; i--) sb.append(lines.get(i)).append('\n');
            lt.setText(sb.length() == 0 ? "пусто" : sb.toString().trim());
        });
        copy.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder();
            for (String s : DcrLog.snapshot()) sb.append(s).append('\n');
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("klounnii logs", sb.toString()));
            toast(a, "Логи скопированы");
        });
    }

    /* =============================== вспомогательные шторки =============================== */

    static void message(Activity a, String title, String text) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, null, title, null);
        TextView t = text(a, text, 15, TEXT2, false);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 14));
        f.body.addView(t);
        LinearLayout ok = bigButton(a, 0, "Понятно", CHIP, TEXT);
        ok.setOnClickListener(v -> f.dismiss());
        f.body.addView(ok);
        f.show();
    }

    static void confirm(Activity a, String title, String text, String action, Runnable onYes) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, null, title, text);
        LinearLayout yes = bigButton(a, IconView.TRASH, action, RED, Color.WHITE);
        yes.setOnClickListener(v -> {
            f.dismiss();
            onYes.run();
        });
        f.body.addView(yes, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout no = bigButton(a, 0, "Отмена", CHIP, TEXT);
        no.setOnClickListener(v -> f.dismiss());
        f.body.addView(no);
        f.show();
    }

    static void startSafely(Activity a, Intent i) {
        try {
            a.startActivity(i);
        } catch (Throwable t) {
            DcrLog.e("startActivity", t);
            toast(a, "Нет приложения для этого действия");
        }
    }

    private static View itemTile(Activity a, DcrRecordingStore.Item it, int size) {
        if (it.name.startsWith("Replay_")) return tile(a, YELLOW, IconView.HISTORY, Color.BLACK, size);
        if (it.name.toLowerCase(Locale.US).endsWith(".mp4")) return tile(a, RED, IconView.VIDEO, Color.WHITE, size);
        return tile(a, 0xFF23A55A, IconView.WAVE, Color.WHITE, size);
    }

    static void showSaved(Activity a, DcrRecordingStore.Item item) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, tile(a, GREEN, IconView.CHECK, Color.WHITE, 44), "Сохранено",
                "Загрузки/" + DcrRecordingStore.FOLDER);
        LinearLayout c = card(a);
        Row r = row(a, itemTile(a, item, 40), item.name,
                String.format(Locale.US, "%.1f МБ", item.size / (1024.0 * 1024.0)), null);
        r.title.setTextSize(14);
        c.addView(r.root);
        f.body.addView(c, cardLp(a));
        LinearLayout share = bigButton(a, IconView.SHARE, "Поделиться", BLURPLE, Color.WHITE);
        share.setOnClickListener(v -> startSafely(a, DcrRecordingStore.shareIntent(item)));
        f.body.addView(share, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout open = bigButton(a, IconView.PLAY, "Открыть", CHIP, TEXT);
        open.setOnClickListener(v -> startSafely(a, DcrRecordingStore.openIntent(item)));
        f.body.addView(open, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout done = bigButton(a, 0, "Готово", CHIP, TEXT2);
        done.setOnClickListener(v -> f.dismiss());
        f.body.addView(done);
        f.show();
    }

    static void showRecordings(Activity a) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, tile(a, FOLDER_BG, IconView.FOLDER, YELLOW, 44), "Сохранённые записи",
                "Загрузки/" + DcrRecordingStore.FOLDER);
        TextView loading = text(a, "Загрузка…", 14, TEXT2, false);
        loading.setPadding(dp(a, 4), dp(a, 8), 0, dp(a, 8));
        f.body.addView(loading);
        f.show();
        final Context app = a.getApplicationContext();
        SimpleDateFormat df = new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US);
        Runnable[] reload = new Runnable[1];
        reload[0] = () -> new Thread(() -> {
            List<DcrRecordingStore.Item> list = DcrRecordingStore.list(app, DcrRecorderEngine.get().activeFileName());
            main.post(() -> {
                f.body.removeAllViews();
                if (list.isEmpty()) {
                    LinearLayout e = card(a);
                    e.addView(text(a, "Записей пока нет. Нажми «Записать звонок» или сохрани откат.", 14, TEXT2, false));
                    f.body.addView(e, cardLp(a));
                    return;
                }
                for (DcrRecordingStore.Item it : list) {
                    LinearLayout c = card(a);
                    c.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
                    Row r = row(a, itemTile(a, it, 40), it.name, String.format(Locale.US, "%.1f МБ · %s",
                            it.size / (1024.0 * 1024.0), df.format(new Date(it.dateMs))), chevron(a));
                    r.title.setTextSize(14);
                    r.title.setSingleLine(true);
                    r.title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    c.addView(r.root);
                    c.setBackground(pressable(roundStroke(CARD, dp(a, 18), dp(a, 1), CARD_STROKE), dp(a, 18)));
                    c.setOnClickListener(v -> itemActions(a, it, reload[0]));
                    f.body.addView(c, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
                }
            });
        }, "dcr-list").start();
        reload[0].run();
    }

    private static void itemActions(Activity a, DcrRecordingStore.Item it, Runnable reload) {
        Frame f = new Frame(a, itemTile(a, it, 44), it.name,
                String.format(Locale.US, "%.1f МБ", it.size / (1024.0 * 1024.0)));
        LinearLayout share = bigButton(a, IconView.SHARE, "Поделиться / отправить", BLURPLE, Color.WHITE);
        share.setOnClickListener(v -> {
            f.dismiss();
            startSafely(a, DcrRecordingStore.shareIntent(it));
        });
        f.body.addView(share, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout open = bigButton(a, IconView.PLAY, "Открыть", CHIP, TEXT);
        open.setOnClickListener(v -> {
            f.dismiss();
            startSafely(a, DcrRecordingStore.openIntent(it));
        });
        f.body.addView(open, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout del = bigButton(a, IconView.TRASH, "Удалить", 0xFF3A1E20, RED);
        del.setOnClickListener(v -> {
            f.dismiss();
            confirm(a, "Удалить запись?", it.name, "Удалить", () -> new Thread(() -> {
                boolean ok = DcrRecordingStore.delete(a.getApplicationContext(), it);
                main.post(() -> {
                    if (!ok) toast(a, "Не удалось удалить");
                    reload.run();
                });
            }, "dcr-delete").start());
        });
        f.body.addView(del);
        f.show();
    }
}
