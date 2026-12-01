package my.yeamu.pixelmap;

import net.minecraft.block.MapColor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.texture.Sprite;
import net.minecraft.resource.Resource;
import net.minecraft.util.Identifier;
import org.joml.Matrix3x2fStack;

import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Настоящая 3D-карта: программная трассировка лучей по карте высот с перспективной камерой.
 * <p>
 * Для каждого пикселя из камеры выпускается луч; он идёт по сетке столбцов (2D DDA, с пропуском пустых
 * участков 8×8) до первой грани — верха столбца или его стенки. Грань красится настоящей текстурой блока
 * (с окраской травы/листвы/воды по биому и мип-уровнями вдали), освещением по стороне света, мягкой тенью
 * у подножий и туманом у горизонта. Перекрытия честные: гора закрывает то, что за ней.
 * Картинка — динамическая текстура на месте карты; заодно строится буфер «какой столбец под пикселем».
 */
final class Terrain3D {

    /** Вертикальный угол обзора камеры. */
    static final double FOV = Math.toRadians(50);
    private static final int BUDGET = 480_000, C = 8, BANDS = 32, MAX_GRID = 768;
    private static final int KNOWN = 1, WATER = 2;
    private static final int EMPTY = Integer.MIN_VALUE / 4;
    private static int counter;

    // ------------------------------------------------------------------ камера
    /** Позиция камеры, вектора вправо (r, по y — 0), вверх (u) и взгляда (l). */
    double cX, cY, cZ, rX, rZ, uX, uY, uZ, lX, lY, lZ;
    /** Фокус в пикселях экрана (GUI) и в пикселях рендера; масштаб рендер/GUI. */
    double focalGui, focal, scale = 1;
    double maxDist, dist, tX, tY, tZ;
    /** Размер картинки в пикселях рендера и область карты в GUI. */
    int W, H, mapW, mapH;

    // ------------------------------------------------------------------ сетка столбцов
    private int gx0, gz0, gw, gh, cw, ch;
    private int[] col = new int[0], hgt = new int[0], blk = new int[0], dep = new int[0];
    private int[] topT = new int[0], sideT = new int[0], topMul = new int[0], sideMul = new int[0], base = new int[0], flags = new int[0];
    private int[] coarse = new int[0];
    private int minH, maxH;
    private long builtAt;
    private int builtVersion = -1;
    private MapData builtFor;
    private boolean hasGrid;

    // ------------------------------------------------------------------ выход
    private int[] px = new int[0], pick = new int[0];
    private NativeImageBackedTexture tex;
    private Identifier texId;
    private int texW, texH;
    private long lastKey;

    // ------------------------------------------------------------------ текстуры блоков
    private static final Map<Identifier, Integer> TEX_INDEX = new HashMap<>();
    private static int[][][] texMips = new int[0][][];

    /** Индексы текстур верха и боков по raw id блока (-2 — ещё не искали). */
    private static int[] rawTop = new int[0], rawSide = new int[0];

    /** Сбросить текстуры (смена мира/ресурспака). */
    static void clearTextures() {
        TEX_INDEX.clear();
        texMips = new int[0][][];
        rawTop = new int[0];
        rawSide = new int[0];
    }

    private static int texFor(int raw, BlockFaces f, boolean top) {
        if (raw < 0) return -1;
        if (raw >= rawTop.length) {
            int n = Math.max(raw + 1, rawTop.length * 2 + 64), old = rawTop.length;
            rawTop = Arrays.copyOf(rawTop, n);
            rawSide = Arrays.copyOf(rawSide, n);
            Arrays.fill(rawTop, old, n, -2);
            Arrays.fill(rawSide, old, n, -2);
        }
        int[] arr = top ? rawTop : rawSide;
        int v = arr[raw];
        if (v != -2) return v;
        v = top ? texIndex(f.top) : f.side == f.top ? texFor(raw, f, true) : texIndex(f.side);
        arr[raw] = v;
        return v;
    }

    // ================================================================== камера

    /**
     * Камера-орбита вокруг точки (x, y, z): yaw — поворот карты, pitch — наклон (π/2 — строго сверху),
     * zoom — пикселей GUI на блок в точке прицела. gs — пикселей экрана на пиксель GUI.
     */
    void setCamera(double x, double y, double z, double yaw, double pitch, double zoom, int mw, int mh, double gs, boolean fast) {
        mapW = Math.max(1, mw);
        mapH = Math.max(1, mh);
        double physW = mapW * gs, physH = mapH * gs;
        int k = 1;
        int budget = fast ? BUDGET / 4 : BUDGET;
        while ((physW / k) * (physH / k) > budget && k < 16) k++;
        scale = gs / k;
        W = Math.max(1, (int) Math.ceil(mapW * scale));
        H = Math.max(1, (int) Math.ceil(mapH * scale));
        focalGui = (mapH / 2.0) / Math.tan(FOV / 2);
        focal = focalGui * scale;
        dist = focalGui / zoom;
        double ct = Math.cos(yaw), st = Math.sin(yaw), cp = Math.cos(pitch), sp = Math.sin(pitch);
        // при наклоне видно дальше — к горизонту
        maxDist = dist * 2.6 + 64 + 260 * cp * cp;
        rX = ct;
        rZ = -st;
        double fX = -st, fZ = -ct;
        lX = fX * cp;
        lY = -sp;
        lZ = fZ * cp;
        uX = fX * sp;
        uY = cp;
        uZ = fZ * sp;
        tX = x;
        tY = y;
        tZ = z;
        cX = x - lX * dist;
        cY = y - lY * dist;
        cZ = z - lZ * dist;
    }

    /** Глубина точки вдоль взгляда (≤ 0 — позади камеры). */
    double depthOf(double x, double y, double z) {
        return (x - cX) * lX + (y - cY) * lY + (z - cZ) * lZ;
    }

    /** Мир → смещение от центра карты в GUI (out[0], out[1]); возвращает глубину. */
    double project(double x, double y, double z, double[] out) {
        double dx = x - cX, dy = y - cY, dz = z - cZ;
        double xc = dx * rX + dz * rZ, yc = dx * uX + dy * uY + dz * uZ, zc = dx * lX + dy * lY + dz * lZ;
        double zz = Math.max(zc, 0.05);
        out[0] = focalGui * xc / zz;
        out[1] = -focalGui * yc / zz;
        return zc;
    }

    /**
     * Смещение от центра карты в GUI → точка на высоте y (out[0] = x, out[1] = z).
     * Если луч не пересекает эту высоту (выше горизонта) — точка на пределе дальности; возвращает false.
     */
    boolean unproject(double ox, double oy, double y, double[] out) {
        double dx = lX * focalGui + rX * ox - uX * oy;
        double dy = lY * focalGui - uY * oy;
        double dz = lZ * focalGui + rZ * ox - uZ * oy;
        if (Math.abs(dy) > 1e-9) {
            double t = (y - cY) / dy;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (t > 0 && t * len <= maxDist * 1.5) {
                out[0] = cX + dx * t;
                out[1] = cZ + dz * t;
                return true;
            }
        }
        double hl = Math.sqrt(dx * dx + dz * dz);
        if (hl < 1e-9) {
            out[0] = tX;
            out[1] = tZ;
        } else {
            out[0] = cX + dx / hl * maxDist;
            out[1] = cZ + dz / hl * maxDist;
        }
        return false;
    }

    // ================================================================== выбор столбца

    /** Столбец под точкой экрана (GUI относительно левого верхнего угла карты): {x, z, высота} или null. */
    int[] pickAt(double gx, double gy) {
        if (!hasGrid || px.length < W * H) return null;
        int x = (int) Math.floor(gx * scale), y = (int) Math.floor(gy * scale);
        if (x < 0 || y < 0 || x >= W || y >= H) return null;
        int i = pick[y * W + x];
        if (i < 0 || i >= gw * gh) return null;
        return new int[]{gx0 + i % gw, gz0 + i / gw, hgt[i]};
    }

    // ================================================================== отрисовка

    /** Нарисовать 3D-карту в область (x0, y0) размером mapW×mapH GUI. Перерисовка — только если что-то изменилось. */
    void draw(DrawContext c, MapData d, int x0, int y0) {
        long now = System.currentTimeMillis();
        boolean rebuilt = ensureGrid(d, now);
        long key = Double.doubleToLongBits(cX) * 31 + Double.doubleToLongBits(cY);
        key = key * 31 + Double.doubleToLongBits(cZ);
        key = key * 31 + Double.doubleToLongBits(lX) + 7 * Double.doubleToLongBits(lY) + 13 * Double.doubleToLongBits(lZ);
        key = key * 31 + Double.doubleToLongBits(focal) + W * 7919L + H * 104729L;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (tex == null || texW != W || texH != H) {
            close();
            texId = Identifier.of("pixelmap", "terrain/" + (counter++));
            tex = new NativeImageBackedTexture(() -> "pixelmap terrain", W, H, true);
            mc.getTextureManager().registerTexture(texId, tex);
            texW = W;
            texH = H;
            rebuilt = true;
        }
        if (rebuilt || key != lastKey) {
            lastKey = key;
            trace();
            NativeImage img = tex.getImage();
            if (img != null) {
                int[] p = px;
                for (int y = 0; y < H; y++) {
                    int row = y * W;
                    for (int x = 0; x < W; x++) img.setColorArgb(x, y, p[row + x]);
                }
                tex.upload();
            }
        }
        Matrix3x2fStack m = c.getMatrices();
        m.pushMatrix();
        m.translate(x0, y0);
        m.scale((float) (1.0 / scale));
        c.drawTexture(RenderPipelines.GUI_TEXTURED, texId, 0, 0, 0f, 0f, W, H, W, H);
        m.popMatrix();
    }

    void close() {
        if (texId != null) MinecraftClient.getInstance().getTextureManager().destroyTexture(texId);
        texId = null;
        tex = null;
        texW = texH = 0;
        lastKey = 0;
    }

    /** Мировые границы сетки, которую сейчас видно: {x0, z0, x1, z1}. */
    double[] viewBounds() {
        double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        double[] o = new double[2];
        double hw = mapW / 2.0, hh = mapH / 2.0;
        double[][] corners = {{-hw, -hh}, {hw, -hh}, {-hw, hh}, {hw, hh}, {0, -hh}, {0, hh}, {-hw, 0}, {hw, 0}};
        for (double y : new double[]{tY - 48, tY + 40})
            for (double[] cr : corners) {
                unproject(cr[0], cr[1], y, o);
                b[0] = Math.min(b[0], o[0]);
                b[1] = Math.min(b[1], o[1]);
                b[2] = Math.max(b[2], o[0]);
                b[3] = Math.max(b[3], o[1]);
            }
        b[0] = Math.max(b[0], tX - maxDist);
        b[1] = Math.max(b[1], tZ - maxDist);
        b[2] = Math.min(b[2], tX + maxDist);
        b[3] = Math.min(b[3], tZ + maxDist);
        return b;
    }

    // ================================================================== сетка

    private boolean ensureGrid(MapData d, long now) {
        double[] b = viewBounds();
        int x0 = (int) Math.floor(b[0]) - 2, z0 = (int) Math.floor(b[1]) - 2;
        int x1 = (int) Math.ceil(b[2]) + 2, z1 = (int) Math.ceil(b[3]) + 2;
        int cxI = (int) Math.floor(tX), czI = (int) Math.floor(tZ), half = MAX_GRID / 2 - 4;
        x0 = Math.max(x0, cxI - half);
        z0 = Math.max(z0, czI - half);
        x1 = Math.min(x1, cxI + half);
        z1 = Math.min(z1, czI + half);
        boolean inside = hasGrid && builtFor == d && x0 >= gx0 && z0 >= gz0 && x1 <= gx0 + gw && z1 <= gz0 + gh;
        boolean stale = hasGrid && d.version != builtVersion && now - builtAt > 250;
        if (inside && !stale) return false;
        int m = 48;
        x0 = Math.max(x0 - m, cxI - MAX_GRID / 2);
        z0 = Math.max(z0 - m, czI - MAX_GRID / 2);
        x1 = Math.min(x1 + m, cxI + MAX_GRID / 2);
        z1 = Math.min(z1 + m, czI + MAX_GRID / 2);
        build(d, x0, z0, Math.max(2, x1 - x0), Math.max(2, z1 - z0));
        builtFor = d;
        builtVersion = d.version;
        builtAt = now;
        hasGrid = true;
        return true;
    }

    private void build(MapData d, int x0, int z0, int w, int h) {
        int n = w * h;
        if (col.length < n) {
            col = new int[n];
            hgt = new int[n];
            blk = new int[n];
            dep = new int[n];
            topT = new int[n];
            sideT = new int[n];
            topMul = new int[n];
            sideMul = new int[n];
            base = new int[n];
            flags = new int[n];
        }
        gx0 = x0;
        gz0 = z0;
        gw = w;
        gh = h;
        d.grid(x0, z0, w, h, col, hgt, blk, dep);
        int water = MapColor.WATER_BLUE.id;
        minH = Integer.MAX_VALUE;
        maxH = Integer.MIN_VALUE;
        long tintKey = Long.MIN_VALUE;
        int tg = 0, tf = 0, tw = 0;
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                int id = col[i];
                if (id == 0) {
                    flags[i] = 0;
                    continue;
                }
                int hh = hgt[i];
                if (hh < minH) minH = hh;
                if (hh + 1 > maxH) maxH = hh + 1;
                int bx = x0 + x, bz = z0 + z;
                boolean isWater = id == water;
                flags[i] = KNOWN | (isWater ? WATER : 0);
                base[i] = MapData.shade(id, hh, hh, dep[i]) & 0xFFFFFF;
                BlockFaces f = BlockFaces.get(blk[i]);
                if (f == null) {
                    topT[i] = sideT[i] = -1;
                    topMul[i] = sideMul[i] = 0xFFFFFF;
                    continue;
                }
                topT[i] = texFor(blk[i], f, true);
                sideT[i] = texFor(blk[i], f, false);
                int tint = 0xFFFFFF;
                if (f.tintTop || f.tintSide) {
                    if (f.tint == BlockFaces.TINT_FIXED) tint = f.fixed;
                    else {
                        long ck = PixelMapClient.ckey(bx >> 4, bz >> 4);
                        if (ck != tintKey) {
                            tintKey = ck;
                            tg = d.tint(bx, bz, BlockFaces.TINT_GRASS);
                            tf = d.tint(bx, bz, BlockFaces.TINT_FOLIAGE);
                            tw = d.tint(bx, bz, BlockFaces.TINT_WATER);
                        }
                        tint = f.tint == BlockFaces.TINT_GRASS ? tg : f.tint == BlockFaces.TINT_FOLIAGE ? tf : tw;
                    }
                }
                topMul[i] = f.tintTop ? tint : 0xFFFFFF;
                sideMul[i] = f.tintSide ? tint : 0xFFFFFF;
            }
        }
        if (minH == Integer.MAX_VALUE) {
            minH = 0;
            maxH = 0;
        }
        cw = (w + C - 1) / C;
        ch = (h + C - 1) / C;
        if (coarse.length < cw * ch) coarse = new int[cw * ch];
        Arrays.fill(coarse, 0, cw * ch, EMPTY);
        for (int z = 0; z < h; z++) {
            int crow = (z / C) * cw;
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                if (flags[i] == 0) continue;
                int ci = crow + x / C, top = hgt[i] + 1;
                if (top > coarse[ci]) coarse[ci] = top;
            }
        }
    }

    // ================================================================== трассировка

    private void trace() {
        int n = W * H;
        if (px.length < n) {
            px = new int[n];
            pick = new int[n];
        }
        if (!hasGrid) {
            Arrays.fill(px, 0, n, 0xFF0B0C0F);
            Arrays.fill(pick, 0, n, -1);
            return;
        }
        int bands = Math.min(BANDS, H);
        IntStream.range(0, bands).parallel().forEach(bnd -> {
            int y0 = bnd * H / bands, y1 = (bnd + 1) * H / bands;
            for (int y = y0; y < y1; y++) traceRow(y);
        });
    }

    private void traceRow(int y) {
        double oy = H / 2.0 - y - 0.5;
        int[][][] mips = texMips;
        for (int x = 0; x < W; x++) {
            double ox = x + 0.5 - W / 2.0;
            double dx = lX * focal + rX * ox + uX * oy;
            double dy = lY * focal + uY * oy;
            double dz = lZ * focal + rZ * ox + uZ * oy;
            double inv = 1 / Math.sqrt(dx * dx + dy * dy + dz * dz);
            int idx = y * W + x;
            traceRay(idx, dx * inv, dy * inv, dz * inv, mips);
        }
    }

    /** Цвет «ничего»: тёмный фон внизу, чуть светлее у горизонта. */
    private static int background(double dy) {
        double t = Math.max(0, Math.min(1, 1 - Math.abs(dy) * 2.2));
        t = t * t;
        int r = (int) (0x0B + (0x1E - 0x0B) * t), g = (int) (0x0C + (0x26 - 0x0C) * t), b = (int) (0x0F + (0x36 - 0x0F) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void traceRay(int idx, double dx, double dy, double dz, int[][][] mips) {
        pick[idx] = -1;
        double tEnd = maxDist;
        double t0 = 0;
        if (cY > maxH) {
            if (dy >= -1e-9) {
                px[idx] = background(dy);
                return;
            }
            t0 = (maxH - cY) / dy;
        }
        if (dy < -1e-9) tEnd = Math.min(tEnd, (minH - 0.5 - cY) / dy);
        // в границах сетки
        double bx0 = gx0, bx1 = gx0 + gw, bz0 = gz0, bz1 = gz0 + gh;
        if (Math.abs(dx) < 1e-12) {
            if (cX < bx0 || cX >= bx1) {
                px[idx] = background(dy);
                return;
            }
        } else {
            double ta = (bx0 - cX) / dx, tb = (bx1 - cX) / dx;
            t0 = Math.max(t0, Math.min(ta, tb));
            tEnd = Math.min(tEnd, Math.max(ta, tb));
        }
        if (Math.abs(dz) < 1e-12) {
            if (cZ < bz0 || cZ >= bz1) {
                px[idx] = background(dy);
                return;
            }
        } else {
            double ta = (bz0 - cZ) / dz, tb = (bz1 - cZ) / dz;
            t0 = Math.max(t0, Math.min(ta, tb));
            tEnd = Math.min(tEnd, Math.max(ta, tb));
        }
        if (t0 >= tEnd) {
            px[idx] = background(dy);
            return;
        }
        int stepX = dx > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
        double tdX = Math.abs(dx) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / dx);
        double tdZ = Math.abs(dz) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / dz);
        double t = t0;
        int axis = -1;
        int ix = Math.max(0, Math.min(gw - 1, (int) Math.floor(cX + dx * (t + 1e-7)) - gx0));
        int iz = Math.max(0, Math.min(gh - 1, (int) Math.floor(cZ + dz * (t + 1e-7)) - gz0));
        double tmX = tdX == Double.MAX_VALUE ? Double.MAX_VALUE : ((gx0 + ix + (stepX > 0 ? 1 : 0)) - cX) / dx;
        double tmZ = tdZ == Double.MAX_VALUE ? Double.MAX_VALUE : ((gz0 + iz + (stepZ > 0 ? 1 : 0)) - cZ) / dz;
        int guard = 0;
        while (guard++ < 4096) {
            // пропуск пустого квадрата 8×8, если луч целиком над ним
            int ci = (iz / C) * cw + ix / C;
            int cm = coarse[ci];
            double tcx = tdX == Double.MAX_VALUE ? Double.MAX_VALUE : ((gx0 + (ix / C) * C + (stepX > 0 ? C : 0)) - cX) / dx;
            double tcz = tdZ == Double.MAX_VALUE ? Double.MAX_VALUE : ((gz0 + (iz / C) * C + (stepZ > 0 ? C : 0)) - cZ) / dz;
            double tc = Math.min(tcx, tcz);
            double yLow = cY + dy * (dy < 0 ? tc : t);
            if (cm == EMPTY || yLow > cm) {
                if (tc >= tEnd) break;
                t = tc;
                axis = tcx < tcz ? 0 : 1;
                int nx = (int) Math.floor(cX + dx * (t + 1e-7)) - gx0, nz = (int) Math.floor(cZ + dz * (t + 1e-7)) - gz0;
                if (axis == 0) nx = (ix / C) * C + (stepX > 0 ? C : -1);
                else nz = (iz / C) * C + (stepZ > 0 ? C : -1);
                if (nx < 0 || nz < 0 || nx >= gw || nz >= gh) break;
                ix = nx;
                iz = nz;
                tmX = tdX == Double.MAX_VALUE ? Double.MAX_VALUE : ((gx0 + ix + (stepX > 0 ? 1 : 0)) - cX) / dx;
                tmZ = tdZ == Double.MAX_VALUE ? Double.MAX_VALUE : ((gz0 + iz + (stepZ > 0 ? 1 : 0)) - cZ) / dz;
                continue;
            }
            int i = iz * gw + ix;
            double tExit = Math.min(tmX, tmZ);
            if (flags[i] != 0) {
                int top = hgt[i] + 1;
                double yE = cY + dy * t;
                if (yE <= top) {
                    if (axis >= 0) {
                        px[idx] = shadeWall(i, ix, iz, axis, axis == 0 ? stepX : stepZ, t, dx, dy, dz, mips);
                        pick[idx] = i;
                        return;
                    }
                    if (yE >= top - 1e-3) {
                        px[idx] = shadeTop(i, ix, iz, t, dx, dy, dz, mips);
                        pick[idx] = i;
                        return;
                    }
                } else if (dy < 0) {
                    double tt = (top - cY) / dy;
                    if (tt <= tExit) {
                        px[idx] = shadeTop(i, ix, iz, tt, dx, dy, dz, mips);
                        pick[idx] = i;
                        return;
                    }
                }
            }
            if (tmX < tmZ) {
                ix += stepX;
                t = tmX;
                tmX += tdX;
                axis = 0;
                if (ix < 0 || ix >= gw) break;
            } else {
                iz += stepZ;
                t = tmZ;
                tmZ += tdZ;
                axis = 1;
                if (iz < 0 || iz >= gh) break;
            }
            if (t > tEnd) break;
        }
        px[idx] = background(dy);
    }

    // ------------------------------------------------------------------ окраска

    private static int level(double t, double focal) {
        double k = 16 * t / focal;
        return k < 1.4 ? 0 : k < 2.8 ? 1 : k < 5.6 ? 2 : k < 11.2 ? 3 : 4;
    }

    private static int sample(int[][][] mips, int ti, int lvl, double u, double v) {
        int s = 16 >> lvl;
        int x = Math.min(s - 1, Math.max(0, (int) (u * s))), y = Math.min(s - 1, Math.max(0, (int) (v * s)));
        return mips[ti][lvl][y * s + x];
    }

    /** Текстура × окраска, полупрозрачное — поверх цвета карты; без текстуры — цвет карты с «зерном». */
    private static int surface(int[][][] mips, int ti, int lvl, double u, double v, int mul, int baseRgb, int bx, int bz) {
        if (ti < 0 || ti >= mips.length) {
            int s = 16 >> Math.min(lvl, 3);
            int hx = Math.min(s - 1, (int) (u * s)), hy = Math.min(s - 1, (int) (v * s));
            int h = (bx * 73856093) ^ (bz * 19349663) ^ (hx * 83492791) ^ (hy * 2654435);
            h ^= h >>> 13;
            h *= 0x5bd1e995;
            h ^= h >>> 15;
            float f = lvl >= 4 ? 1f : 0.9f + (h & 0xFF) / 255f * 0.16f;
            return scaleRgb(baseRgb, f);
        }
        int tx = sample(mips, ti, lvl, u, v);
        int a = tx >>> 24;
        int r = ((tx >> 16) & 0xFF) * ((mul >> 16) & 0xFF) / 255;
        int g = ((tx >> 8) & 0xFF) * ((mul >> 8) & 0xFF) / 255;
        int b = (tx & 0xFF) * (mul & 0xFF) / 255;
        if (a < 255) {
            int br = (int) (((baseRgb >> 16) & 0xFF) * 0.82f), bg = (int) (((baseRgb >> 8) & 0xFF) * 0.82f), bb = (int) ((baseRgb & 0xFF) * 0.82f);
            r = (r * a + br * (255 - a)) / 255;
            g = (g * a + bg * (255 - a)) / 255;
            b = (b * a + bb * (255 - a)) / 255;
        }
        return (r << 16) | (g << 8) | b;
    }

    private static int scaleRgb(int rgb, float f) {
        int r = Math.min(255, (int) (((rgb >> 16) & 0xFF) * f));
        int g = Math.min(255, (int) (((rgb >> 8) & 0xFF) * f));
        int b = Math.min(255, (int) ((rgb & 0xFF) * f));
        return (r << 16) | (g << 8) | b;
    }

    private int fog(int rgb, double t, double dy) {
        double f = (t - maxDist * 0.7) / (maxDist * 0.3);
        if (f <= 0) return 0xFF000000 | rgb;
        if (f > 1) f = 1;
        int bgc = background(dy);
        int r = (int) (((rgb >> 16) & 0xFF) * (1 - f) + ((bgc >> 16) & 0xFF) * f);
        int g = (int) (((rgb >> 8) & 0xFF) * (1 - f) + ((bgc >> 8) & 0xFF) * f);
        int b = (int) ((rgb & 0xFF) * (1 - f) + (bgc & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private int topOf(int ix, int iz) {
        if (ix < 0 || iz < 0 || ix >= gw || iz >= gh) return EMPTY;
        int j = iz * gw + ix;
        return flags[j] == 0 ? EMPTY : hgt[j] + 1;
    }

    private int shadeTop(int i, int ix, int iz, double t, double dx, double dy, double dz, int[][][] mips) {
        int bx = gx0 + ix, bz = gz0 + iz;
        double u = cX + dx * t - bx, v = cZ + dz * t - bz;
        u = Math.max(0, Math.min(0.9999, u));
        v = Math.max(0, Math.min(0.9999, v));
        int lvl = level(t, focal);
        int rgb = surface(mips, topT[i], lvl, u, v, topMul[i], base[i], bx, bz);
        int top = hgt[i] + 1;
        // мягкая тень у подножия более высоких соседей
        float ao = 1f;
        int n;
        if ((n = topOf(ix - 1, iz)) > top) ao = Math.min(ao, occl(u, n - top));
        if ((n = topOf(ix + 1, iz)) > top) ao = Math.min(ao, occl(1 - u, n - top));
        if ((n = topOf(ix, iz - 1)) > top) ao = Math.min(ao, occl(v, n - top));
        if ((n = topOf(ix, iz + 1)) > top) ao = Math.min(ao, occl(1 - v, n - top));
        // склон к северу светлее, к югу темнее — как на ванильной карте, но мягче
        int nn = topOf(ix, iz - 1);
        float slope = nn == EMPTY ? 1f : nn < top ? 1.05f : 1f;
        if ((flags[i] & WATER) != 0) {
            slope = 1f;
            ao = Math.max(ao, 0.85f);
        }
        rgb = scaleRgb(rgb, ao * slope);
        return fog(rgb, t, dy);
    }

    private static float occl(double d, int dh) {
        float strength = Math.min(0.42f, 0.2f + dh * 0.07f);
        double k = Math.min(1, d * 2.4);
        return (float) (1 - strength * (1 - k) * (1 - k));
    }

    private static int mixRgb(int a, int b, float t) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return (r << 16) | (g << 8) | bl;
    }

    private int shadeWall(int i, int ix, int iz, int axis, int step, double t, double dx, double dy, double dz, int[][][] mips) {
        int bx = gx0 + ix, bz = gz0 + iz;
        double hy = cY + dy * t;
        int top = hgt[i] + 1;
        double below = Math.max(0, top - hy);
        double u;
        float light;
        if (axis == 0) {
            double fz = Math.max(0, Math.min(0.9999, cZ + dz * t - bz));
            // step > 0 — луч идёт на восток, значит видна западная грань
            u = step > 0 ? fz : 1 - fz;
            light = step > 0 ? 0.62f : 0.74f;
        } else {
            double fx = Math.max(0, Math.min(0.9999, cX + dx * t - bx));
            // step > 0 — луч идёт на юг, видна северная грань
            u = step > 0 ? 1 - fx : fx;
            light = step > 0 ? 0.7f : 0.86f;
        }
        double v = below - Math.floor(below);
        int lvl = level(t, focal);
        int rgb = surface(mips, sideT[i], lvl, Math.min(0.9999, u), Math.min(0.9999, v), sideMul[i], base[i], bx, bz);
        // ниже — темнее (глубина обрыва), под самым краем — лёгкий блик
        float depthF = (float) Math.max(0.45, 1 - below * 0.05);
        if (below < 0.08) depthF *= 1.08f;
        rgb = scaleRgb(rgb, light * depthF);
        return fog(rgb, t, dy);
    }

    // ================================================================== загрузка текстур

    private static int texIndex(Sprite s) {
        if (s == null) return -1;
        Identifier id;
        try {
            id = s.getContents().getId();
        } catch (Throwable e) {
            return -1;
        }
        Integer k = TEX_INDEX.get(id);
        if (k != null) return k;
        int[] l0 = load(id);
        int idx = -1;
        if (l0 != null) {
            idx = texMips.length;
            int[][][] grown = Arrays.copyOf(texMips, idx + 1);
            grown[idx] = mips(l0);
            texMips = grown;
        }
        TEX_INDEX.put(id, idx);
        return idx;
    }

    /** 16×16 ARGB первого кадра текстуры спрайта (анимированные — лента кадров). */
    private static int[] load(Identifier sprite) {
        try {
            Identifier file = Identifier.of(sprite.getNamespace(), "textures/" + sprite.getPath() + ".png");
            Optional<Resource> res = MinecraftClient.getInstance().getResourceManager().getResource(file);
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().getInputStream(); NativeImage img = NativeImage.read(in)) {
                int fs = Math.min(img.getWidth(), img.getHeight());
                if (fs <= 0) return null;
                int[] out = new int[256];
                for (int y = 0; y < 16; y++)
                    for (int x = 0; x < 16; x++)
                        out[y * 16 + x] = img.getColorArgb(x * fs / 16, y * fs / 16);
                return out;
            }
        } catch (Throwable e) {
            return null;
        }
    }

    /** Мип-уровни 16, 8, 4, 2, 1 (усреднение с учётом прозрачности). */
    private static int[][] mips(int[] l0) {
        int[][] m = new int[5][];
        m[0] = l0;
        int size = 16;
        for (int l = 1; l < 5; l++) {
            int ns = size / 2;
            int[] p = m[l - 1], q = new int[ns * ns];
            for (int y = 0; y < ns; y++)
                for (int x = 0; x < ns; x++) {
                    long sa = 0, sr = 0, sg = 0, sb = 0;
                    for (int k = 0; k < 4; k++) {
                        int c = p[(y * 2 + (k >> 1)) * size + x * 2 + (k & 1)];
                        int a = c >>> 24;
                        sa += a;
                        sr += (long) ((c >> 16) & 0xFF) * a;
                        sg += (long) ((c >> 8) & 0xFF) * a;
                        sb += (long) (c & 0xFF) * a;
                    }
                    q[y * ns + x] = sa == 0 ? 0 : (int) ((sa / 4) << 24 | (sr / sa) << 16 | (sg / sa) << 8 | (sb / sa));
                }
            m[l] = q;
            size = ns;
        }
        return m;
    }
}
