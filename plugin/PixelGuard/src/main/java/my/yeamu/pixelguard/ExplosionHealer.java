package my.yeamu.pixelguard;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Взрыв на территории — «иллюзия»: блоки исчезают без выпадения предметов (сундуки — вместе с содержимым),
 * а через несколько секунд красиво возвращаются снизу вверх с частицами и звуком.
 */
final class ExplosionHealer implements Listener {

    private static final BlockFace[] AROUND = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};

    private final PixelGuardPlugin plugin;
    /** Позиция → сохранённый блок. Если блок взорвали повторно до восстановления, первый снимок не перезаписываем. */
    private final Map<String, BlockState> pending = new LinkedHashMap<>();
    private final List<BukkitTask> tasks = new ArrayList<>();

    ExplosionHealer(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean on() {
        return plugin.getConfig().getBoolean("explosions.heal", true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        if (on()) handle(e.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        if (on()) handle(e.blockList());
    }

    /** Животные, жители, стойки, рамки на территории не страдают от взрывов. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        var c = e.getCause();
        if (c != EntityDamageEvent.DamageCause.ENTITY_EXPLOSION && c != EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) return;
        Entity en = e.getEntity();
        if (en instanceof Enemy) return;
        if (plugin.claims().ownerAt(en.getLocation()) == null) return;
        if (en instanceof Player && plugin.getConfig().getBoolean("explosions.damage-players", true)) return;
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHanging(HangingBreakEvent e) {
        if (e.getCause() == HangingBreakEvent.RemoveCause.EXPLOSION && plugin.claims().ownerAt(e.getEntity().getLocation()) != null) {
            e.setCancelled(true);
        }
    }

    private void handle(List<Block> blocks) {
        List<Block> mine = new ArrayList<>();
        for (Iterator<Block> it = blocks.iterator(); it.hasNext(); ) {
            Block b = it.next();
            if (plugin.claims().ownerAt(b) == null) continue;
            it.remove(); // сами уберём без дропа
            if (!b.getType().isAir()) mine.add(b);
        }
        if (mine.isEmpty()) return;

        // Цепляющиеся соседи (факелы, таблички, кнопки, ковры, двери…) отвалятся — забираем их тоже, чтобы не дропались
        Map<String, Block> all = new LinkedHashMap<>();
        for (Block b : mine) all.put(id(b), b);
        for (Block b : mine) {
            for (BlockFace f : AROUND) {
                Block n = b.getRelative(f);
                if (all.containsKey(id(n)) || n.getType().isAir() || n.isLiquid()) continue;
                if (!n.getType().isSolid() || n.getType().name().endsWith("_DOOR") || n.getType().name().endsWith("_BED")) {
                    if (plugin.claims().ownerAt(n) != null) all.put(id(n), n);
                }
            }
        }

        // Снимки (с содержимым сундуков), потом очищаем и убираем: сначала «прицепленное», потом опоры
        List<Block> order = new ArrayList<>(all.values());
        order.sort(Comparator.comparingInt((Block b) -> b.getType().isSolid() ? 1 : 0).thenComparingInt(b -> -b.getY()));
        List<BlockState> wave = new ArrayList<>();
        for (Block b : order) {
            String k = id(b);
            BlockState snap = b.getState();
            if (!pending.containsKey(k)) pending.put(k, snap);
            wave.add(pending.get(k));
        }
        for (Block b : order) {
            BlockState live = b.getState(false);
            if (live instanceof Chest ch) ch.getBlockInventory().clear();
            else if (live instanceof Container c) c.getInventory().clear();
        }
        for (Block b : order) b.setType(Material.AIR, false);

        schedule(wave);
    }

    private void schedule(List<BlockState> wave) {
        long delay = Math.max(1, plugin.getConfig().getLong("explosions.delay-seconds", 6)) * 20L;
        long interval = Math.max(1, plugin.getConfig().getLong("explosions.interval-ticks", 2));
        int perStep = Math.max(1, plugin.getConfig().getInt("explosions.blocks-per-step", 2));
        // Снизу вверх, сначала твёрдые (опоры), потом всё, что на них держится
        List<BlockState> queue = new ArrayList<>(wave);
        queue.sort(Comparator.comparingInt((BlockState s) -> s.getType().isSolid() ? 0 : 1).thenComparingInt(BlockState::getY));
        final int[] index = {0};
        final BukkitTask[] self = new BukkitTask[1];
        self[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (int i = 0; i < perStep && index[0] < queue.size(); i++) {
                restore(queue.get(index[0]++), true);
            }
            if (index[0] >= queue.size()) {
                self[0].cancel();
                tasks.remove(self[0]);
                if (!queue.isEmpty()) {
                    Location c = queue.get(queue.size() / 2).getLocation().add(0.5, 0.5, 0.5);
                    c.getWorld().playSound(c, Sound.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.BLOCKS, 1.2f, 1.4f);
                }
            }
        }, delay, interval);
        tasks.add(self[0]);
    }

    private void restore(BlockState s, boolean effects) {
        String k = id(s.getBlock());
        BlockState saved = pending.remove(k);
        if (saved == null) return; // уже восстановлен
        Block b = saved.getBlock();
        if (!b.getType().isAir() && !b.isLiquid() && b.getType() != Material.FIRE && b.getType() != Material.SOUL_FIRE) {
            b.breakNaturally(); // кто-то успел поставить блок — вернём его как предмет
        }
        saved.update(true, false);
        if (!effects) return;
        World w = b.getWorld();
        Location c = b.getLocation().add(0.5, 0.5, 0.5);
        w.spawnParticle(Particle.BLOCK, c, 8, 0.3, 0.3, 0.3, 0, saved.getBlockData());
        w.spawnParticle(Particle.END_ROD, c, 2, 0.25, 0.25, 0.25, 0.01);
        w.playSound(c, saved.getBlockData().getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, 0.5f, 1.2f);
        // Не замуровываем игроков и мобов
        if (saved.getType().isSolid()) {
            for (Entity en : w.getNearbyEntities(c, 0.8, 1.5, 0.8)) {
                Block feet = en.getLocation().getBlock();
                if (feet.equals(b) || feet.getRelative(BlockFace.UP).equals(b)) {
                    Location up = en.getLocation();
                    up.setY(b.getY() + 1.05);
                    en.teleport(up);
                }
            }
        }
    }

    /** При выключении сервера всё возвращаем сразу, чтобы ничего не потерялось. */
    void restoreAllNow() {
        for (BukkitTask t : tasks) t.cancel();
        tasks.clear();
        List<BlockState> all = new ArrayList<>(pending.values());
        all.sort(Comparator.comparingInt((BlockState s) -> s.getType().isSolid() ? 0 : 1).thenComparingInt(BlockState::getY));
        for (BlockState s : all) restore(s, false);
        pending.clear();
    }

    int pendingCount() {
        return pending.size();
    }

    private static String id(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

}
