package my.yeamu.pixelmap;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;

/** HUD: только эффект телепорта (компас сверху экрана убран). */
final class MapHud {

    private MapHud() {
    }

    static void render(DrawContext c, RenderTickCounter tick) {
        TeleportFx.render(c);
    }
}
