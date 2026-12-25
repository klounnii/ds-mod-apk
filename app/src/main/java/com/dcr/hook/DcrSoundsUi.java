package com.dcr.hook;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.dcr.hook.DcrTabs.*;
import static com.dcr.hook.DcrUi.*;

/** Вкладка «Звуки» и её экраны, как в iOS: папки, плитки, настройки каждого звука, весь список. */
final class DcrSoundsUi {
    private DcrSoundsUi() {}

    private static void failed(Activity a, String err) { DcrSheet.message(DcrSheet.top(a), "Не удалось открыть звук", err); }

    /* ================================ вкладка ================================ */

    static void build(DcrSheet.Frame f) {
        Activity a = f.activity;
        LinearLayout top = vbox(a);
        f.body.addView(top);
        final String[] sig = {null};
        Runnable rebuild = () -> {
            String sel = DcrSounds.selected(DcrSounds.PANEL_FOLDER), playing = DcrAudioHook.soundpadName();
            List<File> clips = DcrSounds.list(sel);
            StringBuilder s = new StringBuilder(playing + "/" + sel);
            for (DcrSounds.Folder x : DcrSounds.folders()) s.append('/').append(x.id).append(x.name).append(DcrSounds.count(x));
            for (File c : clips) s.append('|').append(c.getName()).append(DcrSounds.fav(c.getName())).append(DcrSounds.loop(c.getName()));
            if (s.toString().equals(sig[0])) return;
            sig[0] = s.toString();
            top.removeAllViews();
            if (playing != null) {
                LinearLayout stop = bigButton(a, IconView.STOP, "Остановить · " + DcrSounds.title(new File(playing)), alpha(RED, 0.16f), 0xFFFF9A9D);
                stop.setMinimumHeight(dp(a, 44));
                onTap(stop, v -> DcrSounds.stop());
                top.addView(stop, gap(a, 14));
            }
            top.addView(section(a, clips.isEmpty() ? "Звуки" : "Звуки · " + clips.size(), true));
            top.addView(folderBar(a, DcrSounds.PANEL_FOLDER, false), gap(a, 10));
            List<View> cells = new ArrayList<>();
            for (File c : clips) cells.add(tile(a, c, c.getName().equals(playing)));
            cells.add(addTile(a, sel));
            for (int i = 0; i < cells.size(); i += 2) {
                LinearLayout row = hbox(a);
                LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(a, 48), 1f), l2 = new LinearLayout.LayoutParams(0, dp(a, 48), 1f);
                l1.setMargins(0, 0, dp(a, 4), 0);
                l2.setMargins(dp(a, 4), 0, 0, 0);
                row.addView(cells.get(i), l1);
                row.addView(i + 1 < cells.size() ? cells.get(i + 1) : new View(a), l2);
                top.addView(row, gap(a, 8));
            }
            top.addView(hint(a, !clips.isEmpty() ? "Тап — играть, ещё раз — стоп. Удержи звук: громкость, папка, по кругу."
                    : sel != null ? "Папка пустая. Удержи её название → «Выбрать звуки»."
                    : "Нажми «Добавить» и выбери MP3 / WAV / M4A / OGG из «Файлов»."));
        };
        DcrSheet.setSoundsChanged(() -> {
            sig[0] = null;
            rebuild.run();
        });
        rebuild.run();
        f.updaters.add(rebuild);

        // общая громкость и весь список
        ListRow vol = listRow(a, IconView.SPEAKER, PURPLE, "Общая громкость", null, new android.widget.Space(a));
        vol.detail.setText(DcrSounds.master() + "%");
        IosSlider vs = new IosSlider(a, 41);
        vs.tint(PURPLE);
        vs.setIndex(Math.min(40, DcrSounds.master() / 5), false);
        vs.setOnChange((i, done) -> {
            vol.detail.setText(i * 5 + "%");
            DcrSounds.setMaster(i * 5, done);
        });
        LinearLayout volBox = vbox(a);
        volBox.addView(vol.root);
        volBox.addView(vs, lpMargins(-1, dp(a, 36), dp(a, 14), 0, dp(a, 14), dp(a, 8)));
        ListRow all = listRow(a, IconView.LIST, TEXT2, "Все звуки списком", null, null);
        f.updaters.add(() -> all.detail.setText(String.valueOf(DcrOverlay.listClips(a).size())));
        tappable(all.root, v -> showAll(a));
        f.body.addView(group(a, volBox, all.root), lpMargins(-1, -2, 0, dp(a, 14), 0, 0));

        f.body.addView(section(a, "Как играет", false));
        IosSwitch rep = toggle(a, DcrAudioHook.getSoundpadReplaceMic());
        rep.setOnChange(on -> {
            DcrAudioHook.setSoundpadReplaceMic(on);
            DcrPrefs.saveSoundpad(on, DcrAudioHook.getSoundpadLocalMonitor());
        });
        IosSwitch mon = toggle(a, DcrAudioHook.getSoundpadLocalMonitor());
        mon.setOnChange(on -> {
            DcrAudioHook.setSoundpadLocalMonitor(on);
            DcrPrefs.saveSoundpad(DcrAudioHook.getSoundpadReplaceMic(), on);
        });
        IosSwitch rec = toggle(a, DcrAudioHook.getSoundpadInRecording());
        rec.setOnChange(on -> {
            DcrAudioHook.setSoundpadInRecording(on);
            DcrPrefs.putBool("sp_in_record", on);
        });
        IosSwitch dot = toggle(a, DcrSoundDot.enabled());
        dot.setOnChange(DcrSoundDot::setEnabled);
        f.body.addView(group(a,
                listRow(a, IconView.SWAP, TEXT2, "Заменять микрофон", "Выкл — звук поверх голоса", rep).root,
                listRow(a, IconView.SPEAKER, GREEN, "Слышать самому", null, mon).root,
                listRow(a, IconView.RECORD, RED, "Саундпад в записи и откате", "Выкл — в войсе слышно, в записи и откате нет", rec).root,
                listRow(a, IconView.DOT, PURPLE, "Точка быстрых звуков", "Кнопка поверх Discord: ★, папки, удержи — стоп", dot).root));
        f.body.addView(hint(a, "Пока играет звук, шумоподавление Discord ставится на паузу — иначе оно вырезает музыку. Потом всё возвращается как было."));
    }

    /** Чипсы папок: «Все» (в точке — «★ Быстрые»), папки, «+». */
    static View folderBar(Activity a, String key, boolean compact) {
        HorizontalScrollView sv = new HorizontalScrollView(a);
        sv.setHorizontalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout row = hbox(a);
        sv.addView(row);
        String sel = DcrSounds.selected(key);
        row.addView(chip(a, compact ? IconView.STAR : 0, compact ? "Быстрые" : "Все", sel == null, compact, v -> DcrSounds.select(key, null)));
        for (DcrSounds.Folder x : DcrSounds.folders()) {
            View c = chip(a, IconView.FOLDER, x.name + " · " + DcrSounds.count(x), x.id.equals(sel), compact, v -> DcrSounds.select(key, x.id));
            if (!compact) c.setOnLongClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                folderMenu(a, x);
                return true;
            });
            row.addView(c);
        }
        if (!compact) {
            View plus = chip(a, IconView.PLUS, DcrSounds.folders().isEmpty() ? "Папка" : "", false, false, v -> newFolder(a, null));
            row.addView(plus);
        }
        return sv;
    }

    private static View chip(Activity a, int icon, String s, boolean on, boolean compact, View.OnClickListener l) {
        LinearLayout c = hbox(a);
        int h = compact ? 30 : 34;
        c.setGravity(Gravity.CENTER);
        c.setMinimumHeight(dp(a, h));
        c.setPadding(dp(a, 12), 0, dp(a, 12), 0);
        c.setBackground(roundStroke(on ? SEL : 0x14FFFFFF, dp(a, h / 2f), dp(a, 1), on ? 0x24FFFFFF : 0));
        if (icon != 0) c.addView(new IconView(a, icon, on ? (icon == IconView.STAR ? YELLOW : Color.WHITE) : TEXT2),
                lpMargins(dp(a, 13), dp(a, 13), 0, 0, s.isEmpty() ? 0 : dp(a, 6), 0));
        if (!s.isEmpty()) c.addView(text(a, s, 13, on ? Color.WHITE : TEXT2, true));
        onTap(c, l);
        c.setLayoutParams(lpMargins(-2, dp(a, h), 0, 0, dp(a, 6), 0));
        return c;
    }

    private static void newFolder(Activity a, File put) {
        DcrSheet.prompt(a, "Новая папка", "Звук может лежать в нескольких папках", "", "Название", "Создать", t -> {
            String id = DcrSounds.createFolder(t);
            if (id == null) return;
            if (put != null) {
                DcrSounds.setInFolder(id, put.getName(), true);
                return;
            }
            DcrSounds.select(DcrSounds.PANEL_FOLDER, id);
            if (!DcrOverlay.listClips(a).isEmpty()) pick(a, id);
        });
    }

    private static void folderMenu(Activity a, DcrSounds.Folder x) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, null, x.name, DcrSounds.count(x) + " зв.");
        ListRow ren = listRow(a, IconView.PENCIL, TEXT2, "Переименовать", null, null);
        tappable(ren.root, v -> f.closeThen(() -> DcrSheet.prompt(a, "Название папки", null, x.name, "Название", "Готово",
                t -> DcrSounds.renameFolder(x.id, t))));
        ListRow pick = listRow(a, IconView.CHECK, GREEN, "Выбрать звуки", null, null);
        tappable(pick.root, v -> f.closeThen(() -> pick(a, x.id)));
        ListRow del = listRow(a, IconView.TRASH, RED, "Удалить папку", "Сами звуки останутся в саундпаде.", null);
        del.title.setTextColor(RED);
        tappable(del.root, v -> f.closeThen(() -> DcrSounds.deleteFolder(x.id)));
        f.body.addView(group(a, ren.root, pick.root, del.root));
        f.show();
    }

    /* ================================ плитки ================================ */

    private static View tile(Activity a, File clip, boolean playing) {
        String name = clip.getName();
        FrameLayout t = new FrameLayout(a);
        t.setBackground(pressable(roundStroke(playing ? alpha(GREEN, 0.18f) : SURFACE, dp(a, 16),
                dp(a, playing ? 1.5f : 1), playing ? alpha(GREEN, 0.7f) : CARD_STROKE), dp(a, 16)));
        LinearLayout row = hbox(a);
        row.setPadding(dp(a, 9), 0, dp(a, 16), 0);
        int tint = playing ? GREEN : PURPLE;
        FrameLayout ic = new FrameLayout(a);
        ic.setBackground(round(alpha(tint, 0.2f), dp(a, 15)));
        ic.addView(new IconView(a, playing ? IconView.STOP : DcrSounds.loop(name) ? IconView.REPEAT : IconView.PLAY, tint),
                new FrameLayout.LayoutParams(dp(a, 13), dp(a, 13), Gravity.CENTER));
        row.addView(ic, lp(dp(a, 30), dp(a, 30)));
        if (playing) beat(ic);
        TextView l = text(a, DcrSounds.title(clip), 14, TEXT, true);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setPadding(dp(a, 9), 0, 0, 0);
        row.addView(l, weight(1));
        t.addView(row, new FrameLayout.LayoutParams(-1, -1));
        if (DcrSounds.fav(name)) {
            FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(a, 9), dp(a, 9), Gravity.TOP | Gravity.END);
            sp.setMargins(0, dp(a, 6), dp(a, 7), 0);
            t.addView(new IconView(a, IconView.STAR, YELLOW), sp);
        }
        onTap(t, v -> DcrSounds.toggle(clip, e -> failed(a, e)));
        t.setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            menu(a, clip);
            return true;
        });
        return t;
    }

    static void beat(View v) {
        ValueAnimator beat = ValueAnimator.ofFloat(0.9f, 1.1f);
        beat.setDuration(500);
        beat.setRepeatMode(ValueAnimator.REVERSE);
        beat.setRepeatCount(ValueAnimator.INFINITE);
        beat.addUpdateListener(x -> {
            float s = (Float) x.getAnimatedValue();
            v.setScaleX(s);
            v.setScaleY(s);
        });
        DcrSheet.whileAttached(v, beat);
    }

    private static View addTile(Activity a, String folder) {
        LinearLayout t = hbox(a);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pressable(roundStroke(alpha(PURPLE, 0.10f), dp(a, 16), dp(a, 1), alpha(PURPLE, 0.4f)), dp(a, 16)));
        t.addView(new IconView(a, IconView.PLUS, PURPLE), lpMargins(dp(a, 14), dp(a, 14), 0, 0, dp(a, 6), 0));
        t.addView(text(a, "Добавить", 14, PURPLE, true));
        onTap(t, v -> DcrOverlay.pickAudio(a));
        return t;
    }

    static void menu(Activity a, File clip) {
        String n = clip.getName();
        boolean fav = DcrSounds.fav(n), loop = DcrSounds.loop(n), playing = n.equals(DcrAudioHook.soundpadName());
        DcrSheet.Frame f = new DcrSheet.Frame(a, null, DcrSounds.title(clip), DcrSounds.summary(clip));
        ListRow play = listRow(a, playing ? IconView.STOP : IconView.PLAY, playing ? RED : GREEN, playing ? "Остановить" : "Проиграть в войс", null, null);
        tappable(play.root, v -> f.closeThen(() -> DcrSounds.toggle(clip, e -> failed(a, e))));
        ListRow star = listRow(a, IconView.STAR, YELLOW, fav ? "Убрать из избранного" : "В избранное ★", null, null);
        tappable(star.root, v -> f.closeThen(() -> DcrSounds.set(n, "fav", !fav)));
        ListRow rep = listRow(a, IconView.REPEAT, PURPLE, loop ? "Играть один раз" : "Играть по кругу", null, null);
        tappable(rep.root, v -> f.closeThen(() -> DcrSounds.set(n, "loop", !loop)));
        ListRow set = listRow(a, IconView.SLIDERS, SKY, "Громкость (" + Math.round(DcrSounds.gain(n) * 100) + "%) и настройки", null, null);
        tappable(set.root, v -> f.closeThen(() -> settings(a, clip)));
        ListRow fol = listRow(a, IconView.FOLDER, YELLOW, "В папку", null, null);
        tappable(fol.root, v -> f.closeThen(() -> toFolder(a, clip)));
        ListRow del = listRow(a, IconView.TRASH, RED, "Удалить", null, null);
        del.title.setTextColor(RED);
        tappable(del.root, v -> f.closeThen(() -> DcrSheet.confirm(a, "Удалить звук?", DcrSounds.title(clip), "Удалить", () -> DcrSounds.delete(clip))));
        f.body.addView(group(a, play.root, star.root, rep.root, set.root, fol.root, del.root));
        f.show();
    }

    private static void toFolder(Activity a, File clip) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, null, "В какие папки", DcrSounds.title(clip));
        List<View> rows = new ArrayList<>();
        for (DcrSounds.Folder x : DcrSounds.folders()) {
            IosSwitch sw = toggle(a, x.sounds.contains(clip.getName()));
            sw.setOnChange(on -> DcrSounds.setInFolder(x.id, clip.getName(), on));
            rows.add(listRow(a, IconView.FOLDER, YELLOW, x.name, null, sw).root);
        }
        ListRow plus = listRow(a, IconView.PLUS, PURPLE, "Новая папка", null, null);
        tappable(plus.root, v -> f.closeThen(() -> newFolder(a, clip)));
        rows.add(plus.root);
        f.body.addView(group(a, rows.toArray(new View[0])));
        f.show();
    }

    /* ================================ настройки звука ================================ */

    static void settings(Activity a, File clip) {
        File[] cur = {clip};
        DcrSheet.Frame f = new DcrSheet.Frame(a, null, "Настройки звука", null);
        ListRow name = listRow(a, IconView.PENCIL, TEXT2, DcrSounds.title(clip), null, null);
        f.body.addView(section(a, "Название", true));
        f.body.addView(group(a, name.root));
        f.body.addView(hint(a, "Нажми, чтобы переименовать звук."));
        tappable(name.root, v -> DcrSheet.prompt(a, "Название звука", null, DcrSounds.title(cur[0]), "Название", "Готово", t -> {
            cur[0] = DcrSounds.rename(cur[0], t);
            name.title.setText(DcrSounds.title(cur[0]));
        }));

        f.body.addView(section(a, "Громкость", false));
        LinearLayout card = vbox(a);
        card.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
        card.setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 8));
        int g = Math.round(DcrSounds.gain(clip.getName()) * 100);
        TextView pc = DcrUi.mono(text(a, g + "%", 17, TEXT, true));
        IosSlider sl = new IosSlider(a, 81);
        sl.tint(PURPLE);
        sl.setIndex(g / 5, false);
        sl.setOnChange((i, done) -> {
            pc.setText(i * 5 + "%");
            if (done) DcrSounds.set(cur[0].getName(), "gain", i * 5 / 100.0);
        });
        card.addView(pc);
        card.addView(sl, new LinearLayout.LayoutParams(-1, dp(a, 36)));
        f.body.addView(card);
        f.body.addView(hint(a, "Тихий звук можно усилить до 400%. Мягкий лимитер не даёт ему хрипеть."));

        f.body.addView(section(a, "Воспроизведение", false));
        f.body.addView(group(a,
                option(a, cur, "norm", IconView.WAVE, GREEN, "Выровнять громкость", "Тихие и громкие звуки — на одном уровне", DcrSounds.norm(clip.getName())),
                option(a, cur, "loop", IconView.REPEAT, PURPLE, "Повтор по кругу", "Пока не нажмёшь «Остановить»", DcrSounds.loop(clip.getName())),
                option(a, cur, "fav", IconView.STAR, YELLOW, "На панель (быстрая кнопка)", "★ — первым в списке и в точке", DcrSounds.fav(clip.getName()))));
        LinearLayout play = bigButton(a, IconView.PLAY, "Проиграть в войс", SEL, Color.WHITE);
        onTap(play, v -> DcrSounds.toggle(cur[0], e -> failed(a, e)));
        f.body.addView(play, lpMargins(-1, -2, 0, dp(a, 14), 0, 0));
        f.updaters.add(() -> setBigButton(play, cur[0].getName().equals(DcrAudioHook.soundpadName()) ? "Остановить" : "Проиграть в войс", SEL, Color.WHITE));
        f.show();
    }

    private static View option(Activity a, File[] cur, String key, int icon, int color, String t, String s, boolean on) {
        IosSwitch sw = toggle(a, on);
        sw.setOnChange(v -> DcrSounds.set(cur[0].getName(), key, v));
        return listRow(a, icon, color, t, s, sw).root;
    }

    /* ================================ списки ================================ */

    interface Fill { void fill(LinearLayout box, String query); }

    private static void searchable(DcrSheet.Frame f, Fill fill) {
        Activity a = f.activity;
        EditText q = DcrScreens.field(a, "Поиск", "");
        LinearLayout box = vbox(a);
        q.addTextChangedListener(new DcrScreens.Watch(() -> fill.fill(box, q.getText().toString().trim().toLowerCase(Locale.ROOT))));
        f.body.addView(q, gap(a, 12));
        f.body.addView(box);
        fill.fill(box, "");
    }

    static void showAll(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, DcrScreens.iconTile(a, IconView.NOTE, PURPLE), "Саундпад", "все звуки");
        String[] query = {""};
        LinearLayout[] holder = new LinearLayout[1];
        Fill fill = (box, q) -> {
            query[0] = q;
            holder[0] = box;
            box.removeAllViews();
            String playing = DcrAudioHook.soundpadName();
            List<View> rows = new ArrayList<>();
            for (File c : DcrSounds.list(null)) {
                if (!DcrSounds.title(c).toLowerCase(Locale.ROOT).contains(q)) continue;
                boolean on = c.getName().equals(playing);
                IconView more = new IconView(a, IconView.SLIDERS, TEXT3);
                FrameLayout btn = new FrameLayout(a);
                btn.addView(more, new FrameLayout.LayoutParams(dp(a, 18), dp(a, 18), Gravity.CENTER));
                btn.setLayoutParams(lp(dp(a, 40), dp(a, 40)));
                onTap(btn, v -> settings(a, c));
                ListRow r = listRow(a, on ? IconView.STOP : IconView.PLAY, on ? GREEN : PURPLE, DcrSounds.title(c), DcrSounds.summary(c), btn);
                r.title.setSingleLine(true);
                if (on) r.title.setTextColor(GREEN);
                tappable(r.root, v -> DcrSounds.toggle(c, e -> failed(a, e)));
                r.root.setOnLongClickListener(v -> {
                    menu(a, c);
                    return true;
                });
                rows.add(r.root);
            }
            if (rows.isEmpty()) box.addView(hint(a, q.isEmpty() ? "Звуков пока нет — нажми «Добавить»." : "Ничего не нашлось."));
            else box.addView(group(a, rows.toArray(new View[0])));
        };
        searchable(f, fill);
        LinearLayout add = bigButton(a, IconView.PLUS, "Добавить звуки", SEL, Color.WHITE);
        onTap(add, v -> DcrOverlay.pickAudio(a));
        f.body.addView(add, lpMargins(-1, -2, 0, dp(a, 14), 0, 0));
        Runnable l = () -> fill.fill(holder[0], query[0]);
        DcrSheet.addSoundsListener(l);
        f.dialog.setOnDismissListener(d -> DcrSheet.removeSoundsListener(l));
        f.show();
    }

    static void pick(Activity a, String folder) {
        DcrSounds.Folder x = DcrSounds.folder(folder);
        if (x == null) return;
        DcrSheet.Frame f = new DcrSheet.Frame(a, DcrScreens.iconTile(a, IconView.FOLDER, YELLOW), x.name, "выбери звуки для папки");
        searchable(f, (box, q) -> {
            box.removeAllViews();
            List<View> rows = new ArrayList<>();
            for (File c : DcrSounds.list(null)) {
                if (!DcrSounds.title(c).toLowerCase(Locale.ROOT).contains(q)) continue;
                IconView ok = new IconView(a, IconView.CHECK, GREEN);
                ok.setLayoutParams(lp(dp(a, 18), dp(a, 18)));
                ok.setVisibility(x.sounds.contains(c.getName()) ? View.VISIBLE : View.INVISIBLE);
                ListRow r = listRow(a, IconView.NOTE, PURPLE, DcrSounds.title(c), null, ok);
                tappable(r.root, v -> {
                    boolean on = !x.sounds.contains(c.getName());
                    DcrSounds.setInFolder(folder, c.getName(), on);
                    ok.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
                });
                rows.add(r.root);
            }
            if (rows.isEmpty()) box.addView(hint(a, "Ничего не нашлось."));
            else box.addView(group(a, rows.toArray(new View[0])));
        });
        f.body.addView(hint(a, "Отметь звуки, которые должны быть в этой папке. Звук может лежать в нескольких папках."));
        f.show();
    }
}
