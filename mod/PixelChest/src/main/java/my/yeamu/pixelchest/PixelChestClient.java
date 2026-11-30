package my.yeamu.pixelchest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;

/**
 * PixelChest — клиентский мод к плагину PixelGuard. Когда сервер открывает чужой сундук «только посмотреть»,
 * сбоку окна появляется пиксельное меню: выбранные предметы, «Запросить», «Сбросить», «Забрать разрешённое».
 * Само окно сундука не меняется. Без сервера с PixelGuard мод ничего не делает.
 */
public final class PixelChestClient implements ClientModInitializer {

    static String version = "?";
    private static boolean helloSent;

    @Override
    public void onInitializeClient() {
        version = FabricLoader.getInstance().getModContainer("pixelchest")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");

        PayloadTypeRegistry.playS2C().register(ChestPayload.ID, ChestPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(ChestPayload.ID, ChestPayload.CODEC);

        ClientPlayNetworking.registerGlobalReceiver(ChestPayload.ID, (payload, context) -> {
            JsonObject o = parse(payload.json());
            if (o != null) context.client().execute(() -> ChestPanel.handle(o));
        });
        C2SPlayChannelEvents.REGISTER.register((handler, sender, client, channels) -> {
            if (channels.contains(ChestPayload.CHANNEL)) client.execute(PixelChestClient::hello);
        });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(PixelChestClient::hello));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            helloSent = false;
            client.execute(ChestPanel::reset);
        });

        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (screen instanceof HandledScreen<?> hs) ChestPanel.onInit(hs);
        });
    }

    private static void hello() {
        if (helloSent || !ClientPlayNetworking.canSend(ChestPayload.ID)) return;
        helloSent = true;
        JsonObject o = new JsonObject();
        o.addProperty("type", "hello");
        o.addProperty("version", version);
        send(o);
    }

    static void send(JsonObject o) {
        if (MinecraftClient.getInstance().getNetworkHandler() == null) return;
        if (ClientPlayNetworking.canSend(ChestPayload.ID)) ClientPlayNetworking.send(new ChestPayload(o.toString()));
    }

    private static JsonObject parse(String s) {
        try {
            JsonElement e = JsonParser.parseString(s);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Exception ex) {
            return null;
        }
    }
}
