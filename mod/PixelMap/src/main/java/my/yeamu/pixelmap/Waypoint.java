package my.yeamu.pixelmap;

import com.google.gson.JsonObject;

/** Точка с сервера. surface — телепорт на поверхность (поставлена по карте). */
public final class Waypoint {
    public String id = "";
    public String name = "";
    public String world = "";
    public int x, y, z;
    public boolean surface, pub, mine, edit;
    public int color = 0xE53935;
    public String owner = "";
    /** Иконка PixelUI (pin — обычная булавка цвета точки). */
    public String icon = "pin";

    static Waypoint fromJson(JsonObject o) {
        Waypoint w = new Waypoint();
        w.id = s(o, "id");
        w.name = s(o, "name");
        w.world = s(o, "world");
        w.x = i(o, "x");
        w.y = i(o, "y");
        w.z = i(o, "z");
        w.surface = b(o, "surface");
        w.pub = b(o, "pub");
        w.mine = b(o, "mine");
        w.edit = b(o, "edit");
        w.color = i(o, "color") & 0xFFFFFF;
        w.owner = s(o, "owner");
        w.icon = s(o, "icon");
        if (w.icon.isEmpty()) w.icon = "pin";
        return w;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        if (!id.isEmpty()) o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("world", world);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        o.addProperty("surface", surface);
        o.addProperty("pub", pub);
        o.addProperty("color", color);
        o.addProperty("icon", icon);
        return o;
    }

    public String coords() {
        return x + " " + (surface ? "~" : String.valueOf(y)) + " " + z;
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    private static int i(JsonObject o, String k) {
        try {
            return o.get(k).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }

    private static boolean b(JsonObject o, String k) {
        try {
            return o.get(k).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }
}
