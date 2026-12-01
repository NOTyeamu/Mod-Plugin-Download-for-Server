package my.yeamu.pixelmap;

import my.yeamu.pixelui.render.Pixel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;

/** HUD: компас-полоска с закреплёнными точками сверху экрана и эффект телепорта. */
final class MapHud {

    private static final int HALF = 96;   // полуширина полоски
    private static final double FOV = 100; // градусов на всю ширину

    private MapHud() {
    }

    static void render(DrawContext c, RenderTickCounter tick) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null && mc.currentScreen == null && !mc.options.hudHidden
                && PixelMapClient.welcomed && Pins.any()) {
            try {
                strip(c, mc);
            } catch (Exception ignored) {
                // HUD не должен ронять игру
            }
        }
        TeleportFx.render(c);
    }

    private static double wrap(double a) {
        a %= 360;
        if (a > 180) a -= 360;
        if (a < -180) a += 360;
        return a;
    }

    private static void strip(DrawContext c, MinecraftClient mc) {
        String world = PixelMapClient.worldName;
        boolean any = false;
        for (Waypoint w : PixelMapClient.points)
            if (w.world.equals(world) && Pins.isPinned(w.id)) {
                any = true;
                break;
            }
        if (!any) return;
        MapScreen.registerIcons();
        TextRenderer tr = mc.textRenderer;
        int cx = c.getScaledWindowWidth() / 2, y = 4;
        c.fill(cx - HALF - 1, y - 1, cx + HALF + 1, y + 13, 0xA0000000);
        c.fill(cx - HALF, y + 12, cx + HALF, y + 13, 0x60FFFFFF);
        double yaw = mc.player.getYaw();
        // стороны света: юг = 0°, запад = 90°, север = 180°, восток = 270° (как yaw в Minecraft)
        String[] names = {"Ю", "З", "С", "В"};
        for (int i = 0; i < 8; i++) {
            double d = wrap(i * 45 - yaw);
            if (Math.abs(d) > FOV / 2) continue;
            int x = cx + (int) Math.round(d / (FOV / 2) * HALF);
            if (i % 2 == 0) {
                String n = names[i / 2];
                c.drawText(tr, n, x - tr.getWidth(n) / 2, y + 2, n.equals("С") ? 0xFFFF6B6B : 0xFFB0B0B0, true);
            } else {
                c.fill(x, y + 8, x + 1, y + 12, 0x80FFFFFF);
            }
        }
        c.fill(cx, y - 1, cx + 1, y + 2, 0xFFFFFFFF);
        double px = mc.player.getX(), pz = mc.player.getZ();
        Waypoint nearest = null;
        double nearestD = 999;
        int nearestX = 0;
        for (Waypoint w : PixelMapClient.points) {
            if (!w.world.equals(world) || !Pins.isPinned(w.id)) continue;
            double dx = w.x + 0.5 - px, dz = w.z + 0.5 - pz;
            double bearing = Math.toDegrees(Math.atan2(-dx, dz));
            double d = wrap(bearing - yaw);
            boolean out = Math.abs(d) > FOV / 2;
            double dc = Math.max(-FOV / 2, Math.min(FOV / 2, d));
            int x = cx + (int) Math.round(dc / (FOV / 2) * HALF);
            int col = 0xFF000000 | w.color;
            String icon = w.icon == null || w.icon.isEmpty() || w.icon.equals("pin") ? "pixelmap_pin" : w.icon;
            float a = out ? 0.45f : 1f;
            c.fill(x - 5, y + 1, x + 5, y + 11, Pixel.alpha(col, a));
            c.fill(x - 4, y + 2, x + 4, y + 10, Pixel.alpha(0xFF181818, a));
            Pixel.icon(c, icon, x - 4, y + 2, 1, col, a);
            if (!out && Math.abs(d) < nearestD) {
                nearestD = Math.abs(d);
                nearest = w;
                nearestX = x;
            }
        }
        if (nearest != null && nearestD < 12) {
            double dist = Math.sqrt(Math.pow(nearest.x + 0.5 - px, 2) + Math.pow(nearest.z + 0.5 - pz, 2));
            String s = nearest.name + " · " + (dist >= 10000 ? Math.round(dist / 1000) + " км" : Math.round(dist) + " м");
            s = tr.trimToWidth(s, 200);
            int tw = tr.getWidth(s);
            c.fill(nearestX - tw / 2 - 3, y + 15, nearestX + tw / 2 + 3, y + 26, 0xA0000000);
            c.drawText(tr, s, nearestX - tw / 2, y + 17, 0xFFFFFFFF, true);
        }
    }
}
