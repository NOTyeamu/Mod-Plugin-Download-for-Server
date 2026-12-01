package my.yeamu.pixelmap;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.render.model.BlockModelPart;
import net.minecraft.client.render.model.BlockStateModel;
import net.minecraft.client.texture.Sprite;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.random.Random;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Текстуры граней блока (верх и бок) из его модели — для детальной и объёмной карты вблизи. */
final class BlockFaces {

    /** Вид окраски: постоянный цвет (fixed) или цвет биома из MapData.tint. */
    static final int TINT_FIXED = -1, TINT_GRASS = 0, TINT_FOLIAGE = 1, TINT_WATER = 2;

    final Sprite top, side;
    final boolean tintTop, tintSide;
    final int tint;
    /** Цвет для TINT_FIXED (RGB). */
    final int fixed;
    /** Текстура с прозрачностью — под неё сначала заливаем цвет карты. */
    final boolean needsBase;

    private BlockFaces(Sprite top, Sprite side, boolean tintTop, boolean tintSide, int tint, int fixed, boolean needsBase) {
        this.top = top;
        this.side = side;
        this.tintTop = tintTop;
        this.tintSide = tintSide;
        this.tint = tint;
        this.fixed = fixed;
        this.needsBase = needsBase;
    }

    private static final BlockFaces NONE = new BlockFaces(null, null, false, false, TINT_FIXED, 0xFFFFFF, false);
    private static final Set<String> GRASS = Set.of("grass_block", "short_grass", "tall_grass", "fern", "large_fern",
            "sugar_cane", "bush", "short_dry_grass", "tall_dry_grass");
    private static final Set<String> FOLIAGE = Set.of("oak_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves",
            "mangrove_leaves", "vine", "pale_oak_leaves");
    private static BlockFaces[] cache = new BlockFaces[0];

    /** Сбросить (после смены ресурспака спрайты другие). */
    static void clear() {
        cache = new BlockFaces[0];
    }

    /** Грани блока по raw id или null, если текстуры нет. */
    static BlockFaces get(int raw) {
        if (raw <= 0) return null;
        if (raw >= cache.length) cache = Arrays.copyOf(cache, Math.max(raw + 1, cache.length * 2 + 64));
        BlockFaces f = cache[raw];
        if (f == null) {
            f = build(raw);
            cache[raw] = f;
        }
        return f == NONE ? null : f;
    }

    private static BlockFaces build(int raw) {
        try {
            Block b = Registries.BLOCK.get(raw);
            if (b == null || b == Blocks.AIR) return NONE;
            BlockState st = b.getDefaultState();
            BlockStateModel model = MinecraftClient.getInstance().getBlockRenderManager().getModel(st);
            List<BlockModelPart> parts = model.getParts(Random.create(42L));
            Sprite top = null, side = null;
            boolean tTop = false, tSide = false;
            int tintIndex = 0;
            for (BlockModelPart part : parts) {
                if (top == null)
                    for (BakedQuad q : part.getQuads(Direction.UP)) {
                        top = q.sprite();
                        tTop = q.hasTint();
                        if (tTop) tintIndex = q.tintIndex();
                        break;
                    }
                if (side == null)
                    for (BakedQuad q : part.getQuads(Direction.SOUTH)) {
                        side = q.sprite();
                        tSide = q.hasTint();
                        break;
                    }
                if (top == null || side == null)
                    for (BakedQuad q : part.getQuads(null)) {
                        if (top == null && q.face() == Direction.UP) {
                            top = q.sprite();
                            tTop = q.hasTint();
                        }
                        if (side == null && q.face().getAxis().isHorizontal()) {
                            side = q.sprite();
                            tSide = q.hasTint();
                        }
                    }
            }
            Sprite particle = model.particleSprite();
            if (top == null) {
                top = particle;
                tTop = false;
            }
            if (side == null) {
                side = top;
                tSide = tTop;
            }
            if (top == null) return NONE;
            String path = Registries.BLOCK.getId(b).getPath();
            int tint = TINT_FIXED, fixed = 0xFFFFFF;
            if (b == Blocks.WATER) {
                tint = TINT_WATER;
                tTop = tSide = true;
            } else if (FOLIAGE.contains(path)) tint = TINT_FOLIAGE;
            else if (GRASS.contains(path)) tint = TINT_GRASS;
            else if (tTop || tSide) {
                try {
                    int c = MinecraftClient.getInstance().getBlockColors().getColor(st, null, null, tintIndex);
                    if (c != -1) fixed = c & 0xFFFFFF;
                    else tTop = tSide = false;
                } catch (Exception e) {
                    tTop = tSide = false;
                }
            }
            boolean base = b == Blocks.WATER || st.isIn(BlockTags.LEAVES) || !st.isOpaque();
            return new BlockFaces(top, side, tTop, tSide, tint, fixed, base);
        } catch (Exception e) {
            return NONE;
        }
    }
}
