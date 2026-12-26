package blendermine.client.screen;

import blendermine.client.BlenderMineClient;
import blendermine.client.ClientKeys;
import blendermine.client.mixin.GuiGraphicsExtractorAccessor;
import blendermine.client.render.SurfaceTexture;
import blendermine.core.client.Bundle;
import blendermine.core.client.Studio;
import blendermine.core.session.BlenderSession;
import blendermine.core.session.DesktopState;
import blendermine.core.session.Protocol;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.lwjgl.sdl.SDLVideo;

/**
 * Where Blender's windows are shown, and where their input comes from. Everything inside the panel is drawn by
 * Blender itself; this class only adds the title bars of its secondary windows, as a window manager does.
 */
public final class BlenderScreen extends Screen {
    /** How much of Minecraft stays visible. */
    public enum Layout {FULL, SPLIT, FRAMED}

    /** In pixels of the framebuffer. */
    public record Panel(int x, int y, int width, int height) {}

    private record Notice(Component text, boolean warning, long until) {}

    /** The part of the window that Blender takes when the world stays next to it. */
    private static final float SPLIT = 0.62F;
    private static Layout layout = Layout.FULL;
    private static final Deque<Notice> NOTICES = new ArrayDeque<>();

    private final Studio studio;
    private final Map<Integer, SurfaceTexture> textures = new HashMap<>();
    private final Set<Integer> keysDown = new HashSet<>(), buttonsDown = new HashSet<>();
    private final BlenderCursor cursor;
    private final long opened = Util.getMillis();
    private double remainderX, remainderY, wheelX, wheelY;

    public BlenderScreen(Studio studio) {
        super(Component.translatable("blendermine.title"));
        this.studio = studio;
        this.cursor = new BlenderCursor(Minecraft.getInstance().getWindow().handle());
    }

    /** The screen if it is open and nothing covers it. */
    public static BlenderScreen active() {
        Minecraft mc = Minecraft.getInstance();
        return mc.gui != null && mc.gui.screen() instanceof BlenderScreen screen && mc.gui.overlay() == null ? screen : null;
    }

    public static boolean hidesWorld() {
        BlenderScreen screen = active();
        return screen != null && layout == Layout.FULL && screen.studio.ready() && !screen.textures.isEmpty();
    }

    /** How far the world is moved to the right, in halves of the window. */
    public static float viewShift() {
        return layout == Layout.SPLIT && active() != null ? SPLIT : 0;
    }

    public static Layout layout() {
        return layout;
    }

    public static void layout(Layout next) {
        layout = next;
    }

    /** A message shown over Blender for a while. */
    public static void notice(Component text, boolean warning) {
        NOTICES.removeIf(notice -> notice.text.equals(text)); // said again: not twice on the screen
        NOTICES.add(new Notice(text, warning, Util.getMillis() + (warning ? 12000 : 7000)));
    }

    public static Panel panel() {
        Window window = Minecraft.getInstance().getWindow();
        int width = window.getWidth(), height = window.getHeight();
        return switch (layout) {
            case FULL -> new Panel(0, 0, width, height);
            case SPLIT -> new Panel(0, 0, Math.round(width * SPLIT), height);
            case FRAMED -> new Panel(width / 20, height / 20, width - width / 10, height - height / 10);
        };
    }

    /** Width, height and dots per inch of the desktop Blender gets. */
    public static int[] desktop() {
        Panel panel = panel();
        float scale = SDLVideo.SDL_GetWindowDisplayScale(Minecraft.getInstance().getWindow().handle());
        return new int[] {Math.max(320, panel.width), Math.max(240, panel.height), Math.round(96 * (scale > 0 ? scale : 1))};
    }

    /** With the world hidden there is nothing to miss: a single player game waits. */
    @Override
    public boolean isPauseScreen() {
        return layout == Layout.FULL && studio.ready();
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void removed() {
        release();
        cursor.release();
        textures.values().forEach(SurfaceTexture::close);
        textures.clear();
        studio.uiClosed();
    }

    /** Lets go of everything that is held, so that nothing stays pressed in Blender. */
    private void release() {
        BlenderSession session = studio.session();
        if (session != null) {
            keysDown.forEach(key -> session.key(key, false, false, 0));
            buttonsDown.forEach(button -> session.button(button, false));
        }
        keysDown.clear();
        buttonsDown.clear();
    }

    // ---------------------------------------------------------------- input

    /** Blender is up and takes input. */
    private BlenderSession receiver() {
        return studio.ready() ? studio.session() : null;
    }

    /** @param action 1 pressed, -1 repeated, 0 released */
    public boolean key(KeyEvent event, int action) {
        minecraft.getFramerateLimitTracker().onInputReceived();
        if (ClientKeys.OPEN.matches(event) || ClientKeys.LAYOUT.matches(event)) {
            if (action == 1) {
                if (ClientKeys.OPEN.matches(event)) {
                    studio.requestClose();
                } else {
                    Layout[] all = Layout.values();
                    layout = all[(layout.ordinal() + 1) % all.length];
                }
            }
            return true;
        }
        BlenderSession session = receiver();
        if (session == null) {
            if (event.key() == InputConstants.KEY_ESCAPE && action == 1) {
                studio.requestClose();
            }
            return true;
        }
        int locks = ((event.modifiers() & 0x2000) != 0 ? Protocol.LOCK_CAPS : 0) | ((event.modifiers() & 0x1000) != 0 ? Protocol.LOCK_NUM : 0);
        if (action == 0 ? keysDown.remove(event.key()) : keysDown.add(event.key()) || action == -1) {
            session.key(event.key(), action != 0, action == -1, locks);
        }
        return true;
    }

    /** @param button as SDL numbers them */
    public boolean button(int button, boolean down) {
        minecraft.getFramerateLimitTracker().onInputReceived();
        BlenderSession session = receiver();
        if (session != null) {
            Devices.give(session); // the pressure of a pen before its click
            int ghost = button - 1;
            if (down ? buttonsDown.add(ghost) : buttonsDown.remove(ghost)) {
                session.button(ghost, down);
            }
        }
        return true;
    }

    /** True if Minecraft must not know: the pointer does not really move while Blender has it grabbed. */
    public boolean move(double x, double y, double dx, double dy) {
        minecraft.getFramerateLimitTracker().onInputReceived();
        BlenderSession session = receiver();
        if (session == null) {
            return false;
        }
        Devices.give(session); // the pressure of a pen before its motion
        Window window = minecraft.getWindow();
        double sx = (double) window.getWidth() / window.getScreenWidth(), sy = (double) window.getHeight() / window.getScreenHeight();
        DesktopState state = session.state();
        if (state.freeMotion()) {
            if (!cursor.relative()) {
                return true; // the pointer is not captured yet
            }
            remainderX += dx * sx;
            remainderY += dy * sy;
            int ix = (int) remainderX, iy = (int) remainderY;
            remainderX -= ix;
            remainderY -= iy;
            if (ix != 0 || iy != 0) {
                session.delta(ix, iy, state.epoch());
            }
            return true;
        }
        if (!cursor.relative()) {
            Panel panel = panel();
            session.motion((int) (x * sx) - panel.x, (int) (y * sy) - panel.y, state.epoch());
        }
        return cursor.relative();
    }

    public boolean scroll(double x, double y) {
        minecraft.getFramerateLimitTracker().onInputReceived();
        BlenderSession session = receiver();
        if (session != null) {
            wheelX += x;
            wheelY += y;
            int ix = (int) wheelX, iy = (int) wheelY;
            wheelX -= ix;
            wheelY -= iy;
            if (ix != 0 || iy != 0) {
                session.wheel(ix, iy);
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- input methods (Chinese, Japanese, Korean...)

    /** What an input method is composing, shown over Blender until it is done; empty otherwise. */
    private String composing = "";
    private long composed;

    @Override
    public boolean preeditUpdated(net.minecraft.client.input.PreeditEvent event) {
        String text = event == null ? "" : event.fullText();
        if (!text.isEmpty() || !composing.isEmpty()) {
            composed = System.nanoTime();
        }
        composing = text;
        return true;
    }

    /**
     * The keys of a keyboard already give Blender their characters (it knows the layout); what an input method composed
     * comes only here: the scripts of Asia, and whatever arrives while one composes or just after.
     */
    @Override
    public boolean charTyped(net.minecraft.client.input.CharacterEvent event) {
        BlenderSession session = receiver();
        int code = event.codepoint();
        boolean fromMethod = !composing.isEmpty() || System.nanoTime() - composed < 300_000_000L || code >= 0x2E80 && code != 0xFEFF;
        if (session != null && fromMethod && code >= 0x20) {
            session.text(code);
        }
        return true;
    }

    private void composing(GuiGraphicsExtractor graphics, Panel panel, BlenderSession session) {
        if (composing.isEmpty()) {
            return;
        }
        DesktopState state = session.state();
        int k = Math.max(1, Math.round(minecraft.getWindow().getGuiScale()));
        int x = panel.x + state.cursorX() + 12, y = panel.y + state.cursorY() + 16, w = font.width(composing) * k;
        graphics.fill(x - 3, y - 3, x + w + 3, y + 9 * k + 1, 0xE0202020);
        scaledText(graphics, composing, x, y, k, 0xFFFFE680);
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        files.stream().filter(file -> file.toString().toLowerCase(Locale.ROOT).endsWith(".blend")).findFirst().ifPresent(studio::openProject);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partial) {
        // neither blur nor shade: the world is there to be seen
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partial) {
        float scale = minecraft.getWindow().getGuiScale();
        graphics.pose().pushMatrix().scale(1 / scale, 1 / scale);
        Panel panel = panel();
        BlenderSession session = studio.session();
        if (session != null) {
            int[] desktop = desktop();
            session.resize(desktop[0], desktop[1], desktop[2]);
            session.focus(minecraft.isWindowActive());
        }
        if (receiver() != null) {
            Devices.start();
            Devices.give(receiver());
            long handle = minecraft.getWindow().handle();
            if (!org.lwjgl.sdl.SDLKeyboard.SDL_TextInputActive(handle)) {
                org.lwjgl.sdl.SDLKeyboard.SDL_StartTextInput(handle); // input methods compose only then
            }
            desktop(graphics, panel, session);
            composing(graphics, panel, session);
        } else {
            waiting(graphics, panel);
        }
        notices(graphics, panel);
        graphics.pose().popMatrix();
    }

    private void desktop(GuiGraphicsExtractor graphics, Panel panel, BlenderSession session) {
        DesktopState state = session.state();
        textures.keySet().removeIf(id -> {
            boolean gone = state.windows().stream().noneMatch(window -> window.id() == id);
            if (gone) {
                textures.get(id).close();
            }
            return gone;
        });
        graphics.fill(panel.x, panel.y, panel.x + panel.width, panel.y + panel.height, 0xFF1D1D1D);
        graphics.enableScissor(panel.x, panel.y, panel.x + panel.width, panel.y + panel.height);
        for (DesktopState.Window window : state.windows()) {
            int x = panel.x + window.x(), y = panel.y + window.y();
            if (!window.main()) {
                titleBar(graphics, window, x, y, state.titlebarHeight());
            }
            SurfaceTexture texture = textures.computeIfAbsent(window.id(), id -> new SurfaceTexture());
            texture.update(session.surface(window));
            if (texture.view() != null) {
                ((GuiGraphicsExtractorAccessor) graphics).blendermine$blit(SurfaceTexture.PIPELINE, texture.view(),
                        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST), x, y, x + window.width(), y + window.height(), 0, 1, 1, 0, -1);
            }
        }
        graphics.disableScissor();
        Window game = minecraft.getWindow();
        float density = (float) game.getScreenWidth() / game.getWidth();
        cursor.apply(state, session.cursorPixels(), (panel.x + state.cursorX()) * density, (panel.y + state.cursorY()) * density);
    }

    private void titleBar(GuiGraphicsExtractor graphics, DesktopState.Window window, int x, int y, int height) {
        int right = x + window.width();
        graphics.fill(x - 1, y - height - 1, right + 1, y + window.height() + 1, 0xFF101010);
        graphics.fill(x, y - height, right, y, window.active() ? 0xFF3D3D3D : 0xFF2B2B2B);
        int k = Math.max(1, height / 13);
        String title = font.plainSubstrByWidth((window.unsaved() ? "* " : "") + window.title(), Math.max(0, (window.width() - height * 2) / k));
        scaledText(graphics, title, x + height / 3, y - height + (height - 8 * k) / 2, k, window.active() ? 0xFFE6E6E6 : 0xFF9A9A9A);
        scaledText(graphics, "×", right - height + (height - font.width("×") * k) / 2, y - height + (height - 8 * k) / 2, k, 0xFFE6E6E6);
    }

    private void scaledText(GuiGraphicsExtractor graphics, String text, int x, int y, int k, int color) {
        graphics.pose().pushMatrix().translate(x, y).scale(k, k);
        graphics.text(font, text, 0, 0, color, false);
        graphics.pose().popMatrix();
    }

    private void waiting(GuiGraphicsExtractor graphics, Panel panel) {
        int k = Math.max(1, Math.round(minecraft.getWindow().getGuiScale()));
        int cx = (panel.x + panel.width / 2) / k, cy = (panel.y + panel.height / 2) / k;
        graphics.fill(panel.x, panel.y, panel.x + panel.width, panel.y + panel.height, 0xFF1D1D1D);
        graphics.pose().pushMatrix().scale(k, k);
        if (studio.failure().isEmpty()) {
            boolean loading = studio.phase() == Studio.Phase.RUNNING;
            if (Bundle.busy()) {
                graphics.centeredText(font, Component.translatable("blendermine.unpacking", Math.round(Bundle.progress() * 100)), cx, cy - 14, 0xFFE6E6E6);
                graphics.centeredText(font, Component.translatable("blendermine.unpacking.help"), cx, cy + 24, 0xFFB0B0B0);
                int line = cy + 40;
                for (var part : font.split(Component.translatable("blendermine.unpacking.where", Bundle.folder().toString()), Math.max(80, panel.width / k - 20))) {
                    graphics.centeredText(font, part, cx, line, 0xFFB0B0B0);
                    line += 10;
                }
                graphics.fill(cx - 100, cy, cx + 100, cy + 4, 0xFF3A3A3A);
                graphics.fill(cx - 100, cy, cx - 100 + Math.round(200 * Bundle.progress()), cy + 4, 0xFFE87D0D);
            } else {
                graphics.centeredText(font, Component.translatable(loading ? "blendermine.loading" : "blendermine.starting"), cx, cy - 4, 0xFFE6E6E6);
            }
            int dots = (int) ((Util.getMillis() - opened) / 250 % 4);
            graphics.centeredText(font, ".".repeat(dots), cx, cy + 8, 0xFFE87D0D);
        } else {
            graphics.centeredText(font, Component.translatable("blendermine." + studio.failure()), cx, cy - 14, 0xFFFF8080);
            graphics.centeredText(font, Component.translatable("blendermine." + studio.failure() + ".help", BlenderMineClient.logFile()), cx, cy, 0xFFB0B0B0);
            graphics.centeredText(font, Component.translatable("blendermine.esc"), cx, cy + 16, 0xFFB0B0B0);
        }
        graphics.pose().popMatrix();
    }

    private void notices(GuiGraphicsExtractor graphics, Panel panel) {
        long now = Util.getMillis();
        NOTICES.removeIf(notice -> notice.until < now);
        int k = Math.max(1, minecraft.getWindow().getGuiScale() - 1);
        int y = panel.y + panel.height - 40;
        if (now - opened < 6000 && receiver() != null) {
            y = notice(graphics, panel, y, k, Component.translatable("blendermine.hint", ClientKeys.OPEN.getTranslatedKeyMessage(),
                    ClientKeys.LAYOUT.getTranslatedKeyMessage()), 0xFFE6E6E6);
        }
        for (Notice notice : NOTICES) {
            y = notice(graphics, panel, y, k, notice.text, notice.warning ? 0xFFFFC080 : 0xFFE6E6E6);
        }
    }

    private int notice(GuiGraphicsExtractor graphics, Panel panel, int bottom, int k, Component text, int color) {
        List<net.minecraft.util.FormattedCharSequence> lines = font.split(text, Math.max(80, (panel.width - 80) / k));
        int width = lines.stream().mapToInt(font::width).max().orElse(0) * k, height = lines.size() * 10 * k;
        int x = panel.x + (panel.width - width) / 2, top = bottom - height - 12;
        graphics.fill(x - 10, top, x + width + 10, bottom, 0xE0181818);
        graphics.fill(x - 10, top, x - 8, bottom, 0xFFE87D0D);
        graphics.pose().pushMatrix().translate(x, top + 6 + k).scale(k, k);
        for (int i = 0; i < lines.size(); i++) {
            graphics.text(font, lines.get(i), 0, i * 10, color, false);
        }
        graphics.pose().popMatrix();
        return top - 6;
    }
}
