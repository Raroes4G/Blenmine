package blendermine.client.screen;

import blendermine.BlenderMine;
import blendermine.core.session.BlenderSession;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLJoystick;
import org.lwjgl.sdl.SDLPen;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_EventFilter;

/**
 * What Minecraft does not read itself, for Blender: the pressure and tilt of a pen (SDL gives the game the pointer and the
 * clicks, not the rest), and a 3D mouse, which SDL sees as a joystick with six axes. SDL hands every event to a watcher
 * as it arrives; it is kept and given to Blender with the next picture.
 */
public final class Devices {
    private static final ConcurrentLinkedQueue<int[]> waiting = new ConcurrentLinkedQueue<>();
    private static SDL_EventFilter watcher;
    private static boolean failed, joysticks;
    /** The pen: pressure, tilt, mode; and the axes of the 3D mouse, as SDL gives them. */
    private static float pressure = 1, tiltX, tiltY;
    private static int mode;
    private static final short[] axes = new short[6];
    /** The 3D mice, by SDL's number of the joystick. */
    private static final java.util.Set<Integer> mice = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** For the tests: what was given to Blender. */
    public static volatile float lastPressure = -1;
    public static volatile int ndofEvents, penEvents;

    private Devices() {}

    /** Once, when Blender is first shown. */
    static void start() {
        if (watcher != null || failed) {
            return;
        }
        try {
            watcher = SDL_EventFilter.create((userdata, address) -> {
                try {
                    seen(SDL_Event.create(address));
                } catch (RuntimeException e) {
                    // a strange event: nothing for Blender
                }
                return true;
            });
            SDLEvents.SDL_AddEventWatch(watcher, 0);
            joysticks = SDLInit.SDL_InitSubSystem(SDLInit.SDL_INIT_JOYSTICK);
            var found = SDLJoystick.SDL_GetJoysticks();
            if (found != null) {
                for (int i = 0; i < found.remaining(); i++) {
                    open(found.get(i));
                }
            }
        } catch (RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("Pens and 3D mice are not given to Blender", e);
            failed = true;
        }
    }

    /** A 3D mouse: 3Dconnexion makes most of them; their name says what they are. */
    private static void open(int id) {
        String name = String.valueOf(SDLJoystick.SDL_GetJoystickNameForID(id)).toLowerCase(Locale.ROOT);
        int vendor = SDLJoystick.SDL_GetJoystickVendorForID(id) & 0xFFFF;
        if (vendor == 0x256F || name.contains("space") && (name.contains("mouse") || name.contains("navigator") || name.contains("pilot"))
                || name.contains("3dconnexion") || name.contains("3d mouse")) {
            if (SDLJoystick.SDL_OpenJoystick(id) != 0) {
                mice.add(id);
                BlenderMine.LOG.info("3D mouse for Blender: {}", name);
            }
        }
    }

    private static void seen(SDL_Event event) {
        int type = event.type();
        if (type == SDLEvents.SDL_EVENT_PEN_AXIS) {
            var axis = event.paxis();
            if (axis.axis() == SDLPen.SDL_PEN_AXIS_PRESSURE) {
                pressure = axis.value();
            } else if (axis.axis() == SDLPen.SDL_PEN_AXIS_XTILT) {
                tiltX = axis.value() / 90F;
            } else if (axis.axis() == SDLPen.SDL_PEN_AXIS_YTILT) {
                tiltY = axis.value() / 90F;
            } else {
                return;
            }
            pen();
        } else if (type == SDLEvents.SDL_EVENT_PEN_PROXIMITY_IN || type == SDLEvents.SDL_EVENT_PEN_DOWN || type == SDLEvents.SDL_EVENT_PEN_UP) {
            boolean eraser = type != SDLEvents.SDL_EVENT_PEN_PROXIMITY_IN && event.ptouch().eraser();
            mode = eraser ? 2 : 1;
            if (type == SDLEvents.SDL_EVENT_PEN_UP) {
                pressure = 0;
            }
            pen();
        } else if (type == SDLEvents.SDL_EVENT_PEN_PROXIMITY_OUT) {
            mode = 0;
            pressure = 1;
            tiltX = tiltY = 0;
            pen();
        } else if (type == SDLEvents.SDL_EVENT_JOYSTICK_ADDED) {
            open(event.jdevice().which());
        } else if (type == SDLEvents.SDL_EVENT_JOYSTICK_AXIS_MOTION && mice.contains(event.jaxis().which())) {
            int axis = event.jaxis().axis();
            if (axis >= 0 && axis < 6) {
                axes[axis] = event.jaxis().value();
                int[] v = new int[6];
                for (int i = 0; i < 6; i++) {
                    v[i] = Math.round(axes[i] * 350F / 32767F);
                }
                // as Blender massages the reports of these mice on Windows (GHOST_SystemWin32)
                waiting.add(new int[] {1, v[0], -v[2], v[1], -v[3], v[5], -v[4]});
            }
        } else if ((type == SDLEvents.SDL_EVENT_JOYSTICK_BUTTON_DOWN || type == SDLEvents.SDL_EVENT_JOYSTICK_BUTTON_UP) && mice.contains(event.jbutton().which())) {
            waiting.add(new int[] {2, event.jbutton().button(), event.jbutton().down() ? 1 : 0});
        }
    }

    private static void pen() {
        waiting.add(new int[] {0, Float.floatToIntBits(pressure), Float.floatToIntBits(tiltX), Float.floatToIntBits(tiltY), mode});
    }

    /** Before the motions of this frame reach Blender. */
    static void give(BlenderSession session) {
        int[] one;
        int[] lastNdof = null;
        while ((one = waiting.poll()) != null) {
            if (session == null) {
                continue;
            }
            switch (one[0]) {
                case 0 -> {
                    float p = Float.intBitsToFloat(one[1]);
                    session.pen(p, Float.intBitsToFloat(one[2]), Float.intBitsToFloat(one[3]), one[4]);
                    lastPressure = p;
                    penEvents++;
                }
                case 1 -> lastNdof = one; // only the latest position of the cap counts
                case 2 -> session.ndofButton(one[1], one[2] != 0);
                default -> {
                }
            }
        }
        if (lastNdof != null && session != null) {
            session.ndof(lastNdof[1], lastNdof[2], lastNdof[3], lastNdof[4], lastNdof[5], lastNdof[6]);
            ndofEvents++;
        }
    }

    /** For the tests: as if a pen or a 3D mouse had spoken. */
    public static void pretend(int[] event) {
        waiting.add(event);
    }

    public static boolean started() {
        return watcher != null;
    }
}
