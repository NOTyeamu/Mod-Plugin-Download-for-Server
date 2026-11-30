package my.yeamu.pixelchest;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Пакет канала pixelchest:main в обе стороны: одна строка JSON (VarInt-длина + UTF-8), как у PixelUI. */
public record ChestPayload(String json) implements CustomPayload {

    public static final Identifier CHANNEL = Identifier.of("pixelchest", "main");
    public static final int MAX = 32767;
    public static final CustomPayload.Id<ChestPayload> ID = new CustomPayload.Id<>(CHANNEL);
    public static final PacketCodec<PacketByteBuf, ChestPayload> CODEC =
            CustomPayload.codecOf(ChestPayload::write, ChestPayload::new);

    private ChestPayload(PacketByteBuf buf) {
        this(buf.readString(MAX));
    }

    private void write(PacketByteBuf buf) {
        buf.writeString(json, MAX);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
