package my.yeamu.pixelmap;

import my.yeamu.pixelui.api.PixelUI;
import my.yeamu.pixelui.api.Theme;
import my.yeamu.pixelui.render.Pixel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.KeybindsScreen;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.joml.Matrix3x2fStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Полноэкранная карта мира. Слева — карта (2D-текстуры издалека, объёмные столбцы вблизи),
 * справа — панель PixelUI со списком точек.
 */
public class MapScreen extends Screen {

    static final Theme THEME = Theme.DARK.withAccent(0xFF3FA9FF);
    static final int ROW = 24;
    static final double MIN_ZOOM = 0.125, MAX_ZOOM = 16, ZOOM_3D = 6;
    static final int[] COLORS = {0xE53935, 0xFB8C00, 0xFDD835, 0x43A047, 0x00ACC1, 0x1E88E5, 0x8E24AA, 0xF5F5F5};

    private static double zoom = 2;
    private static int tab;
    private static String selectedId = "";
    private static boolean iconsReady;

    private double cx, cz;
    private double refY = Double.NaN;
    private boolean dragging, openSent;
    private int mx0, my0, mx1, my1, px, py, pw, ph, listY, listH, scroll;
    private final List<Waypoint> shown = new ArrayList<>();
    private final List<Btn> buttons = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private String confirmDelete = "";
    private long confirmAt, lastTiles;
    private boolean hoverValid, hoverKnown;
    private int hoverX, hoverZ, hoverH;

    record Btn(int x, int y, int w, int h, String label, String icon, int base, boolean active, Runnable action) {
        boolean in(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record Hit(Waypoint w, int x, int y) {
    }

    public MapScreen() {
        super(Text.literal("PixelMap"));
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) {
            cx = mc.player.getX();
            cz = mc.player.getZ();
        }
        registerIcons();
    }

    private static void registerIcons() {
        if (iconsReady) return;
        iconsReady = true;
        PixelUI.registerIcon("pixelmap_pin", new String[]{
                "..kkkk..",
                ".kaaaak.",
                "kaawwaak",
                "kaawwaak",
                ".kaaaak.",
                "..kaak..",
                "...kk...",
                "........"});
    }

    // ------------------------------------------------------------------ жизненный цикл

    @Override
    protected void init() {
        if (!openSent) {
            openSent = true;
            PixelMapClient.requested.clear();
            PixelMapClient.sendSimple("open");
        }
        pw = Math.max(150, Math.min(210, width / 4));
        px = width - pw - 4;
        py = 4;
        ph = height - 8;
        mx0 = 0;
        my0 = 0;
        mx1 = px - 4;
        my1 = height;
        pointsChanged();
    }

    @Override
    public void removed() {
        super.removed();
        if (openSent) {
            openSent = false;
            PixelMapClient.sendSimple("close");
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    /** Сервер прислал новый список точек. */
    void pointsChanged() {
        shown.clear();
        for (Waypoint w : PixelMapClient.points) {
            if (tab == 1 && !w.mine) continue;
            if (tab == 2 && !w.pub) continue;
            shown.add(w);
        }
        String here = PixelMapClient.worldName;
        shown.sort(Comparator.comparing((Waypoint w) -> !w.world.equals(here))
                .thenComparing(w -> !w.mine)
                .thenComparing(w -> w.name.toLowerCase()));
        if (selected() == null) selectedId = "";
        clampScroll();
    }

    private Waypoint selected() {
        if (selectedId.isEmpty()) return null;
        for (Waypoint w : PixelMapClient.points) if (w.id.equals(selectedId)) return w;
        return null;
    }

    private void clampScroll() {
        int max = Math.max(0, shown.size() * ROW - listH);
        scroll = Math.max(0, Math.min(scroll, max));
    }

    // ------------------------------------------------------------------ координаты

    private double mcx() {
        return (mx0 + mx1) / 2.0;
    }

    private double mcy() {
        return (my0 + my1) / 2.0;
    }

    private boolean is3d() {
        return zoom >= ZOOM_3D;
    }

    private double tilt() {
        return Math.min(0.75, (zoom - 5) * 0.15);
    }

    private double screenX(double wx) {
        return mcx() + (wx - cx) * zoom;
    }

    /** Экранная Y верхней грани блока на высоте h (в 3D поднимаем на высоту). */
    private double screenY(double wz, double h) {
        double y = mcy() + (wz - cz) * zoom;
        if (is3d() && !Double.isNaN(refY)) y -= (h - refY) * zoom * tilt();
        return y;
    }

    private boolean inMap(double x, double y) {
        return x >= mx0 && x < mx1 && y >= my0 && y < my1;
    }

    private boolean inPanel(double x, double y) {
        return x >= px && x < px + pw && y >= py && y < py + ph;
    }

    // ------------------------------------------------------------------ отрисовка

    @Override
    public void renderBackground(DrawContext c, int mouseX, int mouseY, float delta) {
        c.fill(0, 0, width, height, 0xFF0B0C0F);
    }

    @Override
    public void render(DrawContext c, int mouseX, int mouseY, float delta) {
        MapData d = PixelMapClient.data;
        boolean active = client != null && client.currentScreen == this;
        c.fill(0, 0, width, height, 0xFF0B0C0F);
        if (d != null) d.housekeeping();
        updateRef(d);
        hits.clear();
        buttons.clear();

        c.enableScissor(mx0, my0, mx1, my1);
        if (d != null) {
            if (is3d()) draw3d(c, d);
            else draw2d(c, d);
        }
        drawWaypoints(c, d, mouseX, mouseY);
        drawPlayers(c, d, mouseX, mouseY);
        c.disableScissor();

        if (active) updateHover(d, mouseX, mouseY);
        drawInfo(c);
        drawPanel(c, mouseX, mouseY);
        drawHint(c);
        if (active && d != null) requestTiles(d);
    }

    private void updateRef(MapData d) {
        double target;
        int bx = (int) Math.floor(cx), bz = (int) Math.floor(cz);
        if (d != null && d.colorId(bx, bz) != 0) target = d.height(bx, bz);
        else if (client != null && client.player != null) target = client.player.getY() - 1;
        else target = 64;
        if (Double.isNaN(refY)) refY = target;
        else refY += (target - refY) * 0.12;
    }

    private void draw2d(DrawContext c, MapData d) {
        boolean lod = zoom < 0.75;
        int[] budget = {lod ? 3 : 2};
        double bx0 = cx - (mcx() - mx0) / zoom, bx1 = cx + (mx1 - mcx()) / zoom;
        double bz0 = cz - (mcy() - my0) / zoom, bz1 = cz + (my1 - mcy()) / zoom;
        int rx0 = Math.floorDiv((int) Math.floor(bx0), MapData.RS), rx1 = Math.floorDiv((int) Math.floor(bx1), MapData.RS);
        int rz0 = Math.floorDiv((int) Math.floor(bz0), MapData.RS), rz1 = Math.floorDiv((int) Math.floor(bz1), MapData.RS);
        int n = lod ? MapData.LOD : MapData.RS;
        float s = (float) (zoom * MapData.RS / n);
        Matrix3x2fStack m = c.getMatrices();
        // от центра к краям — ближние регионы рисуются (и строятся) первыми
        List<int[]> order = new ArrayList<>();
        for (int rz = rz0; rz <= rz1; rz++)
            for (int rx = rx0; rx <= rx1; rx++) order.add(new int[]{rx, rz});
        double ccx = cx / MapData.RS - 0.5, ccz = cz / MapData.RS - 0.5;
        order.sort(Comparator.comparingDouble(a -> (a[0] - ccx) * (a[0] - ccx) + (a[1] - ccz) * (a[1] - ccz)));
        for (int[] r : order) {
            Identifier id = d.texture(r[0], r[1], lod, budget);
            if (id == null) continue;
            m.pushMatrix();
            m.translate((float) screenX(r[0] * (double) MapData.RS), (float) (mcy() + (r[1] * (double) MapData.RS - cz) * zoom));
            m.scale(s, s);
            c.drawTexture(RenderPipelines.GUI_TEXTURED, id, 0, 0, 0f, 0f, n, n, n, n);
            m.popMatrix();
        }
    }

    private void draw3d(DrawContext c, MapData d) {
        double tilt = tilt();
        int bx0 = (int) Math.floor(cx - (mcx() - mx0) / zoom) - 1, bx1 = (int) Math.ceil(cx + (mx1 - mcx()) / zoom) + 1;
        int bz0 = (int) Math.floor(cz - (mcy() - my0) / zoom) - 1, bz1 = (int) Math.ceil(cz + (my1 - mcy()) / zoom) + 1;
        int margin = (int) Math.ceil(96 * tilt) + 2;
        for (int bz = bz0 - margin; bz <= bz1 + margin; bz++) {
            for (int bx = bx0; bx <= bx1; bx++) {
                int id = d.colorId(bx, bz);
                if (id == 0) continue;
                int h = d.height(bx, bz);
                double top = screenY(bz, h);
                int y0 = (int) Math.round(top), y1 = (int) Math.round(top + zoom);
                int hs = d.colorId(bx, bz + 1) != 0 ? d.height(bx, bz + 1) : h;
                int fy1 = hs < h ? (int) Math.round(top + zoom + (h - hs) * zoom * tilt) : y1;
                if (y0 > my1 || fy1 < my0) continue;
                int x0 = (int) Math.round(screenX(bx)), x1 = (int) Math.round(screenX(bx + 1));
                int hn = d.colorId(bx, bz - 1) != 0 ? d.height(bx, bz - 1) : h;
                int col = MapData.shade(id, h, hn, d.depth(bx, bz));
                if (fy1 > y1) {
                    c.fill(x0, y1, x1, fy1, MapData.scale(col, 0.6f));
                    c.fill(x0, y1, x1, Math.min(fy1, y1 + 1), MapData.scale(col, 0.45f));
                }
                c.fill(x0, y0, x1, y1, col);
                if (h > hn && zoom >= 8) c.fill(x0, y0, x1, y0 + 1, MapData.scale(col, 1.18f));
            }
        }
    }

    private double pointHeight(MapData d, Waypoint w) {
        if (w.surface && d != null && d.colorId(w.x, w.z) != 0) return d.height(w.x, w.z);
        return w.y - 1;
    }

    private void drawWaypoints(DrawContext c, MapData d, int mouseX, int mouseY) {
        String world = PixelMapClient.worldName;
        Waypoint hover = null;
        int hx = 0, hy = 0;
        for (Waypoint w : PixelMapClient.points) {
            if (!w.world.equals(world)) continue;
            int sx = (int) Math.round(screenX(w.x + 0.5));
            int sy = (int) Math.round(screenY(w.z + 0.5, pointHeight(d, w)));
            if (sx < mx0 - 20 || sx > mx1 + 20 || sy < my0 - 20 || sy > my1 + 20) continue;
            boolean sel = w.id.equals(selectedId);
            int scale = sel ? 3 : 2;
            int ix = sx - 4 * scale, iy = sy - 13 * scale / 2;
            if (sel) c.fill(sx - 1, sy - 1, sx + 2, sy + 2, 0xFFFFFFFF);
            Pixel.icon(c, "pixelmap_pin", ix, iy, scale, 0xFF000000 | w.color, 1f);
            if (w.pub) Pixel.icon(c, "globe", ix + 6 * scale, iy - 2, 1, 0xFFFFFFFF, 1f);
            hits.add(new Hit(w, sx, sy - 3 * scale));
            if (Math.abs(mouseX - sx) <= 4 * scale && mouseY >= iy && mouseY <= sy) {
                hover = w;
                hx = sx;
                hy = iy;
            }
            if (zoom >= 1.5 || sel) label(c, w.name, sx, iy - 11, sel ? 0xFFFFFFFF : 0xFFE0E0E0);
        }
        if (hover != null && zoom < 1.5 && !hover.id.equals(selectedId)) label(c, hover.name, hx, hy - 11, 0xFFFFFFFF);
    }

    private void label(DrawContext c, String s, int cxp, int y, int color) {
        String t = textRenderer.trimToWidth(s, 120);
        int w = textRenderer.getWidth(t);
        c.fill(cxp - w / 2 - 2, y - 1, cxp + w / 2 + 2, y + 9, 0xB0000000);
        c.drawText(textRenderer, t, cxp - w / 2, y, color, true);
    }

    private SkinTextures skin(UUID id) {
        ClientPlayNetworkHandler nh = client == null ? null : client.getNetworkHandler();
        PlayerListEntry e = nh == null ? null : nh.getPlayerListEntry(id);
        return e != null ? e.getSkinTextures() : DefaultSkinHelper.getSkinTextures(id);
    }

    private void drawPlayers(DrawContext c, MapData d, int mouseX, int mouseY) {
        int size = zoom >= 4 ? 16 : zoom >= 1 ? 12 : 10;
        UUID self = client != null && client.player != null ? client.player.getUuid() : null;
        String hoverName = null;
        int hnx = 0, hny = 0;
        for (PixelMapClient.Remote r : PixelMapClient.players.values()) {
            UUID id;
            try {
                id = UUID.fromString(r.id);
            } catch (Exception e) {
                continue;
            }
            if (id.equals(self)) continue;
            int sx = (int) Math.round(screenX(r.x)), sy = (int) Math.round(screenY(r.z, r.y - 1));
            if (sx < mx0 - size || sx > mx1 + size || sy < my0 - size || sy > my1 + size) continue;
            head(c, skin(id), sx, sy, size, 0xFF000000);
            if (Math.abs(mouseX - sx) <= size / 2 && Math.abs(mouseY - sy) <= size / 2) {
                hoverName = r.name;
                hnx = sx;
                hny = sy - size / 2 - 11;
            } else if (zoom >= 3) {
                label(c, r.name, sx, sy - size / 2 - 11, 0xFFC8C8C8);
            }
        }
        if (client != null && client.player != null) {
            double x = client.player.getX(), y = client.player.getY(), z = client.player.getZ();
            int sx = (int) Math.round(screenX(x)), sy = (int) Math.round(screenY(z, y - 1));
            float yaw = client.player.getYaw();
            double dx = -Math.sin(Math.toRadians(yaw)), dz = Math.cos(Math.toRadians(yaw));
            for (int i = 0; i < 3; i++) {
                int ax = (int) Math.round(sx + dx * (size / 2 + 3 + i * 3)), ay = (int) Math.round(sy + dz * (size / 2 + 3 + i * 3));
                int r = 2 - i / 2;
                c.fill(ax - r, ay - r, ax + r + 1, ay + r + 1, 0xFF000000);
                c.fill(ax - r + 1, ay - r + 1, ax + r, ay + r, 0xFFFFFFFF);
            }
            head(c, skin(client.player.getUuid()), sx, sy, size, 0xFFFFFFFF);
        }
        if (hoverName != null) label(c, hoverName, hnx, hny, 0xFFFFFFFF);
    }

    private static void head(DrawContext c, SkinTextures s, int sx, int sy, int size, int border) {
        int x = sx - size / 2, y = sy - size / 2;
        c.fill(x - 1, y - 1, x + size + 1, y + size + 1, border);
        PlayerSkinDrawer.draw(c, s, x, y, size);
    }

    private void updateHover(MapData d, int mouseX, int mouseY) {
        hoverValid = inMap(mouseX, mouseY);
        hoverKnown = false;
        if (!hoverValid) return;
        int bx = (int) Math.floor(cx + (mouseX - mcx()) / zoom);
        hoverX = bx;
        if (is3d() && d != null) {
            double tilt = tilt();
            int base = (int) Math.floor(cz + (mouseY - mcy()) / zoom);
            int margin = (int) Math.ceil(96 * tilt) + 2;
            for (int bz = base + margin; bz >= base - margin; bz--) {
                if (d.colorId(bx, bz) == 0) continue;
                int h = d.height(bx, bz);
                int hs = d.colorId(bx, bz + 1) != 0 ? d.height(bx, bz + 1) : h;
                double top = screenY(bz, h);
                double bottom = top + zoom + Math.max(0, h - hs) * zoom * tilt;
                if (mouseY >= top && mouseY < bottom) {
                    hoverZ = bz;
                    hoverH = h;
                    hoverKnown = true;
                    return;
                }
            }
            hoverZ = base;
            return;
        }
        hoverZ = (int) Math.floor(cz + (mouseY - mcy()) / zoom);
        if (d != null && d.colorId(hoverX, hoverZ) != 0) {
            hoverH = d.height(hoverX, hoverZ);
            hoverKnown = true;
        }
    }

    private void drawInfo(DrawContext c) {
        String s = hoverValid
                ? "X " + hoverX + "   Z " + hoverZ + (hoverKnown ? "   Y " + (hoverH + 1) : "")
                : PixelMapClient.dimensionLabel();
        String z = zoom >= 1 ? "×" + (zoom == Math.floor(zoom) ? String.valueOf((int) zoom) : String.format("%.1f", zoom))
                : "1:" + Math.round(1 / zoom);
        String line = s + "   ·   " + z + (is3d() ? "  3D" : "");
        int w = textRenderer.getWidth(line) + 12;
        Pixel.panel(c, 6, 6, w, 18, THEME, 0.92f);
        c.drawText(textRenderer, line, 12, 11, 0xFFFFFFFF, true);
    }

    private void drawHint(DrawContext c) {
        String h = "ЛКМ — двигать · колесо — масштаб · ПКМ — новая точка · 2×ЛКМ по точке — телепорт · Пробел — к себе · "
                + PixelMapClient.OPEN.getBoundKeyLocalizedText().getString() + " — закрыть";
        String t = textRenderer.trimToWidth(h, mx1 - 20);
        int w = textRenderer.getWidth(t);
        int x = (mx0 + mx1 - w) / 2, y = height - 14;
        c.fill(x - 4, y - 3, x + w + 4, y + 10, 0x90000000);
        c.drawText(textRenderer, t, x, y, 0xFFB8B8B8, false);
    }

    private void button(DrawContext c, int mouseX, int mouseY, Btn b) {
        buttons.add(b);
        boolean hover = b.active() && b.in(mouseX, mouseY);
        Pixel.button(c, textRenderer, b.x(), b.y(), b.w(), b.h(), Text.literal(b.label()), b.icon(),
                b.base(), THEME.accent(), hover, b.active(), 1f);
    }

    private void drawPanel(DrawContext c, int mouseX, int mouseY) {
        Pixel.panel(c, px, py, pw, ph, THEME, 1f);
        Pixel.icon(c, "map", px + 8, py + 7, 2, THEME.accent(), 1f);
        c.drawText(textRenderer, "Карта мира", px + 28, py + 7, 0xFFFFFFFF, true);
        c.drawText(textRenderer, textRenderer.trimToWidth(PixelMapClient.dimensionLabel() + " · " + PixelMapClient.worldName, pw - 56),
                px + 28, py + 17, 0xFF9A9A9A, false);
        Pixel.separator(c, px + 4, px + pw - 4, py + 28, THEME, 1f);
        // шестерёнка — сменить клавишу карты (стандартное окно «Привязки клавиш»)
        button(c, mouseX, mouseY, new Btn(px + pw - 24, py + 6, 18, 18, "", "gear", 0xFF3A3A3A, true, this::openKeybinds));

        // вкладки
        String[] tabs = {"Все", "Мои", "Общие"};
        int tw = (pw - 16 - 4) / 3;
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            int base = tab == i ? 0xFF2D5F8C : 0xFF3A3A3A;
            button(c, mouseX, mouseY, new Btn(px + 8 + i * (tw + 2), py + 34, tw, 16, tabs[i], null, base, true, () -> {
                tab = idx;
                scroll = 0;
                pointsChanged();
            }));
        }
        button(c, mouseX, mouseY, new Btn(px + 8, py + 54, pw - 16, 18, "Точка здесь", "plus", 0xFF2E7D32, true, this::createHere));

        Waypoint sel = selected();
        int actionsH = sel != null ? 46 : 0;
        listY = py + 78;
        listH = py + ph - 8 - actionsH - listY;
        clampScroll();

        c.enableScissor(px + 4, listY, px + pw - 4, listY + listH);
        if (shown.isEmpty()) {
            String[] msg = tab == 2 ? new String[]{"Общих точек нет."}
                    : new String[]{"Точек пока нет.", "ПКМ по карте или", "«Точка здесь»."};
            for (int i = 0; i < msg.length; i++)
                c.drawText(textRenderer, msg[i], px + (pw - textRenderer.getWidth(msg[i])) / 2, listY + 10 + i * 11, 0xFF8A8A8A, false);
        }
        String here = PixelMapClient.worldName;
        for (int i = 0; i < shown.size(); i++) {
            Waypoint w = shown.get(i);
            int y = listY + i * ROW - scroll;
            if (y + ROW < listY || y > listY + listH) continue;
            int x0 = px + 6, x1 = px + pw - 6;
            boolean s = w.id.equals(selectedId);
            boolean hv = mouseX >= x0 && mouseX < x1 && mouseY >= Math.max(y, listY) && mouseY < Math.min(y + ROW - 2, listY + listH);
            if (s) c.fill(x0, y, x1, y + ROW - 2, 0x553FA9FF);
            else if (hv) c.fill(x0, y, x1, y + ROW - 2, 0x22FFFFFF);
            boolean other = !w.world.equals(here);
            Pixel.icon(c, "pixelmap_pin", x0 + 3, y + 3, 2, 0xFF000000 | w.color, other ? 0.5f : 1f);
            int tx = x0 + 22, room = x1 - tx - (w.pub ? 12 : 2);
            c.drawText(textRenderer, textRenderer.trimToWidth(w.name, room), tx, y + 3, other ? 0xFF9A9A9A : 0xFFFFFFFF, true);
            String sub = other ? w.world + " · " + w.coords() : w.coords();
            if (!w.mine && !w.owner.isEmpty()) sub += " · " + w.owner;
            c.drawText(textRenderer, textRenderer.trimToWidth(sub, x1 - tx - 2), tx, y + 13, 0xFF8A8A8A, false);
            if (w.pub) Pixel.icon(c, "globe", x1 - 10, y + 3, 1, 0xFF6FF2F2, 1f);
        }
        c.disableScissor();
        if (shown.size() * ROW > listH) {
            int total = shown.size() * ROW;
            int bh = Math.max(12, listH * listH / total);
            int by = listY + (listH - bh) * scroll / Math.max(1, total - listH);
            c.fill(px + pw - 5, by, px + pw - 3, by + bh, 0xFF6A6A6A);
        }

        if (sel != null) {
            int y = py + ph - 8 - actionsH + 4;
            Pixel.separator(c, px + 4, px + pw - 4, y - 3, THEME, 1f);
            int bw = (pw - 16 - 4) / 2;
            boolean otherWorld = !sel.world.equals(here);
            button(c, mouseX, mouseY, new Btn(px + 8, y + 2, pw - 16, 18, "Телепорт", "compass", 0xFF1565C0,
                    PixelMapClient.canTp, () -> teleport(sel)));
            button(c, mouseX, mouseY, new Btn(px + 8, y + 22, bw, 18, "Изменить", "pencil", 0xFF3A3A3A,
                    sel.edit, () -> edit(sel)));
            boolean confirm = sel.id.equals(confirmDelete) && System.currentTimeMillis() - confirmAt < 3000;
            button(c, mouseX, mouseY, new Btn(px + 8 + bw + 4, y + 22, bw, 18, confirm ? "Точно?" : "Удалить", "trash",
                    confirm ? 0xFFC62828 : 0xFF5A2A2A, sel.edit, () -> delete(sel)));
            if (otherWorld) {
                // ничего: центрировать некуда, но телепорт/правка работают
            }
        }
    }

    // ------------------------------------------------------------------ действия

    private void select(Waypoint w, boolean center) {
        selectedId = w.id;
        confirmDelete = "";
        if (center && w.world.equals(PixelMapClient.worldName)) {
            cx = w.x + 0.5;
            cz = w.z + 0.5;
        }
    }

    private void openKeybinds() {
        if (client != null) client.setScreen(new KeybindsScreen(this, client.options));
    }

    private void teleport(Waypoint w) {
        if (!PixelMapClient.canTp) {
            PixelUI.notify("Телепорт недоступен", "На этом сервере телепорт по карте выключен.");
            return;
        }
        PixelMapClient.sendId("tp", w.id);
        close();
    }

    private void edit(Waypoint w) {
        if (client != null) client.setScreen(new EditScreen(this, copy(w), false));
    }

    private void delete(Waypoint w) {
        long now = System.currentTimeMillis();
        if (w.id.equals(confirmDelete) && now - confirmAt < 3000) {
            PixelMapClient.sendId("delete", w.id);
            confirmDelete = "";
            selectedId = "";
        } else {
            confirmDelete = w.id;
            confirmAt = now;
        }
    }

    private static Waypoint copy(Waypoint w) {
        Waypoint c = new Waypoint();
        c.id = w.id;
        c.name = w.name;
        c.world = w.world;
        c.x = w.x;
        c.y = w.y;
        c.z = w.z;
        c.surface = w.surface;
        c.pub = w.pub;
        c.color = w.color;
        c.mine = w.mine;
        c.edit = w.edit;
        c.owner = w.owner;
        return c;
    }

    private String nextName() {
        int n = 1;
        for (Waypoint w : PixelMapClient.points) if (w.mine) n++;
        return "Точка " + n;
    }

    private void createHere() {
        if (client == null || client.player == null) return;
        Waypoint w = new Waypoint();
        w.name = nextName();
        w.world = PixelMapClient.worldName;
        w.x = client.player.getBlockX();
        w.y = client.player.getBlockY();
        w.z = client.player.getBlockZ();
        w.surface = false;
        w.color = COLORS[PixelMapClient.points.size() % COLORS.length];
        w.mine = w.edit = true;
        client.setScreen(new EditScreen(this, w, true));
    }

    private void createAt(int x, int z, boolean known, int h) {
        if (client == null) return;
        Waypoint w = new Waypoint();
        w.name = nextName();
        w.world = PixelMapClient.worldName;
        w.x = x;
        w.z = z;
        w.y = known ? h + 1 : 64;
        w.surface = true;
        w.color = COLORS[PixelMapClient.points.size() % COLORS.length];
        w.mine = w.edit = true;
        client.setScreen(new EditScreen(this, w, true));
    }

    private void zoomAt(double mouseX, double mouseY, double factor) {
        double wx = cx + (mouseX - mcx()) / zoom, wz = cz + (mouseY - mcy()) / zoom;
        double nz = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * factor));
        if (Math.abs(nz - 1) < 0.06) nz = 1;
        zoom = nz;
        cx = wx - (mouseX - mcx()) / zoom;
        cz = wz - (mouseY - mcy()) / zoom;
    }

    private void requestTiles(MapData d) {
        long now = System.currentTimeMillis();
        if (!PixelMapClient.serverTiles || zoom < 0.5 || now - lastTiles < 1000) return;
        lastTiles = now;
        int cx0 = Math.floorDiv((int) Math.floor(cx - (mcx() - mx0) / zoom), 16);
        int cx1 = Math.floorDiv((int) Math.floor(cx + (mx1 - mcx()) / zoom), 16);
        int cz0 = Math.floorDiv((int) Math.floor(cz - (mcy() - my0) / zoom), 16);
        int cz1 = Math.floorDiv((int) Math.floor(cz + (my1 - mcy()) / zoom), 16);
        double ccx = cx / 16 - 0.5, ccz = cz / 16 - 0.5;
        List<long[]> want = new ArrayList<>();
        for (int z = cz0; z <= cz1; z++)
            for (int x = cx0; x <= cx1; x++) {
                long k = PixelMapClient.ckey(x, z);
                if (PixelMapClient.requested.contains(k) || PixelMapClient.none.contains(k)) continue;
                if (d.hasChunk(x, z)) continue;
                want.add(new long[]{x, z});
            }
        want.sort(Comparator.comparingDouble(a -> (a[0] - ccx) * (a[0] - ccx) + (a[1] - ccz) * (a[1] - ccz)));
        if (want.size() > 64) want = new ArrayList<>(want.subList(0, 64));
        PixelMapClient.requestTiles(want);
    }

    // ------------------------------------------------------------------ ввод

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        double mx = click.x(), my = click.y();
        int b = click.button();
        if (b > 1 && PixelMapClient.OPEN.matchesMouse(click)) {
            close();
            return true;
        }
        for (Btn bt : buttons) {
            if (bt.in(mx, my)) {
                if (bt.active() && b == 0) {
                    Pixel.sound("minecraft:ui.button.click", 1f);
                    bt.action().run();
                }
                return true;
            }
        }
        if (inPanel(mx, my)) {
            if (b == 0 && my >= listY && my < listY + listH) {
                int idx = (int) ((my - listY + scroll) / ROW);
                if (idx >= 0 && idx < shown.size()) {
                    Waypoint w = shown.get(idx);
                    select(w, true);
                    if (doubled) teleport(w);
                }
            }
            return true;
        }
        if (inMap(mx, my)) {
            if (b == 0) {
                Waypoint hit = waypointAt(mx, my);
                if (hit != null) {
                    select(hit, false);
                    if (doubled) teleport(hit);
                    return true;
                }
                dragging = true;
                return true;
            }
            if (b == 1) {
                if (hoverValid) createAt(hoverX, hoverZ, hoverKnown, hoverH);
                return true;
            }
        }
        return super.mouseClicked(click, doubled);
    }

    private Waypoint waypointAt(double mx, double my) {
        Waypoint best = null;
        double bd = 64;
        for (Hit h : hits) {
            double dx = mx - h.x(), dy = my - h.y();
            double dd = dx * dx + dy * dy;
            if (dd < bd) {
                bd = dd;
                best = h.w();
            }
        }
        return best;
    }

    @Override
    public boolean mouseDragged(Click click, double dx, double dy) {
        if (dragging && click.button() == 0) {
            cx -= dx / zoom;
            cz -= dy / zoom;
            return true;
        }
        return super.mouseDragged(click, dx, dy);
    }

    @Override
    public boolean mouseReleased(Click click) {
        dragging = false;
        return super.mouseReleased(click);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        if (inPanel(mx, my)) {
            scroll -= (int) Math.round(v * ROW);
            clampScroll();
            return true;
        }
        if (v != 0) zoomAt(mx, my, v > 0 ? 1.25 : 0.8);
        return true;
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        if (PixelMapClient.OPEN.matchesKey(input)) {
            close();
            return true;
        }
        if (input.key() == GLFW.GLFW_KEY_SPACE && client != null && client.player != null) {
            cx = client.player.getX();
            cz = client.player.getZ();
            return true;
        }
        if (input.key() == GLFW.GLFW_KEY_EQUAL || input.key() == GLFW.GLFW_KEY_KP_ADD) {
            zoomAt(mcx(), mcy(), 1.25);
            return true;
        }
        if (input.key() == GLFW.GLFW_KEY_MINUS || input.key() == GLFW.GLFW_KEY_KP_SUBTRACT) {
            zoomAt(mcx(), mcy(), 0.8);
            return true;
        }
        return super.keyPressed(input);
    }
}
