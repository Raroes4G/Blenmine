package blendermine.core.session;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * What Blender shows at a given moment: its windows, bottom to top, and its cursor.
 *
 * @param game  the window that shows the world to the player, out of the desktop; null when there is none
 * @param epoch raised by Blender on every cursor grab or warp; motion sent back must carry it
 */
public record DesktopState(List<Window> windows, Window game, int cursorShape, boolean cursorVisible, int grabMode, int epoch,
                           int cursorX, int cursorY, CursorImage cursorImage, int titlebarHeight) {

    public static final DesktopState EMPTY = new DesktopState(List.of(), null, 0, true, 0, 0, 0, 0, new CursorImage(0, 0, 0, 0, 0), 26);
    /** GHOST_kStandardCursorCustom: the cursor is {@link #cursorImage}. */
    public static final int CURSOR_CUSTOM = 46;

    /** A window of Blender; {@code x, y, width, height} is its client area in desktop pixels. */
    public record Window(int id, int x, int y, int width, int height, int flags, int generation, int capacity, String title) {
        /** The window that fills the desktop; the others float over it with a title bar. */
        public boolean main() {
            return (flags & 1) != 0;
        }

        public boolean active() {
            return (flags & 2) != 0;
        }

        public boolean dialog() {
            return (flags & 4) != 0;
        }

        public boolean unsaved() {
            return (flags & 8) != 0;
        }
    }

    public record CursorImage(int version, int width, int height, int hotX, int hotY) {}

    /** Grabbed without bounds: Blender wants movements, not positions. */
    public boolean freeMotion() {
        return grabMode == Protocol.GRAB_WRAP || grabMode == Protocol.GRAB_HIDE;
    }

    static DesktopState read(SharedFile control, DesktopState previous) {
        for (int attempt = 0; attempt < 100; attempt++) {
            int before = control.acquire(Protocol.H_SEQUENCE);
            if ((before & 1) == 0) {
                DesktopState state = parse(control);
                if (control.acquire(Protocol.H_SEQUENCE) == before) {
                    return state;
                }
            }
            Thread.onSpinWait();
        }
        return previous;
    }

    private static DesktopState parse(SharedFile c) {
        int s = Protocol.STATE_OFFSET;
        int count = Math.max(0, Math.min(c.get(s), Protocol.MAX_WINDOWS));
        List<Window> windows = new ArrayList<>(count);
        Window game = null;
        byte[] title = new byte[Protocol.TITLE_SIZE];
        for (int i = 0; i < count; i++) {
            int o = Protocol.WINDOWS_OFFSET + i * Protocol.WINDOW_SIZE;
            c.buffer.get(o + 64, title);
            int length = 0;
            while (length < title.length && title[length] != 0) {
                length++;
            }
            Window window = new Window(c.get(o), c.get(o + 4), c.get(o + 8), c.get(o + 12), c.get(o + 16), c.get(o + 20), c.get(o + 24), c.get(o + 28),
                    new String(title, 0, length, StandardCharsets.UTF_8));
            if ((window.flags() & 16) != 0) {
                game = window;
            } else {
                windows.add(window);
            }
        }
        return new DesktopState(List.copyOf(windows), game, c.get(s + 4), c.get(s + 8) != 0, c.get(s + 12), c.get(s + 16), c.get(s + 20), c.get(s + 24),
                new CursorImage(c.get(s + 28), c.get(s + 32), c.get(s + 36), c.get(s + 40), c.get(s + 44)), c.get(s + 48));
    }
}
