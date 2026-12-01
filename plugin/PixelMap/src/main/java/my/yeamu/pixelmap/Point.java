package my.yeamu.pixelmap;

import com.google.gson.JsonObject;

/** Точка на карте. surface = телепорт на поверхность (точку ставили на карте), иначе — ровно в x/y/z. */
final class Point {
    String id;
    String name;
    String world;
    int x, y, z;
    boolean surface;
    boolean pub;
    int color = 0xE53935;
    /** Иконка PixelUI на карте (pin — булавка). */
    String icon = "pin";
    String owner;
    String ownerName;
    long created;

    JsonObject toJson(boolean mine, boolean edit) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("world", world);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        o.addProperty("surface", surface);
        o.addProperty("pub", pub);
        o.addProperty("color", color);
        o.addProperty("icon", icon == null || icon.isEmpty() ? "pin" : icon);
        o.addProperty("owner", ownerName == null ? "" : ownerName);
        o.addProperty("mine", mine);
        o.addProperty("edit", edit);
        return o;
    }
}
