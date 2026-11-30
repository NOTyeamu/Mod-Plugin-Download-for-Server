package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelBanner;
import my.yeamu.pixelui.paper.api.PixelIcon;
import my.yeamu.pixelui.paper.api.PixelNotification;
import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelTheme;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Всё «видимое»: плашка при входе/выходе с территории, пиксельная граница (только по краю,
 * повторяет рельеф, видна только этому игроку) и подсказки при запрете.
 * Пока игрок не вошёл в аккаунт (PixelAuth), ничего не показываем — окно входа важнее.
 */
final class BorderView implements Listener {

    private final PixelGuardPlugin plugin;
    /** игрок → до какого времени показывать границу */
    private final Map<UUID, Long> showUntil = new HashMap<>();
    /** последний чанк игрока (для входа/выхода) */
    private final Map<UUID, String> lastChunk = new HashMap<>();
    private final Map<UUID, Long> lastDenyBar = new HashMap<>();
    private final Map<UUID, Long> lastDenyNote = new HashMap<>();
    private final PixelBorder pixels;

    BorderView(PixelGuardPlugin plugin) {
        this.plugin = plugin;
        this.pixels = new PixelBorder(plugin);
    }

    PixelBorder pixels() {
        return pixels;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::draw, 10L, 10L);
    }

    void show(Player p, int seconds) {
        showUntil.put(p.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
    }

    boolean toggle(Player p) {
        boolean v = !plugin.claims().alwaysBorder(p.getUniqueId());
        plugin.claims().setAlwaysBorder(p.getUniqueId(), v);
        if (!v) showUntil.remove(p.getUniqueId());
        return v;
    }

    // ------------------------------------------------------------------ подсказки

    void denied(Player p, UUID owner) {
        if (!AuthHook.authed(p)) return;
        long now = System.currentTimeMillis();
        UUID id = p.getUniqueId();
        String name = Claims.name(owner);
        if (now - lastDenyBar.getOrDefault(id, 0L) > 1500) {
            lastDenyBar.put(id, now);
            p.sendActionBar(PixelGuardPlugin.color(PixelGuardPlugin.fill(plugin.msg("denied-actionbar", "&c🔒 Территория &f{owner}"), "owner", name)));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.4f, 0.6f);
            show(p, 3);
        }
        if (now - lastDenyNote.getOrDefault(id, 0L) > 30_000) {
            lastDenyNote.put(id, now);
            PixelNotification.builder()
                    .title(plugin.msg("denied-title", "&cЧужая территория"))
                    .text(PixelGuardPlugin.fill(plugin.msg("denied-text", ""), "owner", name))
                    .icon(PixelIcon.LOCK)
                    .theme(PixelTheme.ERROR)
                    .position(plugin.position())
                    .duration(6000)
                    .send(p);
        }
    }

    void onClaimed(Player p, boolean fresh, int added, int count) {
        String title = fresh ? plugin.msg("claimed-title", "&aНовая территория") : plugin.msg("expanded-title", "&aТерритория расширена");
        String text = fresh ? plugin.msg("claimed-text", "") : plugin.msg("expanded-text", "");
        PixelNotification.builder()
                .title(title)
                .text(PixelGuardPlugin.fill(text, "count", count, "n", added))
                .icon(fresh ? PixelIcon.FLAG : PixelIcon.PLUS)
                .theme(PixelTheme.SUCCESS)
                .position(plugin.position())
                .duration(fresh ? 6000 : 3000)
                .sound(fresh ? "minecraft:ui.toast.challenge_complete" : null)
                .send(p);
        show(p, fresh ? 8 : 4);
        lastChunk.remove(p.getUniqueId());
    }

    // ------------------------------------------------------------------ вход и выход

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location to = e.getTo();
        if (e.getFrom().getBlockX() >> 4 == to.getBlockX() >> 4 && e.getFrom().getBlockZ() >> 4 == to.getBlockZ() >> 4
                && e.getFrom().getWorld() == to.getWorld()) return;
        changed(e.getPlayer(), to);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        changed(e.getPlayer(), e.getTo());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        showUntil.remove(id);
        lastChunk.remove(id);
        lastDenyBar.remove(id);
        lastDenyNote.remove(id);
        pixels.clear(e.getPlayer());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        pixels.clear(e.getPlayer());
    }

    private void changed(Player p, Location to) {
        if (to == null || to.getWorld() == null || !AuthHook.authed(p)) return;
        String k = Claims.key(to);
        String prevKey = lastChunk.put(p.getUniqueId(), k);
        UUID before = prevKey == null ? null : plugin.claims().ownerOf(prevKey);
        UUID after = plugin.claims().ownerOf(k);
        if (prevKey != null && Objects.equals(before, after)) return;
        if (prevKey == null && after == null) return;

        String text;
        String icon;
        PixelTheme theme;
        if (after == null) {
            text = plugin.msg("leave", "&7Свободная земля");
            icon = PixelIcon.GLOBE;
            theme = PixelTheme.STONE;
        } else if (after.equals(p.getUniqueId())) {
            text = plugin.msg("enter-own", "&aВаша территория");
            icon = PixelIcon.HOME;
            theme = PixelTheme.SUCCESS;
        } else if (plugin.claims().hasAccess(p, after)) {
            text = PixelGuardPlugin.fill(plugin.msg("enter-access", "&eТерритория &f{owner}"), "owner", Claims.name(after));
            icon = PixelIcon.UNLOCK;
            theme = PixelTheme.GOLD;
        } else {
            text = PixelGuardPlugin.fill(plugin.msg("enter-foreign", "&eТерритория &f{owner}"), "owner", Claims.name(after));
            icon = PixelIcon.SHIELD;
            theme = PixelTheme.WARNING;
        }
        PixelBanner.builder("pg-zone")
                .text(text)
                .icon(icon)
                .theme(theme)
                .position(PixelPosition.TOP_CENTER)
                .duration(after == null ? 2000 : 3500)
                .send(p);
        int sec = plugin.getConfig().getInt("border.show-on-enter-seconds", 6);
        if (after != null && sec > 0) show(p, sec);
    }

    // ------------------------------------------------------------------ пиксельная граница

    private void draw() {
        long now = System.currentTimeMillis();
        int radius = Math.max(8, Math.min(64, plugin.getConfig().getInt("border.radius", 28)));
        PixelBorder.Palette own = pixels.palette("own", Material.LIME_CONCRETE, Material.GREEN_CONCRETE);
        PixelBorder.Palette foreign = pixels.palette("foreign", Material.RED_CONCRETE, Material.BLACK_CONCRETE);
        PixelBorder.Palette access = pixels.palette("access", Material.YELLOW_CONCRETE, Material.ORANGE_CONCRETE);
        PixelBorder.Palette select = pixels.palette("select", Material.LIGHT_BLUE_CONCRETE, Material.WHITE_CONCRETE);
        for (Player p : Bukkit.getOnlinePlayers()) {
            List<PixelBorder.Seg> segs = new ArrayList<>();
            if (AuthHook.authed(p)) {
                boolean always = plugin.claims().alwaysBorder(p.getUniqueId());
                Long until = showUntil.get(p.getUniqueId());
                if (until != null && until < now) {
                    showUntil.remove(p.getUniqueId());
                    until = null;
                }
                if (always || until != null) collectClaims(p, radius, own, foreign, access, segs);
                int[] rect = plugin.selection().previewRect(p);
                if (rect != null) {
                    World w = p.getWorld();
                    int x1 = rect[0] << 4, z1 = rect[1] << 4, x2 = (rect[2] + 1) << 4, z2 = (rect[3] + 1) << 4;
                    int big = Math.max(radius, 48);
                    edge(p, w, x1, z1, 1, 0, x2 - x1, select, big, segs);
                    edge(p, w, x1, z2, 1, 0, x2 - x1, select, big, segs);
                    edge(p, w, x1, z1, 0, 1, z2 - z1, select, big, segs);
                    edge(p, w, x2, z1, 0, 1, z2 - z1, select, big, segs);
                }
            }
            pixels.render(p, segs);
        }
    }

    private void collectClaims(Player p, int radius, PixelBorder.Palette own, PixelBorder.Palette foreign,
                               PixelBorder.Palette access, List<PixelBorder.Seg> out) {
        Location l = p.getLocation();
        World w = l.getWorld();
        int pcx = l.getBlockX() >> 4, pcz = l.getBlockZ() >> 4;
        int r = (radius >> 4) + 1;
        for (int cx = pcx - r; cx <= pcx + r; cx++) {
            for (int cz = pcz - r; cz <= pcz + r; cz++) {
                UUID o = plugin.claims().ownerOf(Claims.key(w, cx, cz));
                if (o == null) continue;
                PixelBorder.Palette c = o.equals(p.getUniqueId()) ? own : plugin.claims().hasAccess(p, o) ? access : foreign;
                int x0 = cx << 4, z0 = cz << 4;
                // Рисуем только те стороны, за которыми уже не эта территория
                if (!o.equals(plugin.claims().ownerOf(Claims.key(w, cx, cz - 1)))) edge(p, w, x0, z0, 1, 0, 16, c, radius, out);
                if (!o.equals(plugin.claims().ownerOf(Claims.key(w, cx, cz + 1)))) edge(p, w, x0, z0 + 16, 1, 0, 16, c, radius, out);
                if (!o.equals(plugin.claims().ownerOf(Claims.key(w, cx - 1, cz)))) edge(p, w, x0, z0, 0, 1, 16, c, radius, out);
                if (!o.equals(plugin.claims().ownerOf(Claims.key(w, cx + 1, cz)))) edge(p, w, x0 + 16, z0, 0, 1, 16, c, radius, out);
            }
        }
    }

    /**
     * Линия по границе (x, z) длиной len блоков в направлении (dx, dz): по полоске на каждый блок,
     * полоска ложится на поверхность (выше из двух соседних блоков по обе стороны границы).
     */
    private void edge(Player p, World w, int x, int z, int dx, int dz, int len, PixelBorder.Palette pal, int radius,
                      List<PixelBorder.Seg> out) {
        Location pl = p.getLocation();
        int py = pl.getBlockY();
        double r2 = (double) radius * radius;
        for (int t = 0; t < len; t++) {
            int bx = x + dx * t, bz = z + dz * t;
            double cx = bx + (dx == 1 ? 0.5 : 0), cz = bz + (dz == 1 ? 0.5 : 0);
            double ddx = cx - pl.getX(), ddz = cz - pl.getZ();
            if (ddx * ddx + ddz * ddz > r2) continue;
            if (!w.isChunkLoaded(bx >> 4, bz >> 4)) continue;
            // Блоки по обе стороны границы: (bx, bz) и (bx-1, bz) для линии вдоль Z, (bx, bz-1) — вдоль X
            int y1 = surface(w, bx, bz, py);
            int y2 = dx == 1 ? surface(w, bx, bz - 1, py) : surface(w, bx - 1, bz, py);
            int y = Math.max(y1, y2);
            if (y == Integer.MIN_VALUE) continue;
            out.add(new PixelBorder.Seg(bx, y, bz, dx == 1, pal.at(bx, bz)));
        }
    }

    /** Поверхность около высоты игрока: первый «воздух над твёрдым» от py+3 вниз до py-8. */
    private static int surface(World w, int x, int z, int py) {
        for (int y = py + 3; y >= py - 8; y--) {
            if (y <= w.getMinHeight() || y >= w.getMaxHeight()) continue;
            Block b = w.getBlockAt(x, y, z);
            Block below = w.getBlockAt(x, y - 1, z);
            if (b.isPassable() && !b.isLiquid() && (!below.isPassable() || below.isLiquid())) return y;
        }
        return Integer.MIN_VALUE;
    }
}
