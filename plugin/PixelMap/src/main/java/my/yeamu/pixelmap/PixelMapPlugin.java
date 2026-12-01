package my.yeamu.pixelmap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import my.yeamu.pixelui.paper.api.PixelNotification;
import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelTheme;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * PixelMap — серверная часть карты. Хранит точки игроков (свои и публичные), телепортирует по ним,
 * отдаёт открытой карте позиции игроков и тайлы мест, где игрок ещё не был.
 * Мод работает только после «welcome» от этого плагина — на серверах без него карта не откроется.
 */
public final class PixelMapPlugin extends JavaPlugin implements Listener, PluginMessageListener {

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Map<String, Point> points = new LinkedHashMap<>();
    private final Set<UUID> ready = new HashSet<>();
    private final Set<UUID> open = new HashSet<>();
    private final Map<UUID, Long> lastTp = new HashMap<>();
    private Link link;
    private Tiles tiles;
    private File file;
    private int playersTask = -1;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        link = new Link(this);
        tiles = new Tiles(this);
        file = new File(getDataFolder(), "points.json");
        load();
        getServer().getMessenger().registerOutgoingPluginChannel(this, Link.CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, Link.CHANNEL, this);
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, tiles::tick, 1, 1);
        schedulePlayers();
        getLogger().info("PixelMap: точек " + points.size());
    }

    @Override
    public void onDisable() {
        saveNow();
    }

    Link link() {
        return link;
    }

    private void schedulePlayers() {
        if (playersTask != -1) Bukkit.getScheduler().cancelTask(playersTask);
        int every = Math.max(2, getConfig().getInt("players.interval-ticks", 10));
        playersTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (UUID id : open) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) sendPlayers(p);
            }
        }, every, every).getTaskId();
    }

    // ------------------------------------------------------------------ хранение

    private void load() {
        points.clear();
        if (!file.exists()) return;
        try (Reader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            List<Point> list = gson.fromJson(r, new TypeToken<List<Point>>() {}.getType());
            if (list != null) for (Point p : list) if (p != null && p.id != null) points.put(p.id, p);
        } catch (Exception e) {
            getLogger().warning("Не прочитан points.json: " + e.getMessage());
        }
    }

    private void saveAsync() {
        String json = gson.toJson(new ArrayList<>(points.values()));
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> write(json));
    }

    private void saveNow() {
        write(gson.toJson(new ArrayList<>(points.values())));
    }

    private synchronized void write(String json) {
        try {
            getDataFolder().mkdirs();
            File tmp = new File(getDataFolder(), "points.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp.toPath(), StandardCharsets.UTF_8)) {
                w.write(json);
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            getLogger().warning("Не сохранён points.json: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ доступ

    private boolean allowed(Player p) {
        return p.hasPermission("pixelmap.use")
                && !getConfig().getStringList("disabled-worlds").contains(p.getWorld().getName());
    }

    private boolean canEdit(Player p, Point pt) {
        return p.getUniqueId().toString().equals(pt.owner) || p.hasPermission("pixelmap.admin");
    }

    private boolean visible(Player p, Point pt) {
        return pt.pub || p.getUniqueId().toString().equals(pt.owner);
    }

    // ------------------------------------------------------------------ сообщения от мода

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] data) {
        if (!Link.CHANNEL.equals(channel)) return;
        JsonObject o = Link.decode(data);
        if (o == null || !o.has("t")) return;
        String t = o.get("t").getAsString();
        if (t.equals("hello")) {
            if (!ready.contains(p.getUniqueId()))
                getLogger().info("PixelMap: мод карты у " + p.getName() + " (" + str(o, "v") + ")");
            hello(p);
            return;
        }
        if (!ready.contains(p.getUniqueId()) || !allowed(p)) return;
        switch (t) {
            case "open" -> {
                open.add(p.getUniqueId());
                sendPoints(p);
                sendPlayers(p);
            }
            case "close" -> {
                open.remove(p.getUniqueId());
                tiles.cancel(p.getUniqueId());
            }
            case "save" -> save(p, o.getAsJsonObject("p"));
            case "delete" -> delete(p, str(o, "id"));
            case "tp" -> teleport(p, str(o, "id"));
            case "tiles" -> {
                if (o.has("c") && o.get("c").isJsonArray()) tiles.request(p, str(o, "w"), o.getAsJsonArray("c"));
            }
            default -> {
            }
        }
    }

    private static String str(JsonObject o, String k) {
        return o != null && o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    /** Игроки, приславшие hello до того, как сервер узнал, что их клиент слушает канал. */
    private final Set<UUID> pending = new HashSet<>();

    /**
     * Мод может поздороваться раньше, чем Paper обработает регистрацию канала клиентом, —
     * тогда ответ молча теряется. Помечаем канал вручную (CraftPlayer#addChannel) и ждём регистрации.
     */
    private boolean ensureChannel(Player p) {
        if (p.getListeningPluginChannels().contains(Link.CHANNEL)) return true;
        try {
            p.getClass().getMethod("addChannel", String.class).invoke(p, Link.CHANNEL);
        } catch (Throwable ignored) {
            // нет такого метода — дождёмся PlayerRegisterChannelEvent
        }
        return p.getListeningPluginChannels().contains(Link.CHANNEL);
    }

    @EventHandler
    public void onRegisterChannel(PlayerRegisterChannelEvent e) {
        if (Link.CHANNEL.equals(e.getChannel()) && pending.remove(e.getPlayer().getUniqueId())) hello(e.getPlayer());
    }

    private void hello(Player p) {
        if (!ensureChannel(p)) {
            pending.add(p.getUniqueId());
            return;
        }
        pending.remove(p.getUniqueId());
        if (!allowed(p)) {
            ready.remove(p.getUniqueId());
            JsonObject o = new JsonObject();
            o.addProperty("t", "deny");
            o.addProperty("reason", p.hasPermission("pixelmap.use") ? "В этом мире карта выключена" : "Нет права на карту");
            link.send(p, o);
            return;
        }
        ready.add(p.getUniqueId());
        welcome(p);
        sendPoints(p);
    }

    private void welcome(Player p) {
        World w = p.getWorld();
        JsonObject o = new JsonObject();
        o.addProperty("t", "welcome");
        o.addProperty("v", getPluginMeta().getVersion());
        JsonObject wo = new JsonObject();
        wo.addProperty("name", w.getName());
        wo.addProperty("env", w.getEnvironment().name().toLowerCase());
        wo.addProperty("minY", w.getMinHeight());
        wo.addProperty("maxY", w.getMaxHeight());
        o.add("world", wo);
        o.addProperty("tp", getConfig().getBoolean("teleport.enabled", true) && p.hasPermission("pixelmap.teleport"));
        o.addProperty("pub", p.hasPermission("pixelmap.public"));
        o.addProperty("admin", p.hasPermission("pixelmap.admin"));
        o.addProperty("tiles", getConfig().getBoolean("tiles.enabled", true));
        o.addProperty("maxName", getConfig().getInt("points.max-name-length", 32));
        link.send(p, o);
    }

    void sendPoints(Player p) {
        JsonArray arr = new JsonArray();
        for (Point pt : points.values())
            if (visible(p, pt)) arr.add(pt.toJson(p.getUniqueId().toString().equals(pt.owner), canEdit(p, pt)));
        JsonObject o = new JsonObject();
        o.addProperty("t", "points");
        o.add("list", arr);
        link.send(p, o);
    }

    /** После изменения: владельцу — всегда, остальным — если точка публичная (или была ей). */
    private void broadcastPoints(Point pt, boolean wasPublic) {
        for (UUID id : ready) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            if (pt.pub || wasPublic || p.getUniqueId().toString().equals(pt.owner)) sendPoints(p);
        }
    }

    private void sendPlayers(Player viewer) {
        JsonObject o = new JsonObject();
        o.addProperty("t", "players");
        o.addProperty("w", viewer.getWorld().getName());
        JsonArray arr = new JsonArray();
        if (getConfig().getBoolean("players.show", true)) {
            boolean hideSpec = getConfig().getBoolean("players.hide-spectators", true);
            boolean hideInv = getConfig().getBoolean("players.hide-invisible", true);
            for (Player p : viewer.getWorld().getPlayers()) {
                if (p.equals(viewer)) continue;
                if (hideSpec && p.getGameMode() == GameMode.SPECTATOR) continue;
                if (hideInv && p.hasPotionEffect(PotionEffectType.INVISIBILITY)) continue;
                if (!viewer.canSee(p)) continue;
                Location l = p.getLocation();
                JsonObject e = new JsonObject();
                e.addProperty("id", p.getUniqueId().toString());
                e.addProperty("n", p.getName());
                e.addProperty("x", Math.round(l.getX() * 10) / 10.0);
                e.addProperty("y", Math.round(l.getY() * 10) / 10.0);
                e.addProperty("z", Math.round(l.getZ() * 10) / 10.0);
                e.addProperty("yaw", Math.round(l.getYaw()));
                arr.add(e);
            }
        }
        o.add("list", arr);
        link.send(viewer, o);
    }

    // ------------------------------------------------------------------ точки

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").replaceAll("\\p{Cntrl}", "").trim();
    }

    private void save(Player p, JsonObject in) {
        if (in == null) return;
        String id = str(in, "id");
        Point old = id.isEmpty() ? null : points.get(id);
        if (old != null && !canEdit(p, old)) {
            error(p, "Это не ваша точка");
            return;
        }
        String uid = p.getUniqueId().toString();
        int maxName = Math.max(4, getConfig().getInt("points.max-name-length", 32));
        String name = clean(str(in, "name"));
        if (name.isEmpty()) name = "Точка";
        if (name.length() > maxName) name = name.substring(0, maxName);
        String worldName = str(in, "world");
        World w = Bukkit.getWorld(worldName);
        if (w == null) w = p.getWorld();
        int x, y, z;
        boolean surface;
        try {
            x = in.get("x").getAsInt();
            z = in.get("z").getAsInt();
            surface = in.has("surface") && in.get("surface").getAsBoolean();
            y = in.has("y") && !in.get("y").isJsonNull() ? in.get("y").getAsInt() : 64;
        } catch (Exception e) {
            error(p, "Неверные координаты");
            return;
        }
        if (Math.abs(x) > 29_999_000 || Math.abs(z) > 29_999_000) {
            error(p, "Координаты за краем мира");
            return;
        }
        y = Math.max(w.getMinHeight(), Math.min(w.getMaxHeight(), y));
        boolean pub = in.has("pub") && in.get("pub").getAsBoolean();
        boolean wasPublic = old != null && old.pub;
        if (pub && !wasPublic) {
            if (!p.hasPermission("pixelmap.public")) {
                error(p, "Нет права на публичные точки");
                return;
            }
            String owner = old != null ? old.owner : uid;
            long n = points.values().stream().filter(q -> q.pub && owner.equals(q.owner)).count();
            if (n >= getConfig().getInt("points.max-public-per-player", 10) && !p.hasPermission("pixelmap.admin")) {
                error(p, "Публичных точек уже " + n + " — это максимум");
                return;
            }
        }
        Point pt = old;
        if (pt == null) {
            long n = points.values().stream().filter(q -> uid.equals(q.owner)).count();
            if (n >= getConfig().getInt("points.max-per-player", 100) && !p.hasPermission("pixelmap.admin")) {
                error(p, "Точек уже " + n + " — это максимум, удалите ненужные");
                return;
            }
            pt = new Point();
            pt.id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            pt.owner = uid;
            pt.ownerName = p.getName();
            pt.created = System.currentTimeMillis();
        }
        pt.name = name;
        pt.world = w.getName();
        pt.x = x;
        pt.y = y;
        pt.z = z;
        pt.surface = surface;
        pt.pub = pub;
        try {
            pt.color = in.get("color").getAsInt() & 0xFFFFFF;
        } catch (Exception ignored) {
        }
        String icon = "pin";
        try {
            if (in.has("icon")) icon = in.get("icon").getAsString();
        } catch (Exception ignored) {
        }
        pt.icon = icon != null && icon.matches("[a-z0-9_]{1,24}") ? icon : "pin";
        points.put(pt.id, pt);
        saveAsync();
        broadcastPoints(pt, wasPublic);
    }

    private void delete(Player p, String id) {
        Point pt = points.get(id);
        if (pt == null) return;
        if (!canEdit(p, pt)) {
            error(p, "Это не ваша точка");
            return;
        }
        points.remove(id);
        saveAsync();
        broadcastPoints(pt, pt.pub);
    }

    // ------------------------------------------------------------------ телепорт

    private void teleport(Player p, String id) {
        Point pt = points.get(id);
        if (pt == null || !visible(p, pt)) {
            getLogger().info("Телепорт " + p.getName() + ": точка " + id + " не найдена или недоступна");
            error(p, "Точка не найдена — откройте карту заново");
            return;
        }
        getLogger().info("Телепорт " + p.getName() + " → «" + pt.name + "» (" + pt.world + " " + pt.x + " " + pt.y + " " + pt.z
                + "), сейчас в " + p.getWorld().getName());
        if (!getConfig().getBoolean("teleport.enabled", true) || !p.hasPermission("pixelmap.teleport")) {
            error(p, "Телепорт по точкам выключен");
            return;
        }
        World w = Bukkit.getWorld(pt.world);
        if (w == null) {
            error(p, "Мир «" + pt.world + "» не найден");
            return;
        }
        if (!w.equals(p.getWorld()) && !getConfig().getBoolean("teleport.cross-world", true)) {
            error(p, "Сначала перейдите в мир точки");
            return;
        }
        if (getConfig().getStringList("disabled-worlds").contains(w.getName())) {
            error(p, "В том мире карта выключена");
            return;
        }
        long cd = getConfig().getLong("teleport.cooldown-seconds", 15) * 1000L;
        long left = lastTp.getOrDefault(p.getUniqueId(), 0L) + cd - System.currentTimeMillis();
        if (left > 0 && !p.hasPermission("pixelmap.cooldown.bypass")) {
            error(p, "Телепорт будет доступен через " + ((left + 999) / 1000) + " с");
            return;
        }
        lastTp.put(p.getUniqueId(), System.currentTimeMillis());
        float yaw = p.getLocation().getYaw(), pitch = p.getLocation().getPitch();
        UUID pid = p.getUniqueId();
        // Чанк цели грузим асинхронно, а сам телепорт (в том числе в другой мир) — всегда в главном потоке
        // обычным teleport(): так переход Обычный мир ⇄ Незер ⇄ Энд работает надёжно, а ошибки не теряются.
        w.getChunkAtAsync(pt.x >> 4, pt.z >> 4).whenComplete((ch, err) -> Bukkit.getScheduler().runTask(this, () -> {
            Player pl = Bukkit.getPlayer(pid);
            if (pl == null || !pl.isOnline()) return;
            if (err != null) {
                getLogger().warning("Телепорт " + pl.getName() + " → " + pt.name + ": чанк не загружен: " + err);
                lastTp.remove(pid);
                error(pl, "Телепорт не удался: чанк не загрузился");
                return;
            }
            try {
                Location to;
                if (pt.surface) {
                    to = surface(w, pt.x, pt.z);
                    if (to == null) {
                        lastTp.remove(pid);
                        error(pl, "Там нет земли — телепорт отменён");
                        return;
                    }
                } else {
                    to = new Location(w, pt.x + 0.5, pt.y, pt.z + 0.5);
                }
                to.setYaw(yaw);
                to.setPitch(pitch);
                if (pl.isInsideVehicle()) pl.leaveVehicle();
                if (pl.isSleeping()) pl.wakeup(false);
                boolean ok = pl.teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN);
                if (ok && pl.getWorld().equals(w)) {
                    pl.setFallDistance(0);
                    getLogger().info("Телепорт " + pl.getName() + " → «" + pt.name + "» выполнен");
                    toast(pl, PixelTheme.SUCCESS, "compass", "Телепорт", pt.name);
                } else {
                    lastTp.remove(pid);
                    getLogger().warning("Телепорт " + pl.getName() + " → " + pt.name + " (" + w.getName()
                            + ") отменён сервером или другим плагином");
                    error(pl, "Телепорт отменён сервером или другим плагином");
                }
            } catch (Exception e) {
                lastTp.remove(pid);
                getLogger().warning("Телепорт " + pl.getName() + " → " + pt.name + " не удался: " + e);
                error(pl, "Телепорт не удался");
            }
        }));
    }

    /** Безопасная точка на поверхности: над верхним твёрдым блоком; в Незере — первая пустота под потолком. */
    private static Location surface(World w, int x, int z) {
        int min = w.getMinHeight();
        if (w.getEnvironment() == World.Environment.NETHER) {
            for (int y = 120; y > min + 1; y--) {
                Material feet = w.getBlockAt(x, y, z).getType(), head = w.getBlockAt(x, y + 1, z).getType();
                Material below = w.getBlockAt(x, y - 1, z).getType();
                if (feet.isAir() && head.isAir() && below.isSolid()) return new Location(w, x + 0.5, y, z + 0.5);
            }
            return null;
        }
        int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        if (y <= min) return null;
        Material top = w.getBlockAt(x, y, z).getType();
        if (top == Material.LAVA) return null;
        return new Location(w, x + 0.5, y + 1, z + 0.5);
    }

    // ------------------------------------------------------------------ уведомления

    private void error(Player p, String text) {
        toast(p, PixelTheme.ERROR, "cross", "Карта", text);
    }

    private void toast(Player p, PixelTheme theme, String icon, String title, String text) {
        PixelNotification.builder().title(title).text(text).icon(icon).theme(theme)
                .position(PixelPosition.TOP_RIGHT).duration(4000).send(p);
    }

    // ------------------------------------------------------------------ события и команда

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        if (!ready.contains(p.getUniqueId()) && !p.getListeningPluginChannels().contains(Link.CHANNEL)) return;
        tiles.cancel(p.getUniqueId());
        hello(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        ready.remove(id);
        pending.remove(id);
        open.remove(id);
        tiles.cancel(id);
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (a.length > 0 && a[0].equalsIgnoreCase("reload")) {
            if (!s.hasPermission("pixelmap.admin")) {
                s.sendMessage("§cНет права");
                return true;
            }
            reloadConfig();
            load(); // points.json можно заменить на работающем сервере и сделать /pixelmap reload
            schedulePlayers();
            for (UUID id : new ArrayList<>(ready)) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) hello(p);
            }
            s.sendMessage("§aPixelMap: конфиг и точки перезагружены (точек: " + points.size() + ")");
            return true;
        }
        int pub = (int) points.values().stream().filter(p -> p.pub).count();
        s.sendMessage("§6PixelMap §7" + getPluginMeta().getVersion() + " — точек: §f" + points.size()
                + "§7, публичных: §f" + pub + "§7, игроков с картой: §f" + ready.size());
        s.sendMessage("§7Карта открывается клавишей §fM§7 (нужен мод PixelMap).");
        return true;
    }
}
