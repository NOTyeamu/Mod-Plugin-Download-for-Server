package my.yeamu.pixelmap;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Тайлы карты для мест, где игрок ещё не был: верхний блок, высота и глубина воды каждого столбца чанка.
 * Только уже сгенерированные чанки: незагруженные читаются с диска асинхронно (getChunkAtAsync без генерации).
 * Цвет считает мод по id блока (те же цвета, что у ванильной карты).
 */
final class Tiles {
    private static final int BATCH = 16;

    private final PixelMapPlugin plugin;
    private final Map<UUID, Job> jobs = new HashMap<>();
    private final Map<String, Cached> cache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> e) {
            return size() > 6000;
        }
    };
    private int loading;

    private record Cached(JsonObject tile, long time) {}

    private static final class Job {
        String world;
        final ArrayDeque<long[]> queue = new ArrayDeque<>();
        final List<JsonObject> out = new ArrayList<>();
        final JsonArray none = new JsonArray();
        double budget;
    }

    Tiles(PixelMapPlugin plugin) {
        this.plugin = plugin;
    }

    /** Запрос добавляется в очередь игрока (мод шлёт новые чанки с экрана порциями, ближние — первыми). */
    void request(Player p, String world, JsonArray coords) {
        if (!plugin.getConfig().getBoolean("tiles.enabled", true)) return;
        World w = Bukkit.getWorld(world);
        if (w == null || !w.equals(p.getWorld())) return;
        Job j = jobs.computeIfAbsent(p.getUniqueId(), k -> new Job());
        if (!world.equals(j.world)) j.queue.clear();
        j.world = world;
        while (j.queue.size() > 1024) j.queue.poll();
        int n = 0;
        for (var e : coords) {
            if (++n > 256) break;
            try {
                JsonArray a = e.getAsJsonArray();
                j.queue.add(new long[]{a.get(0).getAsInt(), a.get(1).getAsInt()});
            } catch (Exception ignored) {
            }
        }
    }

    void cancel(UUID id) {
        jobs.remove(id);
    }

    /** Каждый тик: понемногу из очереди каждого игрока. */
    void tick() {
        if (jobs.isEmpty()) return;
        int perSecond = Math.max(10, plugin.getConfig().getInt("tiles.per-second", 120));
        int maxLoading = Math.max(1, plugin.getConfig().getInt("tiles.max-loading", 16));
        long now = System.currentTimeMillis();
        for (Iterator<Map.Entry<UUID, Job>> it = jobs.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Job> en = it.next();
            Player p = Bukkit.getPlayer(en.getKey());
            Job j = en.getValue();
            World w = j.world == null ? null : Bukkit.getWorld(j.world);
            if (p == null || w == null || !w.equals(p.getWorld())) {
                it.remove();
                continue;
            }
            j.budget = Math.min(j.budget + perSecond / 20.0, perSecond);
            while (j.budget >= 1 && !j.queue.isEmpty()) {
                long[] c = j.queue.peek();
                int cx = (int) c[0], cz = (int) c[1];
                String key = w.getName() + ":" + cx + ":" + cz;
                Cached hit = cache.get(key);
                if (hit != null && now - hit.time < 300_000) {
                    j.queue.poll();
                    j.budget -= 0.25;
                    j.out.add(hit.tile);
                    continue;
                }
                if (!w.getWorldBorder().isInside(new Location(w, cx * 16 + 8, 0, cz * 16 + 8))
                        || !w.isChunkGenerated(cx, cz)) {
                    j.queue.poll();
                    j.budget -= 0.25;
                    JsonArray a = new JsonArray();
                    a.add(cx);
                    a.add(cz);
                    j.none.add(a);
                    continue;
                }
                if (w.isChunkLoaded(cx, cz)) {
                    j.queue.poll();
                    j.budget -= 1;
                    JsonObject t = encode(w, w.getChunkAt(cx, cz).getChunkSnapshot(true, false, false));
                    cache.put(key, new Cached(t, now));
                    j.out.add(t);
                    continue;
                }
                if (loading >= maxLoading) break;
                j.queue.poll();
                j.budget -= 1;
                loading++;
                UUID pid = en.getKey();
                w.getChunkAtAsync(cx, cz, false).whenComplete((ch, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    loading = Math.max(0, loading - 1);
                    if (ch == null) return;
                    JsonObject t = encode(w, ch.getChunkSnapshot(true, false, false));
                    cache.put(key, new Cached(t, System.currentTimeMillis()));
                    Job jj = jobs.get(pid);
                    if (jj != null && w.getName().equals(jj.world)) jj.out.add(t);
                }));
            }
            if (j.out.size() >= BATCH || (!j.out.isEmpty() && j.queue.isEmpty()) || j.none.size() >= 64
                    || (!j.none.isEmpty() && j.queue.isEmpty())) flush(p, j);
        }
    }

    private void flush(Player p, Job j) {
        while (!j.out.isEmpty() || !j.none.isEmpty()) {
            JsonObject o = new JsonObject();
            o.addProperty("t", "tiles");
            o.addProperty("w", j.world);
            JsonArray arr = new JsonArray();
            int n = 0;
            while (!j.out.isEmpty() && n < BATCH) {
                arr.add(j.out.remove(0));
                n++;
            }
            o.add("c", arr);
            if (!j.none.isEmpty()) {
                JsonArray none = new JsonArray();
                none.addAll(j.none);
                o.add("none", none);
                while (!j.none.isEmpty()) j.none.remove(0);
            }
            plugin.link().send(p, o);
        }
    }

    // ------------------------------------------------------------------ кодирование чанка

    private static boolean clear(Material m) {
        if (m.isAir()) return true;
        String n = m.name();
        return n.endsWith("GLASS") || n.endsWith("GLASS_PANE") || m == Material.BARRIER || m == Material.LIGHT
                || m == Material.STRUCTURE_VOID || m == Material.TRIPWIRE;
    }

    private static boolean water(Material m) {
        return m == Material.WATER || m == Material.KELP || m == Material.KELP_PLANT || m == Material.SEAGRASS
                || m == Material.TALL_SEAGRASS || m == Material.BUBBLE_COLUMN;
    }

    /** Незер: под потолком — ищем первый воздух ниже 120, затем первый блок под ним. */
    private static int netherTop(ChunkSnapshot s, int x, int z, int minY) {
        int y = 120;
        while (y > minY && !s.getBlockType(x, y, z).isAir()) y--;
        while (y > minY && s.getBlockType(x, y, z).isAir()) y--;
        return y > minY ? y : 120; // сплошная порода без пустот — показываем её, а не бедрок
    }

    static JsonObject encode(World w, ChunkSnapshot s) {
        int minY = w.getMinHeight();
        boolean nether = w.getEnvironment() == World.Environment.NETHER;
        Map<Material, Integer> idx = new HashMap<>();
        JsonArray pal = new JsonArray();
        byte[] d = new byte[256 * 4];
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int y = nether ? netherTop(s, x, z, minY) : s.getHighestBlockYAt(x, z);
                Material m = s.getBlockType(x, y, z);
                // стекло, воздух, цветы и трава — смотрим сквозь них на землю
                while (y > minY && (clear(m) || (!m.isSolid() && !water(m) && m != Material.LAVA)))
                    m = s.getBlockType(x, --y, z);
                int depth = 0;
                if (water(m)) {
                    int yy = y;
                    while (yy > minY && water(s.getBlockType(x, yy, z)) && depth < 255) {
                        depth++;
                        yy--;
                    }
                    m = Material.WATER;
                }
                Integer i = idx.get(m);
                if (i == null) {
                    if (idx.size() >= 255) i = 0;
                    else {
                        i = idx.size();
                        idx.put(m, i);
                        pal.add(m.getKey().toString());
                    }
                }
                int o = (z * 16 + x) * 4;
                d[o] = (byte) (int) i;
                d[o + 1] = (byte) (y >> 8);
                d[o + 2] = (byte) y;
                d[o + 3] = (byte) depth;
            }
        JsonObject t = new JsonObject();
        t.addProperty("x", s.getX());
        t.addProperty("z", s.getZ());
        t.add("p", pal);
        t.addProperty("d", Base64.getEncoder().encodeToString(d));
        return t;
    }
}
