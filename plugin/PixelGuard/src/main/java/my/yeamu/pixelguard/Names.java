package my.yeamu.pixelguard;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Русские названия предметов для текстов сервера (уведомления, чат). Картинки и названия в запросах рисует клиент на языке игрока. */
final class Names {

    private Names() {}

    private static final Map<String, String> RU = new HashMap<>();

    static {
        String[] pairs = {
                "DIAMOND", "Алмаз", "EMERALD", "Изумруд", "IRON_INGOT", "Железный слиток", "GOLD_INGOT", "Золотой слиток",
                "COPPER_INGOT", "Медный слиток", "NETHERITE_INGOT", "Незеритовый слиток", "NETHERITE_SCRAP", "Незеритовый лом",
                "COAL", "Уголь", "CHARCOAL", "Древесный уголь", "REDSTONE", "Редстоун", "LAPIS_LAZULI", "Лазурит",
                "QUARTZ", "Кварц", "AMETHYST_SHARD", "Осколок аметиста", "RAW_IRON", "Рудное железо", "RAW_GOLD", "Рудное золото",
                "RAW_COPPER", "Рудная медь", "IRON_NUGGET", "Кусочек железа", "GOLD_NUGGET", "Кусочек золота",
                "DIAMOND_BLOCK", "Алмазный блок", "IRON_BLOCK", "Железный блок", "GOLD_BLOCK", "Золотой блок",
                "COBBLESTONE", "Булыжник", "STONE", "Камень", "DIRT", "Земля", "SAND", "Песок", "GRAVEL", "Гравий",
                "OAK_LOG", "Дубовое бревно", "SPRUCE_LOG", "Еловое бревно", "BIRCH_LOG", "Берёзовое бревно",
                "OAK_PLANKS", "Дубовые доски", "SPRUCE_PLANKS", "Еловые доски", "BIRCH_PLANKS", "Берёзовые доски",
                "STICK", "Палка", "GLASS", "Стекло", "TORCH", "Факел", "CHEST", "Сундук", "FURNACE", "Печь",
                "CRAFTING_TABLE", "Верстак", "BREAD", "Хлеб", "APPLE", "Яблоко", "GOLDEN_APPLE", "Золотое яблоко",
                "ENCHANTED_GOLDEN_APPLE", "Зачарованное золотое яблоко", "COOKED_BEEF", "Стейк", "COOKED_PORKCHOP", "Жареная свинина",
                "COOKED_CHICKEN", "Жареная курица", "COOKED_MUTTON", "Жареная баранина", "BAKED_POTATO", "Печёный картофель",
                "CARROT", "Морковь", "POTATO", "Картофель", "WHEAT", "Пшеница", "WHEAT_SEEDS", "Семена пшеницы", "SUGAR_CANE", "Тростник",
                "PAPER", "Бумага", "BOOK", "Книга", "ENCHANTED_BOOK", "Зачарованная книга", "EXPERIENCE_BOTTLE", "Пузырёк опыта",
                "ENDER_PEARL", "Жемчуг Края", "ENDER_EYE", "Око Края", "BLAZE_ROD", "Огненный стержень", "STRING", "Нить",
                "GUNPOWDER", "Порох", "BONE", "Кость", "BONE_MEAL", "Костная мука", "ROTTEN_FLESH", "Гнилая плоть",
                "LEATHER", "Кожа", "FEATHER", "Перо", "ARROW", "Стрела", "BOW", "Лук", "CROSSBOW", "Арбалет", "SHIELD", "Щит",
                "TOTEM_OF_UNDYING", "Тотем бессмертия", "ELYTRA", "Элитры", "SADDLE", "Седло", "NAME_TAG", "Бирка",
                "BUCKET", "Ведро", "WATER_BUCKET", "Ведро воды", "LAVA_BUCKET", "Ведро лавы", "MILK_BUCKET", "Ведро молока",
                "OBSIDIAN", "Обсидиан", "TNT", "Динамит", "SLIME_BALL", "Слизь", "SPIDER_EYE", "Паучий глаз",
                "GLOWSTONE_DUST", "Светопыль", "EMERALD_BLOCK", "Изумрудный блок", "SHULKER_BOX", "Шалкер",
                "DIAMOND_SWORD", "Алмазный меч", "DIAMOND_PICKAXE", "Алмазная кирка", "DIAMOND_AXE", "Алмазный топор",
                "DIAMOND_SHOVEL", "Алмазная лопата", "DIAMOND_HELMET", "Алмазный шлем", "DIAMOND_CHESTPLATE", "Алмазный нагрудник",
                "DIAMOND_LEGGINGS", "Алмазные поножи", "DIAMOND_BOOTS", "Алмазные ботинки", "IRON_SWORD", "Железный меч",
                "IRON_PICKAXE", "Железная кирка", "IRON_AXE", "Железный топор", "IRON_SHOVEL", "Железная лопата",
                "NETHERITE_SWORD", "Незеритовый меч", "NETHERITE_PICKAXE", "Незеритовая кирка", "TRIDENT", "Трезубец", "MACE", "Булава"
        };
        for (int i = 0; i + 1 < pairs.length; i += 2) RU.put(pairs[i], pairs[i + 1]);
        // Полный список официальных русских названий Minecraft (names_ru.txt) — поверх ручного
        try (InputStream in = Names.class.getResourceAsStream("/names_ru.txt")) {
            if (in != null) {
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq > 0) RU.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        } catch (IOException ignored) {
            // нет файла — остаются ручные названия
        }
    }

    static String of(ItemStack it) {
        if (it == null) return "?";
        ItemMeta meta = it.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            return PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        }
        return of(it.getType());
    }

    static String of(Material m) {
        String ru = RU.get(m.name());
        if (ru != null) return ru;
        String s = m.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
