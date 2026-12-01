package my.yeamu.pixelmap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/** Закреплённые точки — хранятся у игрока, отдельно для каждого сервера. */
final class Pins {

    private static final Set<String> ids = new LinkedHashSet<>();
    private static Path file;

    private Pins() {
    }

    static void load(Path serverDir) {
        ids.clear();
        file = serverDir == null ? null : serverDir.resolve("pinned.json");
        if (file == null || !Files.exists(file)) return;
        try {
            JsonElement e = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (e.isJsonArray())
                for (JsonElement x : e.getAsJsonArray()) ids.add(x.getAsString());
        } catch (Exception ex) {
            PixelMapClient.LOG.warn("PixelMap: pinned.json: {}", ex.toString());
        }
    }

    static boolean isPinned(String id) {
        return id != null && ids.contains(id);
    }

    static boolean any() {
        return !ids.isEmpty();
    }

    static void toggle(String id) {
        if (id == null || id.isEmpty()) return;
        if (!ids.remove(id)) ids.add(id);
        save();
    }

    private static void save() {
        if (file == null) return;
        JsonArray a = new JsonArray();
        for (String s : ids) a.add(s);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, a.toString(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            PixelMapClient.LOG.warn("PixelMap: pinned.json: {}", ex.toString());
        }
    }
}
