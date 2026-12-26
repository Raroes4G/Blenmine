/* SPDX-FileCopyrightText: 2026 BlenderMine Authors
 *
 * SPDX-License-Identifier: GPL-2.0-or-later */

/** \file
 * \ingroup GHOST
 *
 * Shared memory layout between Minecraft (the "display server") and Blender (the client).
 *
 * The Java mirror of this file is `blendermine.core.session.Protocol`: change both together and
 * raise #BM_PROTOCOL_VERSION. All values are little endian.
 *
 * - `control.bin`: header, window state (sequence lock), input ring, cursor image.
 * - `frame_<window>_<generation>.bin`: one per window surface, a lock-free triple buffer.
 */

#pragma once

#include <cstdint>

constexpr uint32_t BM_MAGIC = 0x314E4D42; /* "BMN1" */
constexpr uint32_t BM_PROTOCOL_VERSION = 3;

constexpr int BM_MAX_WINDOWS = 16;
constexpr int BM_TITLE_SIZE = 192;
constexpr uint32_t BM_INPUT_CAPACITY = 4096;
constexpr int BM_CURSOR_MAX = 128;

constexpr size_t BM_STATE_OFFSET = 0x100;
constexpr size_t BM_INPUT_OFFSET = 0x2000;
constexpr size_t BM_CURSOR_OFFSET = 0x22000;
/** The view of the player, read by the Python side (`game.py`). */
constexpr size_t BM_VIEW_OFFSET = 0x32000;
constexpr size_t BM_CONTROL_SIZE = 0x40000;

constexpr size_t BM_FRAME_HEADER_SIZE = 4096;
constexpr uint32_t BM_FRAME_FRESH = 0x100;

struct BM_Header {
  uint32_t magic;
  uint32_t version;
  uint32_t minecraft_pid;
  uint32_t blender_pid;
  uint32_t ready;
  uint32_t desktop_width;
  uint32_t desktop_height;
  uint32_t desktop_dpi;
  uint32_t input_head; /* Written by Minecraft. */
  uint32_t input_tail; /* Written by Blender. */
  uint32_t state_seq;  /* Odd while Blender writes #BM_State. */
  uint32_t heartbeat;
};

enum BM_WindowFlag : uint32_t {
  BM_WINDOW_MAIN = 1 << 0,
  BM_WINDOW_ACTIVE = 1 << 1,
  BM_WINDOW_DIALOG = 1 << 2,
  BM_WINDOW_UNSAVED = 1 << 3,
  BM_WINDOW_GAME = 1 << 4, /* What the player sees of the world: not a window of the desktop. */
};

struct BM_WindowState {
  uint32_t id;
  int32_t x, y, width, height; /* Client area, in desktop pixels, top-left origin. */
  uint32_t flags;
  uint32_t surface_generation;
  uint32_t surface_capacity; /* Bytes per buffer. */
  uint32_t _pad[8];
  char title[BM_TITLE_SIZE];
};
static_assert(sizeof(BM_WindowState) == 256);

struct BM_State {
  uint32_t window_count;
  int32_t cursor_shape; /* #GHOST_TStandardCursor. */
  uint32_t cursor_visible;
  uint32_t grab_mode; /* #GHOST_TGrabCursorMode. */
  uint32_t epoch;     /* Raised on every grab change or warp; motion events carry it back. */
  int32_t cursor_x, cursor_y;
  uint32_t cursor_image_version;
  uint32_t cursor_image_width, cursor_image_height;
  uint32_t cursor_hot_x, cursor_hot_y;
  uint32_t titlebar_height;
  uint32_t _pad[3];
  BM_WindowState windows[BM_MAX_WINDOWS]; /* Bottom to top. */
};
static_assert(sizeof(BM_State) == 64 + 256 * BM_MAX_WINDOWS);

enum BM_InputType : uint32_t {
  BM_INPUT_MOTION = 1,  /* a=x, b=y, c=epoch. */
  BM_INPUT_DELTA = 2,   /* a=dx, b=dy, c=epoch. */
  BM_INPUT_BUTTON = 3,  /* a=button (#GHOST_TButton), b=down. */
  BM_INPUT_WHEEL = 4,   /* a=horizontal ticks, b=vertical ticks. */
  BM_INPUT_KEY = 5,     /* a=USB HID usage (SDL scancode), b=down, c=repeat, d=locks (1 caps, 2 num). */
  BM_INPUT_DESKTOP = 6, /* a=width, b=height, c=dpi. */
  BM_INPUT_FOCUS = 7,   /* a=focused. */
  BM_INPUT_REDRAW = 8,
  BM_INPUT_GAME = 9, /* a=width, b=height of the game window. */
  /* A pen: a=pressure * 65535, b=tilt x * 1000, c=tilt y * 1000 (-1000 to 1000), d=#GHOST_TTabletMode. */
  BM_INPUT_PEN = 10,
  /* A 3D mouse, already in Blender's axes, +/- 350: a, b, c translation, d, e, f rotation. */
  BM_INPUT_NDOF = 11,
  BM_INPUT_NDOF_BUTTON = 12, /* a=button (0 menu, 1 fit, then 1, 2...), b=down. */
  BM_INPUT_TEXT = 13,        /* a=code point: text an input method composed. */
};

struct BM_InputEvent {
  uint32_t type;
  int32_t a, b, c, d;
  int32_t e, f, g;
};
static_assert(sizeof(BM_InputEvent) == 32);

struct BM_FrameBuffer {
  uint32_t width, height, stride, sequence;
  uint32_t view; /* Which view of the player it shows, 0 for the other windows. */
  uint32_t _pad[3];
};

struct BM_FrameHeader {
  uint32_t mailbox; /* Index of the middle buffer, plus #BM_FRAME_FRESH. Exchanged atomically. */
  uint32_t _pad[15];
  BM_FrameBuffer buffers[3];
};
