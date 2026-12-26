package blendermine.core.session;

/** The Java mirror of {@code blender/ghost/BlenderMine_Protocol.hh}: change both together. */
public final class Protocol {
    private Protocol() {}

    static final int MAGIC = 0x314E4D42;
    static final int VERSION = 3;

    static final int MAX_WINDOWS = 16;
    static final int TITLE_SIZE = 192;
    static final int INPUT_CAPACITY = 4096;
    static final int INPUT_SIZE = 32;

    static final int STATE_OFFSET = 0x100;
    static final int WINDOWS_OFFSET = STATE_OFFSET + 64;
    static final int WINDOW_SIZE = 256;
    static final int INPUT_OFFSET = 0x2000;
    static final int CURSOR_OFFSET = 0x22000;
    static final int VIEW_OFFSET = 0x32000;
    static final int CONTROL_SIZE = 0x40000;

    static final int FRAME_HEADER_SIZE = 4096;
    static final int FRAME_FRESH = 0x100;

    // BM_Header
    static final int H_MAGIC = 0, H_VERSION = 4, H_MINECRAFT_PID = 8, H_BLENDER_PID = 12, H_READY = 16,
            H_WIDTH = 20, H_HEIGHT = 24, H_DPI = 28, H_HEAD = 32, H_TAIL = 36, H_SEQUENCE = 40, H_HEARTBEAT = 44;

    static final int INPUT_MOTION = 1, INPUT_DELTA = 2, INPUT_BUTTON = 3, INPUT_WHEEL = 4, INPUT_KEY = 5,
            INPUT_DESKTOP = 6, INPUT_FOCUS = 7, INPUT_REDRAW = 8, INPUT_GAME = 9, INPUT_PEN = 10, INPUT_NDOF = 11, INPUT_NDOF_BUTTON = 12,
            INPUT_TEXT = 13;

    /** GHOST_TButton. */
    public static final int BUTTON_LEFT = 0, BUTTON_MIDDLE = 1, BUTTON_RIGHT = 2, BUTTON_4 = 3, BUTTON_5 = 4;

    /** GHOST_TGrabCursorMode. */
    public static final int GRAB_DISABLE = 0, GRAB_NORMAL = 1, GRAB_WRAP = 2, GRAB_HIDE = 3;

    public static final int LOCK_CAPS = 1, LOCK_NUM = 2;
}
