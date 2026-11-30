package my.yeamu.pixelui.paper.api;

import com.google.gson.JsonObject;
import my.yeamu.pixelui.paper.internal.Txt;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Locale;

/**
 * Строка-предмет в вопросе или меню: картинка предмета, «12× Название» и пояснение серым.
 * Название рисует клиент на языке, выбранном у игрока в Minecraft (зачарования, зелья и свои имена — тоже).
 * Без мода PixelUI строка уходит в чат как переводимый текст с подсказкой предмета при наведении.
 *
 * <pre>
 * PixelPrompt.builder("req").question("Steve просит предметы")
 *         .item(PixelItem.of(stack, 12, "&8было 30 → останется 18"))
 *         .send(owner);
 * </pre>
 */
public final class PixelItem {

    /** Слишком большие предметы (шалкер с вещами, книги) уходят без компонентов — только тип. */
    private static final int MAX_JSON = 4000;

    private final ItemStack stack;
    private final int amount;
    private final String note;
    private final String label;

    private PixelItem(ItemStack stack, int amount, String note, String label) {
        this.stack = stack;
        this.amount = amount;
        this.note = note == null ? "" : note;
        this.label = label;
    }

    public static PixelItem of(ItemStack stack, int amount) {
        return of(stack, amount, null);
    }

    public static PixelItem of(ItemStack stack, int amount, String note) {
        ItemStack s = stack == null || stack.getType().isAir() ? new ItemStack(Material.BARRIER) : stack.clone();
        s.setAmount(1);
        return new PixelItem(s, Math.max(0, amount), note, null);
    }

    public static PixelItem of(Material material, int amount, String note) {
        return of(new ItemStack(material == null || material.isAir() ? Material.BARRIER : material), amount, note);
    }

    /** Текст для старого клиента PixelUI (до 1.2.0), который не умеет рисовать предметы. */
    public PixelItem label(String fallback) {
        return new PixelItem(stack, amount, note, fallback);
    }

    public ItemStack stack() { return stack.clone(); }
    public int amount() { return amount; }
    public String note() { return note; }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", stack.getType().getKey().toString());
        o.addProperty("count", amount);
        if (!note.isEmpty()) o.addProperty("note", Txt.section(note));
        boolean full = false;
        try {
            @SuppressWarnings("deprecation")
            JsonObject j = Bukkit.getUnsafe().serializeItemAsJson(stack);
            j.remove("DataVersion");
            if (j.toString().length() <= MAX_JSON) {
                o.add("item", j);
                full = true;
            }
        } catch (Throwable ignored) {
            // нет такого метода или предмет не сериализуется — хватит id
        }
        if (!full) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                o.addProperty("name", LegacyComponentSerializer.legacySection().serialize(meta.displayName()));
            }
        }
        return o;
    }

    /** Строка для чата: название переводит клиент, при наведении — подсказка предмета. */
    public Component chat() {
        Component name = stack.effectiveName().hoverEvent(stack.asHoverEvent());
        Component c = Component.text(amount + "× ", NamedTextColor.WHITE).append(name.colorIfAbsent(NamedTextColor.WHITE));
        if (!note.isEmpty()) c = c.append(Component.text(" ")).append(Txt.component(note).colorIfAbsent(NamedTextColor.GRAY));
        return c;
    }

    /** Простой текст (&-коды) для старых клиентов. */
    public String plain() {
        String n = label;
        if (n == null || n.isBlank()) {
            String s = stack.getType().getKey().getKey().replace('_', ' ');
            n = s.isEmpty() ? "?" : Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
        }
        return "&f" + amount + "× " + n + (note.isEmpty() ? "" : " " + note);
    }
}
