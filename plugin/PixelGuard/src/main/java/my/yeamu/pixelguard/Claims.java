package my.yeamu.pixelguard;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Территории игроков. Единица привата — чанк (16×16, на всю высоту).
 * Ключ чанка — строка "мир:x:z". Здесь же «очки стройки», по которым приват ставится сам.
 */
public final class Claims {

    private final PixelGuardPlugin plugin;
    private final File file;
    private final File scoreFile;

    /** чанк → владелец */
    private final Map<String, UUID> owners = new HashMap<>();
    /** владелец → его чанки */
    private final Map<UUID, Set<String>> byOwner = new HashMap<>();
    /** владелец → доверенные игроки (им можно всё) */
    private final Map<UUID, Set<UUID>> trusted = new HashMap<>();
    /** владелец → «показывать границу всегда» */
    private final Set<UUID> alwaysBorder = new HashSet<>();
    /** очки стройки: чанк → игрок → (позиция блока → вес). Позиция нужна, чтобы «поставил-сломал» не накручивало очки. */
    private final Map<String, Map<UUID, Map<Integer, Integer>>> scores = new HashMap<>();

    Claims(PixelGuardPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "claims.yml");
        this.scoreFile = new File(plugin.getDataFolder(), "scores.yml");
    }

    // ------------------------------------------------------------------ ключи

    public static String key(World w, int cx, int cz) {
        return w.getName() + ":" + cx + ":" + cz;
    }

    public static String key(Location l) {
        return key(l.getWorld(), l.getBlockX() >> 4, l.getBlockZ() >> 4);
    }

    public static String key(Block b) {
        return key(b.getWorld(), b.getX() >> 4, b.getZ() >> 4);
    }

    public static String key(Chunk c) {
        return key(c.getWorld(), c.getX(), c.getZ());
    }

    /** Позиция блока внутри чанка, упакованная в int. */
    static int pos(Block b) {
        return ((b.getY() + 2048) << 8) | ((b.getX() & 15) << 4) | (b.getZ() & 15);
    }

    // ------------------------------------------------------------------ чтение

    public UUID ownerAt(Location l) {
        return l.getWorld() == null ? null : owners.get(key(l));
    }

    public UUID ownerAt(Block b) {
        return owners.get(key(b));
    }

    public UUID ownerOf(String chunkKey) {
        return owners.get(chunkKey);
    }

    public Set<String> chunksOf(UUID owner) {
        return byOwner.getOrDefault(owner, Set.of());
    }

    public int totalChunks() {
        return owners.size();
    }

    public Collection<UUID> ownersList() {
        return byOwner.keySet();
    }

    public boolean isTrusted(UUID owner, UUID who) {
        Set<UUID> s = trusted.get(owner);
        return s != null && s.contains(who);
    }

    public Set<UUID> trustedOf(UUID owner) {
        return trusted.getOrDefault(owner, Set.of());
    }

    public void trust(UUID owner, UUID who) {
        trusted.computeIfAbsent(owner, k -> new LinkedHashSet<>()).add(who);
    }

    public void untrust(UUID owner, UUID who) {
        Set<UUID> s = trusted.get(owner);
        if (s != null) s.remove(who);
    }

    public boolean alwaysBorder(UUID p) { return alwaysBorder.contains(p); }

    public void setAlwaysBorder(UUID p, boolean v) {
        if (v) alwaysBorder.add(p); else alwaysBorder.remove(p);
    }

    public static String name(UUID id) {
        if (id == null) return "?";
        Player p = Bukkit.getPlayer(id);
        if (p != null) return p.getName();
        OfflinePlayer op = Bukkit.getOfflinePlayer(id);
        return op.getName() == null ? id.toString().substring(0, 8) : op.getName();
    }

    /**
     * Может ли игрок строить/ломать/брать здесь.
     * Владелец, доверенные, обладатели временного доступа и админы с pixelguard.bypass — да.
     */
    public boolean canBuild(Player p, Location l) {
        UUID owner = ownerAt(l);
        return owner == null || hasAccess(p, owner);
    }

    public boolean hasAccess(Player p, UUID owner) {
        if (owner == null || owner.equals(p.getUniqueId())) return true;
        if (isTrusted(owner, p.getUniqueId())) return true;
        if (p.hasPermission("pixelguard.bypass")) return true;
        return plugin.requests().hasBuildPass(p.getUniqueId(), owner);
    }

    // ------------------------------------------------------------------ изменение

    public void claim(String chunkKey, UUID owner) {
        UUID old = owners.put(chunkKey, owner);
        if (old != null && !old.equals(owner)) {
            Set<String> s = byOwner.get(old);
            if (s != null) s.remove(chunkKey);
        }
        byOwner.computeIfAbsent(owner, k -> new LinkedHashSet<>()).add(chunkKey);
        scores.remove(chunkKey);
    }

    public void unclaim(String chunkKey) {
        UUID old = owners.remove(chunkKey);
        if (old != null) {
            Set<String> s = byOwner.get(old);
            if (s != null) {
                s.remove(chunkKey);
                if (s.isEmpty()) byOwner.remove(old);
            }
        }
    }

    // ------------------------------------------------------------------ очки и автоприват

    /**
     * Игрок поставил (delta>0) или сломал блок вне чужой территории.
     * Возвращает число новых чанков, которые стали его территорией (0 — ничего не изменилось).
     */
    int addScore(Player p, Block b, int weight) {
        String k = key(b);
        UUID id = p.getUniqueId();
        UUID owner = owners.get(k);
        if (owner != null) return 0; // уже чей-то
        Map<Integer, Integer> m = scores.computeIfAbsent(k, x -> new HashMap<>()).computeIfAbsent(id, x -> new HashMap<>());
        int pos = pos(b);
        if (weight <= 0) {
            m.remove(pos);
            return 0;
        }
        m.put(pos, weight);
        return tryClaim(id, b.getWorld(), b.getX() >> 4, b.getZ() >> 4, p);
    }

    /** Игрок сломал блок, который сам ставил — очки уходят. */
    void removeScore(Player p, Block b) {
        Map<UUID, Map<Integer, Integer>> byPlayer = scores.get(key(b));
        if (byPlayer == null) return;
        Map<Integer, Integer> m = byPlayer.get(p.getUniqueId());
        if (m != null) m.remove(pos(b));
    }

    int score(String chunkKey, UUID id) {
        Map<UUID, Map<Integer, Integer>> byPlayer = scores.get(chunkKey);
        if (byPlayer == null) return 0;
        Map<Integer, Integer> m = byPlayer.get(id);
        if (m == null) return 0;
        int s = 0;
        for (int v : m.values()) s += v;
        return s;
    }

    private boolean adjacentOwn(UUID id, World w, int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                if (id.equals(owners.get(key(w, cx + dx, cz + dz)))) return true;
            }
        return false;
    }

    /** Есть ли рядом (в gap-chunks) чужая территория, на которую у игрока нет доверия. */
    private boolean nearForeign(UUID id, World w, int cx, int cz) {
        int gap = Math.max(0, plugin.getConfig().getInt("auto-claim.gap-chunks", 1));
        for (int dx = -gap; dx <= gap; dx++)
            for (int dz = -gap; dz <= gap; dz++) {
                UUID o = owners.get(key(w, cx + dx, cz + dz));
                if (o != null && !o.equals(id) && !isTrusted(o, id)) return true;
            }
        return false;
    }

    private int tryClaim(UUID id, World w, int cx, int cz, Player notify) {
        if (!plugin.enabledWorld(w)) return 0;
        int claimScore = plugin.getConfig().getInt("auto-claim.claim-score", 30);
        int expandScore = plugin.getConfig().getInt("auto-claim.expand-score", 4);
        int max = plugin.maxChunks();
        String k = key(w, cx, cz);
        if (owners.containsKey(k)) return 0;
        boolean adj = adjacentOwn(id, w, cx, cz);
        int need = adj ? expandScore : claimScore;
        if (score(k, id) < need) return 0;
        if (!adj && nearForeign(id, w, cx, cz)) return 0;
        if (chunksOf(id).size() >= max) {
            if (notify != null) plugin.send(notify, plugin.msg("limit", "&cДостигнут лимит территории ({max} чанков)."), "max", plugin.maxChunksText());
            return 0;
        }
        boolean fresh = chunksOf(id).isEmpty() || !adj;
        claim(k, id);
        int added = 1;
        // Соседние чанки, где игрок тоже строил (база на стыке чанков, дорога, лестница), — тоже его
        Deque<int[]> queue = new ArrayDeque<>();
        queue.add(new int[]{cx, cz});
        while (!queue.isEmpty() && chunksOf(id).size() < max) {
            int[] c = queue.poll();
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    String nk = key(w, c[0] + dx, c[1] + dz);
                    if (owners.containsKey(nk)) continue;
                    if (score(nk, id) >= expandScore && !nearForeignExcept(id, w, c[0] + dx, c[1] + dz)) {
                        claim(nk, id);
                        added++;
                        queue.add(new int[]{c[0] + dx, c[1] + dz});
                    }
                }
        }
        if (notify != null) plugin.border().onClaimed(notify, fresh, added, chunksOf(id).size());
        return added;
    }

    // ------------------------------------------------------------------ ручной приват (выделение, найденная постройка)

    /** Сколько чанков из списка ещё свободны. */
    int countFree(World w, Collection<int[]> chunks) {
        int n = 0;
        for (int[] c : chunks) if (!owners.containsKey(key(w, c[0], c[1]))) n++;
        return n;
    }

    /** Можно ли занять эти чанки. null — можно, иначе текст причины для игрока. */
    String checkManual(UUID id, World w, Collection<int[]> chunks) {
        if (!plugin.enabledWorld(w)) return "&cВ этом мире приват выключен.";
        int fresh = 0;
        for (int[] c : chunks) {
            UUID o = owners.get(key(w, c[0], c[1]));
            if (o == null) {
                fresh++;
                if (nearForeign(id, w, c[0], c[1])) {
                    return "&cСлишком близко к чужой территории &8(auto-claim.gap-chunks)&c. Выделите чуть дальше.";
                }
            } else if (!o.equals(id)) {
                return "&cВыделение задевает территорию &f" + name(o) + "&c.";
            }
        }
        if (fresh == 0) return "&7Всё выделенное уже ваше.";
        int max = plugin.maxChunks();
        if ((long) chunksOf(id).size() + fresh > max) {
            return "&cНе хватает лимита: у вас &f" + chunksOf(id).size() + "&c, надо ещё &f" + fresh + "&c, максимум &f" + max + "&c.";
        }
        return null;
    }

    /** Занять свободные чанки из списка (после checkManual). Возвращает число новых. */
    int claimManual(UUID id, World w, Collection<int[]> chunks) {
        int added = 0;
        for (int[] c : chunks) {
            String k = key(w, c[0], c[1]);
            if (owners.containsKey(k)) continue;
            claim(k, id);
            added++;
        }
        return added;
    }

    /** Для расширения чужие территории мешают только вплотную (иначе граница двух баз не сойдётся). */
    private boolean nearForeignExcept(UUID id, World w, int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 && dz != 0) continue;
                UUID o = owners.get(key(w, cx + dx, cz + dz));
                if (o != null && !o.equals(id) && !isTrusted(o, id)) return true;
            }
        return false;
    }

    // ------------------------------------------------------------------ хранение

    void load() {
        owners.clear();
        byOwner.clear();
        trusted.clear();
        alwaysBorder.clear();
        scores.clear();
        if (file.exists()) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
            ConfigurationSection root = y.getConfigurationSection("owners");
            if (root != null) {
                for (String sid : root.getKeys(false)) {
                    UUID id;
                    try { id = UUID.fromString(sid); } catch (IllegalArgumentException e) { continue; }
                    for (String k : root.getStringList(sid + ".chunks")) claim(k, id);
                    for (String t : root.getStringList(sid + ".trusted")) {
                        try { trust(id, UUID.fromString(t)); } catch (IllegalArgumentException ignored) {}
                    }
                    if (root.getBoolean(sid + ".always-border", false)) alwaysBorder.add(id);
                }
            }
        }
        if (scoreFile.exists()) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(scoreFile);
            ConfigurationSection root = y.getConfigurationSection("scores");
            if (root != null) {
                for (String chunk : root.getKeys(false)) {
                    if (owners.containsKey(chunk)) continue;
                    ConfigurationSection cs = root.getConfigurationSection(chunk);
                    if (cs == null) continue;
                    for (String sid : cs.getKeys(false)) {
                        UUID id;
                        try { id = UUID.fromString(sid); } catch (IllegalArgumentException e) { continue; }
                        Map<Integer, Integer> m = new HashMap<>();
                        for (String pw : cs.getStringList(sid)) {
                            int i = pw.indexOf('=');
                            if (i <= 0) continue;
                            try { m.put(Integer.parseInt(pw.substring(0, i)), Integer.parseInt(pw.substring(i + 1))); }
                            catch (NumberFormatException ignored) {}
                        }
                        if (!m.isEmpty()) scores.computeIfAbsent(chunk, x -> new HashMap<>()).put(id, m);
                    }
                }
            }
        }
    }

    void save() {
        plugin.getDataFolder().mkdirs();
        YamlConfiguration y = new YamlConfiguration();
        Set<UUID> all = new HashSet<>(byOwner.keySet());
        all.addAll(trusted.keySet());
        all.addAll(alwaysBorder);
        for (UUID id : all) {
            String base = "owners." + id;
            y.set(base + ".name", name(id));
            y.set(base + ".chunks", new ArrayList<>(chunksOf(id)));
            List<String> t = new ArrayList<>();
            for (UUID u : trustedOf(id)) t.add(u.toString());
            y.set(base + ".trusted", t);
            if (alwaysBorder.contains(id)) y.set(base + ".always-border", true);
        }
        YamlConfiguration s = new YamlConfiguration();
        for (var e : scores.entrySet()) {
            for (var pe : e.getValue().entrySet()) {
                if (pe.getValue().isEmpty()) continue;
                List<String> list = new ArrayList<>();
                for (var b : pe.getValue().entrySet()) list.add(b.getKey() + "=" + b.getValue());
                s.set("scores." + e.getKey() + "." + pe.getKey(), list);
            }
        }
        try {
            y.save(file);
            s.save(scoreFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Не удалось сохранить территории: " + ex.getMessage());
        }
    }
}
