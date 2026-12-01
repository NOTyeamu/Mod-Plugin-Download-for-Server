package my.yeamu.pixelmap;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/**
 * Пиксельный переход при телепорте: экран зарастает квадратами,
 * пока сервер переносит игрока, и потом рассыпается обратно.
 */
final class TeleportFx {

    private static final int CELL = 8;
    private static final long COVER_MS = 320, REVEAL_MS = 420, MIN_WAIT_MS = 120, MAX_WAIT_MS = 1500;

    private enum State { IDLE, COVER, WAIT, REVEAL }

    private static State state = State.IDLE;
    private static long stateStart;
    private static Runnable action;
    private static double fx, fy, fz;
    private static boolean hasFrom;
    private static Object fromWorld;
    private static int seed;

    private TeleportFx() {
    }

    static boolean active() {
        return state != State.IDLE;
    }

    static void start(Runnable act) {
        MinecraftClient mc = MinecraftClient.getInstance();
        action = act;
        hasFrom = mc.player != null;
        if (hasFrom) {
            fx = mc.player.getX();
            fy = mc.player.getY();
            fz = mc.player.getZ();
        }
        fromWorld = mc.world;
        seed = (int) (System.nanoTime() & 0x7FFFFFFF);
        state = State.COVER;
        stateStart = System.currentTimeMillis();
    }

    static void tick(MinecraftClient mc) {
        long now = System.currentTimeMillis();
        switch (state) {
            case COVER -> {
                if (now - stateStart >= COVER_MS) {
                    if (action != null) action.run();
                    action = null;
                    state = State.WAIT;
                    stateStart = now;
                }
            }
            case WAIT -> {
                long t = now - stateStart;
                boolean moved = mc.player == null || mc.world != fromWorld
                        || !hasFrom || mc.player.squaredDistanceTo(fx, fy, fz) > 2.25;
                if ((moved && t >= MIN_WAIT_MS) || t >= MAX_WAIT_MS) {
                    state = State.REVEAL;
                    stateStart = now;
                }
            }
            case REVEAL -> {
                if (now - stateStart >= REVEAL_MS) state = State.IDLE;
            }
            default -> {
            }
        }
    }

    /** Порог появления клетки 0..1 — смесь шума и расстояния от центра, чтобы закрывалось «от краёв». */
    private static float threshold(int cx, int cy, int cols, int rows) {
        int h = cx * 73856093 ^ cy * 19349663 ^ seed;
        h ^= h >>> 13;
        h *= 0x5bd1e995;
        h ^= h >>> 15;
        float noise = (h & 0xFFFF) / 65535f;
        float dx = (cx + 0.5f) / cols - 0.5f, dy = (cy + 0.5f) / rows - 0.5f;
        float dist = 1f - Math.min(1f, (float) Math.sqrt(dx * dx + dy * dy) * 1.414f);
        return noise * 0.55f + dist * 0.45f;
    }

    static void render(DrawContext c) {
        if (state == State.IDLE) return;
        long now = System.currentTimeMillis();
        float p; // доля закрытого экрана
        switch (state) {
            case COVER -> p = Math.min(1f, (now - stateStart) / (float) COVER_MS);
            case REVEAL -> p = 1f - Math.min(1f, (now - stateStart) / (float) REVEAL_MS);
            default -> p = 1f;
        }
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        if (p >= 1f) {
            c.fill(0, 0, w, h, 0xFF07070B);
            return;
        }
        if (p <= 0f) return;
        int cols = (w + CELL - 1) / CELL, rows = (h + CELL - 1) / CELL;
        float edge = 0.07f;
        for (int y = 0; y < rows; y++)
            for (int x = 0; x < cols; x++) {
                float t = threshold(x, y, cols, rows);
                if (t > p) continue;
                int col = p - t < edge ? 0xFF2B6BD8 : 0xFF07070B;
                if (p - t < edge * 0.45f) col = 0xFF8FD3FF;
                c.fill(x * CELL, y * CELL, x * CELL + CELL, y * CELL + CELL, col);
            }
    }
}
