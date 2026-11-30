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
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;
import net.minecraft.text.StringVisitable;
import net.minecraft.text.Text;
import net.minecraft.util.Language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Боковое меню у окна чужого сундука. Состояние (что выбрано, есть ли разрешение) приходит с сервера,
 * мод только рисует его и шлёт нажатия кнопок. Клики по предметам обрабатывает сервер:
 * ЛКМ +1, ПКМ −1, Shift+ЛКМ — вся стопка, Shift+ПКМ — сбросить.
 */
final class ChestPanel {

    private static final Theme THEME = Theme.DARK;
    private static final int W = 118;
    private static final int BTN_H = 18;
    private static final int GAP = 3;

    record PassItem(String name, int amount) {}

    // ------------------------------------------------------------------ состояние сессии
    private static boolean active;
    private static String owner = "";
    private static final Map<Integer, Integer> selected = new LinkedHashMap<>();
    private static final List<PassItem> pass = new ArrayList<>();
    private static String passLeft = "";

    /** Экран, к которому прикреплены кнопки, и сами кнопки. */
    private static HandledScreen<?> screen;
    private static ButtonWidget requestBtn, clearBtn, takeBtn;
    private static int px, py, ph;

    private ChestPanel() {}

    static void reset() {
        active = false;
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
                        pass.add(new PassItem(str(x, "name"), x.has("amount") ? x.get("amount").getAsInt() : 0));
                    }
                }
                passLeft = str(o, "passLeft");
                Screen cur = MinecraftClient.getInstance().currentScreen;
                if (cur instanceof HandledScreen<?> hs && !(cur instanceof InventoryScreen)) {
                    if (screen != hs) attach(hs);
                    else updateButtons();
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

        HandledScreenAccessor acc = (HandledScreenAccessor) hs;
        int sx = acc.pixelchest$x(), sy = acc.pixelchest$y(), sw = acc.pixelchest$width(), sh = acc.pixelchest$height();
        ph = Math.max(sh, 150);
        px = sx - W - 4;
        if (px < 2) px = sx + sw + 4;
        if (px + W > hs.width - 2) px = Math.max(2, sx - W - 4);
        py = Math.max(2, Math.min(sy, hs.height - ph - 2));

        int bx = px + 6, bw = W - 12;
        int by = py + ph - 6 - 3 * BTN_H - 2 * GAP;
        requestBtn = ButtonWidget.builder(Text.literal("Запросить"), b -> action("request"))
                .dimensions(bx, by, bw, BTN_H).build();
        clearBtn = ButtonWidget.builder(Text.literal("Сбросить"), b -> action("clear"))
                .dimensions(bx, by + BTN_H + GAP, bw, BTN_H).build();
        takeBtn = ButtonWidget.builder(Text.literal("Забрать"), b -> action("take"))
                .dimensions(bx, by + 2 * (BTN_H + GAP), bw, BTN_H).build();
        buttons.add(requestBtn);
        buttons.add(clearBtn);
        buttons.add(takeBtn);
        updateButtons();

        if (first) {
            ScreenEvents.afterRender(hs).register((s, ctx, mx, my, delta) -> {
                if (active && s == screen) render(ctx, mx, my);
            });
            ScreenEvents.remove(hs).register(s -> {
                if (s == screen) reset();
            });
        }
    }

    private static void updateButtons() {
        if (requestBtn != null) requestBtn.active = !selected.isEmpty();
        if (clearBtn != null) clearBtn.active = !selected.isEmpty();
        if (takeBtn != null) takeBtn.active = !pass.isEmpty();
    }

    private static void action(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "action");
        o.addProperty("name", name);
        PixelChestClient.send(o);
    }

    // ------------------------------------------------------------------ отрисовка

    private static void render(DrawContext c, int mx, int my) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer tr = mc.textRenderer;
        HandledScreen<?> hs = screen;
        HandledScreenAccessor acc = (HandledScreenAccessor) hs;
        int sx = acc.pixelchest$x(), sy = acc.pixelchest$y();

        // Подсветка выбранных слотов сундука
        List<Slot> chestSlots = new ArrayList<>();
        for (Slot slot : hs.getScreenHandler().slots) {
            if (mc.player != null && slot.inventory == mc.player.getInventory()) continue;
            chestSlots.add(slot);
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

        // Панель
        Pixel.panel(c, px, py, W, ph, THEME, 1f);
        int tx = px + 7, ty = py + 6, tw = W - 14;
        Pixel.icon(c, "lock", tx, ty, 1, THEME.accent(), 1f);
        line(c, tr, "Сундук: " + owner, tx + 11, ty, tw - 11, THEME.title());
        ty += 12;
        Pixel.separator(c, px + 4, px + W - 4, ty, THEME, 1f);
        ty += 5;

        int limitY = requestBtn != null ? requestBtn.getY() - 4 : py + ph - 70;
        if (!pass.isEmpty()) {
            line(c, tr, "Разрешено взять" + (passLeft.isEmpty() ? ":" : " (" + passLeft + "):"), tx, ty, tw, 0xFF5BE34A);
            ty += 10;
            for (PassItem it : pass) {
                if (ty + 9 > limitY) break;
                line(c, tr, it.amount() + "× " + it.name(), tx, ty, tw, THEME.text());
                ty += 10;
            }
            ty += 3;
        }

        if (selected.isEmpty()) {
            if (pass.isEmpty()) {
                for (String s : new String[]{"Выберите, что попросить:", "ЛКМ  +1", "ПКМ  −1", "Shift+ЛКМ  всё", "Shift+ПКМ  сброс"}) {
                    if (ty + 9 > limitY) break;
                    line(c, tr, s, tx, ty, tw, s.startsWith("Выберите") ? THEME.title() : THEME.text());
                    ty += 10;
                }
            }
        } else {
            line(c, tr, "Выбрано:", tx, ty, tw, THEME.title());
            ty += 11;
            int total = selected.size(), shown = 0;
            for (Map.Entry<Integer, Integer> e : selected.entrySet()) {
                if (ty + 16 > limitY) break;
                ItemStack st = stackAt(chestSlots, e.getKey());
                if (st != null && !st.isEmpty()) {
                    c.drawItem(st, tx, ty - 3);
                    line(c, tr, e.getValue() + "× " + st.getName().getString(), tx + 18, ty + 1, tw - 18, THEME.text());
                }
                ty += 16;
                shown++;
            }
            if (shown < total && ty + 9 <= limitY) line(c, tr, "и ещё " + (total - shown) + "…", tx, ty, tw, 0xFF909090);
        }

        // Пиксельные кнопки поверх обычных (обычные остаются только для кликов)
        button(c, tr, requestBtn, "mail", 0xFF2E7D32, mx, my);
        button(c, tr, clearBtn, "cross", 0xFF5A5A5A, mx, my);
        button(c, tr, takeBtn, "check", 0xFF1E6FB8, mx, my);
    }

    private static ItemStack stackAt(List<Slot> slots, int index) {
        for (Slot s : slots) if (s.getIndex() == index) return s.getStack();
        return null;
    }

    private static void button(DrawContext c, TextRenderer tr, ButtonWidget b, String icon, int base, int mx, int my) {
        if (b == null) return;
        boolean hover = mx >= b.getX() && my >= b.getY() && mx < b.getX() + b.getWidth() && my < b.getY() + b.getHeight();
        Pixel.button(c, tr, b.getX(), b.getY(), b.getWidth(), b.getHeight(), b.getMessage(), icon, base, 0xFFFFFFFF,
                hover, b.active, 1f);
    }

    private static void line(DrawContext c, TextRenderer tr, String s, int x, int y, int w, int color) {
        StringVisitable t = tr.trimToWidth(StringVisitable.plain(s), w);
        c.drawText(tr, Language.getInstance().reorder(t), x, y, color, THEME.shadow());
    }
}
