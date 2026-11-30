package my.yeamu.pixelguard;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Пиксельная граница: вместо частиц Minecraft по краю территории лежат тонкие «пиксельные» полоски
 * (BlockDisplay толщиной в 1–2 пикселя текстуры), два оттенка через блок — как пунктир в пиксель-арте.
 * Полоски видит только этот игрок (остальным они скрыты), в мир не сохраняются.
 */
final class PixelBorder {

    /** Кусок границы длиной в 1 блок. alongX — линия идёт вдоль X на границе z, иначе вдоль Z на границе x. */
    record Seg(int x, int y, int z, boolean alongX, BlockData data) {
        String key() {
            return x + "," + y + "," + z + "," + (alongX ? 'x' : 'z') + "," + data.getMaterial().ordinal();
        }
    }

    /** Пара оттенков для чередования. */
    record Palette(BlockData light, BlockData dark) {
        BlockData at(int bx, int bz) {
            return ((bx + bz) & 1) == 0 ? light : dark;
        }
    }

    private final PixelGuardPlugin plugin;
    private final Map<UUID, Map<String, BlockDisplay>> shown = new HashMap<>();
    private final Map<UUID, World> worldOf = new HashMap<>();

    PixelBorder(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    Palette palette(String key, Material light, Material dark) {
        List<String> l = plugin.getConfig().getStringList("border." + key);
        Material a = l.size() > 0 ? mat(l.get(0), light) : light;
        Material b = l.size() > 1 ? mat(l.get(1), dark) : a;
        return new Palette(a.createBlockData(), b.createBlockData());
    }

    private static Material mat(String name, Material def) {
        Material m = name == null ? null : Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
        return m != null && m.isBlock() ? m : def;
    }

    /** Показать игроку ровно эти куски: новые появляются, лишние убираются, совпадающие остаются (без мерцания). */
    void render(Player p, List<Seg> segs) {
        UUID id = p.getUniqueId();
        World w = p.getWorld();
        if (worldOf.get(id) != w) {
            clear(p);
            worldOf.put(id, w);
        }
        Map<String, BlockDisplay> cur = shown.computeIfAbsent(id, k -> new HashMap<>());
        if (segs.isEmpty() && cur.isEmpty()) return;
        int max = Math.max(50, plugin.getConfig().getInt("border.max-segments", 600));
        Set<String> want = new HashSet<>();
        List<Seg> toAdd = new ArrayList<>();
        for (Seg s : segs) {
            if (want.size() >= max) break;
            String k = s.key();
            if (!want.add(k)) continue;
            BlockDisplay d = cur.get(k);
            if (d == null || !d.isValid()) toAdd.add(s);
        }
        cur.entrySet().removeIf(e -> {
            if (want.contains(e.getKey()) && e.getValue().isValid()) return false;
            if (e.getValue().isValid()) e.getValue().remove();
            return true;
        });
        float t = Math.max(1, Math.min(8, plugin.getConfig().getInt("border.thickness-pixels", 2))) / 16f;
        float h = Math.max(1, Math.min(8, plugin.getConfig().getInt("border.height-pixels", 1))) / 16f;
        boolean glow = plugin.getConfig().getBoolean("border.glow", false);
        for (Seg s : toAdd) {
            Location loc = new Location(w, s.x(), s.y(), s.z());
            if (!w.isChunkLoaded(s.x() >> 4, s.z() >> 4)) continue;
            Vector3f tr = s.alongX() ? new Vector3f(0f, 0.01f, -t / 2f) : new Vector3f(-t / 2f, 0.01f, 0f);
            Vector3f sc = s.alongX() ? new Vector3f(1f, h, t) : new Vector3f(t, h, 1f);
            BlockDisplay d = w.spawn(loc, BlockDisplay.class, e -> {
                e.setPersistent(false);
                e.setVisibleByDefault(false);
                e.setBlock(s.data());
                e.setTransformation(new Transformation(tr, new AxisAngle4f(), sc, new AxisAngle4f()));
                e.setBrightness(new Display.Brightness(15, 15));
                e.setViewRange(0.75f);
                e.setShadowRadius(0f);
                e.setGlowing(glow);
            });
            p.showEntity(plugin, d);
            cur.put(s.key(), d);
        }
    }

    void clear(Player p) {
        Map<String, BlockDisplay> cur = shown.remove(p.getUniqueId());
        worldOf.remove(p.getUniqueId());
        if (cur == null) return;
        for (BlockDisplay d : cur.values()) if (d.isValid()) d.remove();
    }

    void clearAll() {
        for (Map<String, BlockDisplay> m : shown.values())
            for (BlockDisplay d : m.values()) if (d.isValid()) d.remove();
        shown.clear();
        worldOf.clear();
    }

    /** true, если эта сущность — наша полоска (чтобы её не трогали другие обработчики). */
    boolean isOurs(org.bukkit.entity.Entity e) {
        if (!(e instanceof BlockDisplay)) return false;
        for (Map<String, BlockDisplay> m : shown.values()) if (m.containsValue(e)) return true;
        return false;
    }
}
