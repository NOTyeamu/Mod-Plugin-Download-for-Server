package my.yeamu.pixelmap;

import my.yeamu.pixelui.render.Pixel;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** Окно создания/правки точки: название, X / Y / Z (пустой Y — на поверхность), цвет, иконка, публичная. */
public class EditScreen extends Screen {

    private final MapScreen parent;
    private final Waypoint w;
    private final boolean isNew;
    private TextFieldWidget name, fx, fy, fz;
    private String vName, vx, vy, vz;
    private int color;
    private String icon;
    private int cols, gridH;
    static final String[] ICONS = {"pin", "home", "star", "flag", "heart", "chest", "portal", "pickaxe",
            "sword", "diamond", "emerald", "gold_ingot", "tree", "flower", "wheat", "water",
            "fire", "lava", "skull", "creeper", "crown", "villager", "beacon", "anvil",
            "crafting_table", "furnace", "target", "mushroom", "ender_eye", "trophy", "compass", "tnt"};
    private boolean pub;
    private String error = "";
    private int px, py, pw, ph;
    private final List<MapScreen.Btn> buttons = new ArrayList<>();

    public EditScreen(MapScreen parent, Waypoint w, boolean isNew) {
        super(Text.literal(isNew ? "Новая точка" : "Изменить точку"));
        this.parent = parent;
        this.w = w;
        this.isNew = isNew;
        this.color = w.color;
        this.icon = w.icon == null || w.icon.isEmpty() ? "pin" : w.icon;
        this.pub = w.pub;
        vName = w.name;
        vx = String.valueOf(w.x);
        vy = w.surface ? "" : String.valueOf(w.y);
        vz = String.valueOf(w.z);
    }

    @Override
    protected void init() {
        if (name != null) {
            vName = name.getText();
            vx = fx.getText();
            vy = fy.getText();
            vz = fz.getText();
        }
        pw = Math.min(240, width - 16);
        cols = Math.max(4, (pw - 20) / 20);
        gridH = (ICONS.length + cols - 1) / cols * 20;
        ph = 212 + gridH + (PixelMapClient.canPub || pub ? 16 : 0);
        px = (width - pw) / 2;
        py = Math.max(6, (height - ph) / 2);

        name = new TextFieldWidget(textRenderer, px + 10, py + 44, pw - 20, 18, Text.literal("Название"));
        name.setMaxLength(Math.max(1, PixelMapClient.maxName));
        name.setText(vName);
        addDrawableChild(name);

        int cw = (pw - 20 - 8) / 3;
        fx = coord(px + 10, py + 84, cw, vx, "X");
        fy = coord(px + 10 + cw + 4, py + 84, cw, vy, "Y");
        fy.setPlaceholder(Text.literal("поверхн."));
        fz = coord(px + 10 + 2 * (cw + 4), py + 84, cw, vz, "Z");
        setInitialFocus(name);
    }

    private TextFieldWidget coord(int x, int y, int w, String v, String label) {
        TextFieldWidget f = new TextFieldWidget(textRenderer, x, y, w, 18, Text.literal(label));
        f.setMaxLength(9);
        f.setTextPredicate(s -> s.matches("-?\\d{0,8}"));
        f.setText(v);
        addDrawableChild(f);
        return f;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void renderBackground(DrawContext c, int mouseX, int mouseY, float delta) {
        parent.render(c, -1, -1, delta);
        c.fill(0, 0, width, height, 0xA0000000);
        Pixel.panel(c, px, py, pw, ph, MapScreen.THEME, 1f);
    }

    @Override
    public void render(DrawContext c, int mouseX, int mouseY, float delta) {
        super.render(c, mouseX, mouseY, delta);
        buttons.clear();
        Pixel.icon(c, isNew ? "plus" : "pencil", px + 8, py + 6, 2, MapScreen.THEME.accent(), 1f);
        c.drawText(textRenderer, title, px + 30, py + 11, 0xFFFFFFFF, true);
        Pixel.separator(c, px + 4, px + pw - 4, py + 26, MapScreen.THEME, 1f);

        c.drawText(textRenderer, "Название", px + 10, py + 33, 0xFFC8C8C8, false);
        int cw = (pw - 20 - 8) / 3;
        c.drawText(textRenderer, "X", px + 10, py + 73, 0xFFC8C8C8, false);
        c.drawText(textRenderer, "Y", px + 10 + cw + 4, py + 73, 0xFFC8C8C8, false);
        c.drawText(textRenderer, "Z", px + 10 + 2 * (cw + 4), py + 73, 0xFFC8C8C8, false);
        boolean surface = fy.getText().isBlank();
        String hint = surface ? "Телепорт — на поверхность в этой точке" : "Телепорт — точно на эту высоту";
        c.drawText(textRenderer, textRenderer.trimToWidth(hint, pw - 20), px + 10, py + 106, 0xFF8A8A8A, false);

        c.drawText(textRenderer, "Цвет", px + 10, py + 122, 0xFFC8C8C8, false);
        int sx = px + 10;
        for (int col : MapScreen.COLORS) {
            final int cc = col;
            boolean sel = col == color;
            c.fill(sx - 1, py + 133, sx + 17, py + 151, sel ? 0xFFFFFFFF : 0xFF000000);
            c.fill(sx + 1, py + 135, sx + 15, py + 149, 0xFF000000 | col);
            buttons.add(new MapScreen.Btn(sx - 1, py + 133, 18, 18, "", null, 0, true, () -> color = cc));
            sx += 22;
        }

        c.drawText(textRenderer, "Иконка", px + 10, py + 158, 0xFFC8C8C8, false);
        int gx0 = px + 10 + ((pw - 20) - cols * 20 + 2) / 2, gy0 = py + 169;
        MapScreen.registerIcons();
        for (int i = 0; i < ICONS.length; i++) {
            final String ic = ICONS[i];
            int ix = gx0 + (i % cols) * 20, iy = gy0 + (i / cols) * 20;
            boolean sel = ic.equals(icon);
            boolean hv = mouseX >= ix && mouseX < ix + 18 && mouseY >= iy && mouseY < iy + 18;
            c.fill(ix, iy, ix + 18, iy + 18, sel ? 0xFFFFFFFF : hv ? 0xFF8A8A8A : 0xFF000000);
            c.fill(ix + 1, iy + 1, ix + 17, iy + 17, sel ? 0xFF2D5F8C : 0xFF262626);
            Pixel.icon(c, ic.equals("pin") ? "pixelmap_pin" : ic, ix + 1, iy + 1, 2, 0xFF000000 | color, 1f);
            buttons.add(new MapScreen.Btn(ix, iy, 18, 18, "", null, 0, true, () -> icon = ic));
        }

        int y = gy0 + gridH + 4;
        if (PixelMapClient.canPub || pub) {
            boolean can = PixelMapClient.canPub;
            Pixel.icon(c, pub ? "checkbox_checked" : "checkbox", px + 10, y, 1, MapScreen.THEME.accent(), can ? 1f : 0.5f);
            c.drawText(textRenderer, "Общая — видна всем игрокам", px + 22, y, can ? 0xFFFFFFFF : 0xFF8A8A8A, false);
            if (can) buttons.add(new MapScreen.Btn(px + 8, y - 2, pw - 16, 12, "", null, 0, true, () -> pub = !pub));
            y += 16;
        }
        if (!error.isEmpty()) {
            Pixel.icon(c, "cross", px + 10, y - 2, 1, 0xFFFF5555, 1f);
            c.drawText(textRenderer, textRenderer.trimToWidth(error, pw - 34), px + 22, y - 2, 0xFFFF5555, false);
        }

        int bw = (pw - 20 - 4) / 2, by = py + ph - 26;
        drawBtn(c, mouseX, mouseY, new MapScreen.Btn(px + 10, by, bw, 18, "Сохранить", "check", 0xFF2E7D32, true, this::save));
        drawBtn(c, mouseX, mouseY, new MapScreen.Btn(px + 10 + bw + 4, by, bw, 18, "Отмена", "cross", 0xFF3A3A3A, true, this::close));
    }

    private void drawBtn(DrawContext c, int mouseX, int mouseY, MapScreen.Btn b) {
        buttons.add(b);
        Pixel.button(c, textRenderer, b.x(), b.y(), b.w(), b.h(), Text.literal(b.label()), b.icon(), b.base(),
                MapScreen.THEME.accent(), b.in(mouseX, mouseY), true, 1f);
    }

    private void save() {
        String n = name.getText().trim();
        if (n.isEmpty()) {
            error = "Введите название";
            return;
        }
        int x, z, y;
        try {
            x = Integer.parseInt(fx.getText().trim());
            z = Integer.parseInt(fz.getText().trim());
        } catch (NumberFormatException e) {
            error = "Координаты X и Z — целые числа";
            return;
        }
        boolean surface = fy.getText().isBlank();
        if (surface) y = w.y;
        else {
            try {
                y = Integer.parseInt(fy.getText().trim());
            } catch (NumberFormatException e) {
                error = "Высота Y — целое число или пусто";
                return;
            }
            if (y < PixelMapClient.minY || y > PixelMapClient.maxY) {
                error = "Y от " + PixelMapClient.minY + " до " + PixelMapClient.maxY;
                return;
            }
        }
        w.name = n;
        w.x = x;
        w.y = y;
        w.z = z;
        w.surface = surface;
        w.color = color;
        w.icon = icon;
        w.pub = pub && PixelMapClient.canPub || (pub && w.pub && !isNew);
        PixelMapClient.sendSave(w);
        close();
    }

    @Override
    public void close() {
        if (client != null) client.setScreen(parent);
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (click.button() == 0)
            for (MapScreen.Btn b : buttons)
                if (b.in(click.x(), click.y())) {
                    Pixel.sound("minecraft:ui.button.click", 1f);
                    b.action().run();
                    return true;
                }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        if (input.key() == GLFW.GLFW_KEY_ENTER || input.key() == GLFW.GLFW_KEY_KP_ENTER) {
            save();
            return true;
        }
        return super.keyPressed(input);
    }
}
