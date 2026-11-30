package my.yeamu.pixelchest.mixin;

import net.minecraft.client.gui.screen.ingame.HandledScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Позиция и размер фона окна контейнера — чтобы поставить меню сбоку и подсветить слоты. */
@Mixin(HandledScreen.class)
public interface HandledScreenAccessor {
    @Accessor("x")
    int pixelchest$x();

    @Accessor("y")
    int pixelchest$y();

    @Accessor("backgroundWidth")
    int pixelchest$width();

    @Accessor("backgroundHeight")
    int pixelchest$height();
}
