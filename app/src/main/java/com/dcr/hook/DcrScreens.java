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
import android.widget.ImageView;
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

    static FrameLayout iconTile(Context c, int icon, int color) {
        FrameLayout t = new FrameLayout(c);
        t.setBackground(round(color == Color.WHITE ? SEL : alpha(color, 0.18f), dp(c, 12)));
        t.addView(new IconView(c, icon, color == Color.WHITE ? TEXT : color),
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
    static LinearLayout segmented(Context c, String[] names, int sel, java.util.function.IntConsumer onPick) {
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
                items.get(i).setBackground(on ? roundStroke(SEL, dp(c, 9), dp(c, 1), 0x14FFFFFF) : null);
                items.get(i).setTextColor(on ? Color.WHITE : TEXT3);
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
                    e.kind == DcrGateway.KIND_EDITED && !last ? TEXT2 : TEXT, false);
            body.setLineSpacing(0, 1.12f);
            body.setTextIsSelectable(false);
            if (!(e.kind == DcrGateway.KIND_EDITED && n > 1)) body.setPadding(0, dp(a, 6), 0, 0);
            card.addView(body);
            all.append(v).append('\n');
        }
        if (e.attachments != null && !e.attachments.isEmpty()) {
            for (String u : e.attachments) {
                if (u.startsWith("/")) {
                    if (new java.io.File(u).exists()) card.addView(DcrViewer.attachment(a, u), lpMargins(-2, -2, 0, dp(a, 8), 0, 0));
                    continue;
                }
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

    static EditText field(Context c, String hint, String value) {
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

    private static View caption(Context c, String title, View f) {
        LinearLayout v = vbox(c);
        TextView t = text(c, title, 11, FAINT, true);
        t.setPadding(dp(c, 4), 0, 0, dp(c, 5));
        v.addView(t);
        v.addView(f, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    static final class Watch implements android.text.TextWatcher {
        private final Runnable r;
        Watch(Runnable r) { this.r = r; }
        @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
        @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
        @Override public void afterTextChanged(android.text.Editable e) { r.run(); }
    }

    /** Живой предпросмотр карточки профиля, как в iOS. */
    private static final class ActivityCard {
        final LinearLayout root;
        private final TextView head, name, details, state, time;
        private final FrameLayout tile;
        private final ImageView pic;
        private String shown, asked;
        private long start;
        /** Что вышло со своей картинкой: null — ссылка пустая или ещё проверяется. */
        java.util.function.Consumer<DcrGames.Pic> onOwn = p -> { };

        ActivityCard(Context c) {
            root = vbox(c);
            root.setBackground(roundStroke(0xFF0D0D10, dp(c, 18), dp(c, 1), CARD_STROKE));
            root.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 16));
            head = text(c, "", 12, FAINT, true);
            root.addView(head);
            LinearLayout row = hbox(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            tile = new FrameLayout(c);
            tile.setBackground(round(0xFF34343D, dp(c, 14)));
            tile.setClipToOutline(true);
            pic = new ImageView(c);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            row.addView(tile, lp(dp(c, 64), dp(c, 64)));
            LinearLayout col = vbox(c);
            col.setPadding(dp(c, 12), 0, 0, 0);
            name = line(c, col, 16, TEXT, true);
            details = line(c, col, 14, TEXT2, false);
            state = line(c, col, 14, TEXT2, false);
            time = line(c, col, 13, GREEN, true);
            row.addView(col, weight(1));
            root.addView(row, lpMargins(-1, -2, 0, dp(c, 10), 0, 0));
            start = DcrActivity.enabled() && DcrActivity.startedAt() > 0 ? DcrActivity.startedAt() : System.currentTimeMillis();
        }

        private static TextView line(Context c, LinearLayout to, int size, int color, boolean bold) {
            TextView t = text(c, "", size, color, bold);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            to.addView(t);
            return t;
        }

        void update(int type, String n, String d, String s, String image, boolean timer) {
            int icon = type == DcrActivity.LISTENING ? IconView.NOTE : type == DcrActivity.WATCHING ? IconView.PLAY
                    : type == DcrActivity.STREAMING ? IconView.LIVE : type == DcrActivity.COMPETING ? IconView.STAR : IconView.GAMEPAD;
            head.setText(type == DcrActivity.LISTENING ? "СЛУШАЕТ" : type == DcrActivity.WATCHING ? "СМОТРИТ"
                    : type == DcrActivity.STREAMING ? "СТРИМИТ" : type == DcrActivity.COMPETING ? "СОРЕВНУЕТСЯ" : "ИГРАЕТ В ИГРУ");
            name.setText(n.isEmpty() ? "Название" : n);
            details.setText(d);
            details.setVisibility(d.isEmpty() ? View.GONE : View.VISIBLE);
            state.setText(s);
            state.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
            time.setVisibility(timer ? View.VISIBLE : View.GONE);
            tick();
            String want = type + "|" + n.toLowerCase(Locale.ROOT) + "|" + image;
            if (want.equals(asked)) return;
            asked = want;
            onOwn.accept(null);
            if (tile.getChildAt(0) != pic) placeholder(icon);
            // не дёргаем сеть на каждую букву
            tile.postDelayed(() -> {
                if (!want.equals(asked)) return;
                if (!image.isEmpty()) loadOwn(want, image, icon);
                else DcrActivity.defaultPicture(type, n, (app, url) -> {
                    if (want.equals(asked)) load(want, url, icon);
                });
            }, 350);
        }

        void restart() { if (DcrActivity.startedAt() > 0) start = DcrActivity.startedAt(); }

        void tick() {
            long t = Math.max(0, (System.currentTimeMillis() - start) / 1000);
            time.setText(t >= 3600 ? String.format(Locale.US, "%d:%02d:%02d прошло", t / 3600, t / 60 % 60, t % 60)
                    : String.format(Locale.US, "%02d:%02d прошло", t / 60, t % 60));
        }

        private void placeholder(int icon) {
            shown = null;
            tile.removeAllViews();
            Context c = tile.getContext();
            tile.addView(new IconView(c, icon, 0xFFEDEDF0), new FrameLayout.LayoutParams(dp(c, 28), dp(c, 28), Gravity.CENTER));
        }

        private void loadOwn(String want, String link, int icon) {
            if (link.startsWith("mp:")) { placeholder(icon); return; }
            DcrGames.check(link, p -> {
                if (!want.equals(asked)) return;
                onOwn.accept(p);
                if (p.bitmap == null) placeholder(icon);
                else put(link, p.bitmap);
            });
        }

        private void put(String url, android.graphics.Bitmap b) {
            shown = url;
            pic.setImageBitmap(b);
            tile.removeAllViews();
            tile.addView(pic, new FrameLayout.LayoutParams(-1, -1));
        }

        private void load(String want, String url, int icon) {
            if (url == null) { placeholder(icon); return; }
            if (url.equals(shown)) return;
            DcrGames.picture(url, b -> {
                if (!want.equals(asked)) return;
                if (b == null) placeholder(icon);
                else put(url, b);
            });
        }
    }

    static void showActivity(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, iconTile(a, IconView.GAMEPAD, Color.WHITE), "Активность",
                "что видят другие в твоём профиле");
        if (f.dialog.getWindow() != null) {
            f.dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        Context c = a;
        LinearLayout body = f.body;

        ActivityCard card = new ActivityCard(a);
        body.addView(card.root, gap(a, 10));

        final int[] type = {DcrActivity.type()};
        int sel = 0;
        for (int i = 0; i < DcrActivity.TYPES.length; i++) if (DcrActivity.TYPES[i] == type[0]) sel = i;
        EditText name = field(c, "Minecraft, Spotify, YouTube…", DcrActivity.name());
        EditText details = field(c, "например: Выживание · Ад", DcrActivity.details());
        EditText state = field(c, "например: В команде (2 из 4)", DcrActivity.state());
        EditText url = field(c, "https://twitch.tv/твой_ник", DcrActivity.url());
        EditText image = field(c, "https://…/картинка.png", DcrActivity.image());
        EditText appId = field(c, "необязательно — для игр найдётся сам", DcrActivity.appId());
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        image.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        appId.setInputType(InputType.TYPE_CLASS_NUMBER);
        IosSwitch timer = toggle(a, DcrActivity.timer());

        Runnable preview = () -> card.update(type[0], name.getText().toString().trim(), details.getText().toString().trim(),
                state.getText().toString().trim(), image.getText().toString().trim(), timer.isChecked());
        for (EditText e : new EditText[]{name, details, state, image}) e.addTextChangedListener(new Watch(preview));

        View urlBlock = caption(c, "ССЫЛКА НА СТРИМ (Twitch / YouTube)", url);
        LinearLayout seg = segmented(c, DcrActivity.TYPE_NAMES, sel, idx -> {
            type[0] = DcrActivity.TYPES[idx];
            urlBlock.setVisibility(type[0] == DcrActivity.STREAMING ? View.VISIBLE : View.GONE);
            preview.run();
        });
        urlBlock.setVisibility(type[0] == DcrActivity.STREAMING ? View.VISIBLE : View.GONE);
        body.addView(seg, gap(a, 12));
        body.addView(caption(c, "НАЗВАНИЕ", name), gap(a, 10));
        body.addView(caption(c, "ВТОРАЯ СТРОКА (необязательно)", details), gap(a, 10));
        body.addView(caption(c, "ТРЕТЬЯ СТРОКА (необязательно)", state), gap(a, 10));
        body.addView(urlBlock, gap(a, 10));

        LinearLayout picRow = hbox(c);
        picRow.setGravity(Gravity.CENTER_VERTICAL);
        picRow.addView(image, weight(1));
        TextView paste = text(c, "Вставить", 14, TEXT, true);
        paste.setGravity(Gravity.CENTER);
        paste.setPadding(dp(a, 14), dp(a, 12), dp(a, 14), dp(a, 12));
        paste.setBackground(pressable(roundStroke(CHIP, dp(a, 14), dp(a, 1), CARD_STROKE), dp(a, 14)));
        picRow.addView(paste, lpMargins(-2, -2, dp(a, 8), 0, 0, 0));
        View picBlock = caption(c, "КАРТИНКА (ссылка; пусто — подставится сама)", picRow);
        TextView picNote = text(c, "", 12, FAINT, true);
        picNote.setPadding(dp(a, 4), dp(a, 6), dp(a, 4), 0);
        picNote.setVisibility(View.GONE);
        ((LinearLayout) picBlock).addView(picNote);
        body.addView(picBlock, gap(a, 10));
        card.onOwn = p -> {
            boolean own = image.getText().toString().trim().length() > 0;
            picNote.setVisibility(own ? View.VISIBLE : View.GONE);
            if (!own) return;
            picNote.setText(p == null ? "Проверяю ссылку…" : p.problem != null ? "Не подойдёт: " + p.problem
                    : p.bitmap == null ? "С телефона не открылась, но Discord попробует" : "Картинка подходит");
            picNote.setTextColor(p == null ? FAINT : p.problem != null ? RED : p.bitmap == null ? YELLOW : GREEN);
        };
        body.addView(caption(c, "ID ПРИЛОЖЕНИЯ DISCORD", appId), gap(a, 10));

        ListRow tr = listRow(a, IconView.HISTORY, YELLOW, "Показывать время", "«прошло 12:34» в профиле", timer);
        timer.setOnChange(on -> preview.run());
        body.addView(group(a, tr.root), gap(a, 12));

        LinearLayout apply = bigButton(a, IconView.CHECK, "Показать в профиле", SEL, Color.WHITE);
        body.addView(apply, gap(a, 8));
        LinearLayout off = bigButton(a, IconView.CLOSE, "Убрать активность", CHIP, TEXT);
        body.addView(off, gap(a, 8));
        TextView status = text(a, DcrActivity.enabled() ? "Сейчас: " + DcrActivity.summary() : "Сейчас ничего не показывается", 13, FAINT, false);
        status.setPadding(dp(a, 4), 0, dp(a, 4), 0);
        body.addView(status);

        Runnable offVis = () -> off.setVisibility(DcrActivity.enabled() ? View.VISIBLE : View.GONE);
        offVis.run();
        Runnable doApply = () -> {
            String r = DcrActivity.apply(type[0], name.getText().toString(), details.getText().toString(),
                    state.getText().toString(), url.getText().toString(), timer.isChecked(),
                    image.getText().toString(), appId.getText().toString());
            boolean on = DcrActivity.enabled();
            status.setText(on ? "Сейчас: " + DcrActivity.summary() + ". " + r : r);
            status.setTextColor(on ? GREEN : YELLOW);
            card.restart();
            card.tick();
            offVis.run();
        };
        DcrActivity.onImage = note -> status.setText(status.getText() + "\n" + note);
        f.dialog.setOnDismissListener(d -> DcrActivity.onImage = null);
        onTap(apply, v -> doApply.run());
        onTap(off, v -> {
            status.setText(DcrActivity.turnOff());
            status.setTextColor(FAINT);
            offVis.run();
        });
        onTap(paste, v -> {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData cd = cm != null ? cm.getPrimaryClip() : null;
            ClipData.Item it = cd != null && cd.getItemCount() > 0 ? cd.getItemAt(0) : null;
            CharSequence raw = it == null ? null : it.getText() != null ? it.getText() : it.getUri() != null ? it.getUri().toString() : null;
            String s = raw == null ? null : DcrPicLink.find(raw.toString());
            if (s != null) image.setText(DcrPicLink.clean(s));
            else DcrSheet.toast(a, it != null && it.getUri() != null ? "Скопирована сама картинка, а нужна ссылка на неё" : "В буфере нет ссылки на картинку");
        });
        f.updaters.add(card::tick);
        preview.run();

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
                    for (int i = 0; i < DcrActivity.TYPES.length; i++) if (DcrActivity.TYPES[i] == t) seg.getChildAt(i).performClick();
                    // примеры строк — только подсказки: иначе в профиле висело бы «Название трека»
                    name.setText(it[1]);
                    details.setText("");
                    state.setText("");
                    details.setHint(it[2].isEmpty() ? "необязательно" : it[2]);
                    state.setHint(it[3].isEmpty() ? "необязательно" : it[3]);
                    if (!it[4].isEmpty() && url.getText().length() == 0) url.setText(it[4]);
                    image.setText("");
                    appId.setText("");
                    doApply.run();
                });
                flow.addView(chip);
            }
            body.addView(flow, gap(a, 4));
        }
        body.addView(hint(a, "Тап по заготовке сразу показывает её. Иконка игры или сайта подставляется сама. Своя картинка: скопируй ссылку "
                + "на неё или на страницу, где она есть, и нажми «Вставить». Фото из галереи сначала отправь себе "
                + "в Discord и скопируй ссылку на него. Активность держится, пока Discord открыт; себя в мобильном Discord ты можешь не видеть."));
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
                    DcrAiVoice.isOn() ? "ИИ «" + DcrAiVoice.currentName() + "»" + (DcrAiVoice.loaded() ? "" : " (не загружен)")
                            : DcrVoiceFx.presetNameRu(DcrAudioHook.getVoiceFxPreset()),
                    eng.noiseGateOn ? "вкл" : "выкл",
                    DcrAudioHook.isSoundpadPlaying() ? "играет " + DcrAudioHook.soundpadName() : "тихо"));
        });

        body.addView(section(a, "Discord", false));
        TextView gw = mono(a);
        body.addView(box(a, gw));
        f.updaters.add(() -> gw.setText(DcrEngine.diagnostics() + "\n" + DcrGateway.diagnostics().trim() + "\n" + DcrSpeaking.diagnostics() + "\n" + DcrAutoWatch.diagnostics()));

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
            sb.append(audio.getText()).append("\n\n").append(DcrEngine.diagnostics()).append("\n").append(DcrGateway.diagnostics()).append("\n").append(DcrSpeaking.diagnostics()).append("\n").append(DcrAutoWatch.diagnostics()).append("\n\n");
            sb.append("Без VPN: ").append(DcrNet.diagnostics()).append("\n\nВылеты:\n").append(DcrCrash.text()).append("\n\n");
            for (String s : DcrLog.snapshot()) sb.append(s).append('\n');
            copy(a, "klounnii diagnostics", sb.toString());
        });
        f.show();
    }

    private static TextView mono(Context c) {
        TextView t = text(c, "", 12, TEXT2, false);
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
