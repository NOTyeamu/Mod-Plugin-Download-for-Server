package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelIcon;
import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelPrompt;
import my.yeamu.pixelui.paper.api.PixelTheme;
import org.bukkit.Bukkit;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.BlockData;
import org.bukkit.Material;
import org.bukkit.Axis;
import org.bukkit.ChunkSnapshot;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import com.destroystokyo.paper.event.player.PlayerSetSpawnEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Находит постройки, которые стояли ещё до плагина (за них никто не набрал «очки стройки»).
 * Чанки вокруг игрока сканируются в фоне (снимки чанков). По каждому чанку отдельно считается:
 * <ul>
 *   <li>стройка — доски, стекло, кирпич, двери, кровати, сундуки, факелы, брёвна сверх поваленных деревьев…;</li>
 *   <li>дорога — тропинки (DIRT_PATH) и рельсы;</li>
 *   <li>огород — грядки и посевы;</li>
 *   <li>расчищенная поляна — пни и лесной биом, в котором вырублены деревья.</li>
 * </ul>
 * «Ядро» — чанк с явной стройкой. От ядер (и от уже своих приватов игрока) территория растёт на соседние
 * чанки, где есть хоть какие-то следы игрока, вдоль дорог — дальше. Дыры внутри заполняются.
 * Когда спрашиваем: игрок поставил там точку возрождения (кровать/якорь), пробыл рядом detect.stay-minutes,
 * регулярно, пока он в своём привате (вдруг рядом осталось незанятое), или сам нажал «Найти постройку».
 */
final class BuildDetector implements Listener {

    private static final int BUILD = 0, ROAD = 1, FARM = 2, CLEAR = 3;

    private final PixelGuardPlugin plugin;
    /** игрок → (чанк → сколько секунд рядом) */
    private final Map<UUID, Map<String, Integer>> stay = new HashMap<>();
    /** игрок → сколько секунд подряд в своём привате */
    private final Map<UUID, Integer> ownStay = new HashMap<>();
    /** игрок → когда снова можно спрашивать про этот чанк (после «Нет» или вопроса) */
    private final Map<UUID, Map<String, Long>> quiet = new HashMap<>();
    private final Set<UUID> scanning = new HashSet<>();

    BuildDetector(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 200L, 200L);
    }

    private boolean enabled() {
        return plugin.getConfig().getBoolean("detect.enabled", true);
    }

    // ------------------------------------------------------------------ поводы спросить

    private void tick() {
        if (!enabled()) return;
        int need = plugin.getConfig().getInt("detect.stay-minutes", 5) * 60;
        int ownNeed = plugin.getConfig().getInt("detect.own-every-minutes", 10) * 60;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!eligible(p)) continue;
            String k = Claims.key(p.getLocation());
            UUID owner = plugin.claims().ownerOf(k);
            if (owner != null) {
                // В своём привате время от времени ищем, не осталось ли рядом незанятой части базы
                if (!owner.equals(p.getUniqueId()) || ownNeed <= 0) continue;
                int sec = ownStay.merge(p.getUniqueId(), 10, Integer::sum);
                if (sec >= ownNeed) {
                    ownStay.remove(p.getUniqueId());
                    scan(p, p.getLocation(), false);
                }
                continue;
            }
            if (need <= 0) continue;
            Map<String, Integer> m = stay.computeIfAbsent(p.getUniqueId(), x -> new HashMap<>());
            int sec = m.merge(k, 10, Integer::sum);
            if (m.size() > 64) m.keySet().removeIf(x -> !x.equals(k));
            if (sec >= need) {
                m.remove(k);
                scan(p, p.getLocation(), false);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(PlayerSetSpawnEvent e) {
        if (!enabled() || !plugin.getConfig().getBoolean("detect.on-bed", true)) return;
        Location l = e.getLocation();
        Player p = e.getPlayer();
        if (l == null || l.getWorld() == null || !eligible(p)) return;
        UUID o = plugin.claims().ownerAt(l);
        if (o != null && !o.equals(p.getUniqueId())) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) scan(p, l, false); }, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stay.remove(e.getPlayer().getUniqueId());
        ownStay.remove(e.getPlayer().getUniqueId());
        scanning.remove(e.getPlayer().getUniqueId());
    }

    private boolean eligible(Player p) {
        return p.getGameMode() != GameMode.SPECTATOR && p.hasPermission("pixelguard.use") && AuthHook.authed(p)
                && plugin.enabledWorld(p.getWorld()) && !plugin.selection().active(p);
    }

    // ------------------------------------------------------------------ сканирование

    /** Кнопка «Найти постройку» в меню: сканируем вокруг и сразу отвечаем, даже если ничего нет. */
    void scanNow(Player p) {
        if (!plugin.enabledWorld(p.getWorld())) {
            plugin.send(p, "&cВ этом мире приват выключен.");
            return;
        }
        quiet.remove(p.getUniqueId());
        plugin.send(p, "&7Ищу постройки, дороги и поляны вокруг вас…");
        scan(p, p.getLocation(), true);
    }

    private void scan(Player p, Location at, boolean manual) {
        if (!scanning.add(p.getUniqueId())) return;
        World w = at.getWorld();
        int radius = Math.max(1, Math.min(6, plugin.getConfig().getInt("detect.radius", 5)));
        int pcx = at.getBlockX() >> 4, pcz = at.getBlockZ() >> 4;
        UUID id = p.getUniqueId();
        Map<String, ChunkSnapshot> snaps = new HashMap<>();
        Set<String> own = new HashSet<>();
        Set<String> foreign = new HashSet<>();
        for (int dx = -radius; dx <= radius; dx++)
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = pcx + dx, cz = pcz + dz;
                UUID o = plugin.claims().ownerOf(Claims.key(w, cx, cz));
                if (o != null) {
                    (o.equals(id) ? own : foreign).add(cx + ":" + cz);
                    continue;
                }
                if (!w.isChunkLoaded(cx, cz)) continue;
                snaps.put(cx + ":" + cz, w.getChunkAt(cx, cz).getChunkSnapshot(true, true, false));
            }
        int minY = w.getMinHeight();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Map<String, int[]> score = new HashMap<>();
            try {
                for (var e : snaps.entrySet()) score.put(e.getKey(), score(e.getValue(), minY));
            } catch (Throwable t) {
                plugin.getLogger().warning("Ошибка поиска построек: " + t);
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                scanning.remove(id);
                Player pl = Bukkit.getPlayer(id);
                if (pl != null) found(pl, w, pcx, pcz, score, own, foreign, manual);
            });
        });
    }

    /** Блоки, на которых растут деревья (для пней). */
    private static boolean ground(Material m) {
        return m == Material.GRASS_BLOCK || m == Material.DIRT || m == Material.PODZOL || m == Material.COARSE_DIRT
                || m == Material.ROOTED_DIRT || m == Material.MYCELIUM || m == Material.MUD || m == Material.MOSS_BLOCK;
    }

    private static boolean emptyAbove(Material m) {
        return m.isAir() || m == Material.SNOW || m == Material.SHORT_GRASS || m == Material.TALL_GRASS
                || m == Material.FERN || m.name().endsWith("_CARPET") || m.name().contains("TORCH");
    }

    private static boolean tree(Material m) {
        String n = m.name();
        return n.endsWith("_LEAVES") || n.endsWith("_LOG") && !n.startsWith("STRIPPED_") || n.endsWith("_STEM")
                && !n.contains("MELON") && !n.contains("PUMPKIN") || n.equals("MANGROVE_ROOTS");
    }

    @SuppressWarnings("deprecation")
    private static boolean forest(ChunkSnapshot s, int y) {
        try {
            String b = s.getBiome(8, y, 8).getKey().getKey();
            if (b.contains("sparse")) return false;
            return b.contains("forest") || b.contains("taiga") || b.contains("jungle") || b.equals("cherry_grove")
                    || b.equals("pale_garden") || b.equals("mangrove_swamp");
        } catch (Throwable t) {
            return false;
        }
    }

    /** Биом, где гравий лежит сам по себе (не считать его дорогой). */
    @SuppressWarnings("deprecation")
    private static boolean gravelBiome(ChunkSnapshot s, int y) {
        try {
            String b = s.getBiome(8, y, 8).getKey().getKey();
            return b.contains("gravel") || b.contains("shore") || b.contains("beach") || b.contains("river")
                    || b.contains("ocean") || b.contains("windswept") || b.contains("peaks") || b.contains("slopes");
        } catch (Throwable t) {
            return true;
        }
    }

    /** Вертикальное бревно (ствол дерева или столб сруба). */
    private static boolean upLog(ChunkSnapshot s, Material m, int x, int y, int z) {
        String n = m.name();
        if (!(n.endsWith("_LOG") || n.endsWith("_WOOD")) || n.startsWith("STRIPPED_")) return false;
        BlockData d = s.getBlockData(x, y, z);
        return !(d instanceof Orientable o) || o.getAxis() == Axis.Y;
    }

    /** Очки чанка: [стройка, дорога, огород, поляна]. */
    private static int[] score(ChunkSnapshot s, int minY) {
        int build = 0, road = 0, farm = 0, stumps = 0, flatLogs = 0, treeTop = 0, waterTop = 0, sumTop = 0;
        boolean gravelOk = gravelBiome(s, s.getHighestBlockYAt(8, 8));
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++) {
                int top = s.getHighestBlockYAt(x, z);
                sumTop += top;
                Material t0 = s.getBlockType(x, top, z);
                if (tree(t0) || top > minY && tree(s.getBlockType(x, top - 1, z))) treeTop++;
                if (t0 == Material.WATER || t0 == Material.ICE) waterTop++;
                // Мощёная дорога: «пол» под открытым небом (под травой/снегом/факелом), не под водой
                int fy = top;
                while (fy > minY && !s.getBlockType(x, fy, z).isSolid() && s.getBlockType(x, fy, z) != Material.WATER) fy--;
                Material floor = s.getBlockType(x, fy, z);
                if (floor.isSolid()) road += Weights.paving(floor, gravelOk);
                Material below = Material.AIR;
                // Столбы сруба: вертикальные брёвна, на которых стоит крыша/пол или которые стоят на фундаменте.
                // У дерева сверху листва, снизу земля — оно не в счёт.
                int logRun = 0, logRunY = 0;
                Material logBase = Material.AIR;
                for (int y = minY; y <= top + 1; y++) {
                    Material m = y <= top ? s.getBlockType(x, y, z) : Material.AIR;
                    if (upLog(s, m, x, y, z) && y <= top) {
                        if (logRun == 0) { logBase = below; logRunY = y; }
                        logRun++;
                    } else if (logRun > 0) {
                        boolean roofed = Weights.scan(m) >= 2 && !m.name().contains("TORCH");
                        boolean founded = Weights.scan(logBase) >= 1 || logBase.name().endsWith("_PLANKS");
                        if ((roofed || founded) && logRunY >= top - 16) build += logRun * 2;
                        logRun = 0;
                    }
                    if (y > top) break;
                    if (!m.isAir()) {
                        int v = Weights.scan(m);
                        // Глубоко под землёй (шахты, данжи, крепости) — только явные «блоки базы»
                        build += y >= top - 16 || v >= 4 ? v : 0;
                        if (y >= top - 4) {
                            road += Weights.road(m);
                            farm += Weights.farm(m);
                        }
                        String n = m.name();
                        if (n.endsWith("_LOG") && !n.startsWith("STRIPPED_")) {
                            BlockData d = s.getBlockData(x, y, z);
                            if (d instanceof Orientable o && o.getAxis() != Axis.Y) {
                                flatLogs++;
                            } else if (ground(below) && emptyAbove(s.getBlockType(x, y + 1, z))) {
                                stumps++;
                            }
                        }
                    }
                    below = m;
                }
            }
        // Поваленные деревья (с 1.21.5) — 4–6 лежачих брёвен и один пень на дерево: это природа
        if (flatLogs > 6) build += flatLogs - 6;
        int clear = stumps >= 3 ? stumps * 2 : 0;
        // Лесной биом, а деревьев почти нет — лес вырублен
        if (treeTop < 256 * 8 / 100 && waterTop < 256 * 30 / 100 && forest(s, sumTop / 256)) clear += 8;
        return new int[]{build, road, farm, clear};
    }

    // ------------------------------------------------------------------ сборка территории

    private void found(Player p, World w, int pcx, int pcz, Map<String, int[]> score,
                       Set<String> own, Set<String> foreign, boolean manual) {
        int chunkScore = Math.max(1, plugin.getConfig().getInt("detect.chunk-score", 16));
        int minScore = Math.max(1, plugin.getConfig().getInt("detect.min-score", 60));
        int edgeScore = Math.max(1, plugin.getConfig().getInt("detect.edge-score", 4));
        int expand = Math.max(0, plugin.getConfig().getInt("detect.expand-chunks", 3));
        int roadMax = Math.max(expand, plugin.getConfig().getInt("detect.road-chunks", 10));

        // С чего начинаем: явная стройка рядом с игроком и все свои приваты в округе
        Map<String, Integer> depth = new HashMap<>();
        Deque<String> q = new ArrayDeque<>();
        for (int dx = -2; dx <= 2; dx++)
            for (int dz = -2; dz <= 2; dz++) {
                String k = (pcx + dx) + ":" + (pcz + dz);
                int[] sc = score.get(k);
                if (sc != null && core(sc, chunkScore) && depth.putIfAbsent(k, 0) == null) q.add(k);
            }
        boolean nearOwn = false;
        for (String k : own) {
            depth.put(k, 0);
            q.add(k);
            nearOwn = true;
        }
        if (q.isEmpty()) {
            if (manual) plugin.send(p, "&7Рядом не нашлось постройки. Можно выделить территорию вручную: &f/guard select");
            return;
        }
        // Растём по соседям: стройка — всегда, следы игрока — на expand чанков, дорога — на roadMax
        while (!q.isEmpty()) {
            String k = q.poll();
            int d = depth.get(k);
            int[] c = parse(k);
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    String n = (c[0] + dx) + ":" + (c[1] + dz);
                    if (depth.containsKey(n) || foreign.contains(n)) continue;
                    int[] sc = score.get(n);
                    if (sc == null) continue;
                    int nd;
                    if (core(sc, chunkScore)) nd = 0;
                    else if (sc[ROAD] >= edgeScore && dx * dz == 0 && d + 1 <= roadMax) nd = d + 1;
                    else if (edge(sc, edgeScore) && d + 1 <= expand) nd = d + 1;
                    else continue;
                    depth.put(n, nd);
                    q.add(n);
                }
        }
        // Заполняем дыры: пустой чанк, окружённый территорией (≥5 из 8 соседей)
        Set<String> area = new HashSet<>(depth.keySet());
        for (String k : score.keySet()) {
            if (area.contains(k)) continue;
            int[] c = parse(k);
            int around = 0;
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++)
                    if ((dx != 0 || dz != 0) && area.contains((c[0] + dx) + ":" + (c[1] + dz))) around++;
            if (around >= 5) depth.put(k, 99);
        }

        List<int[]> cluster = new ArrayList<>();
        int total = 0;
        int[] kinds = new int[4];
        boolean touchesOwn = false;
        for (String k : depth.keySet()) {
            if (own.contains(k)) continue;
            int[] sc = score.get(k);
            if (sc == null) continue;
            int[] c = parse(k);
            cluster.add(c);
            total += sc[BUILD] + sc[ROAD] + sc[FARM] + sc[CLEAR];
            if (sc[BUILD] >= edgeScore) kinds[BUILD]++;
            if (sc[ROAD] >= edgeScore) kinds[ROAD]++;
            if (sc[FARM] >= edgeScore) kinds[FARM]++;
            if (sc[CLEAR] >= edgeScore) kinds[CLEAR]++;
            if (!touchesOwn) {
                for (int dx = -1; dx <= 1 && !touchesOwn; dx++)
                    for (int dz = -1; dz <= 1; dz++)
                        if (own.contains((c[0] + dx) + ":" + (c[1] + dz))) { touchesOwn = true; break; }
            }
        }
        if (cluster.isEmpty()) {
            if (manual) plugin.send(p, nearOwn
                    ? "&7Вокруг вашей территории больше нет незанятых построек, дорог или полян."
                    : "&7Рядом не нашлось постройки. Можно выделить территорию вручную: &f/guard select");
            return;
        }
        boolean extend = touchesOwn;
        if (total < (extend ? edgeScore : minScore)) {
            if (manual) plugin.send(p, "&7Постройка рядом слишком маленькая. Можно выделить вручную: &f/guard select");
            return;
        }
        long now = System.currentTimeMillis();
        Map<String, Long> q2 = quiet.computeIfAbsent(p.getUniqueId(), x -> new HashMap<>());
        if (!manual) {
            // Отказался от части — эти чанки не предлагаем, остальное можно
            cluster.removeIf(c -> {
                Long until = q2.get(Claims.key(w, c[0], c[1]));
                return until != null && until > now;
            });
            if (cluster.isEmpty()) return;
        }
        String err = plugin.claims().checkManual(p.getUniqueId(), w, cluster);
        if (err != null) {
            if (manual) plugin.send(p, err);
            return;
        }
        long quietMs = Math.max(1, plugin.getConfig().getInt("detect.ask-again-hours", 24)) * 3600_000L;
        for (int[] c : cluster) q2.put(Claims.key(w, c[0], c[1]), now + quietMs);

        List<String> what = new ArrayList<>();
        if (kinds[BUILD] > 0) what.add("постройки");
        if (kinds[ROAD] > 0) what.add("дороги");
        if (kinds[FARM] > 0) what.add("огород");
        if (kinds[CLEAR] > 0) what.add("расчищенные поляны");
        if (what.isEmpty()) what.add("следы стройки");
        int n = cluster.size();
        String chunks = n + " &7чанк" + plural(n);
        PixelPrompt.builder("pg-detect")
                .question(extend ? "&aДобавить к вашей территории?" : "&aЭто ваша постройка?")
                .text(extend
                        ? "&7Рядом с вашим приватом без защиты:\n&f" + String.join(", ", what) + " &7(&f" + chunks + "&7)."
                        : "&7Рядом без привата найдены:\n&f" + String.join(", ", what) + " &7(&f" + chunks + "&7). Занять?")
                .icon(extend ? PixelIcon.SHIELD : PixelIcon.HOME)
                .theme(plugin.theme())
                .position(PixelPosition.TOP_CENTER)
                .yesLabel(extend ? "Добавить" : "Занять")
                .noLabel("Не моё")
                .timerBar(true)
                .timeout(40_000)
                .onYes(pl -> {
                    String e2 = plugin.claims().checkManual(pl.getUniqueId(), w, cluster);
                    if (e2 != null) { plugin.send(pl, e2); return; }
                    int added = plugin.claims().claimManual(pl.getUniqueId(), w, cluster);
                    plugin.claims().save();
                    plugin.border().onClaimed(pl, true, added, plugin.claims().chunksOf(pl.getUniqueId()).size());
                })
                .onNo(pl -> plugin.send(pl, "&7Хорошо, больше не спрошу. Своё всегда можно выделить: &f/guard select"))
                .send(p);
        plugin.border().show(p, 6);
        plugin.getLogger().fine("Найдено для " + p.getName() + ": " + n + " чанков, " + total + " очков, " + what);
    }

    /** Явная стройка в чанке. */
    private static boolean core(int[] sc, int chunkScore) {
        return sc[BUILD] >= chunkScore || sc[BUILD] * 2 >= chunkScore && sc[BUILD] + sc[ROAD] + sc[FARM] >= chunkScore;
    }

    /** Следы игрока: немного стройки, огород или вырубка. */
    private static boolean edge(int[] sc, int edgeScore) {
        return sc[BUILD] >= edgeScore || sc[FARM] >= edgeScore || sc[CLEAR] >= edgeScore;
    }

    private static int[] parse(String k) {
        int i = k.indexOf(':');
        return new int[]{Integer.parseInt(k.substring(0, i)), Integer.parseInt(k.substring(i + 1))};
    }

    private static String plural(int n) {
        int a = n % 100, b = n % 10;
        if (a >= 11 && a <= 14) return "ов";
        return b == 1 ? "" : b >= 2 && b <= 4 ? "а" : "ов";
    }
}
