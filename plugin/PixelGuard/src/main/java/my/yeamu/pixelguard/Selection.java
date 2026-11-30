package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelBanner;
import my.yeamu.pixelui.paper.api.PixelIcon;
import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelPrompt;
import my.yeamu.pixelui.paper.api.PixelTheme;
import my.yeamu.pixelui.paper.api.PixelUI;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ручное выделение территории: кнопка «Выделить» в /guard (или /guard select), потом
 * ЛКМ по блоку — точка 1, ПКМ по блоку — точка 2. Что в руках — без разницы, блоки при этом
 * не ломаются и не ставятся. Приват по-прежнему чанками: выделение округляется до целых чанков
 * (голубая пиксельная рамка), затем вопрос «Занять?».
 */
final class Selection implements Listener {

    static final class Sel {
        final World world;
        Location p1, p2;
        long until;
        long lastClick;
        boolean asking;

        Sel(World world) {
            this.world = world;
        }
    }

    private final PixelGuardPlugin plugin;
    private final Map<UUID, Sel> active = new HashMap<>();

    Selection(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    boolean active(Player p) {
        return active.containsKey(p.getUniqueId());
    }

    private long timeoutMs() {
        return Math.max(20, plugin.getConfig().getInt("select.timeout-seconds", 180)) * 1000L;
    }

    void toggle(Player p) {
        if (active(p)) stop(p, "&7Выделение отменено.");
        else begin(p);
    }

    void begin(Player p) {
        if (!plugin.enabledWorld(p.getWorld())) {
            plugin.send(p, "&cВ этом мире приват выключен.");
            return;
        }
        Sel s = new Sel(p.getWorld());
        s.until = System.currentTimeMillis() + timeoutMs();
        active.put(p.getUniqueId(), s);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.4f);
        plugin.requests().notify(p, PixelTheme.INFO, PixelIcon.TARGET, "&bВыделение территории",
                "&fЛКМ &7по блоку — точка 1\n&fПКМ &7по блоку — точка 2\n&7Что в руках — неважно. Отмена: &f/guard select");
    }

    void stop(Player p, String msg) {
        Sel s = active.remove(p.getUniqueId());
        if (s == null) return;
        PixelUI.removeBanner(p, "pg-select");
        if (msg != null) plugin.send(p, msg);
    }

    /** Прямоугольник чанков для пиксельной рамки: {minCX, minCZ, maxCX, maxCZ} или null. */
    int[] previewRect(Player p) {
        Sel s = active.get(p.getUniqueId());
        if (s == null || s.p1 == null || s.world != p.getWorld()) return null;
        Location b = s.p2 != null ? s.p2 : s.p1;
        int ax = s.p1.getBlockX() >> 4, az = s.p1.getBlockZ() >> 4, bx = b.getBlockX() >> 4, bz = b.getBlockZ() >> 4;
        return new int[]{Math.min(ax, bx), Math.min(az, bz), Math.max(ax, bx), Math.max(az, bz)};
    }

    // ------------------------------------------------------------------ клики

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        Sel s = active.get(p.getUniqueId());
        if (s == null) return;
        Action a = e.getAction();
        if (a == Action.PHYSICAL) return;
        // В режиме выделения клики ничего не делают в мире
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setUseItemInHand(Event.Result.DENY);
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.OFF_HAND) return;
        long now = System.currentTimeMillis();
        if (now - s.lastClick < 250) return;
        Block b = e.getClickedBlock();
        if (b == null) b = p.getTargetBlockExact(96);
        if (b == null) {
            p.sendActionBar(PixelGuardPlugin.color("&7Наведитесь на блок"));
            return;
        }
        s.lastClick = now;
        boolean first = a == Action.LEFT_CLICK_BLOCK || a == Action.LEFT_CLICK_AIR;
        if (b.getWorld() != s.world) {
            stop(p, "&7Выделение сброшено: другой мир.");
            return;
        }
        if (first) s.p1 = b.getLocation(); else s.p2 = b.getLocation();
        if (!first && s.p1 == null) s.p1 = s.p2; // начали с ПКМ — пусть будет и первой точкой
        s.until = now + timeoutMs();
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.7f, first ? 1.2f : 1.6f);
        plugin.border().show(p, 1); // перерисовать сразу
        if (s.p1 != null && s.p2 != null) ask(p, s);
        else plugin.send(p, "&bТочка 1: &f{x} {y} {z} &7— теперь &fПКМ &7по второму углу.", "x", b.getX(), "y", b.getY(), "z", b.getZ());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent e) {
        if (active(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent e) {
        if (active(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        active.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        stop(e.getPlayer(), null);
    }

    // ------------------------------------------------------------------ подтверждение

    private List<int[]> chunks(Sel s) {
        int ax = s.p1.getBlockX() >> 4, az = s.p1.getBlockZ() >> 4, bx = s.p2.getBlockX() >> 4, bz = s.p2.getBlockZ() >> 4;
        List<int[]> l = new ArrayList<>();
        for (int x = Math.min(ax, bx); x <= Math.max(ax, bx); x++)
            for (int z = Math.min(az, bz); z <= Math.max(az, bz); z++) l.add(new int[]{x, z});
        return l;
    }

    private void ask(Player p, Sel s) {
        List<int[]> list = chunks(s);
        int perSel = plugin.getConfig().getInt("select.max-chunks", 64);
        if (perSel > 0 && list.size() > perSel) {
            plugin.send(p, "&cСлишком большое выделение: &f{n} &cчанков, можно до &f{m}&c. Выберите вторую точку ближе.",
                    "n", list.size(), "m", perSel);
            s.p2 = null;
            return;
        }
        String err = plugin.claims().checkManual(p.getUniqueId(), s.world, list);
        if (err != null) {
            plugin.send(p, err);
            s.p2 = null;
            return;
        }
        int fresh = plugin.claims().countFree(s.world, list);
        int sx = Math.abs((s.p1.getBlockX() >> 4) - (s.p2.getBlockX() >> 4)) + 1;
        int sz = Math.abs((s.p1.getBlockZ() >> 4) - (s.p2.getBlockZ() >> 4)) + 1;
        s.asking = true;
        PixelPrompt.builder("pg-select-ask")
                .question("&bЗанять выделенное?")
                .text("&7Чанков: &f" + sx + "×" + sz + " &7(новых &f" + fresh + "&7)\n&7Блоков: &f" + (sx * 16) + "×" + (sz * 16) + " &7на всю высоту")
                .icon(PixelIcon.FLAG)
                .theme(plugin.theme())
                .position(PixelPosition.TOP_CENTER)
                .yesLabel("Занять")
                .noLabel("Изменить")
                .timeout(30_000)
                .onYes(pl -> confirm(pl))
                .onNo(pl -> {
                    Sel c = active.get(pl.getUniqueId());
                    if (c != null) { c.asking = false; c.p2 = null; }
                    plugin.send(pl, "&7Выберите вторую точку заново (&fПКМ&7) или &f/guard select &7— выйти.");
                })
                .onTimeout(pl -> {
                    Sel c = active.get(pl.getUniqueId());
                    if (c != null) c.asking = false;
                })
                .send(p);
    }

    private void confirm(Player p) {
        Sel s = active.get(p.getUniqueId());
        if (s == null || s.p1 == null || s.p2 == null) return;
        List<int[]> list = chunks(s);
        String err = plugin.claims().checkManual(p.getUniqueId(), s.world, list);
        if (err != null) {
            plugin.send(p, err);
            s.asking = false;
            return;
        }
        int added = plugin.claims().claimManual(p.getUniqueId(), s.world, list);
        plugin.claims().save();
        active.remove(p.getUniqueId());
        PixelUI.removeBanner(p, "pg-select");
        int count = plugin.claims().chunksOf(p.getUniqueId()).size();
        plugin.border().onClaimed(p, true, added, count);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (var it = active.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            Player p = Bukkit.getPlayer(en.getKey());
            Sel s = en.getValue();
            if (p == null) { it.remove(); continue; }
            if (now > s.until && !s.asking) {
                it.remove();
                PixelUI.removeBanner(p, "pg-select");
                plugin.send(p, "&7Режим выделения выключен (время вышло).");
                continue;
            }
            String text = s.p1 == null ? "&bВыделение: &fЛКМ &7— точка 1, &fПКМ &7— точка 2"
                    : s.p2 == null ? "&bТочка 1 есть · &fПКМ &7— точка 2" : "&bОбе точки выбраны";
            PixelBanner.builder("pg-select")
                    .text(text)
                    .icon(PixelIcon.TARGET)
                    .theme(PixelTheme.INFO)
                    .position(PixelPosition.BOTTOM_CENTER)
                    .duration(1500)
                    .send(p);
        }
    }
}
