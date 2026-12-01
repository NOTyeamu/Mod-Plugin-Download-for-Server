package my.yeamu.pixelmap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import my.yeamu.pixelui.api.PixelUI;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.MapColor;
import net.minecraft.client.color.world.BiomeColors;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.WorldChunk;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PixelMap — карта мира на клавишу M. Работает только если сервер ответил «welcome» (стоит плагин PixelMap
 * и карта разрешена). Карту клиент рисует сам из загруженных чанков, а дальние области досылает сервер.
 */
public class PixelMapClient implements ClientModInitializer {

    public static final Logger LOG = LoggerFactory.getLogger("PixelMap");
    static String version = "?";
    static KeyBinding OPEN;
    /** Своя категория в «Управление → Привязки клавиш»: там клавишу карты можно сменить. */
    static final KeyBinding.Category CATEGORY = KeyBinding.Category.create(Identifier.of("pixelmap", "main"));

    // ---- состояние, полученное от сервера
    static boolean welcomed, denied;
    static String denyReason = "";
    static String worldName = "";
    static String worldEnv = "normal";
    static int minY = -64, maxY = 320, maxName = 32;
    static boolean canTp, canPub, admin, serverTiles;
    static final List<Waypoint> points = new ArrayList<>();
    static final Map<String, Remote> players = new LinkedHashMap<>();
    static long playersTime;

    static MapData data;
    private static int helloTries, helloWait;
    private static final ArrayDeque<long[]> scanQueue = new ArrayDeque<>();
    private static final Set<Long> queued = new HashSet<>();
    static final Set<Long> requested = new HashSet<>();
    static final Set<Long> none = new HashSet<>();
    /** Ключ блока с сервера → {id цвета карты, raw id блока}. */
    private static final Map<String, int[]> paletteColors = new HashMap<>();
    static Path serverDir;
    private static int tick;

    /** Игрок с сервера (для голов на карте). */
    static final class Remote {
        String id = "", name = "";
        double x, y, z;
        float yaw;
    }

    @Override
    public void onInitializeClient() {
        version = FabricLoader.getInstance().getModContainer("pixelmap")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");

        PayloadTypeRegistry.playS2C().register(MapPayload.ID, MapPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(MapPayload.ID, MapPayload.CODEC);

        ClientPlayNetworking.registerGlobalReceiver(MapPayload.ID, (payload, context) -> {
            JsonObject o = parse(payload.json());
            if (o != null) context.client().execute(() -> handle(o));
        });
        C2SPlayChannelEvents.REGISTER.register((handler, sender, client, channels) -> {
            if (channels.contains(MapPayload.CHANNEL)) client.execute(PixelMapClient::hello);
        });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(PixelMapClient::hello));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(PixelMapClient::reset));

        OPEN = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.pixelmap.open", InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_M, CATEGORY));

        HudElementRegistry.addLast(Identifier.of("pixelmap", "hud"), MapHud::render);

        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> queueScan(chunk.getPos().x, chunk.getPos().z));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (OPEN.wasPressed()) openMap(client);
            retryHello(client);
            scanTick(client);
            TeleportFx.tick(client);
        });
    }

    // ------------------------------------------------------------------ открытие

    static void openMap(MinecraftClient client) {
        if (client.player == null || client.currentScreen != null) return;
        if (!welcomed) {
            if (denied) {
                PixelUI.notify("Карта недоступна", denyReason.isEmpty() ? "Сервер запретил карту." : denyReason);
            } else if (ClientPlayNetworking.canSend(MapPayload.ID)) {
                // плагин есть, но ещё не ответил — здороваемся заново
                helloTries = 0;
                hello();
                PixelUI.notify("Карта подключается", "Сервер с PixelMap ещё не ответил — нажмите ещё раз через секунду.");
            } else {
                PixelUI.notify("Карта недоступна", "На этом сервере нет плагина PixelMap — карта здесь не работает.");
            }
            return;
        }
        client.setScreen(new MapScreen());
    }

    // ------------------------------------------------------------------ сеть

    /** Пока сервер не ответил welcome/deny — повторяем hello раз в 3 секунды (до 20 раз). */
    private static void retryHello(MinecraftClient client) {
        if (welcomed || denied || client.player == null || client.getNetworkHandler() == null) return;
        if (helloTries >= 20 || --helloWait > 0) return;
        hello();
    }

    private static void hello() {
        if (welcomed || !ClientPlayNetworking.canSend(MapPayload.ID)) return;
        helloTries++;
        helloWait = 60;
        JsonObject o = new JsonObject();
        o.addProperty("t", "hello");
        o.addProperty("v", version);
        send(o);
    }

    private static void reset() {
        helloTries = 0;
        helloWait = 0;
        welcomed = false;
        denied = false;
        denyReason = "";
        worldName = "";
        points.clear();
        players.clear();
        requested.clear();
        none.clear();
        scanQueue.clear();
        queued.clear();
        paletteColors.clear();
        if (data != null) {
            data.close();
            data = null;
        }
    }

    static void send(JsonObject o) {
        if (MinecraftClient.getInstance().getNetworkHandler() == null) return;
        if (ClientPlayNetworking.canSend(MapPayload.ID)) ClientPlayNetworking.send(new MapPayload(o.toString()));
    }

    static void sendSimple(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("t", type);
        send(o);
    }

    static void sendId(String type, String id) {
        JsonObject o = new JsonObject();
        o.addProperty("t", type);
        o.addProperty("id", id);
        send(o);
    }

    /** Телепорт с эффектом: экран закрывается пикселями, затем запрос на сервер, затем раскрытие. */
    static void teleport(String id) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!canTp) {
            PixelUI.notify("Телепорт недоступен", "На этом сервере телепорт по карте выключен.");
            return;
        }
        if (TeleportFx.active()) return;
        // экран карты закрывается, когда пиксели уже всё закрыли
        TeleportFx.start(() -> {
            mc.setScreen(null);
            sendId("tp", id);
        });
    }

    static void sendSave(Waypoint w) {
        JsonObject o = new JsonObject();
        o.addProperty("t", "save");
        o.add("p", w.toJson());
        send(o);
    }

    /** Попросить у сервера чанки, которых у нас нет (ближние — первыми). */
    static void requestTiles(List<long[]> chunks) {
        if (chunks.isEmpty() || !serverTiles) return;
        JsonArray c = new JsonArray();
        for (long[] ch : chunks) {
            JsonArray a = new JsonArray();
            a.add(ch[0]);
            a.add(ch[1]);
            c.add(a);
            requested.add(ckey((int) ch[0], (int) ch[1]));
        }
        JsonObject o = new JsonObject();
        o.addProperty("t", "tiles");
        o.addProperty("w", worldName);
        o.add("c", c);
        send(o);
    }

    static long ckey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    private static JsonObject parse(String s) {
        try {
            JsonElement e = JsonParser.parseString(s);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static void handle(JsonObject o) {
        String t = o.has("t") ? o.get("t").getAsString() : "";
        MinecraftClient mc = MinecraftClient.getInstance();
        try {
            switch (t) {
                case "welcome" -> {
                    JsonObject w = o.getAsJsonObject("world");
                    String name = w.get("name").getAsString();
                    worldEnv = w.get("env").getAsString();
                    minY = w.get("minY").getAsInt();
                    maxY = w.get("maxY").getAsInt();
                    canTp = o.get("tp").getAsBoolean();
                    canPub = o.get("pub").getAsBoolean();
                    admin = o.get("admin").getAsBoolean();
                    serverTiles = o.get("tiles").getAsBoolean();
                    maxName = o.get("maxName").getAsInt();
                    if (!welcomed) LOG.info("PixelMap: сервер разрешил карту (плагин {})", o.has("v") ? o.get("v").getAsString() : "?");
                    welcomed = true;
                    denied = false;
                    denyReason = "";
                    switchWorld(mc, name);
                }
                case "deny" -> {
                    welcomed = false;
                    denied = true;
                    denyReason = o.has("reason") ? o.get("reason").getAsString() : "";
                    if (mc.currentScreen instanceof MapScreen || mc.currentScreen instanceof EditScreen) mc.setScreen(null);
                }
                case "points" -> {
                    points.clear();
                    for (JsonElement e : o.getAsJsonArray("list"))
                        if (e.isJsonObject()) points.add(Waypoint.fromJson(e.getAsJsonObject()));
                    if (mc.currentScreen instanceof MapScreen ms) ms.pointsChanged();
                }
                case "players" -> {
                    players.clear();
                    if (o.get("w").getAsString().equals(worldName))
                        for (JsonElement e : o.getAsJsonArray("list")) {
                            JsonObject p = e.getAsJsonObject();
                            Remote r = new Remote();
                            r.id = p.get("id").getAsString();
                            r.name = p.get("n").getAsString();
                            r.x = p.get("x").getAsDouble();
                            r.y = p.get("y").getAsDouble();
                            r.z = p.get("z").getAsDouble();
                            r.yaw = p.get("yaw").getAsFloat();
                            players.put(r.id, r);
                        }
                    playersTime = System.currentTimeMillis();
                }
                case "tiles" -> tiles(mc, o);
                default -> {
                }
            }
        } catch (Exception ex) {
            LOG.warn("PixelMap: плохой пакет {}: {}", t, ex.toString());
        }
    }

    private static String sanitize(String s) {
        String r = s.toLowerCase().replaceAll("[^a-z0-9._-]", "_");
        return r.isEmpty() ? "_" : r;
    }

    private static void switchWorld(MinecraftClient mc, String name) {
        if (data != null && data.world.equals(name) && name.equals(worldName)) return;
        worldName = name;
        if (data != null) data.close();
        ServerInfo si = mc.getCurrentServerEntry();
        String server = si != null ? si.address : "local";
        serverDir = mc.runDirectory.toPath().resolve("pixelmap").resolve(sanitize(server));
        Pins.load(serverDir);
        BlockFaces.clear();
        Terrain3D.clearTextures();
        Path dir = serverDir.resolve(sanitize(name));
        data = new MapData(dir, name);
        requested.clear();
        none.clear();
        scanQueue.clear();
        queued.clear();
        players.clear();
        if (mc.player != null) {
            int pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4;
            for (int dz = -12; dz <= 12; dz++)
                for (int dx = -12; dx <= 12; dx++) queueScan(pcx + dx, pcz + dz);
        }
    }

    // ------------------------------------------------------------------ тайлы с сервера

    private static int[] paletteColor(MinecraftClient mc, String key) {
        int[] c = paletteColors.get(key);
        if (c != null) return c;
        int id = 0, raw = 0;
        try {
            Identifier ident = Identifier.tryParse(key);
            if (ident != null && mc.world != null) {
                Block b = Registries.BLOCK.get(ident);
                raw = Registries.BLOCK.getRawId(b);
                id = key.equals("minecraft:water") ? MapColor.WATER_BLUE.id
                        : b.getDefaultState().getMapColor(mc.world, BlockPos.ORIGIN).id;
            }
        } catch (Exception ignored) {
            id = 0;
        }
        c = new int[]{id, raw};
        paletteColors.put(key, c);
        return c;
    }

    private static void tiles(MinecraftClient mc, JsonObject o) {
        if (data == null || !o.get("w").getAsString().equals(worldName)) return;
        if (o.has("c"))
            for (JsonElement e : o.getAsJsonArray("c")) {
                JsonObject t = e.getAsJsonObject();
                int cx = t.get("x").getAsInt(), cz = t.get("z").getAsInt();
                JsonArray pal = t.getAsJsonArray("p");
                int[][] ids = new int[pal.size()][];
                for (int i = 0; i < ids.length; i++) ids[i] = paletteColor(mc, pal.get(i).getAsString());
                byte[] d = Base64.getDecoder().decode(t.get("d").getAsString());
                if (d.length < 1024) continue;
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        int off = (z * 16 + x) * 4;
                        int pi = d[off] & 0xFF;
                        int id = pi < ids.length ? ids[pi][0] : 0;
                        int raw = pi < ids.length ? ids[pi][1] : 0;
                        int y = (short) (((d[off + 1] & 0xFF) << 8) | (d[off + 2] & 0xFF));
                        int depth = d[off + 3] & 0xFF;
                        if (id != 0) data.set(cx * 16 + x, cz * 16 + z, raw, id, y, depth);
                    }
            }
        if (o.has("none"))
            for (JsonElement e : o.getAsJsonArray("none")) {
                JsonArray a = e.getAsJsonArray();
                none.add(ckey(a.get(0).getAsInt(), a.get(1).getAsInt()));
            }
    }

    // ------------------------------------------------------------------ сканирование загруженных чанков

    private static void queueScan(int cx, int cz) {
        if (queued.add(ckey(cx, cz))) scanQueue.add(new long[]{cx, cz});
    }

    private static void scanTick(MinecraftClient mc) {
        ClientWorld w = mc.world;
        if (!welcomed || data == null || w == null || mc.player == null) return;
        if (++tick % 100 == 0) {
            int pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4;
            for (int dz = -2; dz <= 2; dz++)
                for (int dx = -2; dx <= 2; dx++) queueScan(pcx + dx, pcz + dz);
        }
        int budget = mc.currentScreen instanceof MapScreen ? 8 : 4;
        while (budget-- > 0 && !scanQueue.isEmpty()) {
            long[] c = scanQueue.poll();
            queued.remove(ckey((int) c[0], (int) c[1]));
            try {
                scan(w, (int) c[0], (int) c[1]);
            } catch (Exception ex) {
                LOG.debug("PixelMap: scan {} {}: {}", c[0], c[1], ex.toString());
            }
        }
    }

    private static void scan(ClientWorld w, int cx, int cz) {
        if (!w.isChunkLoaded(cx, cz)) return;
        WorldChunk c = w.getChunk(cx, cz);
        if (c == null || c.isEmpty()) return;
        boolean ceiling = w.getDimension().hasCeiling();
        int bottom = w.getBottomY();
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int bx = cx * 16 + x, bz = cz * 16 + z;
                int y;
                if (ceiling) {
                    // Незер: бедрок-потолок не рисуем — спускаемся под него до первой пустоты и берём её пол
                    int top = Math.min(120, w.getTopYInclusive());
                    y = top;
                    while (y > bottom && !c.getBlockState(p.set(bx, y, bz)).isAir()) y--;
                    while (y > bottom && c.getBlockState(p.set(bx, y, bz)).isAir()) y--;
                    if (y <= bottom) y = top; // сплошная порода без пустот — показываем её
                } else {
                    // MOTION_BLOCKING: цветы и трава не закрывают землю, листва и вода — закрывают
                    y = c.sampleHeightmap(Heightmap.Type.MOTION_BLOCKING, x, z);
                }
                if (y <= bottom) continue;
                BlockState st = c.getBlockState(p.set(bx, y, bz));
                MapColor col = st.getMapColor(w, p);
                while (col == MapColor.CLEAR && y > bottom) {
                    y--;
                    st = c.getBlockState(p.set(bx, y, bz));
                    col = st.getMapColor(w, p);
                }
                if (col == MapColor.CLEAR) continue;
                int depth = 0;
                if (st.getFluidState().isIn(FluidTags.WATER)) {
                    int yy = y;
                    while (yy > bottom && depth < 255 && c.getBlockState(p.set(bx, yy, bz)).getFluidState().isIn(FluidTags.WATER)) {
                        depth++;
                        yy--;
                    }
                    col = MapColor.WATER_BLUE;
                    st = Blocks.WATER.getDefaultState();
                }
                data.set(bx, bz, Registries.BLOCK.getRawId(st.getBlock()), col.id, y, depth);
            }
        try {
            int ty = ceiling ? Math.max(bottom + 1, data.height(cx * 16 + 8, cz * 16 + 8) + 1)
                    : Math.max(bottom + 1, c.sampleHeightmap(Heightmap.Type.MOTION_BLOCKING, 8, 8));
            p.set(cx * 16 + 8, ty, cz * 16 + 8);
            data.setTints(cx, cz, BiomeColors.getGrassColor(w, p), BiomeColors.getFoliageColor(w, p), BiomeColors.getWaterColor(w, p));
        } catch (Exception ignored) {
            // нет биома — останутся стандартные цвета
        }
    }

    static String dimensionLabel() {
        return switch (worldEnv) {
            case "nether" -> "Незер";
            case "the_end" -> "Энд";
            default -> "Верхний мир";
        };
    }
}
