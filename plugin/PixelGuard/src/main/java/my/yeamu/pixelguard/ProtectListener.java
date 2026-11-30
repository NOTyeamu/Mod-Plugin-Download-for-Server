package my.yeamu.pixelguard;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Ravager;
import org.bukkit.entity.Silverfish;
import org.bukkit.entity.Wither;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Защита территории. Чужак может ходить, открывать двери (по настройке) и смотреть сундуки (серое окно),
 * но не может ломать, ставить, брать, трогать животных/жителей/стойки и т.п. Монстров бить можно.
 */
final class ProtectListener implements Listener {

    private final PixelGuardPlugin plugin;

    ProtectListener(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    private Claims claims() { return plugin.claims(); }

    /** true — действие запрещено (и игроку показано почему). */
    private boolean deny(Player p, Location l, Cancellable e) {
        if (p == null || l == null || l.getWorld() == null) return false;
        UUID owner = claims().ownerAt(l);
        if (owner == null || claims().hasAccess(p, owner)) return false;
        e.setCancelled(true);
        plugin.border().denied(p, owner);
        return true;
    }

    // ------------------------------------------------------------------ блоки

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        deny(e.getPlayer(), e.getBlock().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        deny(e.getPlayer(), e.getBlockPlaced().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        deny(e.getPlayer(), e.getBlock().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        deny(e.getPlayer(), e.getBlockClicked().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent e) {
        deny(e.getPlayer(), e.getBlock().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onLectern(PlayerTakeLecternBookEvent e) {
        deny(e.getPlayer(), e.getLectern().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        if (e.getPlayer() != null) {
            deny(e.getPlayer(), e.getBlock().getLocation(), e);
            return;
        }
        if (!world()) return;
        if ((e.getCause() == BlockIgniteEvent.IgniteCause.SPREAD || e.getCause() == BlockIgniteEvent.IgniteCause.LAVA)
                && claims().ownerAt(e.getBlock()) != null) {
            e.setCancelled(true);
        }
    }

    /** Клик по блоку: сундуки → серое окно, двери/кнопки/прочее — по настройкам. */
    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (b == null) return;
        Player p = e.getPlayer();
        // Не вошёл в аккаунт — PixelAuth уже всё запретил; своё окно поверх окна входа не открываем
        if (!AuthHook.authed(p)) {
            e.setUseInteractedBlock(Event.Result.DENY);
            e.setCancelled(true);
            return;
        }
        // Режим выделения: клики — это точки, а не действия
        if (plugin.selection().active(p)) return;
        UUID owner = claims().ownerAt(b);
        if (owner == null || claims().hasAccess(p, owner)) return;

        if (e.getAction() == Action.PHYSICAL) {
            // Нажимные плиты и растяжки работают (это ходьба), а грядки и яйца черепах топтать нельзя
            Material t = b.getType();
            if (t == Material.FARMLAND || t == Material.TURTLE_EGG || t == Material.SNIFFER_EGG) {
                e.setUseInteractedBlock(Event.Result.DENY);
                e.setCancelled(true);
            }
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        // Сундук, бочка, печь, воронка… — открываем «серое» окно только для просмотра
        if (b.getState(false) instanceof Container) {
            e.setCancelled(true);
            if (e.getHand() == org.bukkit.inventory.EquipmentSlot.HAND && !p.isSneaking()) plugin.chests().open(p, b, owner);
            return;
        }
        Material t = b.getType();
        String n = t.name();
        boolean allowed;
        if (n.endsWith("_DOOR") || n.endsWith("_TRAPDOOR") || n.endsWith("_FENCE_GATE")) {
            allowed = plugin.getConfig().getBoolean("protection.allow-doors", true);
        } else if (n.endsWith("_BUTTON") || t == Material.LEVER) {
            allowed = plugin.getConfig().getBoolean("protection.allow-redstone", false);
        } else if (t == Material.CRAFTING_TABLE || t == Material.ENCHANTING_TABLE || t == Material.STONECUTTER
                || t == Material.LOOM || t == Material.CARTOGRAPHY_TABLE || t == Material.GRINDSTONE
                || t == Material.SMITHING_TABLE || n.contains("ANVIL")) {
            allowed = plugin.getConfig().getBoolean("protection.allow-workstations", true);
        } else if (t == Material.ENDER_CHEST) {
            allowed = true; // эндер-сундук у каждого свой
        } else {
            allowed = !t.isInteractable();
        }
        ItemStack hand = e.getItem();
        boolean placingEntity = hand != null && (hand.getType().name().endsWith("_SPAWN_EGG")
                || hand.getType().name().endsWith("BOAT") || hand.getType().name().endsWith("_RAFT")
                || hand.getType().name().endsWith("MINECART") || hand.getType() == Material.ARMOR_STAND
                || hand.getType() == Material.END_CRYSTAL || hand.getType() == Material.FLINT_AND_STEEL
                || hand.getType() == Material.FIRE_CHARGE || hand.getType() == Material.BONE_MEAL);
        if (!allowed) {
            e.setUseInteractedBlock(Event.Result.DENY);
            if (!placingEntity) e.setUseItemInHand(Event.Result.DEFAULT);
            plugin.border().denied(p, owner);
        }
        if (placingEntity) {
            e.setUseItemInHand(Event.Result.DENY);
            e.setCancelled(true);
            plugin.border().denied(p, owner);
        }
    }

    // ------------------------------------------------------------------ существа

    /** Бить на территории можно только монстров (и игроков — PvP решает сервер). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Entity victim = e.getEntity();
        if (victim instanceof Player || victim instanceof Enemy) return;
        Player attacker = attacker(e.getDamager());
        if (attacker == null) return;
        deny(attacker, victim.getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        Entity t = e.getRightClicked();
        if (t instanceof Player || t instanceof Enemy) return;
        deny(e.getPlayer(), t.getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent e) {
        deny(e.getPlayer(), e.getRightClicked().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onLeash(PlayerLeashEntityEvent e) {
        deny(e.getPlayer(), e.getEntity().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onUnleash(PlayerUnleashEntityEvent e) {
        deny(e.getPlayer(), e.getEntity().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShear(PlayerShearEntityEvent e) {
        deny(e.getPlayer(), e.getEntity().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        Player p = attacker(e.getRemover());
        if (p != null) deny(p, e.getEntity().getLocation(), e);
        else if (e.getRemover() != null && claims().ownerAt(e.getEntity().getLocation()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent e) {
        deny(e.getPlayer(), e.getEntity().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) {
        deny(e.getPlayer(), e.getEntity().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onVehicleDamage(VehicleDamageEvent e) {
        Player p = attacker(e.getAttacker());
        if (p != null) deny(p, e.getVehicle().getLocation(), e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent e) {
        Player p = attacker(e.getAttacker());
        if (p != null) deny(p, e.getVehicle().getLocation(), e);
    }

    /** Брать с земли чужое нельзя. Свои выброшенные вещи — можно. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPickup(PlayerAttemptPickupItemEvent e) {
        if (!plugin.getConfig().getBoolean("protection.deny-pickup", true)) return;
        Item item = e.getItem();
        Player p = e.getPlayer();
        if (p.getUniqueId().equals(item.getThrower())) return;
        UUID owner = claims().ownerAt(item.getLocation());
        if (owner == null || claims().hasAccess(p, owner)) return;
        e.setCancelled(true);
        e.setFlyAtPlayer(false);
    }

    /** Умер на чужой территории — вещи помечаем как свои, чтобы он смог их подобрать. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (e.getKeepInventory()) return;
        UUID owner = claims().ownerAt(p.getLocation());
        if (owner == null || claims().hasAccess(p, owner)) return;
        List<ItemStack> drops = new ArrayList<>(e.getDrops());
        e.getDrops().clear();
        Location l = p.getLocation();
        for (ItemStack it : drops) {
            if (it == null || it.getType().isAir()) continue;
            Item dropped = l.getWorld().dropItemNaturally(l, it);
            dropped.setThrower(p.getUniqueId());
        }
    }

    // ------------------------------------------------------------------ мир (огонь, вода, поршни, мобы)

    private boolean world() {
        return plugin.getConfig().getBoolean("protection.world-protection", true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (world() && claims().ownerAt(e.getBlock()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        if (!world()) return;
        Material t = e.getSource().getType();
        if ((t == Material.FIRE || t == Material.SOUL_FIRE) && claims().ownerAt(e.getBlock()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (!world()) return;
        UUID to = claims().ownerAt(e.getToBlock());
        if (to == null) return;
        UUID from = claims().ownerAt(e.getBlock());
        if (!to.equals(from)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (!world()) return;
        UUID piston = claims().ownerAt(e.getBlock());
        BlockFace dir = e.getDirection();
        for (Block b : e.getBlocks()) {
            if (crosses(piston, b) || crosses(piston, b.getRelative(dir))) {
                e.setCancelled(true);
                return;
            }
        }
        if (crosses(piston, e.getBlock().getRelative(dir))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (!world()) return;
        UUID piston = claims().ownerAt(e.getBlock());
        for (Block b : e.getBlocks()) {
            if (crosses(piston, b)) {
                e.setCancelled(true);
                return;
            }
        }
    }

    private boolean crosses(UUID pistonOwner, Block b) {
        UUID o = claims().ownerAt(b);
        return o != null && !o.equals(pistonOwner);
    }

    /** Эндермены, разорители, чешуйницы, визер не меняют блоки на территории. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onMobChange(EntityChangeBlockEvent e) {
        Entity en = e.getEntity();
        if (!(en instanceof Enderman || en instanceof Ravager || en instanceof Silverfish || en instanceof Wither)) return;
        if (claims().ownerAt(e.getBlock()) != null) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ вспомогательное

    static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        if (damager instanceof org.bukkit.entity.TNTPrimed tnt && tnt.getSource() instanceof Player p) return p;
        if (damager instanceof org.bukkit.entity.AreaEffectCloud c && c.getSource() instanceof Player p) return p;
        return null;
    }
}
