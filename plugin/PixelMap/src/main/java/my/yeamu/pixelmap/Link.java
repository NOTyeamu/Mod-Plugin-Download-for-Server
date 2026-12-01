package my.yeamu.pixelmap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Канал pixelmap:main. Формат как у PixelUI: VarInt длина + JSON в UTF-8 (так пишет PacketByteBuf.writeString).
 */
final class Link {
    static final String CHANNEL = "pixelmap:main";

    private final PixelMapPlugin plugin;

    Link(PixelMapPlugin plugin) {
        this.plugin = plugin;
    }

    void send(Player p, JsonObject o) {
        if (p == null || !p.isOnline()) return;
        p.sendPluginMessage(plugin, CHANNEL, encode(o.toString()));
    }

    static JsonObject decode(byte[] data) {
        try {
            int i = 0, len = 0, shift = 0;
            while (true) {
                byte b = data[i++];
                len |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
                if (shift > 28) return null;
            }
            if (len < 0 || i + len > data.length) return null;
            return JsonParser.parseString(new String(data, i, len, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    static byte[] encode(String s) {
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
}
