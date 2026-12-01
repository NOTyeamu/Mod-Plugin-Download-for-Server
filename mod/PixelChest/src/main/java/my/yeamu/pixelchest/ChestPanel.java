package my.yeamu.pixelchest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import my.yeamu.pixelchest.mixin.HandledScreenAccessor;
import my.yeamu.pixelchest.render.Pixel;
import my.yeamu.pixelchest.render.Theme;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.screen.slot.Slot;
import net.minecraft.text.OrderedText;
import net.minecraft.text.StringVisitable;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Боковое меню у окна чужого сундука — всегда справа от окна (на узком экране — у правого края поверх).
 * Состояние (что выбрано, ждём ли ответа, есть ли разрешение) приходит с сервера,
 * мод только рисует его и шлёт нажатия кнопок. Клики по предметам обрабатывает сервер:
 * ЛКМ +1, ПКМ −1, Shift+ЛКМ — вся стопка, Shift+ПКМ — убрать.
 */
final class ChestPanel {

    private static final Theme THEME = Theme.DARK;
    private static final int MIN_W = 118, MAX_W = 170;
    private static final int PAD = 7;
    private static final int BTN_H = 18;
    private static final int GAP = 3;
    private static final int GREEN = 0xFF5BE34A, RED = 0xFFFF6B6B, YELLOW = 0xFFFFC83D, GRAY = 0xFF9A9A9A;

    record PassItem(String name, String id, int amount) {}

    // ------------------------------------------------------------------ состояние сессии
    private static boolean active;
    private static boolean pending;
    private static String owner = "";
    private static final Map<Integer, Integer> selected = new LinkedHashMap<>();
    private static final List<PassItem> pass = new ArrayList<>();
    private static String passLeft = "";

    /** Экран, к которому прикреплены кнопки, и сами кнопки. */
    private static HandledScreen<?> screen;
    private static ButtonWidget requestBtn, clearBtn, takeBtn;
    private static int px, py, pw, ph;

    private ChestPanel() {}

    static void reset() {
        active = false;
        pending = false;
        selected.clear();
        pass.clear();
        screen = null;
        requestBtn = clearBtn = takeBtn = null;
    }

    static void handle(JsonObject o) {
        String type = o.has("type") ? o.get("type").getAsString() : "";
        switch (type) {
            case "state" -> {
                active = true;
                owner = str(o, "owner");
                pending = o.has("pending") && o.get("pending").getAsBoolean();
                selected.clear();
                if (o.has("selected") && o.get("selected").isJsonArray()) {
                    for (JsonElement e : o.getAsJsonArray("selected")) {
                        JsonArray a = e.getAsJsonArray();
                        selected.put(a.get(0).getAsInt(), a.get(1).getAsInt());
                    }
                }
                pass.clear();
                if (o.has("pass") && o.get("pass").isJsonArray()) {
                    for (JsonElement e : o.getAsJsonArray("pass")) {
                        JsonObject x = e.getAsJsonObject();
                        pass.add(new PassItem(str(x, "name"), str(x, "id"), x.has("amount") ? x.get("amount").getAsInt() : 0));
                    }
                }
                passLeft = str(o, "passLeft");
                Screen cur = MinecraftClient.getInstance().currentScreen;
                if (cur instanceof HandledScreen<?> hs && !(cur instanceof InventoryScreen)) {
                    if (screen != hs) attach(hs);
                    else layout();
                }
            }
            case "close" -> reset();
            default -> { }
        }
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    /** Окно пересоздало свои кнопки (смена размера) — добавить наши заново. */
    static void onInit(HandledScreen<?> hs) {
        if (active && hs == screen) attach(hs);
    }

    private static void attach(HandledScreen<?> hs) {
        boolean first = screen != hs;
        screen = hs;
        List<ClickableWidget> buttons = Screens.getButtons(hs);
        if (requestBtn != null) buttons.remove(requestBtn);
        if (clearBtn != null) buttons.remove(clearBtn);
        if (takeBtn != null) buttons.remove(takeBtn);

        requestBtn = ButtonWidget.builder(Text.literal("Запросить"), b -> action("request")).dimensions(0, 0, 10, BTN_H).build();
        clearBtn = ButtonWidget.builder(Text.literal("Сбросить выбор"), b -> action("clear")).dimensions(0, 0, 10, BTN_H).build();
        takeBtn = ButtonWidget.builder(Text.literal("Забрать"), b -> action("take")).dimensions(0, 0, 10, BTN_H).build();
        buttons.add(requestBtn);
        buttons.add(clearBtn);
        buttons.add(takeBtn);
        layout();

        if (first) {
            ScreenEvents.afterRender(hs).register((s, ctx, mx, my, delta) -> {
                if (active && s == screen) render(ctx, mx, my);
            });
            ScreenEvents.remove(hs).register(s -> {
                if (s == screen) reset();
            });
        }
    }

    private static void action(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "action");
        o.addProperty("name", name);
        PixelChestClient.send(o);
    }

    // ------------------------------------------------------------------ раскладка

    /** Где стоит панель и какие кнопки видны. Вызывается при открытии, смене размера и новом состоянии. */
    private static void layout() {
        HandledScreen<?> hs = screen;
        if (hs == null) return;
        HandledScreenAccessor acc = (HandledScreenAccessor) hs;
        int sx = acc.pixelchest$x(), sy = acc.pixelchest$y(), sw = acc.pixelchest$width(), sh = acc.pixelchest$height();

        // Всегда справа от окна; если справа тесно — у правого края экрана (поверх края окна)
        int freeR = hs.width - (sx + sw) - 6;
        if (freeR >= MIN_W) {
            pw = Math.min(MAX_W, freeR);
            px = sx + sw + 4;
        } else {
            pw = Math.min(MIN_W + 12, hs.width - 4);
            px = hs.width - pw - 2;
        }

        boolean sel = !selected.isEmpty(), take = !pass.isEmpty();
        requestBtn.visible = requestBtn.active = sel;
        clearBtn.visible = clearBtn.active = sel;
        takeBtn.visible = takeBtn.active = take;
        List<ButtonWidget> shown = new ArrayList<>();
        if (take) shown.add(takeBtn);
        if (sel) { shown.add(requestBtn); shown.add(clearBtn); }
        int btnH = shown.isEmpty() ? 0 : shown.size() * BTN_H + (shown.size() - 1) * GAP + 6;

        int maxH = hs.height - 4;
        int content = rows(maxH - btnH - 2 * PAD).stream().mapToInt(Row::h).sum();
        ph = Math.min(maxH, Math.max(sh, PAD + content + btnH + PAD));
        py = Math.max(2, Math.min(sy, hs.height - ph - 2));

        int by = py + ph - PAD + 1 - (btnH == 0 ? 0 : btnH - 6);
        for (ButtonWidget b : shown) {
            b.setX(px + 6);
            b.setY(by);
            b.setWidth(pw - 12);
            by += BTN_H + GAP;
        }
    }

    // ------------------------------------------------------------------ строки панели

    private interface Row {
        int h();

        void draw(DrawContext c, int x, int y, int w);
    }

    private static Row gap(int h) {
        return new Row() {
            public int h() { return h; }

            public void draw(DrawContext c, int x, int y, int w) { }
        };
    }

    /** Текст с переносом по словам, слева — необязательная иконка. */
    private static Row text(String icon, String s, int color, int w) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int ix = icon == null ? 0 : 11;
        List<OrderedText> lines = tr.wrapLines(StringVisitable.plain(s), Math.max(20, w - ix));
        int h = Math.max(icon == null ? 0 : 9, lines.size() * 10);
        return new Row() {
            public int h() { return h; }

            public void draw(DrawContext c, int x, int y, int ww) {
                if (icon != null) Pixel.icon(c, icon, x, y, 1, THEME.accent(), 1f);
                int ly = y;
                for (OrderedText l : lines) {
                    c.drawText(tr, l, x + ix, ly, color, THEME.shadow());
                    ly += 10;
                }
            }
        };
    }

    /** Предмет: картинка 16×16, количество и название (до двух строк). */
    private static Row item(ItemStack st, String fallback, int amount, int w) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        String name = st != null && !st.isEmpty() ? st.getName().getString() : fallback;
        List<OrderedText> lines = tr.wrapLines(StringVisitable.plain(amount + "× " + name), Math.max(20, w - 20));
        if (lines.size() > 2) lines = lines.subList(0, 2);
        List<OrderedText> fl = lines;
        int h = Math.max(18, fl.size() * 10 + 2);
        return new Row() {
            public int h() { return h; }

            public void draw(DrawContext c, int x, int y, int ww) {
                if (st != null && !st.isEmpty()) c.drawItem(st, x, y);
                int ly = y + (fl.size() == 1 ? 4 : 0);
                for (OrderedText l : fl) {
                    c.drawText(tr, l, x + 20, ly, THEME.text(), THEME.shadow());
                    ly += 10;
                }
            }
        };
    }

    /** Ширина пиксельной иконки (у подсказок мыши и Shift свой размер). */
    private static int iconW(String id) {
        String[] rows = my.yeamu.pixelchest.render.PixelIcons.get(id);
        return rows == null ? 8 : rows[0].length();
    }

    /** Строка подсказки: одна-две пиксельные иконки и пояснение с переносом по словам. */
    private static Row hint(String[] icons, String value, int valueColor, String label, int w) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int plus = tr.getWidth("+") + 2;
        int iw = 0;
        for (int i = 0; i < icons.length; i++) iw += iconW(icons[i]) + (i > 0 ? plus : 0);
        int tx = Math.max(30, iw + 5);
        Text line = value.isEmpty()
                ? Text.literal(label).styled(st -> st.withColor(THEME.text() & 0xFFFFFF))
                : Text.literal(value).styled(st -> st.withColor(valueColor & 0xFFFFFF))
                    .append(Text.literal(" " + label).styled(st -> st.withColor(THEME.text() & 0xFFFFFF)));
        List<OrderedText> lines = tr.wrapLines(line, Math.max(20, w - tx));
        int h = Math.max(13, lines.size() * 10 + 3);
        return new Row() {
            public int h() { return h; }

            public void draw(DrawContext c, int x, int y, int ww) {
                int ix = x;
                for (int i = 0; i < icons.length; i++) {
                    if (i > 0) {
                        c.drawText(tr, "+", ix + 1, y + 1, GRAY, THEME.shadow());
                        ix += plus;
                    }
                    Pixel.icon(c, icons[i], ix, y, 1, THEME.accent(), 1f);
                    ix += iconW(icons[i]);
                }
                int ly = y + 1;
                for (OrderedText l : lines) {
                    c.drawText(tr, l, x + tx, ly, THEME.text(), THEME.shadow());
                    ly += 10;
                }
            }
        };
    }

    /**
     * Шаг инструкции: номер в квадратике (готово — галочка), иконка и текст.
     * state: 0 — ещё впереди (серый), 1 — сейчас (жёлтый), 2 — сделано (зелёный).
     */
    private static Row step(int n, String icon, String s, int state, int w) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int tx = 24;
        int color = state == 1 ? THEME.title() : state == 2 ? GREEN : GRAY;
        List<OrderedText> lines = tr.wrapLines(StringVisitable.plain(s), Math.max(20, w - tx));
        int h = Math.max(12, lines.size() * 10 + 2);
        return new Row() {
            public int h() { return h; }

            public void draw(DrawContext c, int x, int y, int ww) {
                int badge = state == 1 ? YELLOW : state == 2 ? GREEN : 0xFF4E4E4E;
                c.fill(x, y, x + 11, y + 11, 0xFF000000);
                c.fill(x + 1, y + 1, x + 10, y + 10, badge);
                if (state == 2) {
                    Pixel.icon(c, "check", x + 2, y + 2, 1, GREEN, 1f);
                } else {
                    String d = String.valueOf(n);
                    c.drawText(tr, d, x + 6 - tr.getWidth(d) / 2, y + 2, state == 1 ? 0xFF000000 : 0xFFDDDDDD, false);
                }
                Pixel.icon(c, icon, x + 13, y + 2, 1, state == 0 ? GRAY : THEME.accent(), state == 0 ? 0.6f : 1f);
                int ly = y + 2;
                for (OrderedText l : lines) {
                    c.drawText(tr, l, x + tx, ly, color, THEME.shadow());
                    ly += 10;
                }
            }
        };
    }

    private static Row separator() {
        return new Row() {
            public int h() { return 6; }

            public void draw(DrawContext c, int x, int y, int w) {
                Pixel.separator(c, x - 3, x + w + 3, y + 2, THEME, 1f);
            }
        };
    }

    /** Все строки панели сверху вниз; список предметов обрезается, чтобы влезть в maxH. */
    private static List<Row> rows(int maxH) {
        int w = pw - 2 * PAD;
        List<Row> top = new ArrayList<>();
        top.add(text("lock", "Сундук " + (owner.isEmpty() ? "чужой" : "игрока " + owner), THEME.title(), w));
        top.add(separator());
        if (pending) {
            top.add(text("wait", "Запрос отправлен. Ждём ответа владельца…", YELLOW, w));
            top.add(gap(4));
        }

        // Список: разрешённое или выбранное
        List<Row> head = new ArrayList<>();
        List<Row> items = new ArrayList<>();
        List<Row> tail = new ArrayList<>();
        if (!pass.isEmpty()) {
            head.add(text("check", "Владелец разрешил" + (passLeft.isEmpty() ? ":" : " (ещё " + passLeft + "):"), GREEN, w));
            for (PassItem it : pass) items.add(item(stackOf(it.id()), it.name(), it.amount(), w));
            tail.add(text(null, "Предметы попадут в ваш инвентарь.", GRAY, w));
            tail.add(gap(4));
        } else if (!selected.isEmpty()) {
            head.add(text(null, "Вы выбрали:", THEME.title(), w));
            List<Slot> chestSlots = chestSlots();
            for (Map.Entry<Integer, Integer> e : selected.entrySet()) {
                items.add(item(stackAt(chestSlots, e.getKey()), "?", e.getValue(), w));
            }
            tail.add(gap(2));
        }

        // Инструкция по шагам — всегда внизу: где вы сейчас и что делать дальше
        int cur = !pass.isEmpty() ? 4 : pending ? 3 : !selected.isEmpty() ? 2 : 1;
        List<Row> legend = new ArrayList<>();
        legend.add(separator());
        legend.add(text(null, "Как попросить предметы:", THEME.title(), w));
        legend.add(gap(2));
        legend.add(step(1, "cursor", "Выберите предметы в сундуке", st(1, cur), w));
        if (cur <= 2) {
            legend.add(hint(new String[]{"mouse_l"}, "+1", GREEN, "ЛКМ — добавить", w));
            legend.add(hint(new String[]{"mouse_r"}, "−1", RED, "ПКМ — убрать", w));
            legend.add(hint(new String[]{"shift", "mouse_l"}, "", GREEN, "вся стопка", w));
            legend.add(hint(new String[]{"shift", "mouse_r"}, "", RED, "сбросить", w));
        }
        legend.add(step(2, "mail", "Нажмите «Запросить»", st(2, cur), w));
        legend.add(step(3, "wait", "Владелец разрешит или откажет", st(3, cur), w));
        legend.add(step(4, "take", "Нажмите «Забрать»", st(4, cur), w));

        int fixed = 0;
        for (List<Row> l : List.of(top, head, tail, legend)) for (Row r : l) fixed += r.h();
        int room = maxH - fixed;
        List<Row> out = new ArrayList<>(top);
        out.addAll(head);
        int used = 0, shownItems = 0;
        for (Row r : items) {
            boolean last = shownItems == items.size() - 1;
            if (used + r.h() + (last ? 0 : 10) > room) break;
            out.add(r);
            used += r.h();
            shownItems++;
        }
        if (shownItems < items.size()) out.add(text(null, "и ещё " + (items.size() - shownItems) + "…", GRAY, w));
        if (!head.isEmpty()) out.add(gap(3));
        out.addAll(tail);
        out.addAll(legend);
        return out;
    }

    private static int st(int n, int cur) {
        return n < cur ? 2 : n == cur ? 1 : 0;
    }

    private static ItemStack stackOf(String id) {
        Identifier ident = id == null || id.isEmpty() ? null : Identifier.tryParse(id);
        if (ident == null) return null;
        Item it = Registries.ITEM.get(ident);
        return it == Items.AIR ? null : new ItemStack(it);
    }

    private static List<Slot> chestSlots() {
        MinecraftClient mc = MinecraftClient.getInstance();
        List<Slot> list = new ArrayList<>();
        if (screen == null) return list;
        for (Slot slot : screen.getScreenHandler().slots) {
            if (mc.player != null && slot.inventory == mc.player.getInventory()) continue;
            list.add(slot);
        }
        return list;
    }

    // ------------------------------------------------------------------ отрисовка

    private static void render(DrawContext c, int mx, int my) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer tr = mc.textRenderer;
        HandledScreen<?> hs = screen;
        HandledScreenAccessor acc = (HandledScreenAccessor) hs;
        int sx = acc.pixelchest$x(), sy = acc.pixelchest$y();

        // Подсветка выбранных слотов сундука
        for (Slot slot : chestSlots()) {
            Integer n = selected.get(slot.getIndex());
            if (n == null) continue;
            int x = sx + slot.x, y = sy + slot.y;
            int acc2 = THEME.accent();
            c.fill(x, y, x + 16, y + 16, Pixel.alpha(acc2, 0.22f));
            c.fill(x - 1, y - 1, x + 17, y, acc2);
            c.fill(x - 1, y + 16, x + 17, y + 17, acc2);
            c.fill(x - 1, y, x, y + 16, acc2);
            c.fill(x + 16, y, x + 17, y + 16, acc2);
            String s = String.valueOf(n);
            int tw = tr.getWidth(s);
            c.fill(x + 16 - tw - 2, y - 1, x + 17, y + 8, 0xFF000000);
            c.drawText(tr, s, x + 16 - tw, y, acc2, false);
        }

        // Панель и строки
        Pixel.panel(c, px, py, pw, ph, THEME, 1f);
        int btnTop = py + ph;
        for (ButtonWidget b : new ButtonWidget[]{takeBtn, requestBtn, clearBtn}) {
            if (b != null && b.visible) btnTop = Math.min(btnTop, b.getY());
        }
        int x = px + PAD, y = py + PAD, w = pw - 2 * PAD;
        int limit = btnTop == py + ph ? py + ph - PAD : btnTop - 4;
        for (Row r : rows(limit - y)) {
            if (y + r.h() > limit + 2) break;
            r.draw(c, x, y, w);
            y += r.h();
        }

        // Пиксельные кнопки поверх обычных (обычные остаются только для кликов)
        button(c, tr, takeBtn, "take", 0xFF1E6FB8, mx, my);
        button(c, tr, requestBtn, "mail", 0xFF2E7D32, mx, my);
        button(c, tr, clearBtn, "cross", 0xFF5A5A5A, mx, my);
    }

    private static ItemStack stackAt(List<Slot> slots, int index) {
        for (Slot s : slots) if (s.getIndex() == index) return s.getStack();
        return null;
    }

    private static void button(DrawContext c, TextRenderer tr, ButtonWidget b, String icon, int base, int mx, int my) {
        if (b == null || !b.visible) return;
        boolean hover = mx >= b.getX() && my >= b.getY() && mx < b.getX() + b.getWidth() && my < b.getY() + b.getHeight();
        Pixel.button(c, tr, b.getX(), b.getY(), b.getWidth(), b.getHeight(), b.getMessage(), icon, base, 0xFFFFFFFF,
                hover, b.active, 1f);
    }
}
