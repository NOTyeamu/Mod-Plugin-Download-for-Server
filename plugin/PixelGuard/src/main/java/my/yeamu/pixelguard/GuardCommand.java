package my.yeamu.pixelguard;

import my.yeamu.pixelui.paper.api.PixelButtonStyle;
import my.yeamu.pixelui.paper.api.PixelIcon;
import my.yeamu.pixelui.paper.api.PixelMenu;
import my.yeamu.pixelui.paper.api.PixelTheme;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** /guard — главное меню PixelUI и подкоманды. */
final class GuardCommand implements TabExecutor {

    private final PixelGuardPlugin plugin;

    GuardCommand(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("pixelguard.admin")) return noPerm(sender);
            plugin.reloadConfig();
            plugin.send(sender, "&aКонфиг перезагружен.");
            return true;
        }
        if (!(sender instanceof Player p)) {
            plugin.send(sender, "&7Команда для игроков. Доступно: /guard reload");
            return true;
        }
        if (!p.hasPermission("pixelguard.use")) return noPerm(p);
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> openMain(p);
            case "border", "граница" -> toggleBorder(p);
            case "requests", "запросы" -> plugin.requests().openInbox(p);
            case "build", "стройка" -> {
                UUID owner = plugin.claims().ownerAt(p.getLocation());
                if (owner == null || owner.equals(p.getUniqueId())) {
                    plugin.send(p, "&7Встаньте на чужую территорию, чтобы попросить стройку.");
                    return true;
                }
                int min = args.length > 1 ? parse(args[1], minutes().get(0)) : minutes().get(0);
                min = Math.max(1, Math.min(min, 120));
                plugin.requests().sendBuildRequest(p, owner, min);
            }
            case "trust" -> {
                if (args.length < 2) { plugin.send(p, "&7/guard trust <ник>"); return true; }
                OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (t == null || t.getUniqueId().equals(p.getUniqueId())) { plugin.send(p, "&cИгрок не найден."); return true; }
                plugin.claims().trust(p.getUniqueId(), t.getUniqueId());
                plugin.claims().save();
                plugin.send(p, "&f{n} &aтеперь может всё на вашей территории.", "n", t.getName());
            }
            case "untrust" -> {
                if (args.length < 2) { plugin.send(p, "&7/guard untrust <ник>"); return true; }
                OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (t == null) { plugin.send(p, "&cИгрок не найден."); return true; }
                plugin.claims().untrust(p.getUniqueId(), t.getUniqueId());
                plugin.requests().revokeBuild(p.getUniqueId(), t.getUniqueId());
                plugin.claims().save();
                plugin.send(p, "&f{n} &7больше не в доверенных.", "n", t.getName());
            }
            case "unclaim" -> unclaimHere(p);
            case "select", "выделить" -> plugin.selection().toggle(p);
            case "scan", "найти" -> plugin.detector().scanNow(p);
            case "take", "забрать" -> plugin.chests().takeLast(p);
            case "info" -> info(p);
            default -> plugin.send(p, "&7/guard &8[&7border&8|&7requests&8|&7build <мин>&8|&7trust <ник>&8|&7untrust <ник>&8|&7unclaim&8|&7info&8]");
        }
        return true;
    }

    private boolean noPerm(CommandSender s) {
        plugin.send(s, "&cНет прав.");
        return true;
    }

    private static int parse(String s, int def) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return def; }
    }

    private List<Integer> minutes() {
        List<Integer> l = plugin.getConfig().getIntegerList("requests.build-minutes");
        return l.isEmpty() ? List.of(5, 10, 15) : l;
    }

    // ------------------------------------------------------------------ меню

    private void openMain(Player p) {
        UUID here = plugin.claims().ownerAt(p.getLocation());
        if (here != null && !here.equals(p.getUniqueId()) && !plugin.claims().isTrusted(here, p.getUniqueId())) {
            openForeign(p, here);
        } else {
            openOwn(p, here);
        }
    }

    /** Стоим на чужой территории: что можно и кнопки «попросить стройку». */
    private void openForeign(Player p, UUID owner) {
        String name = Claims.name(owner);
        boolean pass = plugin.requests().hasBuildPass(p.getUniqueId(), owner);
        PixelMenu.Builder b = PixelMenu.builder("pg-foreign")
                .title("Территория " + name)
                .icon(PixelIcon.SHIELD)
                .theme(plugin.theme())
                .width(280)
                .columns(3)
                .line("&a✔ &7Ходить, открывать двери")
                .line("&a✔ &7Смотреть сундуки &8(просить — мод PixelChest)")
                .line("&a✔ &7Бить монстров")
                .line("&c✘ &7Ломать, ставить, брать, трогать животных")
                .line(pass ? "&eСейчас у вас есть доступ к стройке" : "&7Нужно строить? Попросите доступ на время:");
        for (int min : minutes()) {
            b.button("build-" + min, min + " мин", bb -> bb.icon(PixelIcon.PICKAXE).style(PixelButtonStyle.PRIMARY)
                    .enabled(!pass).closes()
                    .tooltip("&7Попросить &f" + name + " &7разрешить стройку на " + min + " мин")
                    .onClick(pl -> plugin.requests().sendBuildRequest(pl, owner, min)));
        }
        b.button("border", "Граница", bb -> bb.icon(PixelIcon.EYE).closes().onClick(pl -> plugin.border().show(pl, 15)));
        b.button("mine", "Мои территории", bb -> bb.icon(PixelIcon.HOME).onClick(pl -> openOwn(pl, owner)));
        b.button("close", "Закрыть", bb -> bb.icon(PixelIcon.CROSS).closes());
        b.open(p);
    }

    private void openOwn(Player p, UUID here) {
        UUID id = p.getUniqueId();
        int count = plugin.claims().chunksOf(id).size();
        String max = plugin.maxChunksText();
        int req = plugin.requests().pendingFor(id).size();
        List<String> trusted = new ArrayList<>();
        for (UUID t : plugin.claims().trustedOf(id)) trusted.add(Claims.name(t));
        boolean always = plugin.claims().alwaysBorder(id);

        PixelMenu.Builder b = PixelMenu.builder("pg-main")
                .title("Мои территории")
                .icon(PixelIcon.HOME)
                .theme(plugin.theme())
                .width(290)
                .columns(2);
        if (count == 0) {
            b.line("&7У вас пока нет территории.");
            b.line("&7Просто стройте: дом, склад, ферму, дорогу —");
            b.line("&7приват появится сам. Один блок в поле — не в счёт.");
            b.line("&7Или выделите сами: &fВыделить &7→ ЛКМ и ПКМ по углам.");
            b.line("&7Дом стоял до плагина? &fНайти постройку&7.");
        } else {
            b.line("&7Чанков: &f" + count + " &8/ " + max + " &8(16×16 на всю высоту)");
            b.line("&7Растёт сама, когда вы строите рядом.");
        }
        b.line("&7Доверенные: &f" + (trusted.isEmpty() ? "&8нет" : String.join(", ", trusted)));
        if (here != null && here.equals(id)) b.line("&aВы стоите на своей территории.");

        b.button("requests", "Запросы" + (req > 0 ? " (" + req + ")" : ""), bb -> bb.icon(PixelIcon.MAIL)
                .style(req > 0 ? PixelButtonStyle.GOLD : PixelButtonStyle.DEFAULT)
                .onClick(pl -> plugin.requests().openInbox(pl)));
        b.button("border", always ? "Граница: вкл" : "Граница: выкл", bb -> bb.icon(PixelIcon.EYE)
                .style(always ? PixelButtonStyle.SUCCESS : PixelButtonStyle.DEFAULT)
                .tooltip("&7Всегда показывать границу территорий рядом")
                .onClick(pl -> { toggleBorder(pl); openOwn(pl, here); }));
        b.button("select", plugin.selection().active(p) ? "Выделение: выкл" : "Выделить", bb -> bb.icon(PixelIcon.TARGET)
                .style(PixelButtonStyle.PRIMARY).closes().onClick(pl -> plugin.selection().toggle(pl)));
        b.button("scan", "Найти постройку", bb -> bb.icon(PixelIcon.SEARCH).closes().onClick(pl -> plugin.detector().scanNow(pl)));
        b.button("show", "Показать сейчас", bb -> bb.icon(PixelIcon.EYE).closes().onClick(pl -> plugin.border().show(pl, 15)));
        b.button("trust", "Доверие", bb -> bb.icon(PixelIcon.USERS).closes()
                .tooltip("&7/guard trust <ник> — дать полный доступ\n&7/guard untrust <ник> — убрать")
                .onClick(pl -> plugin.send(pl, "&7Доверить: &f/guard trust <ник>&7, убрать: &f/guard untrust <ник>")));
        if (here != null && here.equals(id)) {
            b.button("unclaim", "Снять этот чанк", bb -> bb.icon(PixelIcon.TRASH).style(PixelButtonStyle.DANGER)
                    .closes().onClick(this::unclaimHere));
        }
        b.button("close", "Закрыть", bb -> bb.icon(PixelIcon.CROSS).closes());
        b.open(p);
    }

    private void toggleBorder(Player p) {
        boolean v = plugin.border().toggle(p);
        plugin.claims().save();
        plugin.requests().notify(p, v ? PixelTheme.SUCCESS : PixelTheme.STONE, PixelIcon.EYE,
                v ? "&aГраница: всегда" : "&7Граница: по входу", v ? "&7Вы всегда видите границы рядом." : "&7Граница видна при входе на территорию.");
    }

    private void unclaimHere(Player p) {
        String k = Claims.key(p.getLocation());
        UUID o = plugin.claims().ownerOf(k);
        if (o == null) { plugin.send(p, "&7Здесь нет территории."); return; }
        if (!o.equals(p.getUniqueId()) && !p.hasPermission("pixelguard.admin")) { plugin.send(p, "&cЭто не ваша территория."); return; }
        plugin.claims().unclaim(k);
        plugin.claims().save();
        plugin.send(p, "&7Чанк снят с привата. Если стройка здесь продолжится — он вернётся автоматически.");
    }

    private void info(Player p) {
        UUID o = plugin.claims().ownerAt(p.getLocation());
        String k = Claims.key(p.getLocation());
        plugin.send(p, "&7Чанк &f{k}&7: {o}&7. Ваши очки стройки здесь: &f{s}", "k", k,
                "o", o == null ? "&aсвободен" : "&eвладелец &f" + Claims.name(o),
                "s", plugin.claims().score(k, p.getUniqueId()));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : new String[]{"border", "requests", "build", "select", "scan", "take", "trust", "untrust", "unclaim", "info", "reload"}) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
            }
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("trust") || args[0].equalsIgnoreCase("untrust"))) {
            for (Player pl : Bukkit.getOnlinePlayers()) if (pl.getName().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(pl.getName());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("build")) {
            for (int m : minutes()) out.add(String.valueOf(m));
        }
        return out;
    }
}
