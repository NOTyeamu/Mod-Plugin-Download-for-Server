package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelBanner;
import my.yeamu.pixelui.paper.api.PixelButtonStyle;
import my.yeamu.pixelui.paper.api.PixelIcon;
import my.yeamu.pixelui.paper.api.PixelMenu;
import my.yeamu.pixelui.paper.api.PixelNotification;
import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelPrompt;
import my.yeamu.pixelui.paper.api.PixelTheme;
import my.yeamu.pixelui.paper.api.PixelItem;
import my.yeamu.pixelui.paper.api.PixelUI;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Запросы доступа:
 * <ul>
 *   <li>на предметы из сундука — владелец видит, что и сколько возьмут и сколько останется; разрешение разовое;</li>
 *   <li>на стройку на N минут — временный полный доступ к территории.</li>
 * </ul>
 */
final class Requests implements Listener {

    static final class Entry {
        final ItemStack proto;
        int amount;

        Entry(ItemStack proto, int amount) {
            this.proto = proto;
            this.amount = amount;
        }
    }

    static final class ItemRequest {
        final int id;
        final UUID requester;
        final UUID owner;
        final String world;
        final int x, y, z;
        final String containerKey;
        final List<Entry> items;
        final long created = System.currentTimeMillis();

        ItemRequest(int id, UUID requester, UUID owner, Block b, String containerKey, List<Entry> items) {
            this.id = id;
            this.requester = requester;
            this.owner = owner;
            this.world = b.getWorld().getName();
            this.x = b.getX();
            this.y = b.getY();
            this.z = b.getZ();
            this.containerKey = containerKey;
            this.items = items;
        }

        Block block() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : w.getBlockAt(x, y, z);
        }
    }

    /** Разовое разрешение забрать предметы из конкретного контейнера. */
    static final class Pass {
        final UUID owner;
        final String containerKey;
        final List<Entry> items;
        final long until;

        Pass(UUID owner, String containerKey, List<Entry> items, long until) {
            this.owner = owner;
            this.containerKey = containerKey;
            this.items = items;
            this.until = until;
        }
    }

    private final PixelGuardPlugin plugin;
    private int nextId = 1;
    private final Map<Integer, ItemRequest> pending = new LinkedHashMap<>();
    /** requester → (containerKey → pass) */
    private final Map<UUID, Map<String, Pass>> itemPasses = new HashMap<>();
    /** requester → (owner → до какого времени можно строить) */
    private final Map<UUID, Map<UUID, Long>> buildPasses = new HashMap<>();
    /** ожидающие ответа запросы стройки: requester → owner */
    private final Map<UUID, UUID> buildAsks = new HashMap<>();
    private final Map<String, Long> cooldown = new HashMap<>();

    Requests(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    // ------------------------------------------------------------------ проверки

    boolean hasBuildPass(UUID requester, UUID owner) {
        Map<UUID, Long> m = buildPasses.get(requester);
        if (m == null) return false;
        Long until = m.get(owner);
        return until != null && until > System.currentTimeMillis();
    }

    Pass itemPass(UUID requester, String containerKey) {
        Map<String, Pass> m = itemPasses.get(requester);
        if (m == null) return null;
        Pass p = m.get(containerKey);
        if (p == null || p.until < System.currentTimeMillis()) return null;
        return p;
    }

    /** Есть ли у игрока неотвеченный запрос по этому сундуку. */
    boolean hasPending(UUID requester, String containerKey) {
        for (ItemRequest r : pending.values())
            if (r.requester.equals(requester) && r.containerKey.equals(containerKey)) return true;
        return false;
    }

    List<ItemRequest> pendingFor(UUID owner) {
        List<ItemRequest> list = new ArrayList<>();
        for (ItemRequest r : pending.values()) if (r.owner.equals(owner)) list.add(r);
        return list;
    }

    static String left(long until) {
        long s = Math.max(0, (until - System.currentTimeMillis()) / 1000);
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    private boolean onCooldown(Player p, UUID owner, String kind) {
        String k = p.getUniqueId() + ":" + owner + ":" + kind;
        long now = System.currentTimeMillis();
        long cd = plugin.getConfig().getLong("requests.cooldown-seconds", 20) * 1000L;
        Long last = cooldown.get(k);
        if (last != null && now - last < cd) {
            notify(p, PixelTheme.WARNING, PixelIcon.HOURGLASS, "&eПодождите",
                    "&7Новый запрос можно отправить через &f" + ((cd - (now - last)) / 1000 + 1) + " сек.");
            return true;
        }
        cooldown.put(k, now);
        return false;
    }

    // ------------------------------------------------------------------ запрос предметов

    void sendItemRequest(Player p, Block container, String containerKey, UUID owner, List<Entry> items) {
        if (onCooldown(p, owner, "items")) return;
        // Один активный запрос на контейнер от игрока — старый заменяем
        pending.values().removeIf(r -> r.requester.equals(p.getUniqueId()) && r.containerKey.equals(containerKey));
        ItemRequest r = new ItemRequest(nextId++, p.getUniqueId(), owner, container, containerKey, items);
        pending.put(r.id, r);

        Player o = Bukkit.getPlayer(owner);
        notify(p, PixelTheme.INFO, PixelIcon.MAIL, "&bЗапрос отправлен",
                "&7Владелец &f" + Claims.name(owner) + (o != null ? " &7получил уведомление." : " &7не в сети — увидит, когда зайдёт."));
        if (o != null && AuthHook.authed(o)) askOwner(o, r);
    }

    /** Строки-предметы для вопроса и меню: картинка, сколько просит и сколько останется (название — на языке игрока). */
    private List<PixelItem> items(ItemRequest r, int limit) {
        Inventory real = realInv(r);
        List<PixelItem> out = new ArrayList<>();
        for (Entry e : r.items) {
            if (out.size() >= limit) break;
            int have = real == null ? 0 : count(real, e.proto);
            int after = Math.max(0, have - e.amount);
            String note = have < e.amount
                    ? "&8(в сундуке &c" + have + "&8)"
                    : "&8(в сундуке " + have + " → останется &7" + after + "&8)";
            out.add(PixelItem.of(e.proto, e.amount, note).label(Names.of(e.proto)));
        }
        return out;
    }

    private String more(ItemRequest r, int limit) {
        return r.items.size() > limit ? "\n&7…и ещё " + (r.items.size() - limit) + " вид(а) — подробнее в &f/guard requests" : "";
    }

    private void askOwner(Player o, ItemRequest r) {
        String who = Claims.name(r.requester);
        int total = r.items.stream().mapToInt(e -> e.amount).sum();
        o.playSound(o.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.8f, 1.3f);
        PixelPrompt.builder("pg-req-" + r.id)
                .question("&e" + who + " &fпросит взять из вашего сундука:")
                .text("&7Всего " + total + " шт. · сундук " + r.x + " " + r.y + " " + r.z + more(r, 6))
                .items(items(r, 6))
                .icon(PixelIcon.CHEST)
                .theme(plugin.theme())
                .position(PixelPosition.TOP_CENTER)
                .yesLabel("Разрешить")
                .noLabel("Отказать")
                .timerBar(true)
                .timeout(plugin.getConfig().getLong("requests.prompt-seconds", 45) * 1000L)
                .onYes(pl -> approve(pl, r.id))
                .onNo(pl -> deny(pl, r.id))
                .onTimeout(pl -> notify(pl, PixelTheme.INFO, PixelIcon.MAIL, "&bЗапрос ждёт ответа",
                        "&7Откройте &f/guard requests&7, чтобы ответить."))
                .send(o);
    }

    void approve(Player owner, int id) {
        ItemRequest r = pending.remove(id);
        if (r == null || !r.owner.equals(owner.getUniqueId())) {
            notify(owner, PixelTheme.WARNING, PixelIcon.WARN, "&eЗапрос не найден", "&7Возможно, он устарел.");
            return;
        }
        PixelUI.cancelPrompt(owner, "pg-req-" + id);
        long until = System.currentTimeMillis() + plugin.getConfig().getLong("requests.pass-minutes", 10) * 60_000L;
        itemPasses.computeIfAbsent(r.requester, k -> new HashMap<>())
                .put(r.containerKey, new Pass(r.owner, r.containerKey, r.items, until));
        notify(owner, PixelTheme.SUCCESS, PixelIcon.CHECK, "&aРазрешено",
                "&f" + Claims.name(r.requester) + " &7может один раз забрать выбранное.");
        Player req = Bukkit.getPlayer(r.requester);
        if (req != null) {
            req.playSound(req.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.6f);
            notify(req, PixelTheme.SUCCESS, PixelIcon.UNLOCK, "&aДоступ разрешён!",
                    "&f" + owner.getName() + " &7разрешил забрать предметы.\n&7Откройте сундук и нажмите &a«Забрать»&7.\n&8Действует " + left(until));
        }
        plugin.chests().refreshFor(r.requester);
    }

    void deny(Player owner, int id) {
        ItemRequest r = pending.remove(id);
        if (r == null) return;
        PixelUI.cancelPrompt(owner, "pg-req-" + id);
        notify(owner, PixelTheme.ERROR, PixelIcon.CROSS, "&cОтказано", "&7Запрос &f" + Claims.name(r.requester) + " &7отклонён.");
        Player req = Bukkit.getPlayer(r.requester);
        if (req != null) {
            req.playSound(req.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1f);
            notify(req, PixelTheme.ERROR, PixelIcon.LOCK, "&cВ доступе отказано", "&f" + owner.getName() + " &7не разрешил взять предметы.");
        }
        plugin.chests().refreshFor(r.requester);
    }

    /** Забрать по разовому разрешению: ровно разрешённое (или меньше, если в сундуке уже нет). */
    void takeWithPass(Player p, Pass pass, Inventory real) {
        Map<String, Pass> m = itemPasses.get(p.getUniqueId());
        if (m != null) m.remove(pass.containerKey);
        StringBuilder took = new StringBuilder();
        int total = 0;
        for (Entry e : pass.items) {
            int need = e.amount;
            int got = 0;
            for (int i = 0; i < real.getSize() && need > 0; i++) {
                ItemStack it = real.getItem(i);
                if (it == null || !it.isSimilar(e.proto)) continue;
                int t = Math.min(need, it.getAmount());
                ItemStack give = it.clone();
                give.setAmount(t);
                it.setAmount(it.getAmount() - t);
                real.setItem(i, it.getAmount() <= 0 ? null : it);
                need -= t;
                got += t;
                for (ItemStack over : p.getInventory().addItem(give).values()) p.getWorld().dropItem(p.getLocation(), over).setThrower(p.getUniqueId());
            }
            if (got > 0) {
                total += got;
                if (took.length() > 0) took.append('\n');
                took.append("&f").append(got).append("× ").append(Names.of(e.proto))
                    .append(" &8· осталось &7").append(count(real, e.proto));
            }
        }
        if (total == 0) {
            notify(p, PixelTheme.WARNING, PixelIcon.WARN, "&eПусто", "&7Разрешённых предметов в сундуке уже нет. Разрешение потрачено.");
            return;
        }
        p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.1f);
        notify(p, PixelTheme.SUCCESS, PixelIcon.BAG, "&aВы забрали", took.toString());
        Player o = Bukkit.getPlayer(pass.owner);
        if (o != null) {
            notify(o, PixelTheme.INFO, PixelIcon.CHEST, "&b" + p.getName() + " &fвзял из сундука", took.toString());
        }
    }

    private Inventory realInv(ItemRequest r) {
        Block b = r.block();
        return b == null ? null : ChestView.realInventory(b);
    }

    static int count(Inventory inv, ItemStack proto) {
        int n = 0;
        for (ItemStack it : inv.getContents()) if (it != null && it.isSimilar(proto)) n += it.getAmount();
        return n;
    }

    // ------------------------------------------------------------------ запрос стройки

    void sendBuildRequest(Player p, UUID owner, int minutes) {
        if (hasBuildPass(p.getUniqueId(), owner)) {
            notify(p, PixelTheme.INFO, PixelIcon.PICKAXE, "&bДоступ уже есть", "&7Осталось &f" + left(buildPasses.get(p.getUniqueId()).get(owner)));
            return;
        }
        Player o = Bukkit.getPlayer(owner);
        if (o == null) {
            notify(p, PixelTheme.WARNING, PixelIcon.USER, "&eВладелец не в сети", "&7Стройку можно попросить, только когда &f" + Claims.name(owner) + " &7в игре.");
            return;
        }
        if (onCooldown(p, owner, "build")) return;
        buildAsks.put(p.getUniqueId(), owner);
        notify(p, PixelTheme.INFO, PixelIcon.MAIL, "&bЗапрос отправлен", "&7Ждём ответа &f" + o.getName() + "&7…");
        o.playSound(o.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.8f, 1.1f);
        UUID rid = p.getUniqueId();
        String name = p.getName();
        PixelPrompt.builder("pg-build-" + rid)
                .question("&e" + name + " &fпросит строить")
                .text("&7Ломать и ставить блоки на вашей территории\n&7на &f" + minutes + " мин&7. Потом доступ закроется сам.")
                .icon(PixelIcon.PICKAXE)
                .theme(plugin.theme())
                .yesLabel("Разрешить")
                .noLabel("Отказать")
                .timerBar(true)
                .timeout(plugin.getConfig().getLong("requests.prompt-seconds", 45) * 1000L)
                .onYes(pl -> {
                    buildAsks.remove(rid);
                    long until = System.currentTimeMillis() + minutes * 60_000L;
                    buildPasses.computeIfAbsent(rid, k -> new HashMap<>()).put(pl.getUniqueId(), until);
                    notify(pl, PixelTheme.SUCCESS, PixelIcon.CHECK, "&aРазрешено", "&f" + name + " &7может строить " + minutes + " мин.");
                    Player req = Bukkit.getPlayer(rid);
                    if (req != null) {
                        req.playSound(req.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.4f);
                        notify(req, PixelTheme.SUCCESS, PixelIcon.PICKAXE, "&aМожно строить!",
                                "&f" + pl.getName() + " &7разрешил стройку на &f" + minutes + " мин&7.");
                    }
                })
                .onNo(pl -> {
                    buildAsks.remove(rid);
                    Player req = Bukkit.getPlayer(rid);
                    if (req != null) notify(req, PixelTheme.ERROR, PixelIcon.LOCK, "&cОтказано", "&f" + pl.getName() + " &7не разрешил стройку.");
                })
                .onTimeout(pl -> {
                    buildAsks.remove(rid);
                    Player req = Bukkit.getPlayer(rid);
                    if (req != null) notify(req, PixelTheme.WARNING, PixelIcon.HOURGLASS, "&eНет ответа", "&7Владелец не ответил. Попробуйте позже.");
                })
                .send(o);
    }

    void revokeBuild(UUID owner, UUID who) {
        Map<UUID, Long> m = buildPasses.get(who);
        if (m != null) m.remove(owner);
    }

    // ------------------------------------------------------------------ меню владельца

    void openInbox(Player o) {
        List<ItemRequest> list = pendingFor(o.getUniqueId());
        PixelMenu.Builder b = PixelMenu.builder("pg-inbox")
                .title("Запросы доступа")
                .icon(PixelIcon.MAIL)
                .theme(plugin.theme())
                .width(260);
        if (list.isEmpty()) {
            b.line("&7Новых запросов нет.");
        } else {
            b.line("&7Нажмите на запрос, чтобы увидеть подробности.");
        }
        int i = 0;
        for (ItemRequest r : list) {
            if (i++ >= 8) break;
            int n = r.items.stream().mapToInt(e -> e.amount).sum();
            String icon = r.items.isEmpty() ? PixelIcon.CHEST : PixelIcon.item(r.items.get(0).proto.getType());
            b.button("req-" + r.id, Claims.name(r.requester) + " · " + n + " шт.", bb -> bb.icon(icon)
                    .tooltip("&7" + r.items.size() + " вид(ов) · ждёт " + Math.max(1, (System.currentTimeMillis() - r.created) / 60_000L) + " мин")
                    .onClick(pl -> openDetails(pl, r.id)));
        }
        b.button("close", "Закрыть", bb -> bb.icon(PixelIcon.CROSS).closes());
        b.open(o);
    }

    void openDetails(Player o, int id) {
        ItemRequest r = pending.get(id);
        if (r == null) {
            openInbox(o);
            return;
        }
        PixelMenu.Builder b = PixelMenu.builder("pg-req-" + id)
                .title(Claims.name(r.requester) + " просит")
                .icon(PixelIcon.CHEST)
                .theme(plugin.theme())
                .width(320)
                .columns(2);
        b.line("&7Хочет взять из вашего сундука:");
        for (PixelItem it : items(r, 12)) b.item(it);
        if (r.items.size() > 12) b.line("&8…и ещё " + (r.items.size() - 12));
        b.line("&8Сундук: " + r.x + " " + r.y + " " + r.z + " · разрешение разовое");
        b.button("yes", "Разрешить", bb -> bb.icon(PixelIcon.CHECK).style(PixelButtonStyle.SUCCESS).closes().onClick(pl -> approve(pl, id)));
        b.button("no", "Отказать", bb -> bb.icon(PixelIcon.CROSS).style(PixelButtonStyle.DANGER).closes().onClick(pl -> deny(pl, id)));
        b.button("back", "Назад", bb -> bb.icon(PixelIcon.ARROW_LEFT).onClick(this::openInbox));
        b.open(o);
    }

    // ------------------------------------------------------------------ таймеры и вход

    private void tick() {
        long now = System.currentTimeMillis();
        long expire = plugin.getConfig().getLong("requests.expire-minutes", 30) * 60_000L;
        for (Iterator<ItemRequest> it = pending.values().iterator(); it.hasNext(); ) {
            ItemRequest r = it.next();
            if (now - r.created > expire) {
                it.remove();
                Player req = Bukkit.getPlayer(r.requester);
                if (req != null) notify(req, PixelTheme.WARNING, PixelIcon.HOURGLASS, "&eЗапрос устарел",
                        "&f" + Claims.name(r.owner) + " &7не ответил. Можно запросить снова.");
            }
        }
        for (Map<String, Pass> m : itemPasses.values()) m.values().removeIf(p -> p.until < now);
        itemPasses.values().removeIf(Map::isEmpty);

        // Плашка с таймером временной стройки
        for (var e : buildPasses.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            for (Iterator<Map.Entry<UUID, Long>> it = e.getValue().entrySet().iterator(); it.hasNext(); ) {
                var pe = it.next();
                long ms = pe.getValue() - now;
                if (ms <= 0) {
                    it.remove();
                    if (p != null) {
                        PixelUI.removeBanner(p, "pg-build");
                        notify(p, PixelTheme.WARNING, PixelIcon.CLOCK, "&eВремя вышло", "&7Доступ к стройке у &f" + Claims.name(pe.getKey()) + " &7закрыт.");
                    }
                    continue;
                }
                if (p == null) continue;
                UUID here = plugin.claims().ownerAt(p.getLocation());
                if (pe.getKey().equals(here)) {
                    long total = Math.max(ms, 60_000L);
                    PixelBanner.builder("pg-build")
                            .text("&aСтройка у &f" + Claims.name(pe.getKey()) + " &8· &f" + left(pe.getValue()))
                            .icon(PixelIcon.PICKAXE)
                            .theme(PixelTheme.SUCCESS)
                            .position(PixelPosition.BOTTOM_CENTER)
                            .duration(1600)
                            .progress(Math.min(1f, ms / (float) total))
                            .send(p);
                }
            }
        }
        buildPasses.values().removeIf(Map::isEmpty);
        cooldown.values().removeIf(t -> now - t > 600_000L);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        // Ждём входа в аккаунт (PixelAuth): вопросы поверх окна входа ломали логин
        new org.bukkit.scheduler.BukkitRunnable() {
            int waited;

            @Override
            public void run() {
                if (!p.isOnline() || ++waited > 600) {
                    cancel();
                    return;
                }
                if (!AuthHook.authed(p)) return;
                cancel();
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (!p.isOnline()) return;
                    List<ItemRequest> list = pendingFor(p.getUniqueId());
                    if (list.isEmpty()) return;
                    Requests.this.notify(p, PixelTheme.INFO, PixelIcon.MAIL, "&bЗапросы доступа: &f" + list.size(),
                            "&7Пока вас не было, игроки просили предметы.\n&7Ответьте здесь или в &f/guard requests&7.");
                    for (ItemRequest r : list) askOwner(p, r);
                }, 40L);
            }
        }.runTaskTimer(plugin, 60L, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        buildAsks.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ UI

    void notify(Player p, PixelTheme theme, String icon, String title, String text) {
        PixelNotification.builder()
                .title(title)
                .text(text)
                .icon(icon)
                .theme(theme)
                .position(plugin.position())
                .duration(6000)
                .send(p);
    }

}
