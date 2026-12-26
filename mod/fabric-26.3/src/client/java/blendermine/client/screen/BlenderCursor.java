package blendermine.client.screen;

import blendermine.core.session.DesktopState;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.sdl.SDLHints;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLPixels;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDL_Surface;

/** Gives the mouse pointer the shape Blender wants, and takes the mouse away while Blender has it grabbed. */
final class BlenderCursor {
    private static final int[] SYSTEM = new int[DesktopState.CURSOR_CUSTOM];

    static {
        // GHOST_TStandardCursor, to the closest pointer of the system
        int cross = SDLMouse.SDL_SYSTEM_CURSOR_CROSSHAIR, move = SDLMouse.SDL_SYSTEM_CURSOR_MOVE, hand = SDLMouse.SDL_SYSTEM_CURSOR_POINTER;
        int ns = SDLMouse.SDL_SYSTEM_CURSOR_NS_RESIZE, ew = SDLMouse.SDL_SYSTEM_CURSOR_EW_RESIZE, no = SDLMouse.SDL_SYSTEM_CURSOR_NOT_ALLOWED;
        int nwse = SDLMouse.SDL_SYSTEM_CURSOR_NWSE_RESIZE, nesw = SDLMouse.SDL_SYSTEM_CURSOR_NESW_RESIZE;
        int[] shapes = {0, 0, 0, SDLMouse.SDL_SYSTEM_CURSOR_PROGRESS, no, 0, SDLMouse.SDL_SYSTEM_CURSOR_WAIT, SDLMouse.SDL_SYSTEM_CURSOR_TEXT, cross, cross,
                cross, cross, cross, ns, ns, ew, ns, cross, cross, cross, cross, cross, move, move, ns, ew, no, ns, ew, ns, ns, ew, ew, nwse, nesw, nwse, nesw,
                SDLMouse.SDL_SYSTEM_CURSOR_PROGRESS, ew, ew, ew, hand, move, hand, cross, ew};
        System.arraycopy(shapes, 0, SYSTEM, 0, SYSTEM.length);
    }

    private final long window;
    private final Map<Integer, Long> cursors = new HashMap<>();
    private long custom;
    private int customVersion = -1;
    private boolean relative;

    BlenderCursor(long window) {
        this.window = window;
    }

    boolean relative() {
        return relative;
    }

    /** @param pixels of the cursor image of the state; {@code x, y} where the pointer is in the window, for the end of a grab */
    void apply(DesktopState state, ByteBuffer pixels, float x, float y) {
        if (state.freeMotion() != relative) {
            relative = state.freeMotion();
            if (relative) {
                // the speed of the pointer, not the raw one of the mouse
                SDLHints.SDL_SetHint(SDLHints.SDL_HINT_MOUSE_RELATIVE_SYSTEM_SCALE, "1");
            }
            SDLMouse.SDL_SetWindowRelativeMouseMode(window, relative);
            if (!relative) {
                SDLHints.SDL_SetHint(SDLHints.SDL_HINT_MOUSE_RELATIVE_SYSTEM_SCALE, "0");
                SDLMouse.SDL_WarpMouseInWindow(window, x, y);
            }
        }
        if (relative) {
            return;
        }
        if (state.cursorVisible() != SDLMouse.SDL_CursorVisible()) {
            if (state.cursorVisible()) {
                SDLMouse.SDL_ShowCursor();
            } else {
                SDLMouse.SDL_HideCursor();
            }
        }
        long wanted = state.cursorShape() == DesktopState.CURSOR_CUSTOM ? custom(state.cursorImage(), pixels) : system(state.cursorShape());
        if (wanted != 0 && SDLMouse.SDL_GetCursor() != wanted) {
            SDLMouse.SDL_SetCursor(wanted);
        }
    }

    private long system(int shape) {
        int system = shape >= 0 && shape < SYSTEM.length ? SYSTEM[shape] : 0;
        return cursors.computeIfAbsent(system, SDLMouse::SDL_CreateSystemCursor);
    }

    private long custom(DesktopState.CursorImage image, ByteBuffer pixels) {
        if (image.version() != customVersion && image.width() > 0 && image.height() > 0) {
            customVersion = image.version();
            SDL_Surface surface = SDLSurface.SDL_CreateSurfaceFrom(image.width(), image.height(), SDLPixels.SDL_PIXELFORMAT_ABGR8888, pixels, image.width() * 4);
            if (surface != null) {
                long next = SDLMouse.SDL_CreateColorCursor(surface, image.hotX(), image.hotY());
                SDLSurface.SDL_DestroySurface(surface);
                if (next != 0) {
                    long previous = custom;
                    custom = next;
                    SDLMouse.SDL_SetCursor(next);
                    if (previous != 0) {
                        SDLMouse.SDL_DestroyCursor(previous);
                    }
                }
            }
        }
        return custom;
    }

    /** Back to the pointer of Minecraft. */
    void release() {
        if (relative) {
            SDLMouse.SDL_SetWindowRelativeMouseMode(window, false);
            SDLHints.SDL_SetHint(SDLHints.SDL_HINT_MOUSE_RELATIVE_SYSTEM_SCALE, "0");
            relative = false;
        }
        SDLMouse.SDL_SetCursor(SDLMouse.SDL_GetDefaultCursor());
        SDLMouse.SDL_ShowCursor();
        cursors.values().stream().filter(c -> c != 0).forEach(SDLMouse::SDL_DestroyCursor);
        cursors.clear();
        if (custom != 0) {
            SDLMouse.SDL_DestroyCursor(custom);
            custom = 0;
        }
        customVersion = -1;
    }
}
