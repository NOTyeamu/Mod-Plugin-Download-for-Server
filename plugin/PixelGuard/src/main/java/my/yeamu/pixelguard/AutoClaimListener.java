package my.yeamu.pixelguard;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Автоприват: считаем «очки стройки» за каждый поставленный блок.
 * Срабатывает после ProtectListener (MONITOR), поэтому чужие территории сюда не попадают.
 */
final class AutoClaimListener implements Listener {

    private final PixelGuardPlugin plugin;

    AutoClaimListener(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() == GameMode.SPECTATOR || !p.hasPermission("pixelguard.use")) return;
        Block b = e.getBlockPlaced();
        if (!plugin.enabledWorld(b.getWorld())) return;
        if (plugin.claims().ownerAt(b) != null) return;
        int w = Weights.of(b.getType());
        if (w > 0 && isPillar(p, b)) w = 0;
        plugin.claims().addScore(p, b, w);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (plugin.claims().ownerAt(e.getBlock()) != null) return;
        plugin.claims().removeScore(e.getPlayer(), e.getBlock());
    }

    /** Дорога лопатой (тропинка) тоже считается стройкой. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPath(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (e.useItemInHand() == org.bukkit.event.Event.Result.DENY) return;
        ItemStack it = e.getItem();
        if (it == null || !it.getType().name().endsWith("_SHOVEL")) return;
        Block b = e.getClickedBlock();
        Material before = b.getType();
        if (before == Material.DIRT_PATH || plugin.claims().ownerAt(b) != null) return;
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (b.getType() == Material.DIRT_PATH) plugin.claims().addScore(p, b, 2);
        });
    }

    /** Блок прямо под ногами в прыжке — «столб», чтобы забраться. Не стройка. */
    private boolean isPillar(Player p, Block b) {
        if (!plugin.getConfig().getBoolean("auto-claim.ignore-pillars", true)) return false;
        var l = p.getLocation();
        return l.getBlockX() == b.getX() && l.getBlockZ() == b.getZ() && l.getY() - b.getY() <= 1.6 && l.getY() > b.getY()
                && !b.getRelative(0, -1, 0).isPassable() && b.getRelative(1, 0, 0).isPassable()
                && b.getRelative(-1, 0, 0).isPassable() && b.getRelative(0, 0, 1).isPassable() && b.getRelative(0, 0, -1).isPassable();
    }
}
