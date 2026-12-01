package my.yeamu.pixelguard;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Nameable;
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
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Чужой сундук «только посмотреть»: открывается копия с тем же размером и содержимым — без серых
 * панелей и лишних предметов. Взять ничего нельзя.
 * <ul>
 *   <li>Без мода PixelChest клик по предмету пишет в чат, что для запроса нужен мод (со ссылкой).</li>
 *   <li>С модом сбоку окна появляется пиксельное меню: ЛКМ +1, ПКМ −1, Shift+ЛКМ — вся стопка,
 *       Shift+ПКМ — сбросить; кнопки «Запросить», «Сбросить», «Забрать разрешённое».
 *       Выбор хранится на сервере, мод только показывает его и шлёт нажатия кнопок.</li>
 * </ul>
 */
final class ChestView implements Listener {

    static final class View implements InventoryHolder {
        final Block block;
        final UUID owner;
        final String ownerName;
        final String containerKey;
        /** слот → сколько штук хочет */
        final Map<Integer, Integer> selected = new LinkedHashMap<>();
        Inventory inv;
        boolean hadPass;

        View(Block block, UUID owner, String ownerName) {
            this.block = block;
            this.owner = owner;
            this.ownerName = ownerName;
            this.containerKey = containerKey(block);
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final PixelGuardPlugin plugin;
    private final Map<UUID, View> open = new HashMap<>();
    /** Последний открытый чужой контейнер — для /guard take без мода. */
    private final Map<UUID, View> last = new HashMap<>();
    private final Map<UUID, Long> hintAt = new HashMap<>();

    ChestView(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 10L, 10L);
    }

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

    // ------------------------------------------------------------------ открытие

    void open(Player p, Block b, UUID owner) {
        Inventory real = realInventory(b);
        if (real == null) return;
        View v = new View(b, owner, plugin.claims().name(owner));
        Component title = title(b, v.ownerName);
        Inventory inv;
        InventoryType t = real.getType();
        boolean rows = t == InventoryType.CHEST || t == InventoryType.BARREL || t == InventoryType.SHULKER_BOX
                || t == InventoryType.ENDER_CHEST || real.getSize() % 9 == 0 && real.getSize() <= 54 && t != InventoryType.DISPENSER
                && t != InventoryType.DROPPER && t != InventoryType.CRAFTER;
        try {
            inv = rows ? Bukkit.createInventory(v, Math.max(9, Math.min(54, real.getSize())), title)
                    : Bukkit.createInventory(v, t, title);
        } catch (Exception e) {
            int size = Math.max(9, Math.min(54, (real.getSize() + 8) / 9 * 9));
            inv = Bukkit.createInventory(v, size, title);
        }
        v.inv = inv;
        copy(real, inv);
        open.put(p.getUniqueId(), v);
        last.put(p.getUniqueId(), v);
        p.openInventory(inv);
        p.playSound(p.getLocation(), Sound.BLOCK_CHEST_LOCKED, 0.5f, 1.4f);
        Requests.Pass pass = plugin.requests().itemPass(p.getUniqueId(), v.containerKey);
        v.hadPass = pass != null;
        if (plugin.modLink().has(p)) {
            sendState(p, v);
        } else if (pass != null) {
            p.sendMessage(PixelGuardPlugin.color("&aВладелец разрешил вам взять предметы. ")
                    .append(Component.text("[Забрать разрешённое]", NamedTextColor.GREEN)
                            .clickEvent(ClickEvent.runCommand("/guard take"))));
        }
    }

    private static Component title(Block b, String owner) {
        Component what = null;
        BlockState st = b.getState(false);
        if (st instanceof Nameable n && n.customName() != null) what = n.customName();
        if (what == null) what = Component.translatable(b.getType().translationKey());
        return Component.text("🔒 ", NamedTextColor.DARK_GRAY).append(what.color(NamedTextColor.DARK_GRAY))
                .append(Component.text(" · " + owner, NamedTextColor.DARK_GRAY));
    }

    private static void copy(Inventory real, Inventory view) {
        int n = Math.min(real.getSize(), view.getSize());
        for (int i = 0; i < n; i++) {
            ItemStack it = real.getItem(i);
            ItemStack cur = view.getItem(i);
            if (it == null || it.getType().isAir()) {
                if (cur != null) view.setItem(i, null);
            } else if (cur == null || !cur.equals(it)) {
                view.setItem(i, it.clone());
            }
        }
    }

    /** Содержимое настоящего сундука могло поменяться (владелец доложил, воронка…) — обновляем копию. */
    private void refresh() {
        for (var it = open.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Player p = Bukkit.getPlayer(e.getKey());
            View v = e.getValue();
            if (p == null || p.getOpenInventory().getTopInventory().getHolder() != v) {
                it.remove();
                continue;
            }
            Inventory real = realInventory(v.block);
            UUID owner = plugin.claims().ownerAt(v.block);
            boolean far = p.getWorld() != v.block.getWorld()
                    || p.getLocation().distanceSquared(v.block.getLocation().add(0.5, 0.5, 0.5)) > 64;
            if (real == null || owner == null || !owner.equals(v.owner) || far) {
                it.remove();
                p.closeInventory();
                continue;
            }
            copy(real, v.inv);
            // выбор не должен быть больше, чем лежит в слоте
            boolean changed = v.selected.entrySet().removeIf(s -> {
                ItemStack st = real.getItem(s.getKey());
                if (st == null || st.getType().isAir()) return true;
                if (s.getValue() > st.getAmount()) s.setValue(st.getAmount());
                return false;
            });
            boolean pass = plugin.requests().itemPass(p.getUniqueId(), v.containerKey) != null;
            if (pass != v.hadPass) {
                v.hadPass = pass;
                changed = true;
            }
            if (changed && plugin.modLink().has(p)) sendState(p, v);
        }
    }

    // ------------------------------------------------------------------ клики

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof View v)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        if (raw < 0 || raw >= v.inv.getSize()) return;
        ItemStack it = v.inv.getItem(raw);
        if (it == null || it.getType().isAir()) return;
        if (!plugin.modLink().has(p)) {
            long now = System.currentTimeMillis();
            Long t = hintAt.get(p.getUniqueId());
            if (t != null && now - t < 3000) return;
            hintAt.put(p.getUniqueId(), now);
            String url = plugin.getConfig().getString("chest.mod-url", "https://yeamu.my.id/");
            p.sendMessage(PixelGuardPlugin.color(plugin.msg("chest-need-mod",
                            "&7Чтобы попросить предмет у владельца, скачайте мод &fPixelChest&7: "))
                    .append(Component.text("[скачать]", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(url))));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 1.0f);
            return;
        }
        int max = it.getAmount();
        int cur = v.selected.getOrDefault(raw, 0);
        ClickType ct = e.getClick();
        int next = switch (ct) {
            case SHIFT_LEFT -> max;
            case SHIFT_RIGHT -> 0;
            case RIGHT -> cur - 1;
            case LEFT, DOUBLE_CLICK -> cur + 1;
            default -> cur;
        };
        next = Math.max(0, Math.min(max, next));
        if (next == cur) return;
        if (next == 0) v.selected.remove(raw); else v.selected.put(raw, next);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.35f, next > cur ? 1.6f : 1.2f);
        sendState(p, v);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof View) e.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof View v)) return;
        if (open.get(e.getPlayer().getUniqueId()) == v) open.remove(e.getPlayer().getUniqueId());
        if (e.getPlayer() instanceof Player p && plugin.modLink().has(p)) {
            JsonObject o = new JsonObject();
            o.addProperty("type", "close");
            plugin.modLink().send(p, o);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        open.remove(id);
        last.remove(id);
        hintAt.remove(id);
    }

    // ------------------------------------------------------------------ кнопки мода

    /** Нажатие кнопки в боковом меню мода PixelChest. */
    void action(Player p, String name) {
        View v = open.get(p.getUniqueId());
        if (v == null || p.getOpenInventory().getTopInventory().getHolder() != v) return;
        switch (name) {
            case "request" -> {
                Inventory real = realInventory(v.block);
                if (real == null) return;
                List<Requests.Entry> items = new ArrayList<>();
                for (var s : v.selected.entrySet()) {
                    ItemStack st = real.getItem(s.getKey());
                    if (st == null || st.getType().isAir()) continue;
                    ItemStack proto = st.clone();
                    proto.setAmount(1);
                    boolean merged = false;
                    for (Requests.Entry en : items) {
                        if (en.proto.isSimilar(proto)) {
                            en.amount += Math.min(s.getValue(), st.getAmount());
                            merged = true;
                            break;
                        }
                    }
                    if (!merged) items.add(new Requests.Entry(proto, Math.min(s.getValue(), st.getAmount())));
                }
                if (items.isEmpty()) {
                    plugin.send(p, "&7Сначала выберите предметы: &fЛКМ &7по предмету.");
                    return;
                }
                plugin.requests().sendItemRequest(p, v.block, v.containerKey, v.owner, items);
                v.selected.clear();
                sendState(p, v);
            }
            case "clear" -> {
                v.selected.clear();
                sendState(p, v);
            }
            case "take" -> take(p, v);
            default -> { }
        }
    }

    /** /guard take — забрать разрешённое из последнего открытого чужого сундука (для игроков без мода). */
    void takeLast(Player p) {
        View v = last.get(p.getUniqueId());
        if (v == null) {
            plugin.send(p, "&7Сначала откройте сундук, на который есть разрешение.");
            return;
        }
        if (p.getWorld() != v.block.getWorld() || p.getLocation().distanceSquared(v.block.getLocation()) > 100) {
            plugin.send(p, "&7Подойдите к сундуку ближе.");
            return;
        }
        take(p, v);
    }

    private void take(Player p, View v) {
        Requests.Pass pass = plugin.requests().itemPass(p.getUniqueId(), v.containerKey);
        Inventory real = realInventory(v.block);
        if (pass == null || real == null) {
            plugin.send(p, "&7Разрешения на этот сундук нет или оно закончилось.");
            return;
        }
        p.closeInventory();
        plugin.requests().takeWithPass(p, pass, real);
    }

    private void sendState(Player p, View v) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "state");
        o.addProperty("owner", v.ownerName);
        o.addProperty("size", v.inv.getSize());
        JsonArray sel = new JsonArray();
        for (var s : v.selected.entrySet()) {
            JsonArray a = new JsonArray();
            a.add(s.getKey());
            a.add(s.getValue());
            sel.add(a);
        }
        o.add("selected", sel);
        Requests.Pass pass = plugin.requests().itemPass(p.getUniqueId(), v.containerKey);
        JsonArray pa = new JsonArray();
        if (pass != null) {
            for (Requests.Entry en : pass.items) {
                JsonObject x = new JsonObject();
                x.addProperty("name", Names.of(en.proto));
                x.addProperty("id", en.proto.getType().getKey().toString());
                x.addProperty("amount", en.amount);
                pa.add(x);
            }
            o.addProperty("passLeft", Requests.left(pass.until));
        }
        o.add("pass", pa);
        o.addProperty("pending", plugin.requests().hasPending(p.getUniqueId(), v.containerKey));
        plugin.modLink().send(p, o);
    }

    /** Владелец ответил на запрос — обновить меню, если игрок сейчас смотрит в сундук. */
    void refreshFor(UUID id) {
        View v = open.get(id);
        Player p = Bukkit.getPlayer(id);
        if (v != null && p != null) sendState(p, v);
    }

    void closeAll() {
        for (UUID id : new ArrayList<>(open.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.closeInventory();
        }
        open.clear();
    }
}
