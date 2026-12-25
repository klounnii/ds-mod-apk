package com.dcr.hook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.dcr.core.DcrVoiceFx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.dcr.hook.DcrTabs.*;
import static com.dcr.hook.DcrUi.*;

/** Вложенные экраны «Ещё»: лог сообщений, скрытые каналы, активность, диагностика. */
final class DcrScreens {
    private DcrScreens() {}

    static String buildStamp(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static FrameLayout iconTile(Context c, int icon, int color) {
        FrameLayout t = new FrameLayout(c);
        t.setBackground(round(color == Color.WHITE ? Color.WHITE : alpha(color, 0.17f), dp(c, 12)));
        t.addView(new IconView(c, icon, color == Color.WHITE ? 0xFF0A0A0B : color),
                new FrameLayout.LayoutParams(dp(c, 20), dp(c, 20), Gravity.CENTER));
        t.setLayoutParams(lp(dp(c, 44), dp(c, 44)));
        return t;
    }

    static void copy(Context c, String label, String text) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        DcrSheet.toast(c, "Скопировано");
    }

    /** Двухпозиционный переключатель (как UISegmentedControl). */
    private static LinearLayout segmented(Context c, String[] names, int sel, java.util.function.IntConsumer onPick) {
        LinearLayout seg = hbox(c);
        seg.setBackground(round(0x0DFFFFFF, dp(c, 12)));
        seg.setPadding(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
        List<TextView> items = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            TextView t = text(c, names[i], 13, TEXT2, true);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(c, 32));
            seg.addView(t, weight(1));
            items.add(t);
        }
        Runnable[] paint = new Runnable[1];
        final int[] cur = {sel};
        paint[0] = () -> {
            for (int i = 0; i < items.size(); i++) {
                boolean on = i == cur[0];
                items.get(i).setBackground(on ? round(Color.WHITE, dp(c, 9)) : null);
                items.get(i).setTextColor(on ? 0xFF0A0A0B : TEXT2);
            }
        };
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            onTap(items.get(i), v -> {
                if (cur[0] == idx) return;
                cur[0] = idx;
                paint[0].run();
                onPick.accept(idx);
            });
        }
        paint[0].run();
        return seg;
    }

    /* ============================ удалённые и изменённые ============================ */

    static void showMessageLog(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, iconTile(a, IconView.TRASH, RED), "Удалённые и правки",
                "сохраняются, пока Discord открыт");
        final int[] kind = {DcrGateway.KIND_DELETED};
        LinearLayout list = vbox(a);
        final String[] sig = {null};
        Runnable fill = () -> {
            List<DcrGateway.LogEntry> items = DcrGateway.logEntries(kind[0]);
            String s = kind[0] + "|" + items.size() + "|" + (items.isEmpty() ? 0 : items.get(0).updated);
            if (s.equals(sig[0])) return;
            sig[0] = s;
            list.removeAllViews();
            if (items.isEmpty()) {
                LinearLayout card = vbox(a);
                card.setBackground(roundStroke(SURFACE, dp(a, 16), dp(a, 1), CARD_STROKE));
                card.setPadding(dp(a, 14), dp(a, 14), dp(a, 14), dp(a, 14));
                TextView t = text(a, kind[0] == DcrGateway.KIND_DELETED
                        ? "Пока ничего не удаляли. Когда кто-то удалит сообщение в канале, который Discord загрузил, оно появится тут."
                        : "Пока ничего не меняли. Тут будут все версии изменённых сообщений.", 13, FAINT, false);
                t.setLineSpacing(0, 1.15f);
                card.addView(t);
                list.addView(card);
                return;
            }
            int shown = 0;
            for (DcrGateway.LogEntry e : items) {
                if (shown++ >= 300) break;
                list.addView(entryCard(a, e), gap(a, 8));
            }
        };
        f.body.addView(segmented(a, new String[]{"Удалённые", "Изменённые"}, 0, idx -> {
            kind[0] = idx == 0 ? DcrGateway.KIND_DELETED : DcrGateway.KIND_EDITED;
            f.swapBody(() -> {
                sig[0] = null;
                fill.run();
            });
        }), gap(a, 12));
        f.body.addView(list);
        TextView clear = text(a, "Очистить всё", 14, RED, true);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(0, dp(a, 14), 0, dp(a, 6));
        onTap(clear, v -> DcrSheet.confirm(a, "Очистить лог?", "Все сохранённые удалённые и изменённые сообщения пропадут",
                "Очистить", () -> {
                    DcrGateway.clearLog();
                    sig[0] = null;
                    fill.run();
                }));
        f.body.addView(clear, new LinearLayout.LayoutParams(-1, -2));
        f.updaters.add(fill);
        Runnable l = () -> f.runUpdaters();
        DcrGateway.addListener(l);
        f.dialog.setOnDismissListener(d -> DcrGateway.removeListener(l));
        fill.run();
        f.show();
    }

    private static View entryCard(Activity a, DcrGateway.LogEntry e) {
        LinearLayout card = vbox(a);
        card.setBackground(roundStroke(SURFACE, dp(a, 16), dp(a, 1), CARD_STROKE));
        card.setPadding(dp(a, 14), dp(a, 11), dp(a, 14), dp(a, 12));
        LinearLayout head = hbox(a);
        TextView who = text(a, e.author != null ? e.author : "кто-то", 14, TEXT, true);
        who.setSingleLine(true);
        who.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(who, weight(1));
        head.addView(text(a, DcrGateway.timeLabel(e.updated), 12, FAINT, false));
        card.addView(head);
        if (e.place != null && !e.place.isEmpty()) {
            TextView pl = text(a, e.place, 12, FAINT, false);
            pl.setSingleLine(true);
            pl.setEllipsize(TextUtils.TruncateAt.END);
            pl.setPadding(0, dp(a, 1), 0, 0);
            card.addView(pl);
        }
        StringBuilder all = new StringBuilder();
        int n = e.versions.size();
        for (int i = 0; i < n; i++) {
            String v = e.versions.get(i);
            boolean last = i == n - 1;
            if (e.kind == DcrGateway.KIND_EDITED && n > 1) {
                long ts = i < e.versionTimes.size() ? e.versionTimes.get(i) : 0;
                TextView lab = text(a, (i == 0 ? "было" : last ? "стало" : "правка " + i)
                        + (ts > 0 ? " · " + DcrGateway.timeLabel(ts) : ""), 11, last ? GREEN : AMBER, true);
                lab.setPadding(0, dp(a, 8), 0, dp(a, 2));
                card.addView(lab);
            }
            TextView body = text(a, v == null || v.isEmpty() ? "(без текста)" : v, 14,
                    e.kind == DcrGateway.KIND_EDITED && !last ? 0xFFB5BAC1 : TEXT, false);
            body.setLineSpacing(0, 1.12f);
            body.setTextIsSelectable(false);
            if (!(e.kind == DcrGateway.KIND_EDITED && n > 1)) body.setPadding(0, dp(a, 6), 0, 0);
            card.addView(body);
            all.append(v).append('\n');
        }
        if (e.attachments != null && !e.attachments.isEmpty()) {
            for (String u : e.attachments) {
                TextView at = text(a, "📎 " + u, 12, BLURPLE, false);
                at.setSingleLine(true);
                at.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                at.setPadding(0, dp(a, 6), 0, 0);
                card.addView(at);
                all.append(u).append('\n');
            }
        }
        card.setOnLongClickListener(v -> {
            copy(a, "message", all.toString().trim());
            return true;
        });
        return card;
    }

    /* ================================ скрытые каналы ================================ */

    static void showHidden(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, iconTile(a, IconView.EYE, SKY), "Скрытые каналы",
                "есть на сервере, но тебе не видны");
        LinearLayout list = vbox(a);
        f.body.addView(list);
        final String[] sig = {null};
        Runnable fill = () -> {
            List<DcrGateway.HiddenGuild> gs = DcrGateway.hiddenGuilds();
            StringBuilder s = new StringBuilder();
            for (DcrGateway.HiddenGuild g : gs) {
                s.append(g.name).append(g.channels.size());
                for (DcrGateway.HiddenChannel ch : g.channels) s.append(ch.voiceUsers.size());
            }
            if (s.toString().equals(sig[0])) return;
            sig[0] = s.toString();
            list.removeAllViews();
            if (gs.isEmpty()) {
                LinearLayout card = vbox(a);
                card.setBackground(roundStroke(SURFACE, dp(a, 16), dp(a, 1), CARD_STROKE));
                card.setPadding(dp(a, 14), dp(a, 14), dp(a, 14), dp(a, 14));
                TextView t = text(a, DcrGateway.working()
                        ? "Скрытых каналов не найдено. Discord присылает список каналов при входе — если зашёл недавно, загляни позже."
                        : "Discord ещё не прислал список серверов. Перезапусти Discord — данные придут при входе.", 13, FAINT, false);
                t.setLineSpacing(0, 1.15f);
                card.addView(t);
                list.addView(card);
                return;
            }
            boolean first = true;
            for (DcrGateway.HiddenGuild g : gs) {
                list.addView(section(a, g.name + " · " + g.channels.size(), first));
                first = false;
                List<View> rows = new ArrayList<>();
                for (DcrGateway.HiddenChannel ch : g.channels) {
                    String sub = ch.topic != null && !ch.topic.isEmpty() ? ch.topic
                            : ch.category != null ? ch.category : null;
                    ListRow r = listRow(a, ch.voice ? IconView.SPEAKER : IconView.BUBBLE, ch.voice ? GREEN : GRAY,
                            (ch.voice ? "" : "# ") + ch.name, sub, new android.widget.Space(a));
                    if (!ch.voiceUsers.isEmpty()) {
                        r.subtitle.setVisibility(View.VISIBLE);
                        r.subtitle.setText("сейчас: " + TextUtils.join(", ", ch.voiceUsers));
                        r.subtitle.setTextColor(GREEN);
                        r.detail.setText(String.valueOf(ch.voiceUsers.size()));
                    }
                    rows.add(r.root);
                }
                list.addView(group(a, rows.toArray(new View[0])));
                if (g.approximate) list.addView(hint(a, "Права посчитаны примерно: Discord не прислал все роли."));
            }
            list.addView(hint(a, "Содержимое закрытых каналов не видно — только названия, темы и кто сидит в войсе."));
        };
        f.updaters.add(fill);
        fill.run();
        f.show();
    }

    /* ================================== активность ================================== */

    private static EditText field(Context c, String hint, String value) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(TEXT);
        e.setHintTextColor(TEXT3);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setBackground(roundStroke(SURFACE, dp(c, 14), dp(c, 1), CARD_STROKE));
        e.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        return e;
    }

    static void showActivity(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, iconTile(a, IconView.GAMEPAD, Color.WHITE), "Активность",
                "что видят другие в твоём профиле");
        if (f.dialog.getWindow() != null) {
            f.dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        Context c = a;
        LinearLayout body = f.body;

        TextView now = text(a, "", 13, FAINT, false);
        now.setPadding(dp(a, 4), 0, 0, dp(a, 10));
        body.addView(now);

        final int[] type = {DcrActivity.type()};
        int sel = 0;
        for (int i = 0; i < DcrActivity.TYPES.length; i++) if (DcrActivity.TYPES[i] == type[0]) sel = i;
        EditText name = field(c, "Название (Minecraft, Spotify…)", DcrActivity.name());
        EditText details = field(c, "Вторая строка (необязательно)", DcrActivity.details());
        EditText state = field(c, "Третья строка (необязательно)", DcrActivity.state());
        EditText url = field(c, "Ссылка на Twitch / YouTube", DcrActivity.url());
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        Runnable urlVis = () -> url.setVisibility(type[0] == DcrActivity.STREAMING ? View.VISIBLE : View.GONE);
        body.addView(segmented(c, DcrActivity.TYPE_NAMES, sel, idx -> {
            type[0] = DcrActivity.TYPES[idx];
            urlVis.run();
        }), gap(a, 10));
        body.addView(name, gap(a, 8));
        body.addView(details, gap(a, 8));
        body.addView(state, gap(a, 8));
        body.addView(url, gap(a, 8));
        urlVis.run();
        IosSwitch timer = toggle(a, DcrActivity.timer());
        ListRow tr = listRow(a, IconView.HISTORY, YELLOW, "Показывать время", "«уже 12:34» в профиле", timer);
        body.addView(group(a, tr.root), gap(a, 12));

        LinearLayout apply = bigButton(a, IconView.CHECK, "Показать в профиле", BLURPLE, Color.WHITE);
        body.addView(apply, gap(a, 8));
        LinearLayout off = bigButton(a, IconView.CLOSE, "Убрать активность", CHIP, TEXT);
        body.addView(off);
        onTap(apply, v -> {
            String r = DcrActivity.apply(type[0], name.getText().toString(), details.getText().toString(),
                    state.getText().toString(), url.getText().toString(), timer.isChecked());
            DcrSheet.toast(a, r);
            f.runUpdaters();
        });
        onTap(off, v -> {
            DcrSheet.toast(a, DcrActivity.turnOff());
            f.runUpdaters();
        });
        f.updaters.add(() -> {
            String s = DcrActivity.summary();
            now.setText(s != null ? "Сейчас: " + s : "Сейчас ничего не показывается");
            now.setTextColor(s != null ? GREEN : FAINT);
            off.setVisibility(s != null ? View.VISIBLE : View.GONE);
        });

        body.addView(section(a, "Быстро выбрать", false));
        for (Object[] sec : DcrActivity.PRESETS) {
            TextView st = text(a, (String) sec[0], 12, FAINT, true);
            st.setPadding(dp(a, 4), dp(a, 8), 0, dp(a, 6));
            body.addView(st);
            String[][] items = (String[][]) sec[1];
            FlowRow flow = new FlowRow(a, dp(a, 6));
            for (String[] it : items) {
                int t = Integer.parseInt(it[0]);
                TextView chip = text(a, it[1], 13, TEXT, true);
                chip.setBackground(pressable(roundStroke(SURFACE, dp(a, 14), dp(a, 1), CARD_STROKE), dp(a, 14)));
                chip.setPadding(dp(a, 12), dp(a, 7), dp(a, 12), dp(a, 7));
                onTap(chip, v -> {
                    type[0] = t;
                    name.setText(it[1]);
                    details.setText(it[2]);
                    state.setText(it[3]);
                    url.setText(it[4]);
                    urlVis.run();
                    int si = 0;
                    for (int i = 0; i < DcrActivity.TYPES.length; i++) if (DcrActivity.TYPES[i] == t) si = i;
                    LinearLayout seg = (LinearLayout) body.getChildAt(1);
                    seg.getChildAt(si).performClick();
                    name.requestFocus();
                    name.setSelection(name.getText().length());
                });
                flow.addView(chip);
            }
            body.addView(flow, gap(a, 4));
        }
        body.addView(hint(a, "Картинки как у настоящих игр Discord не даёт поставить с клиента — будет название и строки. "
                + "Видно всем, кроме тебя в мобильном Discord. Активность держится, пока Discord открыт."));
        f.show();
    }

    /** Простейший «перенос по строкам» для чипов. */
    static final class FlowRow extends android.view.ViewGroup {
        private final int gap;

        FlowRow(Context c, int gap) {
            super(c);
            this.gap = gap;
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int x = 0, y = 0, lineH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                ch.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                if (x > 0 && x + ch.getMeasuredWidth() > w) {
                    x = 0;
                    y += lineH + gap;
                    lineH = 0;
                }
                x += ch.getMeasuredWidth() + gap;
                lineH = Math.max(lineH, ch.getMeasuredHeight());
            }
            setMeasuredDimension(w, y + lineH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int x = 0, y = 0, lineH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                int cw = ch.getMeasuredWidth(), chh = ch.getMeasuredHeight();
                if (x > 0 && x + cw > w) {
                    x = 0;
                    y += lineH + gap;
                    lineH = 0;
                }
                ch.layout(x, y, x + cw, y + chh);
                x += cw + gap;
                lineH = Math.max(lineH, chh);
            }
        }
    }

    /* ================================== диагностика ================================== */

    static void showDiagnostics(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, iconTile(a, IconView.PULSE, GRAY), "Диагностика",
                "если что-то не работает — скопируй и пришли");
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        LinearLayout body = f.body;

        body.addView(section(a, "Звук", true));
        TextView audio = mono(a);
        body.addView(box(a, audio));
        f.updaters.add(() -> {
            DcrAudioHook.Stats st = DcrAudioHook.getStats();
            audio.setText(String.format(Locale.US,
                    "Хук:         %s (%d методов)\nЗвук канала: %s · %d Гц · %d кан\nМикрофон:    %s · %d Гц · %d кан\n"
                            + "Звонок:      %s\nОткат:       %s · %s\nВойсмод:     %s\nШумодав:     %s\nСаундпад:    %s",
                    st.hooksInstalled ? "OK" : "ОШИБКА", st.hookedMethods,
                    DcrAudioHook.isRemoteActive() ? "идёт" : "нет", st.lastRemoteSampleRate, st.lastRemoteChannels,
                    DcrAudioHook.isMicActive() ? "идёт" : "нет", st.lastMicSampleRate, st.lastMicChannels,
                    DcrAudioHook.isCallActive() ? "да · " + DcrSheet.mmss(eng.callSeconds()) : "нет",
                    eng.isReplayRecording() ? "пишется" : "ждёт", DcrSheet.mmss(eng.replayAvailableSec()),
                    DcrVoiceFx.presetNameRu(DcrAudioHook.getVoiceFxPreset()),
                    eng.noiseGateOn ? "вкл" : "выкл",
                    DcrAudioHook.isSoundpadPlaying() ? "играет " + DcrAudioHook.soundpadName() : "тихо"));
        });

        body.addView(section(a, "Discord", false));
        TextView gw = mono(a);
        body.addView(box(a, gw));
        f.updaters.add(() -> gw.setText(DcrEngine.diagnostics() + "\n" + DcrGateway.diagnostics().trim()));

        body.addView(section(a, "Подключение без VPN", false));
        TextView net = mono(a);
        body.addView(box(a, net));
        f.updaters.add(() -> net.setText(DcrNet.diagnostics()));

        body.addView(section(a, "Вылеты", false));
        TextView crash = mono(a);
        body.addView(box(a, crash));
        f.updaters.add(() -> crash.setText(DcrCrash.text()));

        LinearLayout logHead = hbox(a);
        logHead.addView(section(a, "Логи", false), weight(1));
        TextView cp = text(a, "Копировать всё", 13, BLURPLE, true);
        cp.setPadding(dp(a, 10), dp(a, 20), dp(a, 4), dp(a, 8));
        logHead.addView(cp);
        body.addView(logHead);
        TextView logs = mono(a);
        logs.setTextSize(11);
        body.addView(box(a, logs));
        final int[] last = {-1};
        f.updaters.add(() -> {
            int n = DcrLog.count();
            if (n == last[0]) return;
            last[0] = n;
            List<String> lines = DcrLog.snapshot();
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, lines.size() - 80);
            for (int i = lines.size() - 1; i >= from; i--) sb.append(lines.get(i)).append('\n');
            logs.setText(sb.length() == 0 ? "пусто" : sb.toString().trim());
        });
        onTap(cp, v -> {
            StringBuilder sb = new StringBuilder();
            sb.append("klounnii · Discord ").append(buildStamp(a)).append("\n\n");
            sb.append(audio.getText()).append("\n\n").append(DcrEngine.diagnostics()).append("\n").append(DcrGateway.diagnostics()).append("\n\n");
            sb.append("Без VPN: ").append(DcrNet.diagnostics()).append("\n\nВылеты:\n").append(DcrCrash.text()).append("\n\n");
            for (String s : DcrLog.snapshot()) sb.append(s).append('\n');
            copy(a, "klounnii diagnostics", sb.toString());
        });
        f.show();
    }

    private static TextView mono(Context c) {
        TextView t = text(c, "", 12, 0xFFB5BAC1, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setLineSpacing(0, 1.2f);
        t.setTextIsSelectable(true);
        return t;
    }

    private static View box(Context c, View inner) {
        LinearLayout card = vbox(c);
        card.setBackground(roundStroke(SURFACE, dp(c, 16), dp(c, 1), CARD_STROKE));
        card.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        card.addView(inner);
        return card;
    }
}
