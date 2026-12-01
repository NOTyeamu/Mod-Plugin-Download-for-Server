package my.yeamu.pixelmap;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.util.Window;
import org.joml.Matrix3x2fStack;

/**
 * Ровные фигуры для интерфейса карты: треугольники, круги и линии заливаются построчно
 * в настоящих пикселях экрана (а не GUI), поэтому повёрнутые стрелки не «рвутся» на ступеньки.
 */
final class Shapes {

    private Shapes() {
    }

    /** Пикселей экрана на один пиксель GUI. */
    static double gs() {
        Window w = MinecraftClient.getInstance().getWindow();
        return Math.max(1.0, (double) w.getFramebufferWidth() / Math.max(1, w.getScaledWidth()));
    }

    private static double lo, hi;

    private static void edge(double x1, double y1, double x2, double y2, double yc) {
        if (y1 == y2) return;
        if ((yc < Math.min(y1, y2)) || (yc >= Math.max(y1, y2))) return;
        double x = x1 + (yc - y1) * (x2 - x1) / (y2 - y1);
        if (x < lo) lo = x;
        if (x > hi) hi = x;
    }

    /** Залитый треугольник (координаты GUI). */
    static void tri(DrawContext c, double ax, double ay, double bx, double by, double cx, double cy, int color) {
        double s = gs();
        Matrix3x2fStack m = c.getMatrices();
        m.pushMatrix();
        m.scale((float) (1 / s));
        ax *= s;
        ay *= s;
        bx *= s;
        by *= s;
        cx *= s;
        cy *= s;
        int y0 = (int) Math.ceil(Math.min(ay, Math.min(by, cy)) - 0.5);
        int y1 = (int) Math.floor(Math.max(ay, Math.max(by, cy)) - 0.5);
        for (int y = y0; y <= y1; y++) {
            double yc = y + 0.5;
            lo = Double.MAX_VALUE;
            hi = -Double.MAX_VALUE;
            edge(ax, ay, bx, by, yc);
            edge(bx, by, cx, cy, yc);
            edge(cx, cy, ax, ay, yc);
            if (hi <= lo) continue;
            int l = (int) Math.round(lo), r = (int) Math.round(hi);
            if (r > l) c.fill(l, y, r, y + 1, color);
        }
        m.popMatrix();
    }

    /** Залитый круг (координаты GUI). */
    static void disc(DrawContext c, double cx, double cy, double r, int color) {
        double s = gs();
        Matrix3x2fStack m = c.getMatrices();
        m.pushMatrix();
        m.scale((float) (1 / s));
        cx *= s;
        cy *= s;
        r *= s;
        int y0 = (int) Math.ceil(cy - r - 0.5), y1 = (int) Math.floor(cy + r - 0.5);
        for (int y = y0; y <= y1; y++) {
            double dy = y + 0.5 - cy;
            double hw = Math.sqrt(Math.max(0, r * r - dy * dy));
            int l = (int) Math.round(cx - hw), rr = (int) Math.round(cx + hw);
            if (rr > l) c.fill(l, y, rr, y + 1, color);
        }
        m.popMatrix();
    }

    /** Отрезок толщиной w (в пикселях GUI). */
    static void line(DrawContext c, double x1, double y1, double x2, double y2, double w, int color) {
        double dx = x2 - x1, dy = y2 - y1, len = Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-6) return;
        double nx = -dy / len * w / 2, ny = dx / len * w / 2;
        tri(c, x1 + nx, y1 + ny, x2 + nx, y2 + ny, x2 - nx, y2 - ny, color);
        tri(c, x1 + nx, y1 + ny, x2 - nx, y2 - ny, x1 - nx, y1 - ny, color);
    }

    /**
     * Стрелка-«навигатор» (наконечник с вырезом сзади) с тёмным контуром.
     * angle — 0 вверх, по часовой; tip — расстояние от (x, y) до острия, len — длина, half — полуширина.
     */
    static void pointer(DrawContext c, double x, double y, double angle, double tip, double len, double half, int fill, int outline) {
        double fx = Math.sin(angle), fy = -Math.cos(angle), qx = -fy, qy = fx;
        for (int pass = 0; pass < 2; pass++) {
            double g = pass == 0 ? 1.1 : 0;
            int col = pass == 0 ? outline : fill;
            double tX = x + fx * (tip + g), tY = y + fy * (tip + g);
            double bk = tip - len - g;
            double lX = x + fx * bk + qx * (half + g), lY = y + fy * bk + qy * (half + g);
            double rX = x + fx * bk - qx * (half + g), rY = y + fy * bk - qy * (half + g);
            double nk = tip - len * 0.62 - g * 0.3;
            double nX = x + fx * nk, nY = y + fy * nk;
            tri(c, tX, tY, lX, lY, nX, nY, col);
            tri(c, tX, tY, nX, nY, rX, rY, col);
        }
    }
}
