package com.dcr.hook;

import static com.dcr.hook.DcrTabs.*;
import static com.dcr.hook.DcrUi.*;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Экран «ИИ голоса», как в iOS-версии. */
final class DcrAiUi {
    private DcrAiUi() {}

    static final int VIOLET = 0xFF8B5CF6;
    private static final int BLUE = 0xFF3B82F6;

    static void show(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, DcrScreens.iconTile(a, IconView.BRAIN, VIOLET), "ИИ голоса", "нейросеть прямо на телефоне");
        LinearLayout body = f.body;

        /* модель */
        LinearLayout card = card(a);
        TextView title = text(a, "", 16, TEXT, true), sub = text(a, "", 13, TEXT3, false);
        sub.setPadding(0, dp(a, 4), 0, 0);
        sub.setLineSpacing(0, 1.15f);
        FrameLayout track = new FrameLayout(a);
        track.setBackground(round(0x1AFFFFFF, dp(a, 3)));
        track.setClipToOutline(true);
        View fill = new View(a);
        fill.setBackground(round(VIOLET, dp(a, 3)));
        fill.setPivotX(0);
        track.addView(fill, new FrameLayout.LayoutParams(-1, -1));
        TextView button = text(a, "", 15, Color.WHITE, true);
        button.setGravity(Gravity.CENTER);
        card.addView(title);
        card.addView(sub);
        card.addView(track, lpMargins(-1, dp(a, 6), 0, dp(a, 12), 0, 0));
        card.addView(button, lpMargins(-1, dp(a, 44), 0, dp(a, 12), 0, 0));
        body.addView(card);

        /* что сейчас происходит */
        LinearLayout live = card(a);
        TextView liveText = text(a, "", 13, TEXT, true);
        liveText.setLineSpacing(0, 1.2f);
        live.addView(liveText);
        body.addView(live, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));
        LinearLayout off = bigButton(a, 0, "Выключить ИИ голос", 0x1FE5484D, RED);
        body.addView(off, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));

        /* голоса */
        List<TextView> tiles = new ArrayList<>();
        final int[] shown = new int[DcrAiVoice.VOICES.length];     // 0 — ещё не рисовали, 1 обычная, 2 ждёт, 3 выбрана
        for (int female = 1; female >= 0; female--) {
            body.addView(section(a, female == 1 ? "Женские" : "Мужские", false));
            LinearLayout row = null;
            int k = 0;
            for (int i = 0; i < DcrAiVoice.VOICES.length; i++) {
                if (DcrAiVoice.female(i) != (female == 1)) continue;
                if (k % 3 == 0) {
                    row = hbox(a);
                    body.addView(row, lpMargins(-1, dp(a, 58), 0, k == 0 ? 0 : dp(a, 8), 0, 0));
                }
                TextView t = text(a, "", 15, TEXT, true);
                t.setGravity(Gravity.CENTER);
                t.setTag(i);
                final int v = i;
                onTap(t, x -> {
                    if (DcrAiVoice.voice() == v) DcrAiVoice.turnOff();
                    else DcrAiVoice.select(v);
                    f.runUpdaters();
                });
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
                p.setMargins(k % 3 == 0 ? 0 : dp(a, 4), 0, k % 3 == 2 ? 0 : dp(a, 4), 0);
                row.addView(t, p);
                tiles.add(t);
                k++;
            }
            for (; k % 3 != 0; k++) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
                p.setMargins(dp(a, 4), 0, k % 3 == 2 ? 0 : dp(a, 4), 0);
                row.addView(new android.widget.Space(a), p);
            }
        }

        body.addView(section(a, "Настройки", false));
        IosSwitch saver = toggle(a, DcrAiVoice.saver()), clear = toggle(a, DcrAiVoice.clarity());
        saver.setOnChange(on -> DcrAiVoice.setOption("ai_saver", on));
        clear.setOnChange(on -> DcrAiVoice.setOption("ai_clarity", on));
        body.addView(group(a,
                listRow(a, IconView.MOON, GREEN, "Экономия батареи", "Спит, пока ты молчишь. Выключи, если обрезает начало слов", saver).root,
                listRow(a, IconView.SPARKLES, YELLOW, "Чёткость", "Поднимает верха. Выключи, если шипит", clear).root));
        body.addView(hint(a, "Это не изменение высоты, а другой голос: нейросеть слышит, что ты говоришь, и произносит это голосом из списка. "
                + "Работает без серверов, интернет нужен один раз — скачать модель. Задержка около 0,4–0,5 с. Редкие слова иногда смазываются. "
                + "Голоса — синтетические смеси, это не копии реальных людей."));
        body.addView(hint(a, "Модель MeanVC2 (ASLP@NPU, Apache-2.0), файл проверяется по SHA-256."));

        onTap(off, v -> {
            DcrAiVoice.turnOff();
            f.runUpdaters();
        });
        onTap(button, v -> {
            if (DcrAiVoice.state() == DcrAiVoice.DOWNLOADING) DcrAiVoice.cancel();
            else if (DcrAiVoice.onDisk()) {
                DcrSheet.confirm(a, "Удалить нейросеть?", "Освободится 111 МБ. Скачать можно снова в любой момент.", "Удалить", DcrAiVoice::deleteModel);
            } else DcrAiVoice.download();
            f.runUpdaters();
        });

        f.updaters.add(() -> {
            int st = DcrAiVoice.state(), pend = DcrAiVoice.pending();
            String err = DcrAiVoice.error();
            boolean bar = st == DcrAiVoice.DOWNLOADING;
            String t, s, b = null;
            int color = VIOLET;
            if (st == DcrAiVoice.DOWNLOADING) {
                t = "Скачиваю нейросеть…";
                s = String.format(Locale.US, "%d из 111 МБ%s", DcrAiVoice.received() >> 20, pend >= 0 ? " · потом включу «" + DcrAiVoice.name(pend) + "»" : "");
                b = "Отмена";
                color = 0xFF4E5058;
            } else if (st == DcrAiVoice.VERIFYING) {
                t = "Проверяю файл…";
                s = "пара секунд";
            } else if (st == DcrAiVoice.PRESENT) {
                boolean ld = DcrAiVoice.loading();
                t = err != null ? "Не получилось" : ld ? "Загружаю нейросеть…" : "Нейросеть готова";
                s = err != null ? err : DcrAiVoice.loaded() ? "В памяти, пока идёт звонок с ИИ голосом" : "111 МБ на телефоне · выбери голос ниже";
                b = "Удалить модель";
                color = 0xFF2B2D31;
            } else if (st == DcrAiVoice.FAILED) {
                t = "Не получилось";
                s = err != null ? err : "Попробуй ещё раз";
                b = DcrAiVoice.supported() ? "Повторить" : null;
            } else {
                t = "Нейросеть не скачана";
                s = "Нужна один раз, 111 МБ. Нажми на любой голос — скачается и включится.";
                b = "Скачать 111 МБ";
            }
            set(title, t);
            set(sub, s);
            track.setVisibility(bar ? View.VISIBLE : View.GONE);
            fill.setScaleX(Math.min(1f, DcrAiVoice.received() / (float) DcrAiVoice.BYTES));
            button.setVisibility(b != null ? View.VISIBLE : View.GONE);
            if (b != null && !b.contentEquals(button.getText())) {
                button.setText(b);
                button.setBackground(pressable(round(color, dp(a, 12)), dp(a, 12)));
            }
            int cur = DcrAiVoice.voice();
            live.setVisibility(cur >= 0 ? View.VISIBLE : View.GONE);
            off.setVisibility(cur >= 0 ? View.VISIBLE : View.GONE);
            if (cur >= 0) set(liveText, liveLine(cur));
            for (TextView x : tiles) style(a, x, cur, pend, shown);
        });
        f.show();
    }

    private static String liveLine(int cur) {
        String n = "«" + DcrAiVoice.name(cur) + "» · ";
        double[] s = DcrAiVoice.stats();
        if (s == null) return n + (DcrAiVoice.loading() ? "загружаю нейросеть, микрофон пока молчит" : "включится, когда зайдёшь в войс");
        StringBuilder b = new StringBuilder(n);
        b.append(s[0] == 0 ? "включится, когда зайдёшь в войс" : s[0] == 1 ? "слушаю — нейросеть спит" : "говоришь — нейросеть работает");
        if (s[1] > 0) {
            b.append(String.format(Locale.US, "\nзадержка %.2f с · нагрузка %.0f%%", s[2] / 1000, s[3] * 100));
            if (s[4] > 1) b.append(String.format(Locale.US, "\nзапаздывала %.1f с — задержка подстроилась", s[4] / 1000));
            if (s[3] > 0.9) b.append("\nтелефон не успевает — закрой лишние приложения");
        }
        return b.toString();
    }

    private static void set(TextView t, String s) { if (!s.contentEquals(t.getText())) t.setText(s); }

    private static void style(Activity a, TextView t, int cur, int pend, int[] shown) {
        int i = (Integer) t.getTag();
        int st = i == cur ? 3 : i == pend ? 2 : 1;
        if (shown[i] == st) return;
        shown[i] = st;
        int accent = DcrAiVoice.female(i) ? PINK : BLUE;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(DcrAiVoice.name(i));
        int from = b.length();
        b.append("\n").append(DcrAiVoice.VOICES[i][3]).append(" Гц");
        b.setSpan(new android.text.style.RelativeSizeSpan(0.73f), from, b.length(), 0);
        b.setSpan(new android.text.style.ForegroundColorSpan(st == 3 ? 0xD9FFFFFF : TEXT3), from, b.length(), 0);
        t.setText(b);
        t.setTextColor(st == 3 ? Color.WHITE : TEXT);
        t.setBackground(pressable(st == 3 ? round(accent, dp(a, 14))
                : roundStroke(SURFACE, dp(a, 14), dp(a, 1), st == 2 ? accent : 0x17FFFFFF), dp(a, 14)));
    }

    private static LinearLayout card(Activity a) {
        LinearLayout v = vbox(a);
        v.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
        v.setPadding(dp(a, 14), dp(a, 14), dp(a, 14), dp(a, 14));
        return v;
    }
}
