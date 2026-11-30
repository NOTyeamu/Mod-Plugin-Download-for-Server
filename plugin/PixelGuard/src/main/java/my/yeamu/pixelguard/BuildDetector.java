package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelIcon;
import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelPrompt;
import my.yeamu.pixelui.paper.api.PixelTheme;
import org.bukkit.Bukkit;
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
 * Чанки вокруг игрока сканируются в фоне (снимки чанков), считаются только явно построенные блоки
 * (доски, стекло, кирпич, двери, кровати, сундуки…), природа не в счёт. Если рядом есть такая постройка
 * и она ничья, игроку приходит вопрос «Это ваша постройка? Занять?».
 * Когда спрашиваем: игрок поставил там точку возрождения (кровать/якорь), пробыл рядом detect.stay-minutes
 * или сам нажал «Найти постройку» в /guard.
 */
final class BuildDetector implements Listener {

    private final PixelGuardPlugin plugin;
    /** игрок → (чанк → сколько секунд рядом) */
    private final Map<UUID, Map<String, Integer>> stay = new HashMap<>();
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
        if (need <= 0) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!eligible(p)) continue;
            String k = Claims.key(p.getLocation());
            if (plugin.claims().ownerOf(k) != null) continue;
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
        if (plugin.claims().ownerAt(l) != null) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) scan(p, l, false); }, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stay.remove(e.getPlayer().getUniqueId());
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
        plugin.send(p, "&7Ищу постройку вокруг вас…");
        scan(p, p.getLocation(), true);
    }

    private void scan(Player p, Location at, boolean manual) {
        if (!scanning.add(p.getUniqueId())) return;
        World w = at.getWorld();
        int radius = Math.max(1, Math.min(6, plugin.getConfig().getInt("detect.radius", 3)));
        int pcx = at.getBlockX() >> 4, pcz = at.getBlockZ() >> 4;
        Map<String, ChunkSnapshot> snaps = new HashMap<>();
        for (int dx = -radius; dx <= radius; dx++)
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = pcx + dx, cz = pcz + dz;
                if (!w.isChunkLoaded(cx, cz)) continue;
                if (plugin.claims().ownerOf(Claims.key(w, cx, cz)) != null) continue;
                snaps.put(cx + ":" + cz, w.getChunkAt(cx, cz).getChunkSnapshot(true, false, false));
            }
        int minY = w.getMinHeight();
        UUID id = p.getUniqueId();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Map<String, Integer> score = new HashMap<>();
            for (var e : snaps.entrySet()) score.put(e.getKey(), score(e.getValue(), minY));
            Bukkit.getScheduler().runTask(plugin, () -> {
                scanning.remove(id);
                Player pl = Bukkit.getPlayer(id);
                if (pl != null) found(pl, w, pcx, pcz, score, manual);
            });
        });
    }

    private static int score(ChunkSnapshot s, int minY) {
        int sum = 0;
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++) {
                int top = s.getHighestBlockYAt(x, z);
                for (int y = minY; y <= top; y++) {
                    int v = Weights.scan(s.getBlockType(x, y, z));
                    if (v > 0) sum += v;
                }
            }
        return sum;
    }

    private void found(Player p, World w, int pcx, int pcz, Map<String, Integer> score, boolean manual) {
        int chunkScore = Math.max(1, plugin.getConfig().getInt("detect.chunk-score", 16));
        int minScore = Math.max(1, plugin.getConfig().getInt("detect.min-score", 60));
        // Откуда начинаем: чанк игрока или самый «построенный» сосед
        String start = null;
        int best = -1;
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                String k = (pcx + dx) + ":" + (pcz + dz);
                int v = score.getOrDefault(k, 0);
                if (v >= chunkScore && (dx == 0 && dz == 0 ? v + 1000000 : v) > best) {
                    best = dx == 0 && dz == 0 ? v + 1000000 : v;
                    start = k;
                }
            }
        if (start == null) {
            if (manual) plugin.send(p, "&7Рядом не нашлось постройки. Можно выделить территорию вручную: &f/guard select");
            return;
        }
        // Связная постройка: соседние чанки, где тоже есть стройка
        List<int[]> cluster = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Deque<String> q = new ArrayDeque<>();
        q.add(start);
        seen.add(start);
        int total = 0;
        while (!q.isEmpty()) {
            String k = q.poll();
            String[] a = k.split(":");
            int cx = Integer.parseInt(a[0]), cz = Integer.parseInt(a[1]);
            cluster.add(new int[]{cx, cz});
            total += score.getOrDefault(k, 0);
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    String n = (cx + dx) + ":" + (cz + dz);
                    if (seen.contains(n) || score.getOrDefault(n, 0) < chunkScore) continue;
                    seen.add(n);
                    q.add(n);
                }
        }
        if (total < minScore) {
            if (manual) plugin.send(p, "&7Постройка рядом слишком маленькая. Можно выделить вручную: &f/guard select");
            return;
        }
        String key = Claims.key(w, cluster.get(0)[0], cluster.get(0)[1]);
        long now = System.currentTimeMillis();
        Map<String, Long> q2 = quiet.computeIfAbsent(p.getUniqueId(), x -> new HashMap<>());
        for (int[] c : cluster) {
            Long until = q2.get(Claims.key(w, c[0], c[1]));
            if (!manual && until != null && until > now) return;
        }
        String err = plugin.claims().checkManual(p.getUniqueId(), w, cluster);
        if (err != null) {
            if (manual) plugin.send(p, err);
            return;
        }
        long quietMs = Math.max(1, plugin.getConfig().getInt("detect.ask-again-hours", 24)) * 3600_000L;
        for (int[] c : cluster) q2.put(Claims.key(w, c[0], c[1]), now + quietMs);
        int n = cluster.size();
        PixelPrompt.builder("pg-detect")
                .question("&aЭто ваша постройка?")
                .text("&7Рядом найдена постройка без привата\n&7(&f" + n + " &7чанк" + (n == 1 ? "" : n < 5 ? "а" : "ов") + "). Занять её?")
                .icon(PixelIcon.HOME)
                .theme(plugin.theme())
                .position(PixelPosition.TOP_CENTER)
                .yesLabel("Занять")
                .noLabel("Не моя")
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
        plugin.getLogger().fine("Найдена постройка " + key + " для " + p.getName() + ": " + n + " чанков, " + total + " очков");
    }
}
