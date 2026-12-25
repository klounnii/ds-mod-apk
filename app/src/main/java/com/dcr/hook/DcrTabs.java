package com.dcr.hook;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.dcr.core.DcrVoiceFx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.dcr.hook.DcrUi.*;

/**
 * Вкладки главной шторки — один в один с iOS-версией (DCROverlayUI.m):
 * Запись · Голос · Звуки · Ещё.
 */
final class DcrTabs {
    private DcrTabs() {}

    static final int FAINT = TEXT3;
    static final int SKY = 0xFF0EA5E9;
    static final int GRAY = TEXT2;
    static final int PINK = 0xFFF47FB0;
    static final int AMBER = 0xFFF59E0B;

    /* Иконки и цвета войсмодов (как DCRFXSymbol / DCRFXColor). */
    static final int[] FX_ICON = {
            IconView.MIC, IconView.PERSON, IconView.FLAME, IconView.HARE,
            IconView.CPU, IconView.ANTENNA, IconView.WAVEPATH, IconView.SPEAKER,
            IconView.SPARKLES, IconView.PERSON, IconView.FACE, IconView.MOON,
            IconView.PHONE, IconView.DROP, IconView.COLUMNS, IconView.MASKS,
            IconView.SPARKLES, IconView.HISTORY, IconView.PERSON, IconView.FACE,
            IconView.PERSON, IconView.LIVE, IconView.BUBBLE};
    static final int[] FX_COLOR = {
            0xFF4E5058, 0xFFA0785A, 0xFFE5484D, 0xFFE2A336,
            0xFF00A8FC, 0xFF30A46C, 0xFF5865F2, 0xFFE67E22,
            0xFFEB459E, 0xFF3B82F6, 0xFF3BA55C, 0xFF1ABC9C,
            0xFF7F8C8D, 0xFF0EA5E9, 0xFF8E7CF0, 0xFF7C3AED,
            0xFFF47FB0, 0xFF8E7F6A, 0xFFD9467A, 0xFF22B8CF,
            0xFF4C6EF5, 0xFFC2410C, 0xFF94A3B8};

    /** Плитка-папка «ИИ голоса» в сетке войсмодов. */
    private static final int AI = 100;

    static int alpha(int color, float a) {
        return (Math.round(a * 255) << 24) | (color & 0x00FFFFFF);
    }

    /* ================================ строительные блоки ================================ */

    /** Заголовок раздела: «В войсе», «Микрофон»… */
    static TextView section(Context c, String s, boolean first) {
        TextView t = text(c, s, 12, FAINT, true);
        t.setPadding(dp(c, 4), first ? 0 : dp(c, 20), 0, dp(c, 8));
        return t;
    }

    static TextView hint(Context c, String s) {
        TextView t = text(c, s, 12, FAINT, false);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(dp(c, 4), dp(c, 8), dp(c, 4), 0);
        return t;
    }

    static final class ListRow {
        LinearLayout root;
        TextView title, subtitle, detail;
    }

    /** Строка списка как listRowWithIcon: плитка 30, заголовок, подпись, число справа, свитч или стрелка. */
    static ListRow listRow(Context c, int icon, int color, String title, String subtitle, View accessory) {
        ListRow lr = new ListRow();
        LinearLayout row = hbox(c);
        row.setMinimumHeight(dp(c, 52));
        row.setPadding(dp(c, 14), dp(c, 9), dp(c, 14), dp(c, 9));
        boolean mono = color == Color.WHITE;
        FrameLayout tile = new FrameLayout(c);
        tile.setBackground(round(mono ? SEL : alpha(color, 0.17f), dp(c, 9)));
        IconView iv = new IconView(c, icon, mono ? TEXT : color);
        tile.addView(iv, new FrameLayout.LayoutParams(dp(c, 16), dp(c, 16), Gravity.CENTER));
        row.addView(tile, lp(dp(c, 30), dp(c, 30)));
        LinearLayout texts = vbox(c);
        texts.setPadding(dp(c, 12), 0, dp(c, 8), 0);
        lr.title = text(c, title, 16, TEXT, true);
        lr.title.setMaxLines(2);
        lr.title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(lr.title);
        lr.subtitle = text(c, subtitle != null ? subtitle : "", 12, FAINT, false);
        lr.subtitle.setMaxLines(2);
        lr.subtitle.setEllipsize(TextUtils.TruncateAt.END);
        lr.subtitle.setLineSpacing(0, 1.1f);
        lr.subtitle.setPadding(0, dp(c, 2), 0, 0);
        lr.subtitle.setVisibility(subtitle != null && !subtitle.isEmpty() ? View.VISIBLE : View.GONE);
        texts.addView(lr.subtitle);
        row.addView(texts, weight(1));
        lr.detail = text(c, "", 15, FAINT, false);
        lr.detail.setPadding(0, 0, dp(c, 8), 0);
        row.addView(lr.detail);
        if (accessory == null) {
            IconView ch = new IconView(c, IconView.CHEVRON, FAINT);
            row.addView(ch, lp(dp(c, 14), dp(c, 14)));
        } else {
            row.addView(accessory);
        }
        lr.root = row;
        return lr;
    }

    /** Сгруппированный список: скруглённая карточка, строки через тонкий разделитель с отступом 56. */
    static LinearLayout group(Context c, View... rows) {
        LinearLayout g = vbox(c);
        g.setBackground(roundStroke(SURFACE, dp(c, 18), dp(c, 1), CARD_STROKE));
        g.setClipToOutline(true);
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) {
                View sep = new View(c);
                sep.setBackgroundColor(CARD_STROKE);
                g.addView(sep, lpMargins(-1, Math.max(1, dp(c, 0.7f)), dp(c, 56), 0, 0, 0));
            }
            g.addView(rows[i], new LinearLayout.LayoutParams(-1, -2));
        }
        return g;
    }

    static void tappable(View row, View.OnClickListener l) {
        row.setBackground(pressable(null, 0));
        onTap(row, l);
    }

    /** Большая плитка «Записать звонок»: квадрат 40 с иконкой, заголовок, 2 строки подписи, стрелка. */
    static ListRow wideTile(Context c, int icon, int color, String title, String subtitle) {
        ListRow lr = new ListRow();
        LinearLayout t = hbox(c);
        t.setPadding(dp(c, 14), dp(c, 13), dp(c, 16), dp(c, 13));
        t.setBackground(pressable(roundStroke(SURFACE, dp(c, 20), dp(c, 1), CARD_STROKE), dp(c, 20)));
        FrameLayout tile = new FrameLayout(c);
        tile.setBackground(round(alpha(color, 0.17f), dp(c, 13)));
        tile.addView(new IconView(c, icon, color), new FrameLayout.LayoutParams(dp(c, 19), dp(c, 19), Gravity.CENTER));
        t.addView(tile, lp(dp(c, 40), dp(c, 40)));
        LinearLayout texts = vbox(c);
        texts.setPadding(dp(c, 12), 0, dp(c, 8), 0);
        lr.title = text(c, title, 16, TEXT, true);
        lr.subtitle = text(c, subtitle, 12, FAINT, false);
        lr.subtitle.setMaxLines(2);
        lr.subtitle.setLineSpacing(0, 1.1f);
        lr.subtitle.setPadding(0, dp(c, 2), 0, 0);
        texts.addView(lr.title);
        texts.addView(lr.subtitle);
        t.addView(texts, weight(1));
        t.addView(new IconView(c, IconView.CHEVRON, FAINT), lp(dp(c, 14), dp(c, 14)));
        lr.root = t;
        return lr;
    }

    static LinearLayout.LayoutParams gap(Context c, int bottomDp) {
        return lpMargins(-1, -2, 0, 0, 0, dp(c, bottomDp));
    }

    /* ================================ вкладка «Запись» ================================ */

    static void buildRecord(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        DcrRecorderEngine eng = DcrRecorderEngine.get();

        LinearLayout chips = hbox(a);
        TextView hook = statusChip(a, "Хук", GREEN);
        TextView voices = statusChip(a, "Голоса —", YELLOW);
        TextView mic = statusChip(a, "Микрофон —", YELLOW);
        chips.addView(hook, lpMargins(-2, -2, 0, 0, dp(a, 6), 0));
        chips.addView(voices, lpMargins(-2, -2, 0, 0, dp(a, 6), 0));
        chips.addView(mic);
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(a);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipScroll.addView(chips);
        body.addView(chipScroll, gap(a, 12));
        f.updaters.add(() -> {
            DcrAudioHook.Stats st = DcrAudioHook.getStats();
            setStatus(hook, "Хук", st.hooksInstalled ? GREEN : RED);
            boolean r = DcrAudioHook.isRemoteActive();
            setStatus(voices, r ? (st.lastRemoteSampleRate >= 1000 ? "Голоса " + st.lastRemoteSampleRate / 1000 + "к" : "Голоса ✓") : "Голоса —", r ? GREEN : YELLOW);
            boolean m = DcrAudioHook.isMicActive();
            setStatus(mic, m ? (st.lastMicSampleRate >= 1000 ? "Микрофон " + st.lastMicSampleRate / 1000 + "к" : "Микрофон ✓") : "Микрофон —", m ? GREEN : YELLOW);
        });

        FrameLayout main = new FrameLayout(a);
        body.addView(main, gap(a, 12));
        final int[] shownMode = {-1};
        final Runnable[] live = {null};
        f.updaters.add(() -> {
            int m = eng.activeMode();
            if (m != shownMode[0]) {
                boolean first = shownMode[0] < 0;
                shownMode[0] = m;
                main.removeAllViews();
                View v = m == DcrRecorderEngine.MODE_SCREEN || m == DcrRecorderEngine.MODE_VOICE ? recordingCard(a, live) : recordTile(f, live);
                main.addView(v);
                if (!first) {
                    v.setAlpha(0f);
                    v.animate().alpha(1f).setDuration(220).start();
                }
            }
            if (live[0] != null) live[0].run();
        });

        if (DcrPrefs.replayEnabled()) body.addView(replayCard(f), gap(a, 12));

        body.addView(section(a, "В войсе", false));
        body.addView(voiceCard(f), gap(a, 12));

        IosSwitch watchSw = toggle(a, DcrAutoWatch.enabled());
        ListRow watch = listRow(a, IconView.TV, RED, "Открывать демку сама", "Кто-то стримит — демка открывается и попадает в откат", watchSw);
        watchSw.setOnChange(DcrAutoWatch::setEnabled);

        IosSwitch winSw = toggle(a, DcrPrefs.voiceWindow());
        ListRow win = listRow(a, IconView.WINDOW, Color.WHITE, "Окно войса",
                "Откроется само, когда выйдешь из Discord во время звонка", winSw);
        winSw.setOnChange(on -> {
            DcrPrefs.setVoiceWindow(on);
            if (on && !DcrVoiceWindow.canDraw(a)) requestOverlayPermission(a);
            f.runUpdaters();
        });
        tappable(win.root, v -> {
            if (DcrPrefs.voiceWindow() && !DcrVoiceWindow.canDraw(a)) requestOverlayPermission(a);
            else winSw.toggle();
        });
        body.addView(group(a, watch.root, win.root), gap(a, 12));
        f.updaters.add(() -> {
            if (DcrPrefs.voiceWindow() && !DcrVoiceWindow.canDraw(a)) {
                win.subtitle.setText("Нужно разрешение «Поверх других окон» — нажми сюда");
                win.subtitle.setTextColor(YELLOW);
            } else {
                win.subtitle.setText(DcrVoiceWindow.isShowing() ? "Сейчас открыто поверх приложений"
                        : "Откроется само, когда выйдешь из Discord во время звонка");
                win.subtitle.setTextColor(FAINT);
            }
        });

        ListRow saved = listRow(a, IconView.FOLDER, YELLOW, "Сохранённые записи", null, null);
        tappable(saved.root, v -> DcrSheet.showRecordings(a));
        ListRow stats = listRow(a, IconView.CHART, PURPLE, "Статистика войса", null, null);
        tappable(stats.root, v -> DcrVoiceStats.showScreen(a));
        f.updaters.add(() -> {
            long t = DcrVoiceStats.today();
            stats.detail.setText(t >= 60 ? "сегодня " + DcrSheet.mmss(t) : "");
        });
        body.addView(group(a, saved.root, stats.root));
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            int n = DcrRecordingStore.list(app, eng.activeFileName()).size();
            DcrSheet.main.post(() -> saved.detail.setText(n > 0 ? String.valueOf(n) : ""));
        }, "dcr-count").start();
    }

    private static View recordTile(DcrSheet.Frame f, Runnable[] live) {
        Activity a = f.activity;
        live[0] = null;
        ListRow rec = wideTile(a, IconView.RECORD, RED, "Записать звонок", "MP4 как на ПК: все демки, участники, кто говорит, дата и время");
        onTap(rec.root, v -> {
            DcrRecorderEngine.get().startScreen(a, err -> {
                DcrOverlay.refreshPills();
                if (err != null) DcrSheet.message(DcrSheet.top(a), "Не получилось начать запись", err);
                else DcrBanner.show(IconView.RECORD, RED, "Запись пошла", "Кнопка покажет время, останови из меню");
            });
            f.dismiss();
        });
        return rec.root;
    }

    /** Красная карточка «ИДЁТ ЗАПИСЬ»: таймер, что пишется, кто говорит, «Остановить и сохранить». */
    static View recordingCard(Activity a, Runnable[] live) {
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        LinearLayout card = vbox(a);
        card.setBackground(roundStroke(alpha(RED, 0.12f), dp(a, 22), dp(a, 1), alpha(RED, 0.35f)));
        card.setPadding(dp(a, 14), dp(a, 16), dp(a, 14), dp(a, 14));
        LinearLayout head = hbox(a);
        View dot = new View(a);
        dot.setBackground(round(RED, dp(a, 6)));
        head.addView(dot, lpMargins(dp(a, 12), dp(a, 12), dp(a, 4), 0, dp(a, 8), 0));
        ValueAnimator pulse = ValueAnimator.ofFloat(1f, 0.2f);
        pulse.setDuration(800);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(x -> dot.setAlpha((Float) x.getAnimatedValue()));
        DcrSheet.whileAttached(dot, pulse);
        TextView title = text(a, "ИДЁТ ЗАПИСЬ", 12, RED, true);
        title.setTypeface(heavy());
        head.addView(title);
        card.addView(head);
        TextView timer = DcrUi.mono(text(a, "00:00", 44, TEXT, true));
        timer.setIncludeFontPadding(false);
        card.addView(timer, lpMargins(-1, -2, dp(a, 4), dp(a, 6), 0, dp(a, 4)));
        TextView status = text(a, "", 13, TEXT2, false);
        status.setLineSpacing(0, 1.12f);
        card.addView(status, lpMargins(-1, -2, dp(a, 4), 0, dp(a, 4), 0));
        TextView talk = text(a, "Тишина", 13, FAINT, true);
        card.addView(talk, lpMargins(-1, -2, dp(a, 4), dp(a, 6), 0, 0));
        LinearLayout stop = bigButton(a, IconView.STOP, "Остановить и сохранить", alpha(RED, 0.22f), 0xFFFF9A9D);
        ((GradientDrawable) stop.getBackground()).setStroke(dp(a, 1), alpha(RED, 0.4f));
        stop.setMinimumHeight(dp(a, 52));
        onTap(stop, v -> stopAndShow(a));
        card.addView(stop, lpMargins(-1, -2, 0, dp(a, 14), 0, 0));
        live[0] = () -> {
            timer.setText(DcrSheet.mmss(eng.elapsedSeconds()));
            int n = eng.videosInFrame();
            status.setText((eng.activeMode() == DcrRecorderEngine.MODE_VOICE ? "Войс · WAV"
                    : n > 0 ? "Звонок как на ПК · демок в кадре: " + n : "Звонок как на ПК · участники в кадре, демка появится, когда её откроют")
                    + (!eng.includeMicrophone ? " · твой микрофон не пишется"
                    : eng.noiseGateOn ? " · твой микрофон пишется · шумодав" : " · твой микрофон пишется"));
            boolean them = DcrAudioHook.isRemoteSpeaking(), me = eng.includeMicrophone && DcrAudioHook.isMicSpeaking();
            talk.setText(them && me ? "Говорят: собеседники и ты" : them ? "Говорят: собеседники" : me ? "Говоришь: ты" : "Тишина");
            talk.setTextColor(them || me ? GREEN : FAINT);
        };
        live[0].run();
        return card;
    }

    /** «В войсе»: кто в канале и с чего сидит (из gateway), иначе — подсказка. */
    static View voiceCard(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout card = vbox(a);
        card.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
        card.setPadding(dp(a, 12), dp(a, 12), dp(a, 14), dp(a, 10));
        final String[] sig = {null};
        f.updaters.add(() -> {
            DcrGateway.VoiceRoom room = DcrGateway.voiceRoom();
            boolean call = DcrAudioHook.isCallActive() || DcrRecorderEngine.get().callSeconds() > 0;
            StringBuilder s = new StringBuilder(room == null ? (call ? "call" : "-") : room.channelName + "|" + room.guildName);
            if (room != null) for (DcrGateway.VoiceMember m : room.members) {
                s.append('|').append(m.id).append(m.name).append(m.selfMute).append(m.selfDeaf).append(m.serverMute)
                        .append(m.serverDeaf).append(m.video).append(m.streaming).append(m.platform);
            }
            if (s.toString().equals(sig[0])) {
                updateSpeaking(card, room);
                return;
            }
            sig[0] = s.toString();
            card.removeAllViews();
            if (room == null) {
                String txt = call
                        ? "Звонок идёт · " + DcrSheet.mmss(DcrRecorderEngine.get().callSeconds())
                        + ". Список участников появится, когда Discord пришлёт состояние войса."
                        : "Ты не в войсе. Зайди — тут будет видно, кто в канале и с чего сидит: ПК, телефон или браузер.";
                TextView t = text(a, txt, 13, FAINT, false);
                t.setLineSpacing(0, 1.15f);
                card.addView(t);
                return;
            }
            LinearLayout head = hbox(a);
            head.addView(new IconView(a, IconView.SPEAKER, GREEN), lp(dp(a, 14), dp(a, 14)));
            TextView pl = text(a, room.guildName != null ? room.channelName + " · " + room.guildName : room.channelName,
                    13, TEXT2, true);
            pl.setSingleLine(true);
            pl.setEllipsize(TextUtils.TruncateAt.END);
            pl.setPadding(dp(a, 6), 0, 0, 0);
            head.addView(pl, weight(1));
            card.addView(head, gap(a, 6));
            int shown = 0;
            for (DcrGateway.VoiceMember m : room.members) {
                if (shown++ >= 15) break;
                card.addView(memberRow(a, m));
            }
            if (room.members.size() > 15) {
                card.addView(text(a, "и ещё " + (room.members.size() - 15), 12, FAINT, false));
            }
            updateSpeaking(card, room);
        });
        return card;
    }

    /** Участник как на ПК: аватарка с зелёным кольцом, ник, под ним — с чего сидит, справа — эфир, камера, мут. */
    private static View memberRow(Context c, DcrGateway.VoiceMember m) {
        LinearLayout row = hbox(c);
        row.setMinimumHeight(dp(c, 46));
        row.setTag(m.id);
        DcrAvatars.AvatarView av = new DcrAvatars.AvatarView(c, m.avatarUrl, m.id, m.name, 32);
        av.setTag("avatar");
        row.addView(av);
        LinearLayout t = vbox(c);
        t.setPadding(dp(c, 9), 0, dp(c, 6), 0);
        TextView n = text(c, m.name + (m.me ? " (ты)" : ""), 15, TEXT, true);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(n);
        int pi = m.platform == DcrGateway.PLATFORM_DESKTOP ? IconView.DESKTOP
                : m.platform == DcrGateway.PLATFORM_MOBILE ? IconView.MOBILE
                : m.platform == DcrGateway.PLATFORM_WEB ? IconView.GLOBE : 0;
        int pc = pi == IconView.DESKTOP ? BLURPLE : pi == IconView.MOBILE ? GREEN : FAINT;
        LinearLayout pb = hbox(c);
        if (pi != 0) pb.addView(new IconView(c, pi, pc), lpMargins(dp(c, 11), dp(c, 11), 0, 0, dp(c, 4), 0));
        pb.addView(text(c, pi != 0 ? DcrGateway.platformName(m.platform) : "не в сети / скрыт", 11, pc, true));
        t.addView(pb, lpMargins(-2, -2, 0, dp(c, 1), 0, 0));
        row.addView(t, weight(1));
        if (m.streaming) {
            TextView live = text(c, "В ЭФИРЕ", 9, Color.WHITE, true);
            live.setTypeface(heavy());
            live.setBackground(round(RED, dp(c, 5)));
            live.setPadding(dp(c, 5), dp(c, 2), dp(c, 5), dp(c, 2));
            row.addView(live, lpMargins(-2, -2, 0, 0, dp(c, 8), 0));
        }
        if (m.video) row.addView(new IconView(c, IconView.VIDEO, TEXT2), lpMargins(dp(c, 15), dp(c, 15), 0, 0, dp(c, 8), 0));
        if (m.selfMute || m.serverMute) row.addView(new IconView(c, IconView.MIC_OFF, m.serverMute ? RED : FAINT),
                lpMargins(dp(c, 15), dp(c, 15), 0, 0, dp(c, 8), 0));
        if (m.selfDeaf || m.serverDeaf) row.addView(new IconView(c, IconView.DEAF, m.serverDeaf ? RED : FAINT), lp(dp(c, 15), dp(c, 15)));
        return row;
    }

    /** Зелёное кольцо у говорящего: по событиям самого Discord, а нет их — по звуку звонка. */
    private static void updateSpeaking(LinearLayout card, DcrGateway.VoiceRoom room) {
        if (room == null) return;
        Set<String> on = DcrSpeaking.talking(room.members, true, new boolean[1]);
        for (int i = 0; i < card.getChildCount(); i++) {
            View row = card.getChildAt(i);
            View av = row.getTag() != null ? row.findViewWithTag("avatar") : null;
            if (av != null) ((DcrAvatars.AvatarView) av).setTalking(on.contains((String) row.getTag()));
        }
    }

    /** Короткая длительность: «30с», «1:35», «5 мин», «1.5 ч» — как DCRShortSpan из iOS. */
    static String shortSpan(double t) {
        if (t < 60) return Math.round(t) + " с";
        if (t < 600 && Math.abs(t - Math.round(t / 60.0) * 60.0) >= 1) return DcrSheet.mmss(Math.round(t));
        if (t < 3600) return Math.round(t / 60.0) + " мин";
        double h = t / 3600.0;
        return (h % 1.0) < 0.05 ? Math.round(h) + " ч" : String.format(Locale.US, "%.1f ч", h);
    }

    /** Карточка «Откат»: дорожка звонка, быстрые длины, «Сохранить последние N мин». */
    static LinearLayout replayCard(DcrSheet.Frame f) {
        Activity a = f.activity;
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        LinearLayout card = vbox(a);
        card.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
        card.setPadding(dp(a, 14), dp(a, 14), dp(a, 14), dp(a, 14));

        // шапка
        LinearLayout head = hbox(a);
        FrameLayout tile = new FrameLayout(a);
        tile.setBackground(round(alpha(YELLOW, 0.17f), dp(a, 9)));
        tile.addView(new IconView(a, IconView.HISTORY, YELLOW), new FrameLayout.LayoutParams(dp(a, 15), dp(a, 15), Gravity.CENTER));
        head.addView(tile, lp(dp(a, 30), dp(a, 30)));
        LinearLayout texts = vbox(a);
        texts.setPadding(dp(a, 12), 0, 0, 0);
        texts.addView(text(a, "Откат", 15, TEXT, true));
        TextView sub = text(a, "", 12, FAINT, false);
        sub.setPadding(0, dp(a, 2), 0, 0);
        texts.addView(sub);
        head.addView(texts, weight(1));
        card.addView(head);

        // таймлайн-волна
        DcrReplayTimeline tl = new DcrReplayTimeline(a);
        card.addView(tl, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

        // «момент» + «К сейчас»
        LinearLayout momentRow = hbox(a);
        TextView moment = text(a, "", 13, TEXT2, true);
        DcrUi.mono(moment);
        momentRow.addView(moment, weight(1));
        TextView nowBtn = text(a, "К сейчас", 12, YELLOW, true);
        nowBtn.setPadding(dp(a, 8), dp(a, 4), dp(a, 4), dp(a, 4));
        momentRow.addView(nowBtn);
        card.addView(momentRow, lpMargins(-1, -2, dp(a, 2), dp(a, 8), 0, 0));

        // чипсы длины
        LinearLayout chips = hbox(a);
        List<TextView> chipViews = new ArrayList<>();
        for (int i = 0; i < DcrPrefs.REPLAY_LENGTHS.length; i++) {
            TextView c = text(a, DcrPrefs.REPLAY_LEN_LABELS[i], 12, TEXT2, true);
            c.setGravity(Gravity.CENTER);
            c.setMinHeight(dp(a, 30));
            LinearLayout.LayoutParams p = weight(1);
            p.setMargins(i == 0 ? 0 : dp(a, 2.5f), 0, i == DcrPrefs.REPLAY_LENGTHS.length - 1 ? 0 : dp(a, 2.5f), 0);
            chips.addView(c, p);
            chipViews.add(c);
        }
        card.addView(chips, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

        // кнопка сохранить
        LinearLayout save = bigButton(a, IconView.DOWNLOAD, "Пока нечего сохранять", alpha(YELLOW, 0.18f), 0xFFF3BE5E);
        ((GradientDrawable) save.getBackground()).setStroke(dp(a, 1), alpha(YELLOW, 0.38f));
        card.addView(save, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

        TextView tip = text(a, "Без меню: удержи плавающую кнопку — откат сохранится сразу", 11, FAINT, false);
        tip.setGravity(Gravity.CENTER);
        card.addView(tip, lpMargins(-1, -2, 0, dp(a, 9), 0, 0));

        Runnable refreshChips = () -> {
            int cur = DcrPrefs.replayLengthSec();
            for (int i = 0; i < chipViews.size(); i++) {
                boolean on = DcrPrefs.REPLAY_LENGTHS[i] == cur;
                TextView c = chipViews.get(i);
                c.setBackground(roundStroke(on ? alpha(YELLOW, 0.2f) : 0x0DFFFFFF, dp(a, 10),
                        dp(a, 1), on ? alpha(YELLOW, 0.6f) : 0x00000000));
                c.setTextColor(on ? YELLOW : TEXT2);
            }
        };
        for (int i = 0; i < chipViews.size(); i++) {
            final int len = DcrPrefs.REPLAY_LENGTHS[i];
            onTap(chipViews.get(i), v -> {
                DcrPrefs.setReplayLengthSec(len);
                tl.followNow = true;
                refreshChips.run();
                f.runUpdaters();
            });
        }
        onTap(nowBtn, v -> {
            tl.followNow = true;
            f.runUpdaters();
        });
        tl.setOnChange((resized, done) -> {
            if (resized || tl.followNow) {
                double len = tl.clipEnd - tl.clipStart;
                if (tl.followNow && tl.clipStart <= tl.oldest + 0.5) len = 0;   // растянуто на весь звонок
                DcrPrefs.setReplayLengthSec((int) Math.round(len));
                refreshChips.run();
            }
            updateReplayCard(eng, tl, moment, nowBtn, chipViews, save);
        });

        onTap(save, v -> {
            if (eng.isReplaySaving() || tl.now - tl.oldest < 1) return;
            long len = Math.max(1, Math.round(tl.clipEnd - tl.clipStart));
            long ago = Math.max(0, Math.round(tl.now - tl.clipEnd));
            eng.saveReplay(len, ago, (item, err) -> {
                Activity t = DcrSheet.top(a);
                if (err != null) DcrSheet.message(t, "Откат", err);
                else if (item != null) DcrSheet.showSaved(t, item);
                f.runUpdaters();
            });
            f.runUpdaters();
        });

        refreshChips.run();
        f.updaters.add(() -> {
            sub.setText(replaySubtitle(eng));
            updateReplayCard(eng, tl, moment, nowBtn, chipViews, save);
        });
        return card;
    }

    private static String replaySubtitle(DcrRecorderEngine eng) {
        long av = eng.replayAvailableSec();
        long cap = eng.replayCapacitySec();
        boolean video = DcrPrefs.replayVideo();
        if (av < 1) return "пишется сам весь звонок, места на ~" + shortSpan(cap) + (video ? " · видео как на ПК" : "");
        return "записано " + DcrSheet.mmss(av) + " звонка" + (cap - av < 3600 ? " · места ещё на " + shortSpan(Math.max(0, cap - av)) : "")
                + (video && eng.isReplayRecording() ? " · + видео" : "");
    }

    private static void updateReplayCard(DcrRecorderEngine eng, DcrReplayTimeline tl, TextView moment,
                                         TextView nowBtn, List<TextView> chips, LinearLayout save) {
        double now = eng.replayClockSec();
        double av = Math.min(now, eng.replayAvailableSec());
        int prefLen = DcrPrefs.replayLengthSec();
        double len = prefLen;
        if (now < tl.now) tl.followNow = true;            // начался новый звонок
        tl.now = now;
        tl.oldest = now - av;
        if (!tl.dragging()) {
            double eff = (len <= 0 || len > av) ? av : len;
            double end = tl.followNow ? now : Math.max(tl.oldest + eff, Math.min(now, tl.clipEnd));
            tl.clipEnd = end;
            tl.clipStart = Math.max(tl.oldest, end - eff);
        }
        tl.setAlpha(av >= 1 ? 1f : 0.5f);
        tl.refresh();

        double st = tl.clipStart, en = tl.clipEnd, ago = Math.max(0, now - en);
        nowBtn.setVisibility(tl.followNow || av < 1 ? View.GONE : View.VISIBLE);
        moment.setText(av < 1 ? "Появится, когда пойдёт звонок"
                : ago < 1 ? DcrSheet.mmss(Math.round(st)) + " – сейчас"
                : DcrSheet.mmss(Math.round(st)) + " – " + DcrSheet.mmss(Math.round(en)) + " · " + shortSpan(ago) + " назад");
        for (int i = 0; i < chips.size(); i++) {
            chips.get(i).setAlpha(DcrPrefs.REPLAY_LENGTHS[i] == 0 || DcrPrefs.REPLAY_LENGTHS[i] <= Math.max(av, 1) ? 1f : 0.45f);
        }

        String label;
        boolean ready = av >= 1 || eng.isReplaySaving();
        if (eng.isReplaySaving()) label = eng.saveProgress() > 0 ? "Сохраняю… " + Math.round(eng.saveProgress() * 100) + "%" : "Сохраняю…";
        else if (av < 1) label = "Пока нечего сохранять";
        else if (en - st >= av - 0.5) label = "Сохранить весь звонок · " + DcrSheet.mmss(Math.round(av));
        else if (ago < 1) label = "Сохранить последние " + shortSpan(en - st);
        else label = "Сохранить этот момент · " + shortSpan(en - st);
        setBigButton(save, label, ready ? alpha(YELLOW, 0.18f) : alpha(YELLOW, 0.1f), ready ? 0xFFF3BE5E : alpha(0xFFF3BE5E, 0.6f));
        if (save.getBackground() instanceof GradientDrawable)
            ((GradientDrawable) save.getBackground()).setStroke(dp(save.getContext(), 1), alpha(YELLOW, ready ? 0.38f : 0.2f));
    }

    static void requestOverlayPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 23) return;
        DcrSheet.toast(a, "Разреши Discord «Поверх других окон»");
        try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + a.getPackageName())));
        } catch (Throwable t) {
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable t2) {
                DcrSheet.toast(a, "Открой настройки → Приложения → Discord → Поверх других окон");
            }
        }
    }

    static void stopAndShow(Activity a) {
        DcrRecorderEngine.get().stop((item, err) -> {
            DcrOverlay.refreshPills();
            Activity t = DcrSheet.top(a);
            if (err != null) DcrSheet.message(t, "Ошибка остановки", err);
            else if (item != null) DcrSheet.showSaved(t, item);
        });
    }

    /* ================================ вкладка «Голос» ================================ */

    static void buildVoice(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        TextView title = section(a, "Войсмод", true);
        body.addView(title);

        LinearLayout grid = vbox(a);
        grid.setBackground(roundStroke(SURFACE, dp(a, 20), dp(a, 1), CARD_STROKE));
        grid.setPadding(dp(a, 8), dp(a, 8), dp(a, 8), dp(a, 8));
        List<LinearLayout> tiles = new ArrayList<>();
        List<View> circles = new ArrayList<>();
        List<IconView> icons = new ArrayList<>();
        List<TextView> labels = new ArrayList<>();
        LinearLayout row = null;
        // «ИИ голоса» — сразу после «Обычный», как на айфоне: 24 плитки, шесть полных рядов
        final int[] order = new int[DcrVoiceFx.ORDER.length + 1];
        order[0] = DcrVoiceFx.ORDER[0];
        order[1] = AI;
        System.arraycopy(DcrVoiceFx.ORDER, 1, order, 2, DcrVoiceFx.ORDER.length - 1);
        for (int k = 0; k < order.length; k++) {
            int p = order[k];
            if (k % 4 == 0) {
                row = hbox(a);
                row.setGravity(Gravity.TOP);
                grid.addView(row, lpMargins(-1, -2, 0, k == 0 ? 0 : dp(a, 6), 0, 0));
            }
            LinearLayout t = vbox(a);
            t.setGravity(Gravity.CENTER_HORIZONTAL);
            t.setPadding(dp(a, 2), dp(a, 8), dp(a, 2), dp(a, 7));
            FrameLayout circle = new FrameLayout(a);
            IconView iv = new IconView(a, p == AI ? IconView.BRAIN : FX_ICON[p], Color.WHITE);
            circle.addView(iv, new FrameLayout.LayoutParams(dp(a, 19), dp(a, 19), Gravity.CENTER));
            t.addView(circle, lp(dp(a, 42), dp(a, 42)));
            TextView l = text(a, p == AI ? "ИИ голоса" : DcrVoiceFx.presetNameRu(p), 11, FAINT, true);
            l.setSingleLine(true);
            l.setEllipsize(TextUtils.TruncateAt.END);
            l.setGravity(Gravity.CENTER);
            t.addView(l, lpMargins(-1, -2, 0, dp(a, 5), 0, 0));
            final int preset = p;
            onTap(t, v -> {
                if (preset == AI) {
                    DcrAiUi.show(a);
                    return;
                }
                DcrAiVoice.turnOff();
                int now = DcrAudioHook.getVoiceFxPreset();
                int next = now == preset ? DcrVoiceFx.PRESET_OFF : preset;
                DcrAudioHook.setVoiceFxPreset(next);
                DcrPrefs.saveFxPreset(next);
                DcrOverlay.refreshPills();
                f.runUpdaters();
            });
            LinearLayout.LayoutParams lpc = weight(1);
            lpc.setMargins(k % 4 == 0 ? 0 : dp(a, 3), 0, k % 4 == 3 ? 0 : dp(a, 3), 0);
            row.addView(t, lpc);
            tiles.add(t);
            circles.add(circle);
            icons.add(iv);
            labels.add(l);
        }
        for (int k = order.length; k % 4 != 0; k++) row.addView(new View(a), weight(1));
        body.addView(grid);
        final int[] shown = {-1};
        f.updaters.add(() -> {
            int cur = DcrAiVoice.isOn() ? AI : DcrAudioHook.getVoiceFxPreset(), key = cur == AI ? AI + DcrAiVoice.voice() : cur;
            if (key == shown[0]) return;
            boolean animate = shown[0] >= 0;
            shown[0] = key;
            title.setText(cur == 0 ? "Войсмод" : "Войсмод · " + (cur == AI ? "ИИ: " + DcrAiVoice.currentName() : DcrVoiceFx.presetNameRu(cur)));
            for (int i = 0; i < tiles.size(); i++) {
                int p = order[i];
                boolean on = p == cur;
                int c = p == AI ? DcrAiUi.VIOLET : FX_COLOR[p];
                tiles.get(i).setBackground(on ? roundStroke(alpha(c, 0.16f), dp(a, 16), dp(a, 1), alpha(c, 0.5f)) : null);
                circles.get(i).setBackground(round(alpha(c, on ? 0.45f : p == 0 ? 0.35f : 0.13f), dp(a, 21)));
                icons.get(i).setColor(on || p == 0 ? Color.WHITE : c);
                labels.get(i).setTextColor(on ? TEXT : FAINT);
                if (on && animate) {
                    View cv = circles.get(i);
                    cv.setScaleX(0.8f);
                    cv.setScaleY(0.8f);
                    cv.animate().scaleX(1f).scaleY(1f).setDuration(360).setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
                    ring(a, (FrameLayout) cv, c);
                }
            }
        });
        body.addView(hint(a, "Тап — включить, «Обычный» — свой голос. Слышат все в войсе, сам себя ты не слышишь. "
                + "Самый настоящий женский голос — в папке «ИИ голоса». "
                + "Живые голоса пару секунд подстраиваются под твой — говори обычным тоном."));
        ListRow tune = listRow(a, IconView.SLIDERS, PINK, "Подогнать женский голос", "Высота и тембр под твой голос", null);
        tappable(tune.root, v -> showTuning(a));
        body.addView(group(a, tune.root), lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

        body.addView(section(a, "Микрофон", false));
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        IosSwitch micSw = toggle(a, eng.includeMicrophone);
        ListRow micRow = listRow(a, IconView.MIC, GREEN, "Мой микрофон в записи", null, micSw);
        micSw.setOnChange(on -> {
            eng.includeMicrophone = on;
            DcrPrefs.setIncludeMic(on);
        });
        IosSwitch gateSw = toggle(a, DcrPrefs.noiseGate());
        ListRow gateRow = listRow(a, IconView.GATE, SKY, "Шумодав микрофона", null, gateSw);
        gateSw.setOnChange(on -> {
            eng.noiseGateOn = on;
            DcrPrefs.setNoiseGate(on);
        });
        body.addView(group(a, micRow.root, gateRow.root));
        body.addView(hint(a, "Шумодав чистит только запись и откат — собеседники слышат тебя как обычно."));

        body.addView(section(a, "Войс-канал", false));
        IosSwitch joinSw = toggle(a, DcrJoinSound.enabled());
        joinSw.setOnChange(DcrJoinSound::setEnabled);
        body.addView(group(a, listRow(a, IconView.BELL, BLURPLE, "Звук входа и выхода", null, joinSw).root));
        body.addView(hint(a, "Звук входа и выхода — короткий сигнал, когда кто-то заходит или выходит из твоего войса. Слышишь только ты, в запись и в звонок он не попадает."));
    }

    /** Кольцо расходится от выбранного голоса. */
    private static void ring(Context c, FrameLayout circle, int color) {
        View r = new View(c);
        r.setBackground(roundStroke(Color.TRANSPARENT, dp(c, 21), dp(c, 2), color));
        circle.setClipChildren(false);
        for (ViewGroup p = circle; p != null && !(p instanceof android.widget.ScrollView); p = p.getParent() instanceof ViewGroup ? (ViewGroup) p.getParent() : null) {
            if (p != circle && p.getClipToOutline()) break;
            p.setClipChildren(false);
        }
        circle.addView(r, new FrameLayout.LayoutParams(-1, -1));
        r.animate().scaleX(1.45f).scaleY(1.45f).alpha(0f).setDuration(420).setInterpolator(EASE_OUT).withEndAction(() -> circle.removeView(r)).start();
    }

    /** «Женский голос»: высота и тембр, меняются прямо в войсе. */
    static void showTuning(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, null, "Женский голос", null);
        IosSlider tone = new IosSlider(a, 33).tint(PINK), timbre = new IosSlider(a, 41).tint(PINK);
        TextView t1 = DcrUi.mono(text(a, "", 13, TEXT2, true)), t2 = DcrUi.mono(text(a, "", 13, TEXT2, true));
        Runnable show = () -> {
            float t = (tone.index() - 16) / 2f;
            int m = timbre.index() - 15;
            t1.setText(t == 0 ? "обычная" : String.format(Locale.US, "%+.1f полутона", t));
            t2.setText(m == 0 ? "обычный" : String.format(Locale.US, "%+d%%", m));
        };
        Runnable load = () -> {
            tone.setIndex(Math.round(DcrPrefs.femaleTone() * 2) + 16, false);
            timbre.setIndex(DcrPrefs.femaleTimbre() - 85, false);
            show.run();
        };
        load.run();
        IosSlider.OnChange ch = (i, done) -> {
            show.run();
            DcrPrefs.setFemaleTuning((tone.index() - 16) / 2f, 85 + timbre.index());
        };
        tone.setOnChange(ch);
        timbre.setOnChange(ch);
        f.body.addView(section(a, "Высота", true));
        f.body.addView(tuneCard(a, t1, tone));
        f.body.addView(hint(a, "Для «Женский», «Девушка» и «Женщина». Если звучит как мультик — опусти, если как парень — подними. Меняется сразу, прямо в войсе."));
        f.body.addView(section(a, "Тембр", false));
        f.body.addView(tuneCard(a, t2, timbre));
        f.body.addView(hint(a, "Больше — голос «меньше» и звонче, меньше — взрослее и глубже. Если звучит гнусаво или по-детски, сдвинь влево."));
        LinearLayout reset = bigButton(a, 0, "Сбросить", SURFACE, RED);
        onTap(reset, v -> {
            DcrPrefs.setFemaleTuning(0, 100);
            load.run();
        });
        f.body.addView(reset, lpMargins(-1, -2, 0, dp(a, 18), 0, 0));
        f.body.addView(hint(a, "Совет: говори чуть мягче и тише обычного и не дави басом — эффект поднимает голос, а манеру речи ты задаёшь сам."));
        f.show();
    }

    private static View tuneCard(Activity a, TextView value, IosSlider s) {
        LinearLayout v = vbox(a);
        v.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
        v.setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 6));
        value.setGravity(Gravity.CENTER);
        v.addView(value, new LinearLayout.LayoutParams(-1, -2));
        v.addView(s, new LinearLayout.LayoutParams(-1, dp(a, 40)));
        return v;
    }

    /* ================================ вкладка «Ещё» ================================ */

    static void buildMore(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        DcrRecorderEngine eng = DcrRecorderEngine.get();

        body.addView(section(a, "Профиль", true));
        ListRow act = listRow(a, IconView.GAMEPAD, Color.WHITE, "Активность",
                "Игра, музыка, видео, сайт — что угодно в профиле", null);
        tappable(act.root, v -> DcrScreens.showActivity(a));
        body.addView(group(a, act.root));
        f.updaters.add(() -> {
            String s = DcrActivity.summary();
            act.subtitle.setText(s != null ? s : "Игра, музыка, видео, сайт — что угодно в профиле");
        });

        body.addView(section(a, "Discord", false));
        ListRow log = listRow(a, IconView.TRASH, RED, "Удалённые и изменённые", null, null);
        tappable(log.root, v -> DcrScreens.showMessageLog(a));
        ListRow hid = listRow(a, IconView.EYE, SKY, "Скрытые каналы", "и кто сидит в закрытых войсах", null);
        tappable(hid.root, v -> DcrScreens.showHidden(a));
        IosSwitch hidSw = toggle(a, DcrGateway.hiddenInList());
        ListRow hidList = listRow(a, IconView.EYE_SLASH, SKY, "Скрытые каналы в списке",
                "🔒 прямо среди каналов сервера · после перезапуска Discord", hidSw);
        hidSw.setOnChange(DcrGateway::setHiddenInList);
        IosSwitch logSw = toggle(a, DcrGateway.loggingEnabled());
        ListRow logOn = listRow(a, IconView.TRAY, GRAY, "Сохранять сообщения", null, logSw);
        logSw.setOnChange(DcrGateway::setLoggingEnabled);
        IosSwitch keepSw = toggle(a, DcrGateway.keeperEnabled());
        ListRow keep = listRow(a, IconView.BUBBLE, AMBER, "Удалённые и правки в чате",
                "🗑️ и ✏️ прямо в переписке — и после повторного открытия канала", keepSw);
        keepSw.setOnChange(DcrGateway::setKeeperEnabled);
        IosSwitch netSw = toggle(a, DcrNet.enabled());
        ListRow net = listRow(a, IconView.GLOBE, BLURPLE, "Работать без VPN",
                "Обход блокировки по имени сайта · помогает не у всех провайдеров", netSw);
        netSw.setOnChange(DcrNet::setEnabled);
        ListRow diag = listRow(a, IconView.PULSE, GRAY, "Диагностика", null, null);
        tappable(diag.root, v -> DcrScreens.showDiagnostics(a));
        IosSwitch banSw = toggle(a, DcrGateway.deleteBanners());
        ListRow ban = listRow(a, IconView.BELL, RED, "Сразу показывать удалённые", "Плашка сверху: кто, что и где удалил", banSw);
        banSw.setOnChange(DcrGateway::setDeleteBanners);
        IosSwitch medSw = toggle(a, DcrMediaKeep.enabled());
        ListRow med = listRow(a, IconView.PHOTO, SKY, "Сохранять фото и голосовые",
                "Скачиваются сразу (до 8 МБ): из ЛС всегда, с серверов по Wi‑Fi", medSw);
        medSw.setOnChange(DcrMediaKeep::setEnabled);
        body.addView(group(a, log.root, hid.root, hidList.root, logOn.root, ban.root, med.root, keep.root, net.root, diag.root));
        TextView gw = hint(a, DcrGateway.statusText());
        body.addView(gw);
        Runnable counts = () -> {
            int del = DcrGateway.logCount(DcrGateway.KIND_DELETED), ed = DcrGateway.logCount(DcrGateway.KIND_EDITED);
            log.detail.setText(del > 0 || ed > 0 ? del + " / " + ed : "");
            int h = DcrGateway.hiddenCount();
            hid.detail.setText(h > 0 ? String.valueOf(h) : "");
            gw.setText(DcrGateway.statusText());
        };
        f.updaters.add(counts);

        body.addView(section(a, "Запись", false));
        IosSwitch repSw = toggle(a, DcrPrefs.replayEnabled());
        ListRow rep = listRow(a, IconView.HISTORY, YELLOW, "Откат звонка",
                "Весь звонок пишется сам, сохраняешь любой кусок", repSw);
        IosSwitch vidSw = toggle(a, DcrPrefs.replayVideo());
        ListRow vid = listRow(a, IconView.USERS_CARD, PURPLE, "Откат с видео", "Как на ПК: все демки, участники, кто говорит", vidSw);
        vidSw.setOnChange(on -> DcrPrefs.putBool("replay_video", on));
        repSw.setOnChange(DcrPrefs::setReplayEnabled);
        ListRow wav = listRow(a, IconView.WAVE, GREEN, "Записать только звук", "WAV без сжатия: все участники + ты", null);
        tappable(wav.root, v -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                stopAndShow(a);
            } else if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                DcrSheet.toast(a, "Сейчас идёт запись видео — останови её на вкладке «Запись»");
            } else {
                eng.startVoice(a, err -> {
                    DcrOverlay.refreshPills();
                    if (err != null) DcrSheet.message(DcrSheet.top(a), "Не получилось начать запись", err);
                });
            }
        });
        f.updaters.add(() -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                wav.title.setText("Идёт запись звука · " + DcrSheet.mmss(eng.elapsedSeconds()));
                wav.title.setTextColor(RED);
                wav.subtitle.setText("Нажми, чтобы остановить и сохранить WAV");
            } else {
                wav.title.setText("Записать только звук");
                wav.title.setTextColor(TEXT);
                wav.subtitle.setText("WAV без сжатия: все участники + ты");
            }
        });
        ListRow clr = listRow(a, IconView.TRASH, RED, "Очистить откат", "Удалить накопленные минуты звонка", null);
        tappable(clr.root, v -> DcrSheet.confirm(a, "Очистить откат?", "Накопленные минуты будут удалены",
                "Очистить", () -> eng.clearReplay(() -> DcrSheet.toast(a, "Откат очищен"))));
        body.addView(group(a, rep.root, vid.root, wav.root, clr.root));

        String ver = "?";
        try {
            ver = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
            // нет версии
        }
        TextView foot = hint(a, "klounnii · Discord " + ver);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, dp(a, 16), 0, 0);
        body.addView(foot, new LinearLayout.LayoutParams(-1, -2));
    }
}
