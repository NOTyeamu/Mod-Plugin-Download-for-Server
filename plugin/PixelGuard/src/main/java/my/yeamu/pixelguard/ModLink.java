package my.yeamu.pixelguard;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Канал pixelchest:main — связь с клиентским модом PixelChest (боковое меню в окне сундука).
 * Пакет: VarInt-длина + UTF-8 JSON (как у PixelUI).
 * Сервер → клиент: state {owner, selected[[slot, n]], pass[{name, amount}], passLeft}, close.
 * Клиент → сервер: hello {version}, action {name: request|clear|take}.
 */
final class ModLink implements PluginMessageListener, Listener {

    static final String CHANNEL = "pixelchest:main";
    private static final int MAX_CHARS = 32767;

    private final PixelGuardPlugin plugin;
    private final Map<UUID, String> versions = new HashMap<>();

    ModLink(PixelGuardPlugin plugin) {
        this.plugin = plugin;
    }

    void register() {
        var m = plugin.getServer().getMessenger();
        m.registerOutgoingPluginChannel(plugin, CHANNEL);
        m.registerIncomingPluginChannel(plugin, CHANNEL, this);
    }

    void unregister() {
        var m = plugin.getServer().getMessenger();
        m.unregisterIncomingPluginChannel(plugin);
        m.unregisterOutgoingPluginChannel(plugin);
    }

    /** Стоит ли у игрока мод PixelChest. */
    boolean has(Player p) {
        return versions.containsKey(p.getUniqueId()) || p.getListeningPluginChannels().contains(CHANNEL);
    }

    void send(Player p, JsonObject o) {
        if (!has(p)) return;
        try {
            p.sendPluginMessage(plugin, CHANNEL, encode(o));
        } catch (Exception e) {
            plugin.getLogger().fine("PixelChest: не удалось отправить пакет: " + e.getMessage());
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] message) {
        if (!CHANNEL.equals(channel)) return;
        JsonObject o = decode(message);
        if (o == null) return;
        String type = o.has("type") ? o.get("type").getAsString() : "";
        switch (type) {
            case "hello" -> versions.put(p.getUniqueId(), o.has("version") ? o.get("version").getAsString() : "?");
            case "action" -> {
                if (!AuthHook.authed(p)) return;
                String name = o.has("name") ? o.get("name").getAsString() : "";
                plugin.chests().action(p, name);
            }
            default -> { }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        versions.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ кодирование

    static byte[] encode(JsonObject o) {
        String s = o.toString();
        if (s.length() > MAX_CHARS) throw new IllegalArgumentException("пакет слишком большой");
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 5);
        int v = b.length;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    static JsonObject decode(byte[] data) {
        try {
            int pos = 0, len = 0, shift = 0;
            while (true) {
                if (pos >= data.length || shift > 28) return null;
                int b = data[pos++] & 0xFF;
                len |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            if (len < 0 || len > MAX_CHARS * 3 || pos + len > data.length) return null;
            JsonElement e = JsonParser.parseString(new String(data, pos, len, StandardCharsets.UTF_8));
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Exception ex) {
            return null;
        }
    }
}
