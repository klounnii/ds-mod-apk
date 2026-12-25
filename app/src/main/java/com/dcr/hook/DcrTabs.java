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

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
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

    static final int SURFACE = CARD;
    static final int FAINT = TEXT2;
    static final int PURPLE = 0xFF9B59F6;
    static final int SKY = 0xFF0EA5E9;
    static final int GRAY = 0xFF4E5058;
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
            0xFF4E5058, 0xFFA0785A, 0xFFF23F43, 0xFFF0B232,
            0xFF00A8FC, 0xFF23A55A, 0xFF5865F2, 0xFFE67E22,
            0xFFEB459E, 0xFF3B82F6, 0xFF3BA55C, 0xFF1ABC9C,
            0xFF7F8C8D, 0xFF0EA5E9, 0xFF9B59F6, 0xFF7C3AED,
            0xFFFF73C0, 0xFFB08968, 0xFFD946EF, 0xFF22C1A4,
            0xFF4A7DFF, 0xFFEF7D32, 0xFF94A3B8};

    static int alpha(int color, float a) {
        return (Math.round(a * 255) << 24) | (color & 0x00FFFFFF);
    }

    /* ================================ строительные блоки ================================ */

    /** Заголовок раздела: «В ВОЙСЕ», «МИКРОФОН»… */
    static TextView section(Context c, String s, boolean first) {
        TextView t = text(c, s.toUpperCase(new Locale("ru")), 12, FAINT, true);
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
        tile.setBackground(round(mono ? Color.WHITE : alpha(color, 0.17f), dp(c, 8)));
        IconView iv = new IconView(c, icon, mono ? 0xFF0A0A0B : color);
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
        tile.setBackground(round(color, dp(c, 13)));
        tile.addView(new IconView(c, icon, Color.WHITE), new FrameLayout.LayoutParams(dp(c, 19), dp(c, 19), Gravity.CENTER));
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

        ListRow rec = wideTile(a, IconView.RECORD, RED, "Записать звонок",
                "MP4 как на ПК: все демки, участники, кто говорит, дата и время");
        onTap(rec.root, v -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                stopAndShow(a);
            } else if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                DcrSheet.toast(a, "Сейчас идёт запись звука — останови её во вкладке «Ещё»");
            } else {
                eng.startScreen(a, err -> {
                    DcrOverlay.refreshPills();
                    if (err != null) DcrSheet.message(DcrSheet.top(a), "Не получилось начать запись", err);
                    else DcrSheet.toast(a, "Запись пошла — кнопка покажет время");
                });
                f.dismiss();
            }
        });
        body.addView(rec.root, new LinearLayout.LayoutParams(-1, -2));
        f.updaters.add(() -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                rec.title.setText("Идёт запись · " + DcrSheet.mmss(eng.elapsedSeconds()));
                rec.title.setTextColor(RED);
                rec.subtitle.setText("Нажми, чтобы остановить и сохранить MP4");
            } else {
                rec.title.setText("Записать звонок");
                rec.title.setTextColor(TEXT);
                rec.subtitle.setText("MP4 как на ПК: все демки, участники, кто говорит, дата и время");
            }
        });

        if (DcrPrefs.replayEnabled()) body.addView(replayCard(f), gap(a, 12));

        body.addView(section(a, "В войсе", false));
        body.addView(voiceCard(f), gap(a, 12));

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
        body.addView(group(a, win.root), gap(a, 12));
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
        body.addView(group(a, saved.root));
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            int n = DcrRecordingStore.list(app, eng.activeFileName()).size();
            DcrSheet.main.post(() -> saved.detail.setText(n > 0 ? String.valueOf(n) : ""));
        }, "dcr-count").start();
    }

    /** «В войсе»: кто в канале и с чего сидит (из gateway), иначе — подсказка. */
    static View voiceCard(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout card = vbox(a);
        card.setBackground(roundStroke(SURFACE, dp(a, 16), dp(a, 1), CARD_STROKE));
        card.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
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
                    13, 0xFFB5BAC1, true);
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

    private static View memberRow(Context c, DcrGateway.VoiceMember m) {
        LinearLayout row = hbox(c);
        row.setPadding(0, dp(c, 4), 0, dp(c, 4));
        row.setTag(m.me ? "me" : "remote");
        FrameLayout av = new FrameLayout(c);
        int hue = (int) (Math.abs((long) m.id.hashCode()) % 6);
        int[] avc = {0xFF5865F2, 0xFF3BA55C, 0xFFFAA61A, 0xFFED4245, 0xFFEB459E, 0xFF747F8D};
        View ring = new View(c);
        ring.setTag("ring");
        ring.setBackground(roundStroke(Color.TRANSPARENT, dp(c, 16), dp(c, 2), Color.TRANSPARENT));
        av.addView(ring, new FrameLayout.LayoutParams(dp(c, 32), dp(c, 32)));
        TextView ini = text(c, m.name.isEmpty() ? "?" : m.name.substring(0, 1).toUpperCase(), 12, Color.WHITE, true);
        ini.setGravity(Gravity.CENTER);
        ini.setBackground(round(avc[hue], dp(c, 13)));
        av.addView(ini, new FrameLayout.LayoutParams(dp(c, 26), dp(c, 26), Gravity.CENTER));
        row.addView(av, lp(dp(c, 32), dp(c, 32)));
        TextView n = text(c, m.name + (m.me ? " (ты)" : ""), 14, TEXT, true);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setPadding(dp(c, 10), 0, dp(c, 6), 0);
        row.addView(n, weight(1));
        int pi = m.platform == DcrGateway.PLATFORM_DESKTOP ? IconView.DESKTOP
                : m.platform == DcrGateway.PLATFORM_MOBILE ? IconView.MOBILE
                : m.platform == DcrGateway.PLATFORM_WEB ? IconView.GLOBE : 0;
        if (m.streaming) {
            TextView live = text(c, "LIVE", 10, Color.WHITE, true);
            live.setBackground(round(RED, dp(c, 4)));
            live.setPadding(dp(c, 4), dp(c, 1), dp(c, 4), dp(c, 1));
            row.addView(live, lpMargins(-2, -2, 0, 0, dp(c, 6), 0));
        }
        if (m.video) row.addView(new IconView(c, IconView.VIDEO, FAINT), lpMargins(dp(c, 15), dp(c, 15), 0, 0, dp(c, 6), 0));
        if (m.selfMute || m.serverMute) row.addView(new IconView(c, IconView.MIC_OFF, m.serverMute ? RED : FAINT),
                lpMargins(dp(c, 15), dp(c, 15), 0, 0, dp(c, 6), 0));
        if (m.selfDeaf || m.serverDeaf) row.addView(new IconView(c, IconView.DEAF, m.serverDeaf ? RED : FAINT),
                lpMargins(dp(c, 15), dp(c, 15), 0, 0, dp(c, 6), 0));
        if (pi != 0) {
            TextView plat = text(c, DcrGateway.platformName(m.platform), 11, FAINT, true);
            LinearLayout pb = hbox(c);
            pb.setBackground(round(0xFF232428, dp(c, 8)));
            pb.setPadding(dp(c, 6), dp(c, 3), dp(c, 7), dp(c, 3));
            pb.addView(new IconView(c, pi, FAINT), lpMargins(dp(c, 12), dp(c, 12), 0, 0, dp(c, 4), 0));
            pb.addView(plat);
            row.addView(pb);
        }
        return row;
    }

    /** Зелёное кольцо у говорящего: ты — по своему микрофону, собеседники — по звуку звонка. */
    private static void updateSpeaking(LinearLayout card, DcrGateway.VoiceRoom room) {
        if (room == null) return;
        boolean meTalk = DcrAudioHook.isMicSpeaking();
        boolean remoteTalk = DcrAudioHook.isRemoteSpeaking();
        int remotes = 0;
        for (DcrGateway.VoiceMember m : room.members) if (!m.me) remotes++;
        for (int i = 0; i < card.getChildCount(); i++) {
            View row = card.getChildAt(i);
            Object tag = row.getTag();
            if (tag == null) continue;
            View ring = row.findViewWithTag("ring");
            if (ring == null) continue;
            boolean on = "me".equals(tag) ? meTalk : (remoteTalk && remotes == 1);
            ((GradientDrawable) ring.getBackground()).setStroke(dp(card.getContext(), 2), on ? GREEN : Color.TRANSPARENT);
        }
    }

    /** Карточка «Откат»: ползунок 1–45 мин, быстрые кнопки, «Сохранить последние N мин». */
    /** Короткая длительность: «30с», «1:35», «5 мин», «1.5 ч» — как DCRShortSpan из iOS. */
    static String shortSpan(double t) {
        if (t < 60) return Math.round(t) + " с";
        if (t < 600 && Math.abs(t - Math.round(t / 60.0) * 60.0) >= 1) return DcrSheet.mmss(Math.round(t));
        if (t < 3600) return Math.round(t / 60.0) + " мин";
        double h = t / 3600.0;
        return (h % 1.0) < 0.05 ? Math.round(h) + " ч" : String.format(Locale.US, "%.1f ч", h);
    }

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
        moment.setTypeface(android.graphics.Typeface.MONOSPACE);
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
        if (av < 1) return "пишется сам весь звонок · видео как на ПК";
        return "записано " + DcrSheet.mmss(av) + " звонка" + (eng.isReplayRecording() ? " · + видео" : "");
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
        if (eng.isReplaySaving()) label = "Сохраняю…";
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
        TextView title = section(a, "Войсмод · выкл", true);
        body.addView(title);

        LinearLayout grid = vbox(a);
        grid.setBackground(roundStroke(SURFACE, dp(a, 20), dp(a, 1), CARD_STROKE));
        grid.setPadding(dp(a, 8), dp(a, 8), dp(a, 8), dp(a, 8));
        List<LinearLayout> tiles = new ArrayList<>();
        List<View> circles = new ArrayList<>();
        List<IconView> icons = new ArrayList<>();
        List<TextView> labels = new ArrayList<>();
        LinearLayout row = null;
        for (int k = 0; k < DcrVoiceFx.ORDER.length; k++) {
            int p = DcrVoiceFx.ORDER[k];
            if (k % 4 == 0) {
                row = hbox(a);
                row.setGravity(Gravity.TOP);
                grid.addView(row, lpMargins(-1, -2, 0, k == 0 ? 0 : dp(a, 6), 0, 0));
            }
            LinearLayout t = vbox(a);
            t.setGravity(Gravity.CENTER_HORIZONTAL);
            t.setPadding(dp(a, 2), dp(a, 8), dp(a, 2), dp(a, 7));
            FrameLayout circle = new FrameLayout(a);
            IconView iv = new IconView(a, FX_ICON[p], Color.WHITE);
            circle.addView(iv, new FrameLayout.LayoutParams(dp(a, 19), dp(a, 19), Gravity.CENTER));
            t.addView(circle, lp(dp(a, 42), dp(a, 42)));
            TextView l = text(a, DcrVoiceFx.presetNameRu(p), 11, FAINT, true);
            l.setSingleLine(true);
            l.setEllipsize(TextUtils.TruncateAt.END);
            l.setGravity(Gravity.CENTER);
            t.addView(l, lpMargins(-1, -2, 0, dp(a, 5), 0, 0));
            final int preset = p;
            onTap(t, v -> {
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
        for (int k = DcrVoiceFx.ORDER.length; k % 4 != 0; k++) row.addView(new View(a), weight(1));
        body.addView(grid);
        View tuning = femaleTuning(a);
        body.addView(tuning, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));
        final int[] shown = {-1};
        f.updaters.add(() -> {
            int cur = DcrAudioHook.getVoiceFxPreset();
            if (cur == shown[0]) return;
            boolean animate = shown[0] >= 0;
            shown[0] = cur;
            tuning.setVisibility(cur == DcrVoiceFx.PRESET_FEMALE || cur == DcrVoiceFx.PRESET_GIRL || cur == DcrVoiceFx.PRESET_LADY
                    ? View.VISIBLE : View.GONE);
            title.setText(cur == 0 ? "ВОЙСМОД · ВЫКЛ" : "ВОЙСМОД · " + DcrVoiceFx.presetNameRu(cur).toUpperCase(new Locale("ru")));
            for (int i = 0; i < tiles.size(); i++) {
                int p = DcrVoiceFx.ORDER[i];
                boolean on = p == cur;
                int c = FX_COLOR[p];
                tiles.get(i).setBackground(on ? roundStroke(alpha(c, 0.16f), dp(a, 16), dp(a, 1), alpha(c, 0.5f)) : null);
                circles.get(i).setBackground(round(on ? c : alpha(c, p == 0 ? 0.35f : 0.16f), dp(a, 21)));
                icons.get(i).setColor(on || p == 0 ? Color.WHITE : c);
                labels.get(i).setTextColor(on ? TEXT : FAINT);
                if (on && animate) {
                    View cv = circles.get(i);
                    cv.setScaleX(0.8f);
                    cv.setScaleY(0.8f);
                    cv.animate().scaleX(1f).scaleY(1f).setDuration(360).setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
                }
            }
        });
        body.addView(hint(a, "Тап — включить, «Выкл» — свой голос. Слышат все в войсе, сам себя ты не слышишь. "
                + "Живые голоса пару секунд подстраиваются под твой — говори обычным тоном."));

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
    }

    /** «Настрой под себя» для женских голосов: выше/ниже и тембр (как в iOS). */
    private static View femaleTuning(Activity a) {
        LinearLayout v = vbox(a);
        v.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
        v.setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 10));
        IosSlider tone = new IosSlider(a, 17), timbre = new IosSlider(a, 9);
        TextView t1 = text(a, "", 13, TEXT, true), t2 = text(a, "", 13, TEXT, true);
        Runnable show = () -> {
            int t = tone.index() - 8, m = 85 + timbre.index() * 5;
            t1.setText("Высота: " + (t == 0 ? "обычная" : t > 0 ? "выше на " + t : "ниже на " + -t));
            t2.setText("Тембр: " + (m == 100 ? "обычный" : m > 100 ? "тоньше +" + (m - 100) + "%" : "плотнее −" + (100 - m) + "%"));
        };
        tone.setIndex(DcrPrefs.femaleTone() + 8, false);
        timbre.setIndex((DcrPrefs.femaleTimbre() - 85) / 5, false);
        IosSlider.OnChange ch = (i, done) -> {
            show.run();
            DcrPrefs.setFemaleTuning(tone.index() - 8, 85 + timbre.index() * 5);
        };
        tone.setOnChange(ch);
        timbre.setOnChange(ch);
        show.run();
        v.addView(t1);
        v.addView(tone, new LinearLayout.LayoutParams(-1, dp(a, 34)));
        v.addView(t2, lpMargins(-1, -2, 0, dp(a, 4), 0, 0));
        v.addView(timbre, new LinearLayout.LayoutParams(-1, dp(a, 34)));
        return v;
    }

    /* ================================ вкладка «Звуки» ================================ */

    static Set<String> favorites() {
        String s = DcrPrefs.string("sp_favs", "");
        Set<String> out = new HashSet<>();
        for (String x : s.split("\n")) if (!x.isEmpty()) out.add(x);
        return out;
    }

    static void setFavorite(String name, boolean on) {
        Set<String> f = favorites();
        if (on) f.add(name);
        else f.remove(name);
        DcrPrefs.putString("sp_favs", TextUtils.join("\n", f));
    }

    static String soundTitle(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    static void buildSounds(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        LinearLayout wrap = vbox(a);
        body.addView(wrap);
        final String[] sig = {null};
        Runnable rebuild = () -> {
            List<File> clips = DcrOverlay.listClips(a);
            Set<String> favs = favorites();
            String playing = DcrAudioHook.soundpadName();
            StringBuilder s = new StringBuilder(String.valueOf(playing));
            for (File c : clips) s.append('|').append(c.getName()).append(favs.contains(c.getName()));
            if (s.toString().equals(sig[0])) return;
            sig[0] = s.toString();
            wrap.removeAllViews();
            List<File> ordered = new ArrayList<>();
            for (File c : clips) if (favs.contains(c.getName())) ordered.add(c);
            for (File c : clips) if (!favs.contains(c.getName())) ordered.add(c);

            if (playing != null) {
                LinearLayout stop = bigButton(a, IconView.STOP, "Стоп · " + playing, RED, Color.WHITE);
                onTap(stop, v -> {
                    DcrAudioHook.stopSoundpad();
                    f.runUpdaters();
                });
                wrap.addView(stop, gap(a, 14));
            }
            wrap.addView(section(a, clips.isEmpty() ? "Звуки" : "Звуки · " + clips.size(), true));
            List<View> cells = new ArrayList<>();
            for (File c : ordered) cells.add(soundTile(f, c, favs.contains(c.getName()), c.getName().equals(playing)));
            cells.add(addTile(a));
            for (int i = 0; i < cells.size(); i += 2) {
                LinearLayout row = hbox(a);
                LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(a, 48), 1f);
                l1.setMargins(0, 0, dp(a, 4), 0);
                row.addView(cells.get(i), l1);
                LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(a, 48), 1f);
                l2.setMargins(dp(a, 4), 0, 0, 0);
                row.addView(i + 1 < cells.size() ? cells.get(i + 1) : new View(a), l2);
                wrap.addView(row, gap(a, 8));
            }
            wrap.addView(hint(a, clips.isEmpty()
                    ? "Нажми «Добавить» и выбери MP3 / WAV / M4A / OGG из «Файлов»."
                    : "Тап — играть, тап ещё раз — стоп. Удержи звук: избранное, удалить."));

            wrap.addView(section(a, "Как играет", false));
            IosSwitch rep = toggle(a, DcrAudioHook.getSoundpadReplaceMic());
            ListRow r1 = listRow(a, IconView.SWAP, Color.WHITE, "Заменять микрофон", "Выкл — звук поверх голоса", rep);
            rep.setOnChange(on -> {
                DcrAudioHook.setSoundpadReplaceMic(on);
                DcrPrefs.saveSoundpad(on, DcrAudioHook.getSoundpadLocalMonitor());
            });
            IosSwitch mon = toggle(a, DcrAudioHook.getSoundpadLocalMonitor());
            ListRow r2 = listRow(a, IconView.SPEAKER, GREEN, "Слышать самому", null, mon);
            mon.setOnChange(on -> {
                DcrAudioHook.setSoundpadLocalMonitor(on);
                DcrPrefs.saveSoundpad(DcrAudioHook.getSoundpadReplaceMic(), on);
            });
            IosSwitch loop = toggle(a, DcrAudioHook.getSoundpadLoop());
            ListRow r3 = listRow(a, IconView.REPEAT, PURPLE, "Повторять", "Играет по кругу, пока не нажмёшь «Стоп»", loop);
            loop.setOnChange(on -> {
                DcrAudioHook.setSoundpadLoop(on);
                DcrPrefs.putBool("sp_loop", on);
            });
            wrap.addView(group(a, r1.root, r2.root, r3.root));

            LinearLayout vol = vbox(a);
            vol.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
            vol.setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 8));
            TextView vt = text(a, "Громкость звуков: " + Math.round(DcrAudioHook.getSoundpadVolume() * 100) + "%", 13, TEXT, true);
            IosSlider vs = new IosSlider(a, 10);
            vs.setIndex(Math.round(DcrAudioHook.getSoundpadVolume() * 10) - 1, false);
            vs.setOnChange((i, done) -> {
                int pc = (i + 1) * 10;
                vt.setText("Громкость звуков: " + pc + "%");
                DcrAudioHook.setSoundpadVolume(pc / 100f);
                if (done) DcrPrefs.saveSoundpadVolume(pc);
            });
            vol.addView(vt);
            vol.addView(vs, new LinearLayout.LayoutParams(-1, dp(a, 34)));
            wrap.addView(vol, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));
            wrap.addView(hint(a, "Громкость у всех звуков одинаковая сама. Пока играет звук, мод ставит шумоподавление Discord на паузу — "
                    + "иначе оно вырезает музыку, — потом всё возвращается как было."));
        };
        DcrSheet.setSoundsChanged(() -> {
            sig[0] = null;
            rebuild.run();
        });
        rebuild.run();
        f.updaters.add(rebuild);
    }

    private static View soundTile(DcrSheet.Frame f, File clip, boolean fav, boolean playing) {
        Activity a = f.activity;
        FrameLayout t = new FrameLayout(a);
        t.setBackground(pressable(roundStroke(playing ? alpha(0xFF23A55A, 0.18f) : SURFACE, dp(a, 16),
                dp(a, playing ? 1.5f : 1), playing ? alpha(0xFF23A55A, 0.7f) : CARD_STROKE), dp(a, 16)));
        LinearLayout row = hbox(a);
        row.setPadding(dp(a, 9), 0, dp(a, 16), 0);
        int tint = playing ? 0xFF23A55A : PURPLE;
        FrameLayout ic = new FrameLayout(a);
        ic.setBackground(round(alpha(tint, 0.22f), dp(a, 15)));
        ic.addView(new IconView(a, playing ? IconView.STOP : IconView.PLAY, tint),
                new FrameLayout.LayoutParams(dp(a, 12), dp(a, 12), Gravity.CENTER));
        row.addView(ic, lp(dp(a, 30), dp(a, 30)));
        if (playing) {
            ValueAnimator beat = ValueAnimator.ofFloat(0.9f, 1.1f);
            beat.setDuration(500);
            beat.setRepeatMode(ValueAnimator.REVERSE);
            beat.setRepeatCount(ValueAnimator.INFINITE);
            beat.addUpdateListener(x -> {
                float s = (Float) x.getAnimatedValue();
                ic.setScaleX(s);
                ic.setScaleY(s);
            });
            ic.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) { beat.start(); }
                @Override public void onViewDetachedFromWindow(View v) { beat.cancel(); }
            });
        }
        TextView l = text(a, soundTitle(clip), 14, TEXT, true);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setPadding(dp(a, 9), 0, 0, 0);
        row.addView(l, weight(1));
        t.addView(row, new FrameLayout.LayoutParams(-1, -1));
        if (fav) {
            IconView star = new IconView(a, IconView.STAR, YELLOW);
            FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(a, 10), dp(a, 10), Gravity.TOP | Gravity.END);
            sp.setMargins(0, dp(a, 6), dp(a, 7), 0);
            t.addView(star, sp);
        }
        onTap(t, v -> {
            if (clip.getName().equals(DcrAudioHook.soundpadName())) {
                DcrAudioHook.stopSoundpad();
                f.runUpdaters();
                return;
            }
            new Thread(() -> {
                try {
                    DcrAudioHook.playSoundpadFile(clip);
                    DcrSheet.main.post(f::runUpdaters);
                } catch (Throwable e) {
                    DcrLog.e("soundpad", e);
                    DcrSheet.main.post(() -> DcrSheet.message(a, "Звук не включился",
                            e.getMessage() != null ? e.getMessage() : "Неподдерживаемый формат"));
                }
            }, "dcr-soundpad").start();
        });
        t.setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            soundMenu(a, clip);
            return true;
        });
        return t;
    }

    private static View addTile(Activity a) {
        LinearLayout t = hbox(a);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pressable(roundStroke(alpha(PURPLE, 0.10f), dp(a, 16), dp(a, 1), alpha(PURPLE, 0.4f)), dp(a, 16)));
        t.addView(new IconView(a, IconView.PLUS, PURPLE), lpMargins(dp(a, 14), dp(a, 14), 0, 0, dp(a, 6), 0));
        t.addView(text(a, "Добавить", 14, PURPLE, true));
        onTap(t, v -> DcrOverlay.pickAudio(a));
        return t;
    }

    private static void soundMenu(Activity a, File clip) {
        boolean fav = favorites().contains(clip.getName());
        DcrSheet.Frame f = new DcrSheet.Frame(a, null, soundTitle(clip),
                String.format(Locale.US, "%.1f МБ", clip.length() / (1024.0 * 1024.0)));
        ListRow play = listRow(a, IconView.PLAY, PURPLE, "Играть", null, null);
        tappable(play.root, v -> f.closeThen(() -> new Thread(() -> {
            try {
                DcrAudioHook.playSoundpadFile(clip);
            } catch (Throwable e) {
                DcrLog.e("soundpad", e);
            }
        }, "dcr-soundpad").start()));
        ListRow star = listRow(a, IconView.STAR, YELLOW, fav ? "Убрать из избранного" : "В избранное (наверх)", null, null);
        tappable(star.root, v -> f.closeThen(() -> {
            setFavorite(clip.getName(), !fav);
            DcrSheet.onSoundsChanged();
        }));
        ListRow del = listRow(a, IconView.TRASH, RED, "Удалить", null, null);
        del.title.setTextColor(RED);
        tappable(del.root, v -> f.closeThen(() -> DcrSheet.confirm(a, "Удалить звук?", clip.getName(), "Удалить", () -> {
            //noinspection ResultOfMethodCallIgnored
            clip.delete();
            setFavorite(clip.getName(), false);
            DcrSheet.onSoundsChanged();
        })));
        f.body.addView(group(a, play.root, star.root, del.root));
        f.show();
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
        body.addView(group(a, log.root, hid.root, hidList.root, logOn.root, keep.root, net.root, diag.root));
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
        ListRow rep = listRow(a, IconView.HISTORY, YELLOW, "Откат до 45 мин",
                "Звонок пишется на диск, сохраняешь сколько нужно", repSw);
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
        body.addView(group(a, rep.root, wav.root, clr.root));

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
