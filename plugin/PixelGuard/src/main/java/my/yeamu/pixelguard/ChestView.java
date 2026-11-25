package my.yeamu.pixelguard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * «Серое» окно чужого сундука: видно содержимое, взять ничего нельзя.
 * ЛКМ +1, ПКМ −1, Shift+ЛКМ — вся стопка, Shift+ПКМ — сбросить.
 * Кнопка «Запросить доступ» отправляет владельцу список. Если владелец разрешил — тут же появляется «Забрать».
 */
final class ChestView implements Listener {

    private static final int PER_PAGE = 45;

    private final PixelGuardPlugin plugin;
    private final Map<UUID, View> open = new HashMap<>();

    ChestView(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    /** Окно, привязанное к контейнеру. Выбор — по номеру слота настоящего контейнера. */
    static final class View implements InventoryHolder {
        final Block block;
        final UUID owner;
        final String containerKey;
        final Map<Integer, Integer> selected = new LinkedHashMap<>();
        int page;
        Inventory inv;

        View(Block block, UUID owner) {
            this.block = block;
            this.owner = owner;
            this.containerKey = containerKey(block);
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    /** Ключ контейнера; у двойного сундука один ключ на обе половины. */
    static String containerKey(Block b) {
        BlockState st = b.getState(false);
        Location l = b.getLocation();
        if (st instanceof Chest ch && ch.getInventory().getHolder() instanceof DoubleChest dc
                && dc.getLeftSide() instanceof Chest left) {
            l = left.getLocation();
        }
        return l.getWorld().getName() + ":" + l.getBlockX() + ":" + l.getBlockY() + ":" + l.getBlockZ();
    }

    static Inventory realInventory(Block b) {
        return b.getState(false) instanceof Container c ? c.getInventory() : null;
    }

    void open(Player p, Block block, UUID owner) {
        Inventory real = realInventory(block);
        if (real == null) return;
        View v = new View(block, owner);
        render(p, v, real, true);
        p.playSound(p.getLocation(), Sound.BLOCK_CHEST_LOCKED, 0.6f, 1.2f);
    }

    private void render(Player p, View v, Inventory real, boolean openNew) {
        int n = real.getSize();
        int pages = Math.max(1, (n + PER_PAGE - 1) / PER_PAGE);
        v.page = Math.max(0, Math.min(v.page, pages - 1));
        int shown = Math.min(PER_PAGE, n - v.page * PER_PAGE);
        int rows = Math.max(1, (Math.min(n, PER_PAGE) + 8) / 9);
        int size = rows * 9 + 9;
        Requests.Pass pass = plugin.requests().itemPass(p.getUniqueId(), v.containerKey);

        if (v.inv == null || v.inv.getSize() != size) {
            String title = "&8🔒 " + Claims.name(v.owner) + " &8· " + (pass != null ? "&2есть разрешение" : "&7только просмотр");
            v.inv = Bukkit.createInventory(v, size, PixelGuardPlugin.color(title));
            openNew = true;
        }
        Inventory inv = v.inv;
        inv.clear();
        ItemStack filler = named(Material.LIGHT_GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < rows * 9; i++) {
            int realSlot = v.page * PER_PAGE + i;
            if (i >= shown) {
                inv.setItem(i, named(Material.GRAY_STAINED_GLASS_PANE, " "));
                continue;
            }
            ItemStack it = real.getItem(realSlot);
            if (it == null || it.getType().isAir()) {
                inv.setItem(i, filler);
                continue;
            }
            inv.setItem(i, display(it, v.selected.getOrDefault(realSlot, 0)));
        }
        int base = rows * 9;
        ItemStack bar = named(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 9; i++) inv.setItem(base + i, bar);
        if (v.page > 0) inv.setItem(base, named(Material.ARROW, "&7◀ Назад"));
        if (v.page < pages - 1) inv.setItem(base + 8, named(Material.ARROW, "&7Вперёд ▶"));
        inv.setItem(base + 1, named(Material.PAPER, "&fКак выбрать",
                "&7ЛКМ — &f+1   &7ПКМ — &f−1",
                "&7Shift+ЛКМ — &fвся стопка",
                "&7Shift+ПКМ — &fсбросить",
                "",
                "&8Владелец: &7" + Claims.name(v.owner)));
        int total = v.selected.values().stream().mapToInt(Integer::intValue).sum();
        if (total > 0) {
            List<String> lore = new ArrayList<>();
            lore.add("&7Выбрано: &f" + total + " шт.");
            for (var e : v.selected.entrySet()) {
                ItemStack it = real.getItem(e.getKey());
                if (it != null) lore.add("&8• &f" + e.getValue() + "× &7" + Names.of(it));
                if (lore.size() > 8) { lore.add("&8…"); break; }
            }
            lore.add("");
            lore.add("&eНажмите, чтобы отправить запрос владельцу");
            inv.setItem(base + 4, named(Material.WRITABLE_BOOK, "&a✉ Запросить доступ", lore.toArray(new String[0])));
            inv.setItem(base + 6, named(Material.BARRIER, "&cСбросить выбор"));
        } else {
            inv.setItem(base + 4, named(Material.BOOK, "&7✉ Запросить доступ", "&8Сначала выберите предметы"));
        }
        if (pass != null) {
            List<String> lore = new ArrayList<>();
            lore.add("&7Владелец разрешил забрать:");
            for (Requests.Entry e : pass.items) lore.add("&8• &f" + e.amount + "× &7" + Names.of(e.proto));
            lore.add("");
            lore.add("&7Разрешение разовое, осталось &f" + Requests.left(pass.until));
            inv.setItem(base + 7, named(Material.CHEST_MINECART, "&a⬇ Забрать разрешённое", lore.toArray(new String[0])));
        }
        if (openNew) {
            open.put(p.getUniqueId(), v);
            p.openInventory(inv);
        }
    }

    private ItemStack display(ItemStack real, int sel) {
        ItemStack it = real.clone();
        ItemMeta meta = it.getItemMeta();
        if (meta == null) return it;
        List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
        lore.add(Component.empty());
        if (sel > 0) {
            lore.add(PixelGuardPlugin.color("&a✔ Выбрано: &f" + sel + " &7из &f" + real.getAmount()).decoration(TextDecoration.ITALIC, false));
            meta.setEnchantmentGlintOverride(true);
        } else {
            lore.add(PixelGuardPlugin.color("&8🔒 Только просмотр · ЛКМ — выбрать").decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    static ItemStack named(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(PixelGuardPlugin.color(name).decoration(TextDecoration.ITALIC, false));
        if (lore.length > 0) {
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(PixelGuardPlugin.color(s).decoration(TextDecoration.ITALIC, false));
            meta.lore(l);
        }
        it.setItemMeta(meta);
        return it;
    }

    // ------------------------------------------------------------------ клики

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof View v)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        if (raw < 0 || raw >= v.inv.getSize()) return;
        Inventory real = realInventory(v.block);
        if (real == null || plugin.claims().ownerAt(v.block) == null) {
            p.closeInventory();
            return;
        }
        int base = v.inv.getSize() - 9;
        if (raw < base) {
            int realSlot = v.page * PER_PAGE + raw;
            if (realSlot >= real.getSize()) return;
            ItemStack it = real.getItem(realSlot);
            if (it == null || it.getType().isAir()) return;
            int cur = v.selected.getOrDefault(realSlot, 0);
            ClickType c = e.getClick();
            int next = switch (c) {
                case LEFT -> cur + 1;
                case RIGHT -> cur - 1;
                case SHIFT_LEFT -> it.getAmount();
                case SHIFT_RIGHT -> 0;
                default -> cur;
            };
            next = Math.max(0, Math.min(next, it.getAmount()));
            if (next == 0) v.selected.remove(realSlot); else v.selected.put(realSlot, next);
            if (next != cur) p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, next > cur ? 1.4f : 0.9f);
            render(p, v, real, false);
            return;
        }
        int b = raw - base;
        if (b == 0 && v.page > 0) { v.page--; render(p, v, real, false); return; }
        if (b == 8) { v.page++; render(p, v, real, false); return; }
        if (b == 6) { v.selected.clear(); render(p, v, real, false); return; }
        if (b == 4 && !v.selected.isEmpty()) {
            List<Requests.Entry> items = new ArrayList<>();
            for (var en : v.selected.entrySet()) {
                ItemStack it = real.getItem(en.getKey());
                if (it == null || it.getType().isAir()) continue;
                merge(items, it, en.getValue());
            }
            v.selected.clear();
            p.closeInventory();
            if (!items.isEmpty()) plugin.requests().sendItemRequest(p, v.block, v.containerKey, v.owner, items);
            return;
        }
        if (b == 7) {
            Requests.Pass pass = plugin.requests().itemPass(p.getUniqueId(), v.containerKey);
            if (pass == null) return;
            p.closeInventory();
            plugin.requests().takeWithPass(p, pass, real);
        }
    }

    private static void merge(List<Requests.Entry> items, ItemStack it, int amount) {
        for (Requests.Entry e : items) {
            if (e.proto.isSimilar(it)) {
                e.amount += amount;
                return;
            }
        }
        ItemStack proto = it.clone();
        proto.setAmount(1);
        items.add(new Requests.Entry(proto, amount));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof View) e.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder() instanceof View) open.remove(e.getPlayer().getUniqueId());
    }

    void closeAll() {
        for (UUID id : new ArrayList<>(open.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.closeInventory();
        }
        open.clear();
    }

}
