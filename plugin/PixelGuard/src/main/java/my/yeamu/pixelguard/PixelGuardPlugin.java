package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelPosition;
import my.yeamu.pixelui.paper.api.PixelTheme;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;

/**
 * PixelGuard — умный автоприват.
 * <ul>
 *   <li>Приват ставится сам: плагин считает «очки стройки» в каждом чанке и закрывает только то,
 *       что похоже на базу/постройку/дорогу (один блок в пустоши — нет).</li>
 *   <li>Территорию можно выделить вручную (ЛКМ/ПКМ), а старые постройки плагин находит сам и предлагает занять.</li>
 *   <li>Чужак может открывать сундуки только для просмотра. С модом PixelChest сбоку окна появляется меню:
 *       выбрать предметы и отправить запрос владельцу. Разрешение — разовое.</li>
 *   <li>Можно запросить стройку на несколько минут.</li>
 *   <li>Взрывы на территории — как иллюзия: блоки потом красиво восстанавливаются.</li>
 *   <li>Мобов на территории трогать нельзя (кроме монстров).</li>
 * </ul>
 */
public final class PixelGuardPlugin extends JavaPlugin {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private Claims claims;
    private Requests requests;
    private ExplosionHealer healer;
    private BorderView border;
    private ChestView chests;
    private Selection selection;
    private BuildDetector detector;
    private ModLink modLink;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        reloadConfig();
        migrateConfig();
        claims = new Claims(this);
        claims.load();
        border = new BorderView(this);
        requests = new Requests(this);
        healer = new ExplosionHealer(this);
        chests = new ChestView(this);
        selection = new Selection(this);
        detector = new BuildDetector(this);
        modLink = new ModLink(this);
        modLink.register();

        var pm = getServer().getPluginManager();
        pm.registerEvents(new ProtectListener(this), this);
        pm.registerEvents(new AutoClaimListener(this), this);
        pm.registerEvents(healer, this);
        pm.registerEvents(border, this);
        pm.registerEvents(chests, this);
        pm.registerEvents(requests, this);
        pm.registerEvents(selection, this);
        pm.registerEvents(detector, this);
        pm.registerEvents(modLink, this);

        GuardCommand cmd = new GuardCommand(this);
        var pc = getCommand("guard");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }
        border.start();
        requests.start();
        chests.start();
        selection.start();
        detector.start();
        // Автосохранение раз в 5 минут
        getServer().getScheduler().runTaskTimer(this, () -> claims.save(), 6000L, 6000L);
        getLogger().info("PixelGuard " + getPluginMeta().getVersion() + " запущен, чанков в привате: " + claims.totalChunks());
    }

    @Override
    public void onDisable() {
        if (healer != null) healer.restoreAllNow();
        if (chests != null) chests.closeAll();
        if (border != null) border.pixels().clearAll();
        if (modLink != null) modLink.unregister();
        if (claims != null) claims.save();
    }

    public Claims claims() { return claims; }
    public Requests requests() { return requests; }
    public BorderView border() { return border; }
    public ChestView chests() { return chests; }
    public Selection selection() { return selection; }
    public BuildDetector detector() { return detector; }
    public ModLink modLink() { return modLink; }

    /** Лимит чанков на игрока; 0 или меньше в конфиге — без лимита. */
    public int maxChunks() {
        int m = getConfig().getInt("auto-claim.max-chunks", 400);
        return m <= 0 ? Integer.MAX_VALUE : m;
    }

    public String maxChunksText() {
        int m = maxChunks();
        return m == Integer.MAX_VALUE ? "∞" : String.valueOf(m);
    }

    public boolean enabledWorld(World w) {
        List<String> list = getConfig().getStringList("worlds");
        return list.isEmpty() || list.contains(w.getName());
    }

    // ------------------------------------------------------------------ тексты и тема

    public String msg(String key, String def) {
        String s = getConfig().getString("messages." + key);
        return s == null ? def : s;
    }

    public static Component color(String s) {
        return LEGACY.deserialize(s == null ? "" : s);
    }

    public void send(CommandSender to, String text, Object... kv) {
        if (text == null || text.isEmpty()) return;
        to.sendMessage(color(msg("prefix", "&8[&6Приват&8] ") + fill(text, kv)));
    }

    public static String fill(String s, Object... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) s = s.replace("{" + kv[i] + "}", String.valueOf(kv[i + 1]));
        return s;
    }

    public PixelTheme theme() {
        PixelTheme t = PixelTheme.preset(getConfig().getString("ui.theme", "dark"));
        return t == null ? PixelTheme.DARK : t;
    }

    /**
     * Старые конфиги: светлая тема stone выбивалась из остальных меню — переводим на общую тёмную (v2);
     * поиск построек смотрел слишком близко — радиус 3 → 5 (v3). Новые ключи берутся из config.yml в jar.
     */
    private void migrateConfig() {
        // isSet не смотрит на значения по умолчанию из jar: у старого конфига ключа нет — значит версия 1
        int v = getConfig().isSet("config-version") ? getConfig().getInt("config-version", 1) : 1;
        if (v >= 3) return;
        if ("stone".equalsIgnoreCase(getConfig().getString("ui.theme", ""))) getConfig().set("ui.theme", "dark");
        if (getConfig().getInt("detect.radius", 5) <= 3) getConfig().set("detect.radius", 5);
        getConfig().set("config-version", 3);
        saveConfig();
    }

    public PixelPosition position() {
        try {
            return PixelPosition.valueOf(getConfig().getString("ui.position", "TOP_CENTER").toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            return PixelPosition.TOP_CENTER;
        }
    }
}
