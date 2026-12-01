package my.yeamu.pixelmap;

import net.minecraft.block.Block;
import net.minecraft.block.MapColor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Карта одного мира на одном сервере: регионы 512×512 блоков (как .mca), в каждом — цвет (id MapColor),
 * высота и глубина воды каждого столбца. Кэш на диске: .minecraft/pixelmap/&lt;сервер&gt;/&lt;мир&gt;/r.X.Z.bin.
 * Для отрисовки — текстура региона (512×512) и уменьшенная (128×128) для дальнего масштаба.
 */
final class MapData {
    static final int RS = 512, LOD = 128, SIZE = RS * RS;
    private static final int MAGIC = 0x504D4150, VERSION = 2;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PixelMap-IO");
        t.setDaemon(true);
        return t;
    });
    private static int texCounter;

    final String world;
    /** Растёт при любом изменении данных (для перестройки 3D-сетки). */
    volatile int version;
    private final Path dir;
    private final Map<Long, Region> regions = new HashMap<>();
    /** Цвета биома по чанкам (трава, листва, вода) — только для чанков, которые клиент видел сам. */
    private final Map<Long, int[]> chunkTints = new HashMap<>();
    private long lastSave = System.currentTimeMillis();

    static final class Region {
        final int rx, rz;
        byte[] color;
        short[] height;
        byte[] depth;
        /** raw id блока в Registries.BLOCK (0 — неизвестно). */
        short[] block;
        boolean dirtyDisk, dirtyTex = true, dirtyLod = true;
        NativeImageBackedTexture tex, lod;
        Identifier texId, lodId;
        long usedTex, usedLod, usedData;

        Region(int rx, int rz) {
            this.rx = rx;
            this.rz = rz;
        }
    }

    MapData(Path dir, String world) {
        this.dir = dir;
        this.world = world;
    }

    private static long key(int rx, int rz) {
        return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
    }

    // ------------------------------------------------------------------ данные

    Region region(int rx, int rz) {
        long k = key(rx, rz);
        Region r = regions.get(k);
        if (r == null) {
            r = new Region(rx, rz);
            regions.put(k, r);
        }
        if (r.color == null) load(r);
        r.usedData = System.currentTimeMillis();
        return r;
    }

    /** Регион, только если он уже в памяти (без чтения с диска). */
    private Region loaded(int rx, int rz) {
        Region r = regions.get(key(rx, rz));
        return r != null && r.color != null ? r : null;
    }

    private Path file(int rx, int rz) {
        return dir.resolve("r." + rx + "." + rz + ".bin");
    }

    private void load(Region r) {
        version++;
        r.color = new byte[SIZE];
        r.height = new short[SIZE];
        r.depth = new byte[SIZE];
        r.block = new short[SIZE];
        Path f = file(r.rx, r.rz);
        if (!Files.exists(f)) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(f))))) {
            if (in.readInt() != MAGIC) return;
            int ver = in.readInt();
            if (ver != 1 && ver != VERSION) return;
            in.readFully(r.color);
            byte[] hb = new byte[SIZE * 2];
            in.readFully(hb);
            ByteBuffer.wrap(hb).asShortBuffer().get(r.height);
            in.readFully(r.depth);
            if (ver >= 2) {
                int n = in.readUnsignedShort();
                short[] raw = new short[n];
                for (int i = 0; i < n; i++) raw[i] = (short) rawId(in.readUTF());
                byte[] bb = new byte[SIZE * 2];
                in.readFully(bb);
                short[] idx = new short[SIZE];
                ByteBuffer.wrap(bb).asShortBuffer().get(idx);
                for (int i = 0; i < SIZE; i++) {
                    int k = idx[i] & 0xFFFF;
                    r.block[i] = k < n ? raw[k] : 0;
                }
            }
        } catch (IOException e) {
            r.color = new byte[SIZE];
            r.height = new short[SIZE];
            r.depth = new byte[SIZE];
            r.block = new short[SIZE];
        }
        r.dirtyTex = r.dirtyLod = true;
    }

    static int rawId(String key) {
        Identifier id = Identifier.tryParse(key);
        if (id == null) return 0;
        Block b = Registries.BLOCK.get(id);
        return Registries.BLOCK.getRawId(b);
    }

    private void saveAsync(Region r) {
        if (!r.dirtyDisk || r.color == null) return;
        r.dirtyDisk = false;
        byte[] c = r.color.clone(), d = r.depth.clone();
        byte[] hb = new byte[SIZE * 2];
        ByteBuffer.wrap(hb).asShortBuffer().put(r.height);
        // блоки — через палитру имён, чтобы кэш пережил смену набора модов
        Map<Integer, Integer> pal = new HashMap<>();
        List<String> names = new ArrayList<>();
        short[] idx = new short[SIZE];
        for (int i = 0; i < SIZE; i++) {
            int raw = r.block[i];
            Integer k = pal.get(raw);
            if (k == null) {
                k = names.size();
                pal.put(raw, k);
                Block blk = Registries.BLOCK.get(raw);
                names.add(blk == null ? "minecraft:air" : Registries.BLOCK.getId(blk).toString());
            }
            idx[i] = (short) (int) k;
        }
        byte[] bb = new byte[SIZE * 2];
        ByteBuffer.wrap(bb).asShortBuffer().put(idx);
        Path f = file(r.rx, r.rz);
        IO.execute(() -> {
            try {
                Files.createDirectories(dir);
                Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp))))) {
                    out.writeInt(MAGIC);
                    out.writeInt(VERSION);
                    out.write(c);
                    out.write(hb);
                    out.write(d);
                    out.writeShort(names.size());
                    for (String nm : names) out.writeUTF(nm);
                    out.write(bb);
                }
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                PixelMapClient.LOG.warn("PixelMap: не сохранён регион {}: {}", f, e.toString());
            }
        });
    }

    /** Записать столбец. colorId 0 — неизвестно; block — raw id блока. */
    void set(int bx, int bz, int block, int colorId, int h, int depth) {
        Region r = region(Math.floorDiv(bx, RS), Math.floorDiv(bz, RS));
        int i = Math.floorMod(bz, RS) * RS + Math.floorMod(bx, RS);
        byte c = (byte) colorId;
        if (r.color[i] == c && r.height[i] == (short) h && r.depth[i] == (byte) depth && r.block[i] == (short) block) return;
        r.color[i] = c;
        r.height[i] = (short) h;
        r.depth[i] = (byte) depth;
        r.block[i] = (short) block;
        r.dirtyDisk = r.dirtyTex = r.dirtyLod = true;
        version++;
        if (Math.floorMod(bz, RS) == RS - 1) {
            Region s = loaded(r.rx, r.rz + 1);
            if (s != null) s.dirtyTex = s.dirtyLod = true;
        }
    }

    boolean hasChunk(int cx, int cz) {
        Region r = region(Math.floorDiv(cx, 32), Math.floorDiv(cz, 32));
        int bx = Math.floorMod(cx, 32) * 16, bz = Math.floorMod(cz, 32) * 16;
        // достаточно проверить пару столбцов
        return r.color[(bz + 8) * RS + bx + 8] != 0 || r.color[bz * RS + bx] != 0;
    }

    int colorId(int bx, int bz) {
        Region r = region(Math.floorDiv(bx, RS), Math.floorDiv(bz, RS));
        return r.color[Math.floorMod(bz, RS) * RS + Math.floorMod(bx, RS)] & 0xFF;
    }

    int height(int bx, int bz) {
        Region r = region(Math.floorDiv(bx, RS), Math.floorDiv(bz, RS));
        return r.height[Math.floorMod(bz, RS) * RS + Math.floorMod(bx, RS)];
    }

    /** Скопировать прямоугольник столбцов в массивы (индекс (z-bz0)*w + (x-bx0)) — быстро, по регионам. */
    void grid(int bx0, int bz0, int w, int h, int[] col, int[] hgt, int[] blk, int[] dep) {
        int z = 0;
        while (z < h) {
            int wz = bz0 + z, rz = Math.floorDiv(wz, RS), lz = Math.floorMod(wz, RS);
            int x = 0;
            while (x < w) {
                int wx = bx0 + x, rx = Math.floorDiv(wx, RS), lx = Math.floorMod(wx, RS);
                int run = Math.min(w - x, RS - lx);
                Region r = region(rx, rz);
                int src = lz * RS + lx, dst = z * w + x;
                for (int i = 0; i < run; i++) {
                    col[dst + i] = r.color[src + i] & 0xFF;
                    hgt[dst + i] = r.height[src + i];
                    blk[dst + i] = r.block[src + i];
                    dep[dst + i] = r.depth[src + i] & 0xFF;
                }
                x += run;
            }
            z++;
        }
    }

    int block(int bx, int bz) {
        Region r = region(Math.floorDiv(bx, RS), Math.floorDiv(bz, RS));
        return r.block[Math.floorMod(bz, RS) * RS + Math.floorMod(bx, RS)];
    }

    void setTints(int cx, int cz, int grass, int foliage, int water) {
        chunkTints.put(PixelMapClient.ckey(cx, cz), new int[]{grass, foliage, water});
        version++;
    }

    /** Цвет биома для столбца: 0 — трава, 1 — листва, 2 — вода. Нет данных — стандартные цвета. */
    int tint(int bx, int bz, int kind) {
        int[] t = chunkTints.get(PixelMapClient.ckey(bx >> 4, bz >> 4));
        if (t != null) return t[kind];
        return kind == 0 ? 0x79C05A : kind == 1 ? 0x59AE30 : 0x3F76E4;
    }

    int depth(int bx, int bz) {
        Region r = region(Math.floorDiv(bx, RS), Math.floorDiv(bz, RS));
        return r.depth[Math.floorMod(bz, RS) * RS + Math.floorMod(bx, RS)] & 0xFF;
    }

    // ------------------------------------------------------------------ цвет

    static int scale(int rgb, float f) {
        int r = Math.min(255, (int) (((rgb >> 16) & 0xFF) * f));
        int g = Math.min(255, (int) (((rgb >> 8) & 0xFF) * f));
        int b = Math.min(255, (int) ((rgb & 0xFF) * f));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Цвет столбца с тенью «как на ванильной карте»: выше северного соседа — светлее, ниже — темнее. */
    static int shade(int id, int h, int hNorth, int depth) {
        if (id == 0) return 0;
        int base = MapColor.get(id).color;
        if (id == MapColor.WATER_BLUE.id) {
            float f = depth <= 1 ? 1.0f : depth <= 3 ? 0.9f : depth <= 7 ? 0.8f : depth <= 14 ? 0.7f : 0.6f;
            return scale(base, f);
        }
        float f = h > hNorth ? 1.0f : h < hNorth ? 0.78f : 0.89f;
        return scale(base, f);
    }

    private int pixel(Region r, int lx, int lz) {
        int i = lz * RS + lx;
        int id = r.color[i] & 0xFF;
        if (id == 0) return 0;
        int h = r.height[i], hn = h;
        if (lz > 0) {
            if (r.color[i - RS] != 0) hn = r.height[i - RS];
        } else {
            Region n = loaded(r.rx, r.rz - 1);
            if (n != null && n.color[(RS - 1) * RS + lx] != 0) hn = n.height[(RS - 1) * RS + lx];
        }
        return shade(id, h, hn, r.depth[i] & 0xFF);
    }

    // ------------------------------------------------------------------ текстуры

    private final Map<Long, Long> absentUntil = new HashMap<>();

    /** Региона нет ни в памяти, ни на диске — не создаём пустышку ради отрисовки (проверка раз в 5 с). */
    private boolean absent(int rx, int rz) {
        long k = key(rx, rz), now = System.currentTimeMillis();
        Long until = absentUntil.get(k);
        if (until != null && until > now) return true;
        if (Files.exists(file(rx, rz))) {
            absentUntil.remove(k);
            return false;
        }
        absentUntil.put(k, now + 5000);
        return true;
    }

    /** Текстура региона (полная или уменьшенная). Перерисовка — только если есть бюджет на этот кадр. */
    Identifier texture(int rx, int rz, boolean lod, int[] budget) {
        Region r = regions.get(key(rx, rz));
        if (r == null || r.color == null) {
            if (r == null && absent(rx, rz)) return null;
            if (budget[0] <= 0) return r != null ? (lod ? r.lodId : r.texId) : null;
            budget[0]--;
            r = region(rx, rz);
        }
        long now = System.currentTimeMillis();
        r.usedData = now;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (lod) {
            r.usedLod = now;
            if (r.lod == null) {
                r.lodId = Identifier.of("pixelmap", "lod/" + (texCounter++));
                r.lod = new NativeImageBackedTexture(() -> "pixelmap lod", LOD, LOD, true);
                mc.getTextureManager().registerTexture(r.lodId, r.lod);
                r.dirtyLod = true;
            }
            if (r.dirtyLod && budget[0] > 0) {
                budget[0]--;
                NativeImage img = r.lod.getImage();
                if (img != null) {
                    for (int z = 0; z < LOD; z++)
                        for (int x = 0; x < LOD; x++) img.setColorArgb(x, z, pixel(r, x * 4 + 1, z * 4 + 1));
                    r.lod.upload();
                }
                r.dirtyLod = false;
            }
            return r.lodId;
        }
        r.usedTex = now;
        if (r.tex == null) {
            r.texId = Identifier.of("pixelmap", "region/" + (texCounter++));
            r.tex = new NativeImageBackedTexture(() -> "pixelmap region", RS, RS, true);
            mc.getTextureManager().registerTexture(r.texId, r.tex);
            r.dirtyTex = true;
        }
        if (r.dirtyTex && budget[0] > 0) {
            budget[0]--;
            NativeImage img = r.tex.getImage();
            if (img != null) {
                for (int z = 0; z < RS; z++)
                    for (int x = 0; x < RS; x++) img.setColorArgb(x, z, pixel(r, x, z));
                r.tex.upload();
            }
            r.dirtyTex = false;
        }
        return r.texId;
    }

    /** Раз в кадр: убрать давно не нужные текстуры и данные, раз в минуту — сохранить изменённое. */
    void housekeeping() {
        long now = System.currentTimeMillis();
        MinecraftClient mc = MinecraftClient.getInstance();
        int lods = 0;
        for (Region r : regions.values()) if (r.lod != null) lods++;
        List<Long> drop = new ArrayList<>();
        for (Map.Entry<Long, Region> e : regions.entrySet()) {
            Region r = e.getValue();
            if (r.tex != null && now - r.usedTex > 10_000) {
                mc.getTextureManager().destroyTexture(r.texId);
                r.tex = null;
                r.texId = null;
            }
            if (r.lod != null && lods > 400 && now - r.usedLod > 60_000) {
                mc.getTextureManager().destroyTexture(r.lodId);
                r.lod = null;
                r.lodId = null;
                lods--;
            }
            if (r.color != null && r.tex == null && now - r.usedData > 30_000) {
                saveAsync(r);
                r.color = null;
                r.height = null;
                r.depth = null;
                r.block = null;
                r.dirtyTex = r.dirtyLod = true;
                if (r.lod == null) drop.add(e.getKey());
            }
        }
        for (Long k : drop) regions.remove(k);
        if (now - lastSave > 60_000) {
            lastSave = now;
            for (Region r : regions.values()) saveAsync(r);
        }
    }

    /** Выход с сервера / смена мира: сохранить всё и освободить текстуры. */
    void close() {
        MinecraftClient mc = MinecraftClient.getInstance();
        for (Region r : regions.values()) {
            saveAsync(r);
            if (r.texId != null) mc.getTextureManager().destroyTexture(r.texId);
            if (r.lodId != null) mc.getTextureManager().destroyTexture(r.lodId);
        }
        regions.clear();
    }
}
