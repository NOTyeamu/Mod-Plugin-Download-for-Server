package my.yeamu.pixelmap;

import my.yeamu.pixelui.api.PixelUI;
import my.yeamu.pixelui.api.Theme;
import my.yeamu.pixelui.render.Pixel;
import net.minecraft.block.MapColor;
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
import net.minecraft.client.texture.Sprite;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Полноэкранная карта мира. Издалека — плоские текстуры регионов, вблизи — настоящие
 * текстуры блоков в ортографической 3D-проекции (поворот и наклон камеры).
 * Справа — панель PixelUI со списком точек.
 */
public class MapScreen extends Screen {

    static final Theme THEME = Theme.DARK.withAccent(0xFF3FA9FF);
    static final int ROW = 24;
    static final double MIN_ZOOM = 0.125, MAX_ZOOM = 24, DETAIL = 5;
    static final int[] COLORS = {0xE53935, 0xFB8C00, 0xFDD835, 0x43A047, 0x00ACC1, 0x1E88E5, 0x8E24AA, 0xF5F5F5};
    private static final int WALL_TEX = 6, EDGE = 14, FLY_MS = 220;

    // камера переживает закрытие карты
    private static double zoom = 2, yaw, yawTarget, pitchOff;
    private static int tab;
    private static String selectedId = "";
    private static boolean iconsReady;

    private double cx, cz;
    private double refY = Double.NaN;
    private boolean dragging, rdrag, rmoved, openSent;
    private double rx0, ry0;
    private boolean flying;
    private double flyX0, flyZ0, flyX1, flyZ1;
    private long flyStart, lastFrame;
    private int mx0, my0, mx1, my1, px, py, pw, ph, listY, listH, scroll;
    private final List<Waypoint> shown = new ArrayList<>();
    private final List<Btn> buttons = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private String confirmDelete = "";
    private long confirmAt, lastTiles;
    private boolean hoverValid, hoverKnown;
    private int hoverX, hoverZ, hoverH;
    private int compX, compY;

    // параметры проекции текущего кадра
    private double cosT = 1, sinT, cosP, sinP = 1;
    private double psx, psy, ux, uz;
    private final Matrix3x2f tmp = new Matrix3x2f();
    private int[] gCol = new int[0], gH = new int[0], gB = new int[0], gD = new int[0];

    record Btn(int x, int y, int w, int h, String label, String icon, int base, boolean active, Runnable action) {
        boolean in(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record Hit(Waypoint w, int x, int y, boolean edge) {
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

    static void registerIcons() {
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

    /** Сервер прислал новый список точек (или изменились закрепы). */
    void pointsChanged() {
        shown.clear();
        for (Waypoint w : PixelMapClient.points) {
            if (tab == 1 && !w.mine) continue;
            if (tab == 2 && !w.pub) continue;
            shown.add(w);
        }
        String here = PixelMapClient.worldName;
        shown.sort(Comparator.comparing((Waypoint w) -> !Pins.isPinned(w.id))
                .thenComparing(w -> !w.world.equals(here))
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

    // ------------------------------------------------------------------ камера и проекция

    private double mcx() {
        return (mx0 + mx1) / 2.0;
    }

    private double mcy() {
        return (my0 + my1) / 2.0;
    }

    private static boolean detail() {
        return zoom >= DETAIL;
    }

    /** Наклон камеры в градусах: 90 — строго сверху. Вблизи сам наклоняется, плюс поправка игрока. */
    private static double pitchDeg() {
        if (!detail()) return 90;
        double t = Math.min(1, (zoom - DETAIL) / (12 - DETAIL));
        return Math.max(30, Math.min(90, 90 - t * 35 + pitchOff));
    }

    private void updateTrig() {
        cosT = Math.cos(yaw);
        sinT = Math.sin(yaw);
        double p = Math.toRadians(pitchDeg());
        sinP = Math.sin(p);
        cosP = Math.abs(Math.cos(p)) < 1e-4 ? 0 : Math.cos(p);
    }

    private void updateCamera() {
        long now = System.currentTimeMillis();
        double dt = lastFrame == 0 ? 0.016 : Math.min(0.1, (now - lastFrame) / 1000.0);
        lastFrame = now;
        double k = 1 - Math.exp(-dt * 16);
        yaw += (yawTarget - yaw) * k;
        if (Math.abs(yawTarget - yaw) < 1e-4) yaw = yawTarget;
        if (flying) {
            double t = Math.min(1, (now - flyStart) / (double) FLY_MS);
            double e = 1 - Math.pow(1 - t, 3);
            cx = flyX0 + (flyX1 - flyX0) * e;
            cz = flyZ0 + (flyZ1 - flyZ0) * e;
            if (t >= 1) flying = false;
        }
        updateTrig();
    }

    private void flyTo(double x, double z) {
        flyX0 = cx;
        flyZ0 = cz;
        flyX1 = x;
        flyZ1 = z;
        flyStart = System.currentTimeMillis();
        flying = true;
    }

    /** Мир → экран (результат в psx/psy). */
    private void project(double x, double y, double z) {
        double rx = x - cx, rz = z - cz;
        double u = rx * cosT - rz * sinT, v = rx * sinT + rz * cosT;
        psx = mcx() + u * zoom;
        psy = mcy() + v * zoom * sinP - (cosP == 0 ? 0 : (y - refY) * zoom * cosP);
    }

    /** Экран → смещение от центра камеры на высоте y (результат в ux/uz). */
    private void unprojectRel(double mx, double my, double y) {
        double u = (mx - mcx()) / zoom, w = (my - mcy()) / zoom;
        double v = (w + (cosP == 0 ? 0 : (y - refY) * cosP)) / sinP;
        ux = u * cosT + v * sinT;
        uz = -u * sinT + v * cosT;
    }

    /** Мировые границы видимой области на высотах lo..hi: {x0, z0, x1, z1}. */
    private double[] bounds(double lo, double hi) {
        double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        double[][] corners = {{mx0, my0}, {mx1, my0}, {mx0, my1}, {mx1, my1}};
        for (double y : new double[]{lo, hi})
            for (double[] c : corners) {
                unprojectRel(c[0], c[1], y);
                b[0] = Math.min(b[0], cx + ux);
                b[1] = Math.min(b[1], cz + uz);
                b[2] = Math.max(b[2], cx + ux);
                b[3] = Math.max(b[3], cz + uz);
            }
        return b;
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
        updateCamera();
        hits.clear();
        buttons.clear();

        c.enableScissor(mx0, my0, mx1, my1);
        if (d != null) {
            if (detail()) drawBlocks(c, d);
            else draw2d(c, d);
        }
        drawPlayers(c, mouseX, mouseY);
        drawWaypoints(c, d, mouseX, mouseY);
        c.disableScissor();

        if (active) updateHover(d, mouseX, mouseY);
        drawInfo(c);
        drawCompass(c, mouseX, mouseY);
        drawPanel(c, mouseX, mouseY);
        drawHint(c);
        if (active && d != null) requestTiles(d);
        if (TeleportFx.active()) {
            c.createNewRootLayer();
            TeleportFx.render(c);
        }
    }

    private void updateRef(MapData d) {
        double target;
        int bx = (int) Math.floor(cx), bz = (int) Math.floor(cz);
        if (d != null && d.colorId(bx, bz) != 0) target = d.height(bx, bz) + 1;
        else if (client != null && client.player != null) target = client.player.getY();
        else target = 64;
        if (Double.isNaN(refY)) refY = target;
        else refY += (target - refY) * 0.12;
    }

    private void draw2d(DrawContext c, MapData d) {
        boolean lod = zoom < 0.75;
        int[] budget = {lod ? 3 : 2};
        double[] b = bounds(refY, refY);
        int rx0 = Math.floorDiv((int) Math.floor(b[0]), MapData.RS), rx1 = Math.floorDiv((int) Math.floor(b[2]), MapData.RS);
        int rz0 = Math.floorDiv((int) Math.floor(b[1]), MapData.RS), rz1 = Math.floorDiv((int) Math.floor(b[3]), MapData.RS);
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
            project(r[0] * (double) MapData.RS, refY, r[1] * (double) MapData.RS);
            m.pushMatrix();
            tmp.set((float) (s * cosT), (float) (s * sinT * sinP), (float) (-s * sinT), (float) (s * cosT * sinP), (float) psx, (float) psy);
            m.mul(tmp);
            c.drawTexture(RenderPipelines.GUI_TEXTURED, id, 0, 0, 0f, 0f, n, n, n, n);
            m.popMatrix();
        }
    }

    private static int mul(int rgb, float f) {
        return MapData.scale(rgb & 0xFFFFFF, f);
    }

    private static int mulRgb(int a, int b, float f) {
        int r = ((a >> 16) & 0xFF) * ((b >> 16) & 0xFF) / 255;
        int g = ((a >> 8) & 0xFF) * ((b >> 8) & 0xFF) / 255;
        int bl = (a & 0xFF) * (b & 0xFF) / 255;
        return MapData.scale((r << 16) | (g << 8) | bl, f);
    }

    private static float depthShade(int depth) {
        return depth <= 1 ? 1.0f : depth <= 3 ? 0.9f : depth <= 7 ? 0.8f : depth <= 14 ? 0.7f : 0.6f;
    }

    /** Цвет, на который умножается текстура грани (окраска биома × освещение грани). */
    private static int faceColor(MapData d, BlockFaces f, boolean tinted, int bx, int bz, float light) {
        if (!tinted) return mul(0xFFFFFF, light);
        int t = f.tint == BlockFaces.TINT_FIXED ? f.fixed : d.tint(bx, bz, f.tint);
        return mul(t, light);
    }

    /** Объёмная карта: каждый столбец — верхняя грань и видимые стенки с текстурами блока. */
    private void drawBlocks(DrawContext c, MapData d) {
        double[] b = bounds(refY - 40, refY + 56);
        int bx0 = (int) Math.floor(b[0]) - 1, bz0 = (int) Math.floor(b[1]) - 1;
        int bx1 = (int) Math.ceil(b[2]) + 1, bz1 = (int) Math.ceil(b[3]) + 1;
        // защита от огромных областей при сильном наклоне
        int cxi = (int) Math.floor(cx), czi = (int) Math.floor(cz), lim = 260;
        bx0 = Math.max(bx0, cxi - lim);
        bx1 = Math.min(bx1, cxi + lim);
        bz0 = Math.max(bz0, czi - lim);
        bz1 = Math.min(bz1, czi + lim);
        int gw = bx1 - bx0 + 1, gh = bz1 - bz0 + 1;
        if (gw <= 2 || gh <= 2) return;
        int need = gw * gh;
        if (gCol.length < need) {
            gCol = new int[need];
            gH = new int[need];
            gB = new int[need];
            gD = new int[need];
        }
        d.grid(bx0, bz0, gw, gh, gCol, gH, gB, gD);

        Matrix3x2fStack m = c.getMatrices();
        float z16 = (float) (zoom / 16);
        // верхняя грань: s → +x, t → +z
        float t00 = (float) (z16 * cosT), t01 = (float) (z16 * sinT * sinP);
        float t10 = (float) (-z16 * sinT), t11 = (float) (z16 * cosT * sinP);
        float wall11 = (float) (z16 * cosP);
        boolean walls = cosP > 0.02;
        // видимые стенки и их направление (чтобы текстура шла слева направо)
        boolean zWall = walls && Math.abs(cosT) > 1e-3, xWall = walls && Math.abs(sinT) > 1e-3;
        int nzOff = cosT > 0 ? 1 : -1, nxOff = sinT > 0 ? 1 : -1;
        // стенка вдоль x (южная/северная)
        double zwX = cosT > 0 ? 0 : 1, zwZ = cosT > 0 ? 1 : 0, zwDir = cosT > 0 ? 1 : -1;
        float zw00 = (float) (z16 * zwDir * cosT), zw01 = (float) (z16 * zwDir * sinT * sinP);
        // стенка вдоль z (восточная/западная)
        double xwX = sinT > 0 ? 1 : 0, xwZ = sinT > 0 ? 1 : 0, xwDir = sinT > 0 ? -1 : 1;
        float xw00 = (float) (z16 * -xwDir * sinT), xw01 = (float) (z16 * xwDir * cosT * sinP);

        boolean zOuter = Math.abs(cosT) >= Math.abs(sinT);
        int zs = cosT >= 0 ? 1 : gh - 2, ze = cosT >= 0 ? gh - 1 : 0, zStep = cosT >= 0 ? 1 : -1;
        int xs = sinT >= 0 ? 1 : gw - 2, xe = sinT >= 0 ? gw - 1 : 0, xStep = sinT >= 0 ? 1 : -1;
        int outerS = zOuter ? zs : xs, outerE = zOuter ? ze : xe, outerStep = zOuter ? zStep : xStep;
        int innerS = zOuter ? xs : zs, innerE = zOuter ? xe : ze, innerStep = zOuter ? xStep : zStep;
        double margin = zoom * 1.5;
        int water = MapColor.WATER_BLUE.id;

        for (int o = outerS; o != outerE; o += outerStep) {
            for (int in = innerS; in != innerE; in += innerStep) {
                int gx = zOuter ? in : o, gz = zOuter ? o : in;
                int i = gz * gw + gx;
                int id = gCol[i];
                if (id == 0) continue;
                int h = gH[i];
                int bx = bx0 + gx, bz = bz0 + gz;
                double top = h + 1;
                project(bx + 0.5, top, bz + 0.5);
                double csx = psx, csy = psy;
                if (csx < mx0 - margin || csx > mx1 + margin || csy > my1 + margin) continue;
                int dropZ = 0, dropX = 0;
                if (zWall) {
                    int j = i + nzOff * gw;
                    if (gCol[j] != 0 && gH[j] < h) dropZ = h - gH[j];
                }
                if (xWall) {
                    int j = i + nxOff;
                    if (gCol[j] != 0 && gH[j] < h) dropX = h - gH[j];
                }
                double drop = Math.max(dropZ, dropX) * zoom * cosP;
                if (csy + drop < my0 - margin) continue;

                int depth = gD[i];
                int mapCol = MapData.shade(id, h, h, depth);
                BlockFaces f = BlockFaces.get(gB[i]);
                float wl = id == water ? depthShade(depth) : 1f;

                if (dropZ > 0) {
                    wall(c, m, f, d, bx, bz, mapCol, 0.8f, zw00, zw01, wall11, bx + zwX, bz + zwZ, top, dropZ);
                }
                if (dropX > 0) {
                    wall(c, m, f, d, bx, bz, mapCol, 0.62f, xw00, xw01, wall11, bx + xwX, bz + xwZ, top, dropX);
                }
                project(bx, top, bz);
                m.pushMatrix();
                tmp.set(t00, t01, t10, t11, (float) psx, (float) psy);
                m.mul(tmp);
                if (f == null || f.top == null) {
                    c.fill(0, 0, 16, 16, mapCol);
                } else {
                    if (f.needsBase) c.fill(0, 0, 16, 16, id == water ? mapCol : MapData.scale(mapCol & 0xFFFFFF, 0.85f));
                    c.drawSpriteStretched(RenderPipelines.GUI_TEXTURED, f.top, 0, 0, 16, 16,
                            faceColor(d, f, f.tintTop, bx, bz, wl));
                }
                m.popMatrix();
            }
        }
    }

    /** Стенка столбца: до WALL_TEX блоков текстурой, остальное — заливкой. */
    private void wall(DrawContext c, Matrix3x2fStack m, BlockFaces f, MapData d, int bx, int bz, int mapCol, float light,
                      float m00, float m01, float m11, double wx, double wz, double top, int blocks) {
        Sprite sp = f != null ? f.side : null;
        int tex = sp == null ? 0 : Math.min(blocks, WALL_TEX);
        int col = sp != null ? faceColor(d, f, f.tintSide, bx, bz, light) : 0;
        for (int k = 0; k < tex; k++) {
            project(wx, top - k, wz);
            m.pushMatrix();
            tmp.set(m00, m01, 0f, m11, (float) psx, (float) psy);
            m.mul(tmp);
            if (f.needsBase) c.fill(0, 0, 16, 16, mul(mapCol, light * 0.85f));
            c.drawSpriteStretched(RenderPipelines.GUI_TEXTURED, sp, 0, 0, 16, 16, col);
            m.popMatrix();
        }
        int rest = blocks - tex;
        if (rest <= 0) return;
        project(wx, top - tex, wz);
        m.pushMatrix();
        tmp.set(m00, m01, 0f, m11 * rest, (float) psx, (float) psy);
        m.mul(tmp);
        c.fill(0, 0, 16, 16, mul(mapCol, light * 0.8f));
        m.popMatrix();
    }

    private double pointHeight(MapData d, Waypoint w) {
        if (w.surface && d != null && d.colorId(w.x, w.z) != 0) return d.height(w.x, w.z) + 1;
        return w.y;
    }

    private boolean pin(Waypoint w) {
        return w.icon == null || w.icon.isEmpty() || w.icon.equals("pin");
    }

    /** Маркер точки: булавка её цвета или значок с выбранной иконкой. Возвращает верх маркера. */
    private int marker(DrawContext c, Waypoint w, int sx, int sy, boolean big, boolean sel) {
        int col = 0xFF000000 | w.color;
        if (pin(w)) {
            int scale = sel ? 3 : 2;
            int ix = sx - 4 * scale, iy = sy - 13 * scale / 2;
            if (sel) c.fill(sx - 1, sy - 1, sx + 2, sy + 2, 0xFFFFFFFF);
            Pixel.icon(c, "pixelmap_pin", ix, iy, scale, col, 1f);
            if (Pins.isPinned(w.id)) c.fill(ix + 8 * scale - 3, iy, ix + 8 * scale, iy + 3, 0xFFFFD83D);
            return iy;
        }
        int scale = big || sel ? 2 : 1;
        int bs = 8 * scale + 4;
        int x0 = sx - bs / 2, y0 = sy - bs - 3;
        // хвостик к точке
        c.fill(sx - 2, y0 + bs - 1, sx + 2, y0 + bs + 1, sel ? 0xFFFFFFFF : col);
        c.fill(sx - 1, y0 + bs + 1, sx + 1, sy, sel ? 0xFFFFFFFF : col);
        c.fill(x0 - 1, y0 - 1, x0 + bs + 1, y0 + bs + 1, 0xFF000000);
        c.fill(x0, y0, x0 + bs, y0 + bs, sel ? 0xFFFFFFFF : col);
        c.fill(x0 + 1, y0 + 1, x0 + bs - 1, y0 + bs - 1, 0xF0181818);
        Pixel.icon(c, w.icon, x0 + 2, y0 + 2, scale, col, 1f);
        if (Pins.isPinned(w.id)) c.fill(x0 + bs - 3, y0 - 1, x0 + bs + 1, y0 + 3, 0xFFFFD83D);
        return y0;
    }

    private void drawWaypoints(DrawContext c, MapData d, int mouseX, int mouseY) {
        String world = PixelMapClient.worldName;
        Waypoint hover = null;
        boolean hoverEdge = false;
        int hx = 0, hy = 0;
        boolean big = zoom >= 2;
        int ex0 = mx0 + EDGE, ex1 = mx1 - EDGE, ey0 = my0 + EDGE + 22, ey1 = my1 - EDGE - 14;
        double ocx = (ex0 + ex1) / 2.0, ocy = (ey0 + ey1) / 2.0;
        for (Waypoint w : PixelMapClient.points) {
            if (!w.world.equals(world)) continue;
            project(w.x + 0.5, pointHeight(d, w), w.z + 0.5);
            int sx = (int) Math.round(psx), sy = (int) Math.round(psy);
            boolean sel = w.id.equals(selectedId);
            if (sx >= mx0 + 4 && sx < mx1 - 4 && sy >= my0 + 4 && sy < my1 - 4) {
                int top = marker(c, w, sx, sy, big, sel);
                hits.add(new Hit(w, sx, (sy + top) / 2, false));
                if (Math.abs(mouseX - sx) <= 8 && mouseY >= top && mouseY <= sy) {
                    hover = w;
                    hx = sx;
                    hy = top;
                }
                if (zoom >= 1.5 || sel) label(c, w.name, sx, top - 11, sel ? 0xFFFFFFFF : 0xFFE0E0E0);
                continue;
            }
            // точка за краем — значок у края карты в её стороне
            double dx = psx - ocx, dy = psy - ocy;
            if (Math.abs(dx) < 1e-6 && Math.abs(dy) < 1e-6) continue;
            double t = Math.min(dx != 0 ? ((dx > 0 ? ex1 : ex0) - ocx) / dx : Double.MAX_VALUE,
                    dy != 0 ? ((dy > 0 ? ey1 : ey0) - ocy) / dy : Double.MAX_VALUE);
            int ex = (int) Math.round(ocx + dx * t), ey = (int) Math.round(ocy + dy * t);
            edgeBadge(c, w, ex, ey, Math.atan2(dx, -dy), sel);
            hits.add(new Hit(w, ex, ey, true));
            if (Math.abs(mouseX - ex) <= 8 && Math.abs(mouseY - ey) <= 8) {
                hover = w;
                hoverEdge = true;
                hx = ex;
                hy = ey - 8;
            }
        }
        if (hover != null && (zoom < 1.5 || hoverEdge) && !hover.id.equals(selectedId)) {
            String extra = "";
            if (client != null && client.player != null) {
                double dist = Math.sqrt(Math.pow(hover.x + 0.5 - client.player.getX(), 2) + Math.pow(hover.z + 0.5 - client.player.getZ(), 2));
                extra = " · " + Math.round(dist) + " м";
            }
            label(c, hover.name + extra, hx, hy - 11, 0xFFFFFFFF);
        }
    }

    private void edgeBadge(DrawContext c, Waypoint w, int ex, int ey, double angle, boolean sel) {
        int col = 0xFF000000 | w.color;
        Matrix3x2fStack m = c.getMatrices();
        // стрелка наружу
        m.pushMatrix();
        m.translate(ex, ey);
        m.rotate((float) angle);
        c.fill(-1, -12, 1, -11, 0xFF000000);
        c.fill(-2, -11, 2, -10, sel ? 0xFFFFFFFF : col);
        c.fill(-3, -10, 3, -9, sel ? 0xFFFFFFFF : col);
        c.fill(-4, -9, 4, -8, 0xFF000000);
        m.popMatrix();
        c.fill(ex - 7, ey - 7, ex + 7, ey + 7, 0xFF000000);
        c.fill(ex - 6, ey - 6, ex + 6, ey + 6, sel ? 0xFFFFFFFF : col);
        c.fill(ex - 5, ey - 5, ex + 5, ey + 5, 0xF0181818);
        Pixel.icon(c, pin(w) ? "pixelmap_pin" : w.icon, ex - 4, ey - 4, 1, col, 1f);
        if (Pins.isPinned(w.id)) c.fill(ex + 4, ey - 7, ex + 7, ey - 4, 0xFFFFD83D);
        if (client != null && client.player != null) {
            double dist = Math.sqrt(Math.pow(w.x + 0.5 - client.player.getX(), 2) + Math.pow(w.z + 0.5 - client.player.getZ(), 2));
            String s = dist >= 10000 ? Math.round(dist / 1000) + " км" : Math.round(dist) + " м";
            int tw = textRenderer.getWidth(s);
            int ty = ey + 9;
            if (ty + 9 > my1 - 16) ty = ey - 19;
            c.fill(ex - tw / 2 - 2, ty - 1, ex + tw / 2 + 2, ty + 9, 0xB0000000);
            c.drawText(textRenderer, s, ex - tw / 2, ty, 0xFFE0E0E0, false);
        }
    }

    private void label(DrawContext c, String s, int cxp, int y, int color) {
        String t = textRenderer.trimToWidth(s, 140);
        int w = textRenderer.getWidth(t);
        c.fill(cxp - w / 2 - 2, y - 1, cxp + w / 2 + 2, y + 9, 0xB0000000);
        c.drawText(textRenderer, t, cxp - w / 2, y, color, true);
    }

    private SkinTextures skin(UUID id) {
        ClientPlayNetworkHandler nh = client == null ? null : client.getNetworkHandler();
        PlayerListEntry e = nh == null ? null : nh.getPlayerListEntry(id);
        return e != null ? e.getSkinTextures() : DefaultSkinHelper.getSkinTextures(id);
    }

    /** Экранный угол направления взгляда (0 — вверх, по часовой). */
    private double screenAngle(float mcYaw) {
        double fx = -Math.sin(Math.toRadians(mcYaw)), fz = Math.cos(Math.toRadians(mcYaw));
        double du = fx * cosT - fz * sinT, dv = (fx * sinT + fz * cosT) * sinP;
        return Math.atan2(du, -dv);
    }

    private static final String[] ARROW = {
            "....k....",
            "...kwk...",
            "..kwwwk..",
            ".kwwwwwk.",
            "kwwwkwwwk",
            "kwwk.kwwk",
            "kkk...kkk"};

    /** Пиксельная стрелка-указатель вокруг головы, повёрнутая по взгляду. */
    private void arrow(DrawContext c, int sx, int sy, double angle, int size, int fill) {
        int ps = size >= 14 ? 2 : 1;
        Matrix3x2fStack m = c.getMatrices();
        m.pushMatrix();
        m.translate(sx, sy);
        m.rotate((float) angle);
        int ox = -ARROW[0].length() * ps / 2, oy = -size / 2 - 1 - ARROW.length * ps + ps;
        for (int r = 0; r < ARROW.length; r++) {
            String row = ARROW[r];
            for (int col = 0; col < row.length(); col++) {
                char ch = row.charAt(col);
                if (ch == '.') continue;
                int x = ox + col * ps, y = oy + r * ps;
                c.fill(x, y, x + ps, y + ps, ch == 'k' ? 0xFF000000 : fill);
            }
        }
        m.popMatrix();
    }

    private void drawPlayers(DrawContext c, int mouseX, int mouseY) {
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
            project(r.x, r.y, r.z);
            int sx = (int) Math.round(psx), sy = (int) Math.round(psy);
            if (sx < mx0 - size || sx > mx1 + size || sy < my0 - size || sy > my1 + size) continue;
            int s2 = size - 2;
            arrow(c, sx, sy, screenAngle(r.yaw), s2, 0xFFC8C8C8);
            head(c, skin(id), sx, sy, s2, 0xFF000000);
            if (Math.abs(mouseX - sx) <= s2 / 2 && Math.abs(mouseY - sy) <= s2 / 2) {
                hoverName = r.name;
                hnx = sx;
                hny = sy - s2 / 2 - 13;
            } else if (zoom >= 3) {
                label(c, r.name, sx, sy - s2 / 2 - 13, 0xFFC8C8C8);
            }
        }
        if (client != null && client.player != null) {
            project(client.player.getX(), client.player.getY(), client.player.getZ());
            int sx = (int) Math.round(psx), sy = (int) Math.round(psy);
            sx = Math.max(mx0 + 10, Math.min(mx1 - 10, sx));
            sy = Math.max(my0 + 10, Math.min(my1 - 10, sy));
            arrow(c, sx, sy, screenAngle(client.player.getYaw()), size, 0xFFFFFFFF);
            head(c, skin(client.player.getUuid()), sx, sy, size, 0xFFFFFFFF);
        }
        if (hoverName != null) label(c, hoverName, hnx, hny, 0xFFFFFFFF);
    }

    private static void head(DrawContext c, SkinTextures skin, int sx, int sy, int size, int border) {
        int x = sx - size / 2, y = sy - size / 2;
        c.fill(x - 2, y - 2, x + size + 2, y + size + 2, 0xFF000000);
        c.fill(x - 1, y - 1, x + size + 1, y + size + 1, border);
        PlayerSkinDrawer.draw(c, skin, x, y, size);
    }

    private void updateHover(MapData d, int mouseX, int mouseY) {
        hoverValid = inMap(mouseX, mouseY);
        hoverKnown = false;
        if (!hoverValid) return;
        if (d != null && detail() && cosP > 0) {
            int hi = (int) Math.ceil(refY + 80), lo = (int) Math.floor(refY - 80);
            for (int y = hi; y >= lo; y--) {
                unprojectRel(mouseX, mouseY, y);
                int bx = (int) Math.floor(cx + ux), bz = (int) Math.floor(cz + uz);
                if (d.colorId(bx, bz) == 0) continue;
                int h = d.height(bx, bz);
                if (h + 1 >= y) {
                    hoverX = bx;
                    hoverZ = bz;
                    hoverH = h;
                    hoverKnown = true;
                    return;
                }
            }
        }
        unprojectRel(mouseX, mouseY, refY);
        hoverX = (int) Math.floor(cx + ux);
        hoverZ = (int) Math.floor(cz + uz);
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
        String line = s + "   ·   " + z + (detail() && pitchDeg() < 89.5 ? "  3D" : "");
        int w = textRenderer.getWidth(line) + 12;
        Pixel.panel(c, 6, 6, w, 18, THEME, 0.92f);
        c.drawText(textRenderer, line, 12, 11, 0xFFFFFFFF, true);
    }

    /** Компас в углу карты: показывает, где север; клик — вернуть поворот и наклон. */
    private void drawCompass(DrawContext c, int mouseX, int mouseY) {
        int size = 34;
        compX = mx1 - size - 6;
        compY = my0 + 6;
        boolean hv = mouseX >= compX && mouseX < compX + size && mouseY >= compY && mouseY < compY + size;
        Pixel.panel(c, compX, compY, size, size, THEME, 0.92f);
        if (hv) c.fill(compX + 2, compY + 2, compX + size - 2, compY + size - 2, 0x22FFFFFF);
        int ccx = compX + size / 2, ccy = compY + size / 2;
        Matrix3x2fStack m = c.getMatrices();
        m.pushMatrix();
        m.translate(ccx, ccy);
        m.rotate((float) yaw);
        c.fill(-1, -10, 1, 0, 0xFFFF4B4B);
        c.fill(-2, -8, 2, -1, 0xFFFF4B4B);
        c.fill(-1, 0, 1, 10, 0xFFD0D0D0);
        c.fill(-2, 1, 2, 8, 0xFFD0D0D0);
        m.popMatrix();
        c.fill(ccx - 1, ccy - 1, ccx + 1, ccy + 1, 0xFF000000);
        String[] names = {"С", "В", "Ю", "З"};
        for (int i = 0; i < 4; i++) {
            double a = yaw + i * Math.PI / 2;
            int lx = (int) Math.round(ccx + Math.sin(a) * 12), ly = (int) Math.round(ccy - Math.cos(a) * 12);
            if (i == 0) {
                int tw = textRenderer.getWidth(names[i]);
                c.drawText(textRenderer, names[i], lx - tw / 2 + 1, ly - 3, 0xFFFF6B6B, true);
            }
        }
    }

    private void drawHint(DrawContext c) {
        String h = "ЛКМ — двигать · ПКМ — точка · ПКМ+тянуть — повернуть" + (detail() ? "/наклонить" : "")
                + " · Q/E — поворот · R — сброс · Пробел — к себе · "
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
        boolean iconOnly = b.label().isEmpty() && b.icon() != null;
        Pixel.button(c, textRenderer, b.x(), b.y(), b.w(), b.h(), Text.literal(b.label()), iconOnly ? null : b.icon(),
                b.base(), THEME.accent(), hover, b.active(), 1f);
        if (iconOnly) {
            // по центру лицевой части кнопки (без нижней тёмной толщины)
            Pixel.icon(c, b.icon(), b.x() + (b.w() - 8) / 2, b.y() + 2 + (b.h() - 5 - 8) / 2, 1, THEME.accent(),
                    b.active() ? 1f : 0.5f);
        }
    }

    private void drawPanel(DrawContext c, int mouseX, int mouseY) {
        Pixel.panel(c, px, py, pw, ph, THEME, 1f);
        Pixel.icon(c, "map", px + 8, py + 7, 2, THEME.accent(), 1f);
        c.drawText(textRenderer, "Карта мира", px + 28, py + 7, 0xFFFFFFFF, true);
        c.drawText(textRenderer, textRenderer.trimToWidth(PixelMapClient.dimensionLabel() + " · " + PixelMapClient.worldName, pw - 34),
                px + 28, py + 17, 0xFF9A9A9A, false);
        Pixel.separator(c, px + 4, px + pw - 4, py + 28, THEME, 1f);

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

        // низ панели — клавиша карты (окно «Привязки клавиш»)
        int footY = py + ph - 8 - 18;
        String key = PixelMapClient.OPEN.getBoundKeyLocalizedText().getString();
        button(c, mouseX, mouseY, new Btn(px + 8, footY, pw - 16, 18, "Клавиша карты: " + key, "key", 0xFF3A3A3A, true, this::openKeybinds));

        Waypoint sel = selected();
        int actionsH = sel != null ? 66 : 0;
        listY = py + 78;
        listH = footY - 6 - actionsH - listY;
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
            float a = other ? 0.5f : 1f;
            int col = 0xFF000000 | w.color;
            // значок точки
            c.fill(x0 + 2, y + 2, x0 + 20, y + 20, Pixel.alpha(col, a));
            c.fill(x0 + 3, y + 3, x0 + 19, y + 19, Pixel.alpha(0xFF181818, a));
            Pixel.icon(c, pin(w) ? "pixelmap_pin" : w.icon, x0 + 3, y + 3, 2, col, a);
            boolean pinned = Pins.isPinned(w.id);
            int right = x1 - 12;
            int tx = x0 + 24, room = right - tx - (w.pub ? 12 : 2);
            c.drawText(textRenderer, textRenderer.trimToWidth(w.name, room), tx, y + 3, other ? 0xFF9A9A9A : 0xFFFFFFFF, true);
            String sub = other ? w.world + " · " + w.coords() : w.coords();
            if (!w.mine && !w.owner.isEmpty()) sub += " · " + w.owner;
            c.drawText(textRenderer, textRenderer.trimToWidth(sub, x1 - tx - 2), tx, y + 13, 0xFF8A8A8A, false);
            if (w.pub) Pixel.icon(c, "globe", right - 10, y + 3, 1, 0xFF6FF2F2, 1f);
            // закрепить — флажок справа в строке
            boolean pinHover = mouseX >= right && mouseX < x1 && mouseY >= y + 1 && mouseY < y + 13;
            if (pinned || hv) {
                Pixel.icon(c, "bookmark", right + 1, y + 3, 1, 0xFFFFD83D, pinned ? 1f : pinHover ? 0.9f : 0.35f);
            }
        }
        c.disableScissor();
        if (shown.size() * ROW > listH) {
            int total = shown.size() * ROW;
            int bh = Math.max(12, listH * listH / total);
            int by = listY + (listH - bh) * scroll / Math.max(1, total - listH);
            c.fill(px + pw - 5, by, px + pw - 3, by + bh, 0xFF6A6A6A);
        }

        if (sel != null) {
            int y = footY - 6 - actionsH + 4;
            Pixel.separator(c, px + 4, px + pw - 4, y - 3, THEME, 1f);
            int bw = (pw - 16 - 4) / 2;
            button(c, mouseX, mouseY, new Btn(px + 8, y + 2, pw - 16, 18, "Телепорт", "compass", 0xFF1565C0,
                    PixelMapClient.canTp, () -> PixelMapClient.teleport(sel.id)));
            button(c, mouseX, mouseY, new Btn(px + 8, y + 22, bw, 18, "Изменить", "pencil", 0xFF3A3A3A,
                    sel.edit, () -> edit(sel)));
            boolean confirm = sel.id.equals(confirmDelete) && System.currentTimeMillis() - confirmAt < 3000;
            button(c, mouseX, mouseY, new Btn(px + 8 + bw + 4, y + 22, bw, 18, confirm ? "Точно?" : "Удалить", "trash",
                    confirm ? 0xFFC62828 : 0xFF5A2A2A, sel.edit, () -> delete(sel)));
            boolean pinned = Pins.isPinned(sel.id);
            button(c, mouseX, mouseY, new Btn(px + 8, y + 42, pw - 16, 18, pinned ? "Открепить" : "Закрепить", "bookmark",
                    pinned ? 0xFF6B5A1E : 0xFF3A3A3A, true, () -> togglePin(sel)));
        }
    }

    // ------------------------------------------------------------------ действия

    private void togglePin(Waypoint w) {
        Pins.toggle(w.id);
        pointsChanged();
    }

    private void select(Waypoint w, boolean center) {
        selectedId = w.id;
        confirmDelete = "";
        if (center && w.world.equals(PixelMapClient.worldName)) flyTo(w.x + 0.5, w.z + 0.5);
    }

    private void openKeybinds() {
        if (client != null) client.setScreen(new KeybindsScreen(this, client.options));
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
        c.icon = w.icon;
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
        flying = false;
        unprojectRel(mouseX, mouseY, refY);
        double wx = cx + ux, wz = cz + uz;
        double nz = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * factor));
        if (Math.abs(nz - 1) < 0.06) nz = 1;
        zoom = nz;
        updateTrig();
        unprojectRel(mouseX, mouseY, refY);
        cx = wx - ux;
        cz = wz - uz;
    }

    private void rotate(double delta) {
        yawTarget += delta;
    }

    private void resetView() {
        double twoPi = Math.PI * 2;
        yaw = ((yaw % twoPi) + twoPi + Math.PI) % twoPi - Math.PI;
        yawTarget = 0;
        pitchOff = 0;
    }

    private void requestTiles(MapData d) {
        long now = System.currentTimeMillis();
        if (!PixelMapClient.serverTiles || zoom < 0.5 || now - lastTiles < 1000) return;
        lastTiles = now;
        double[] b = bounds(refY - 16, refY + 16);
        int cx0 = Math.floorDiv((int) Math.floor(b[0]), 16), cx1 = Math.floorDiv((int) Math.floor(b[2]), 16);
        int cz0 = Math.floorDiv((int) Math.floor(b[1]), 16), cz1 = Math.floorDiv((int) Math.floor(b[3]), 16);
        int ccxi = Math.floorDiv((int) Math.floor(cx), 16), cczi = Math.floorDiv((int) Math.floor(cz), 16);
        cx0 = Math.max(cx0, ccxi - 24);
        cx1 = Math.min(cx1, ccxi + 24);
        cz0 = Math.max(cz0, cczi - 24);
        cz1 = Math.min(cz1, cczi + 24);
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
        if (TeleportFx.active()) return true;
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
                    int rowY = listY + idx * ROW - scroll;
                    int x1 = px + pw - 6;
                    if (mx >= x1 - 12 && mx < x1 && my >= rowY + 1 && my < rowY + 13) {
                        Pixel.sound("minecraft:ui.button.click", 1.2f);
                        togglePin(w);
                        return true;
                    }
                    select(w, true);
                    if (doubled) PixelMapClient.teleport(w.id);
                }
            }
            return true;
        }
        if (b == 0 && mx >= compX && mx < compX + 34 && my >= compY && my < compY + 34) {
            Pixel.sound("minecraft:ui.button.click", 1f);
            resetView();
            return true;
        }
        if (inMap(mx, my)) {
            if (b == 0) {
                Hit hit = hitAt(mx, my);
                if (hit != null) {
                    select(hit.w(), hit.edge());
                    if (doubled) PixelMapClient.teleport(hit.w().id);
                    return true;
                }
                dragging = true;
                flying = false;
                return true;
            }
            if (b == 1) {
                rdrag = true;
                rmoved = false;
                rx0 = mx;
                ry0 = my;
                return true;
            }
        }
        return super.mouseClicked(click, doubled);
    }

    private Hit hitAt(double mx, double my) {
        Hit best = null;
        double bd = 81;
        for (Hit h : hits) {
            double dx = mx - h.x(), dy = my - h.y();
            double dd = dx * dx + dy * dy;
            if (dd < bd) {
                bd = dd;
                best = h;
            }
        }
        return best;
    }

    @Override
    public boolean mouseDragged(Click click, double dx, double dy) {
        if (dragging && click.button() == 0) {
            double du = dx / zoom, dv = dy / (zoom * sinP);
            cx -= du * cosT + dv * sinT;
            cz -= -du * sinT + dv * cosT;
            return true;
        }
        if (rdrag && click.button() == 1) {
            if (!rmoved && Math.abs(click.x() - rx0) + Math.abs(click.y() - ry0) > 3) rmoved = true;
            if (rmoved) {
                yaw += dx * 0.012;
                yawTarget = yaw;
                if (detail()) pitchOff = Math.max(-60, Math.min(60, pitchOff + dy * 0.5));
                updateTrig();
            }
            return true;
        }
        return super.mouseDragged(click, dx, dy);
    }

    @Override
    public boolean mouseReleased(Click click) {
        if (click.button() == 1 && rdrag) {
            rdrag = false;
            if (!rmoved && hoverValid) createAt(hoverX, hoverZ, hoverKnown, hoverH);
            return true;
        }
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
        int k = input.key();
        if (k == GLFW.GLFW_KEY_SPACE && client != null && client.player != null) {
            flyTo(client.player.getX(), client.player.getZ());
            return true;
        }
        if (k == GLFW.GLFW_KEY_Q) {
            rotate(-Math.PI / 4);
            return true;
        }
        if (k == GLFW.GLFW_KEY_E) {
            rotate(Math.PI / 4);
            return true;
        }
        if (k == GLFW.GLFW_KEY_R) {
            resetView();
            return true;
        }
        if (k == GLFW.GLFW_KEY_EQUAL || k == GLFW.GLFW_KEY_KP_ADD) {
            zoomAt(mcx(), mcy(), 1.25);
            return true;
        }
        if (k == GLFW.GLFW_KEY_MINUS || k == GLFW.GLFW_KEY_KP_SUBTRACT) {
            zoomAt(mcx(), mcy(), 0.8);
            return true;
        }
        return super.keyPressed(input);
    }
}
