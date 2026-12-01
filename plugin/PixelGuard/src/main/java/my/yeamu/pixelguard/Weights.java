package my.yeamu.pixelguard;

import org.bukkit.Material;

import java.util.EnumSet;
import java.util.Set;

/**
 * «Насколько блок похож на стройку». По сумме весов в чанке решаем, база это или случайный блок.
 * 4 — то, что ставят только на базе (сундук, печь, кровать, дверь…),
 * 2 — строительные блоки (ступени, полублоки, доски, стекло, кирпич, заборы, лестницы…),
 * 1 — прочие твёрдые блоки, 0 — мусор (земля-песок-гравий, факелы, листва, цветы, строительные леса).
 */
final class Weights {

    private Weights() {}

    private static final Set<Material> ZERO = EnumSet.noneOf(Material.class);
    private static final Set<Material> BASE = EnumSet.noneOf(Material.class);

    static {
        for (String n : new String[]{"SAND", "RED_SAND", "GRAVEL", "SUSPICIOUS_SAND", "SUSPICIOUS_GRAVEL", "SCAFFOLDING",
                "TNT", "FIRE", "SOUL_FIRE", "SNOW", "SNOW_BLOCK", "POWDER_SNOW", "COBWEB", "NETHERRACK", "MAGMA_BLOCK",
                "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN", "DEAD_BUSH", "VINE", "LILY_PAD", "SEAGRASS", "KELP",
                "SUGAR_CANE", "BAMBOO", "CACTUS", "SWEET_BERRY_BUSH", "POINTED_DRIPSTONE", "SCULK_VEIN", "GLOW_LICHEN"}) {
            add(ZERO, n);
        }
        for (String n : new String[]{"CHEST", "TRAPPED_CHEST", "BARREL", "ENDER_CHEST", "FURNACE", "BLAST_FURNACE", "SMOKER",
                "CRAFTING_TABLE", "CRAFTER", "ANVIL", "CHIPPED_ANVIL", "DAMAGED_ANVIL", "ENCHANTING_TABLE", "BREWING_STAND",
                "LECTERN", "BOOKSHELF", "CHISELED_BOOKSHELF", "SMITHING_TABLE", "STONECUTTER", "LOOM", "CARTOGRAPHY_TABLE",
                "FLETCHING_TABLE", "GRINDSTONE", "COMPOSTER", "CAULDRON", "HOPPER", "DISPENSER", "DROPPER", "JUKEBOX",
                "NOTE_BLOCK", "BEACON", "RESPAWN_ANCHOR", "LODESTONE", "BELL", "CAMPFIRE", "SOUL_CAMPFIRE", "DECORATED_POT",
                "ARMOR_STAND", "BEEHIVE", "FLOWER_POT"}) {
            add(BASE, n);
        }
    }

    private static void add(Set<Material> set, String name) {
        Material m = Material.matchMaterial(name);
        if (m != null) set.add(m);
    }

    static int of(Material m) {
        if (m == null || !m.isBlock() || m.isAir()) return 0;
        if (ZERO.contains(m)) return 0;
        String n = m.name();
        if (n.endsWith("_SAPLING") || n.contains("TORCH") || n.endsWith("_LEAVES") || n.endsWith("_TULIP")
                || n.contains("FLOWER") || n.endsWith("_MUSHROOM") || n.endsWith("CORAL") || n.endsWith("_CORAL_FAN")
                || n.endsWith("CONCRETE_POWDER") || n.endsWith("_BUTTON") || n.endsWith("_PRESSURE_PLATE")) {
            return 0;
        }
        if (BASE.contains(m) || n.endsWith("_BED") || n.endsWith("_DOOR") || n.endsWith("SHULKER_BOX")
                || n.endsWith("_BANNER") || n.endsWith("COPPER_CHEST")) {
            return 4;
        }
        if (n.endsWith("_STAIRS") || n.endsWith("_SLAB") || n.contains("GLASS") || n.endsWith("_PLANKS")
                || n.contains("BRICK") || n.endsWith("_CONCRETE") || n.contains("TERRACOTTA") || n.endsWith("_WOOL")
                || n.endsWith("_FENCE") || n.endsWith("_FENCE_GATE") || n.endsWith("_WALL") || n.endsWith("_TRAPDOOR")
                || n.equals("LADDER") || n.contains("LANTERN") || n.startsWith("POLISHED_") || n.contains("TILES")
                || n.contains("QUARTZ") || n.startsWith("STRIPPED_") || n.endsWith("_SIGN") || n.contains("COPPER")
                || n.startsWith("SMOOTH_") || n.startsWith("CUT_") || n.startsWith("CHISELED_") || n.endsWith("_CARPET")
                || n.endsWith("RAIL") || n.equals("DIRT_PATH") || n.equals("IRON_BARS") || n.equals("CHAIN")
                || n.contains("PRISMARINE") || n.endsWith("_LOG") || n.endsWith("_WOOD") || n.equals("GLOWSTONE")
                || n.equals("SEA_LANTERN") || n.equals("FARMLAND") || n.endsWith("_BLOCK") && !n.equals("GRASS_BLOCK")) {
            return 2;
        }
        if (m.isSolid() || n.equals("WHEAT") || n.equals("CARROTS") || n.equals("POTATOES") || n.equals("BEETROOTS")) {
            return 1;
        }
        return 0;
    }

    private static int[] scanTable;

    /**
     * Вес блока для поиска уже готовой постройки (построенной до плагина). Природа (камень, земля, брёвна,
     * листва, руда) — 0, иначе любая гора набрала бы очки. 4 — «блоки базы» (сундук, печь, кровать, дверь…),
     * 2 — явно скрафченное (доски, ступени, полублоки, стекло, кирпич, шерсть, бетон, заборы, люки…),
     * 2 — ещё факелы и фонари (в природе их почти нет), 1 — мелочи (булыжник, цепи, стены).
     * Тропинки и рельсы считаются отдельно — {@link #road}, грядки и посевы — {@link #farm}.
     */
    static int scan(Material m) {
        int[] t = scanTable;
        if (t == null) {
            Material[] all = Material.values();
            t = new int[all.length];
            for (Material x : all) t[x.ordinal()] = computeScan(x);
            scanTable = t;
        }
        return m == null ? 0 : t[m.ordinal()];
    }

    private static int computeScan(Material m) {
        if (m.isLegacy() || !m.isBlock() || m.isAir()) return 0;
        String n = m.name();
        if (BASE.contains(m) && !n.equals("BOOKSHELF")) return 4;
        if (n.endsWith("_BED") || n.endsWith("_DOOR") || n.endsWith("SHULKER_BOX") || n.endsWith("_BANNER")
                || n.endsWith("COPPER_CHEST")) return 4;
        if (n.endsWith("_ORE") || n.contains("_LOG") || n.endsWith("_WOOD") || n.endsWith("_LEAVES") || n.endsWith("_STEM")
                || n.endsWith("_HYPHAE") || n.equals("MOSS_BLOCK") || n.equals("SNOW_BLOCK") || n.equals("MAGMA_BLOCK")
                || n.equals("BONE_BLOCK") || n.equals("DRIPSTONE_BLOCK") || n.equals("AMETHYST_BLOCK")
                || n.equals("BUDDING_AMETHYST") || n.contains("TERRACOTTA") && !n.contains("GLAZED")
                || n.contains("PRISMARINE") || n.equals("SEA_LANTERN") || n.equals("GLOWSTONE")
                || n.contains("SCULK") || n.contains("CORAL") || n.equals("MUD") || n.equals("PACKED_MUD")) return 0;
        if (n.endsWith("_PLANKS") || n.endsWith("_STAIRS") || n.endsWith("_SLAB") || n.contains("GLASS")
                || n.endsWith("_WOOL") || n.endsWith("_CARPET") || n.endsWith("_CONCRETE") || n.contains("GLAZED")
                || n.endsWith("_FENCE") || n.endsWith("_FENCE_GATE") || n.endsWith("_TRAPDOOR") || n.equals("LADDER")
                || n.endsWith("_SIGN") || n.equals("IRON_BARS") || n.contains("BRICK") || n.startsWith("STRIPPED_")
                || n.startsWith("POLISHED_") || n.startsWith("SMOOTH_STONE") || n.equals("BOOKSHELF")
                || n.endsWith("_BUTTON") || n.endsWith("_PRESSURE_PLATE") || n.equals("ITEM_FRAME") || n.equals("PAINTING")
                || n.equals("HAY_BLOCK") || n.startsWith("POTTED_") || n.equals("SCAFFOLDING")
                || n.contains("TORCH") || n.contains("LANTERN")
                || n.equals("IRON_BLOCK") || n.equals("GOLD_BLOCK") || n.equals("DIAMOND_BLOCK") || n.equals("EMERALD_BLOCK")
                || n.equals("NETHERITE_BLOCK") || n.equals("REDSTONE_LAMP") || n.endsWith("_CANDLE") || n.equals("CANDLE")) return 2;
        if (n.equals("COBBLESTONE") || n.equals("MOSSY_COBBLESTONE") || n.equals("CHAIN")
                || n.endsWith("_WALL") || n.equals("REDSTONE_WIRE") || n.equals("REPEATER") || n.equals("COMPARATOR")) return 1;
        return 0;
    }

    /** Вес «дороги»: тропинки лопатой и рельсы. */
    static int road(Material m) {
        if (m == Material.DIRT_PATH) return 3;
        String n = m.name();
        return n.equals("RAIL") || n.endsWith("_RAIL") ? 2 : 0;
    }

    /**
     * Вес «мощёной» дороги: верхний блок под открытым небом, по которому ходят. Булыжник, каменный кирпич,
     * доски, полублоки, бетон, гладкий камень, гравий — 1 за блок (гравий в гравийных биомах и на берегах — 0).
     * Порог «дороги» в чанке — detect.edge-score, т.е. несколько блоков подряд, а не одна плитка.
     */
    static int paving(Material m, boolean gravelBiome) {
        if (m == null) return 0;
        String n = m.name();
        if (n.equals("GRAVEL")) return gravelBiome ? 0 : 1;
        if (n.equals("COBBLESTONE") || n.equals("MOSSY_COBBLESTONE") || n.equals("COBBLED_DEEPSLATE")
                || n.endsWith("_PLANKS") || n.endsWith("_SLAB") || n.endsWith("_STAIRS") || n.contains("BRICK")
                || n.startsWith("POLISHED_") || n.equals("SMOOTH_STONE") || n.endsWith("_CONCRETE")
                || n.contains("TILES") || n.equals("PACKED_MUD") || n.startsWith("CHISELED_STONE")) return 1;
        return 0;
    }

    /** Вес «огорода»: вспаханная земля и посевы. */
    static int farm(Material m) {
        if (m == Material.FARMLAND) return 2;
        String n = m.name();
        if (n.equals("WHEAT") || n.equals("CARROTS") || n.equals("POTATOES") || n.equals("BEETROOTS")
                || n.equals("TORCHFLOWER_CROP") || n.equals("PITCHER_CROP") || n.equals("MELON_STEM")
                || n.equals("PUMPKIN_STEM") || n.startsWith("ATTACHED_") || n.endsWith("_SAPLING")) return 1;
        return 0;
    }
}
