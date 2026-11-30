package my.yeamu.pixelui.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import my.yeamu.pixelui.render.Pixel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Строка-предмет в вопросе или меню: картинка предмета 16×16, «12× Название» и пояснение серым.
 * Название берётся из самого предмета, поэтому оно на языке, выбранном в настройках игры
 * (вместе с зачарованиями, зельями и своими именами).
 */
public record ItemRow(ItemStack stack, Text name, int count, Text note) {

    /** Высота строки в пикселях GUI. */
    public static final int HEIGHT = 18;

    public static ItemRow of(ItemStack stack, int count, String note) {
        ItemStack s = stack == null || stack.isEmpty() ? new ItemStack(Items.BARRIER) : stack.copyWithCount(1);
        return new ItemRow(s, s.getName(), count, note == null || note.isEmpty() ? Text.empty() : Pixel.text(note));
    }

    public static ItemRow fromJson(JsonObject o) {
        ItemStack st = null;
        if (o.has("item") && o.get("item").isJsonObject()) st = parse(o.getAsJsonObject("item"));
        if (st == null || st.isEmpty()) {
            Identifier id = o.has("id") ? Identifier.tryParse(o.get("id").getAsString()) : null;
            Item it = id == null ? Items.BARRIER : Registries.ITEM.get(id);
            st = new ItemStack(it == Items.AIR ? Items.BARRIER : it);
        }
        int count = o.has("count") ? o.get("count").getAsInt() : st.getCount();
        String note = o.has("note") ? o.get("note").getAsString() : "";
        ItemRow r = of(st, count, note);
        if (o.has("name") && !o.get("name").getAsString().isBlank()) {
            r = new ItemRow(r.stack(), Pixel.text(o.get("name").getAsString()), r.count(), r.note());
        }
        return r;
    }

    public static List<ItemRow> listFromJson(JsonElement e) {
        List<ItemRow> out = new ArrayList<>();
        if (e == null || !e.isJsonArray()) return out;
        for (JsonElement x : e.getAsJsonArray()) {
            if (!x.isJsonObject()) continue;
            try {
                out.add(fromJson(x.getAsJsonObject()));
            } catch (Exception ignored) {
                // битая строка — пропускаем
            }
        }
        return out;
    }

    /** Полный предмет с компонентами (зачарования, зелья, имя) — через реестры текущего мира. */
    private static ItemStack parse(JsonObject j) {
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            DynamicOps<JsonElement> ops = mc.world != null
                    ? mc.world.getRegistryManager().getOps(JsonOps.INSTANCE) : JsonOps.INSTANCE;
            return ItemStack.CODEC.parse(ops, j).result().orElse(null);
        } catch (Exception ex) {
            return null;
        }
    }

    /** «12× Название». */
    public Text label() {
        MutableText t = Text.literal(count + "× ");
        return t.append(name);
    }

    public int width(TextRenderer tr) {
        int w = 20 + tr.getWidth(label());
        if (!note.getString().isEmpty()) w += 5 + tr.getWidth(note);
        return w;
    }

    /** Рисует строку: x, y — левый верхний угол картинки. */
    public void draw(DrawContext c, TextRenderer tr, int x, int y, int textColor, int noteColor, boolean shadow, float a) {
        if (a >= 0.5f) c.drawItem(stack, x, y); // предметы не умеют прозрачность — прячем в начале/конце анимации
        Text l = label();
        c.drawText(tr, l, x + 20, y + 4, Pixel.alpha(textColor, a), shadow);
        if (!note.getString().isEmpty()) {
            c.drawText(tr, note, x + 20 + tr.getWidth(l) + 5, y + 4, Pixel.alpha(noteColor, a), shadow);
        }
    }
}
