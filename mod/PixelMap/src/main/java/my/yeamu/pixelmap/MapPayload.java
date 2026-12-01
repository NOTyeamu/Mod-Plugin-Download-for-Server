package my.yeamu.pixelmap;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Пакет канала pixelmap:main в обе стороны: одна строка JSON (VarInt-длина + UTF-8). Тайлы бывают крупными. */
public record MapPayload(String json) implements CustomPayload {

    public static final Identifier CHANNEL = Identifier.of("pixelmap", "main");
    public static final int MAX = 1 << 20;
    public static final CustomPayload.Id<MapPayload> ID = new CustomPayload.Id<>(CHANNEL);
    public static final PacketCodec<PacketByteBuf, MapPayload> CODEC =
            CustomPayload.codecOf(MapPayload::write, MapPayload::new);

    private MapPayload(PacketByteBuf buf) {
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
