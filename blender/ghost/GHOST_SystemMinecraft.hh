/* SPDX-FileCopyrightText: 2026 BlenderMine Authors
 *
 * SPDX-License-Identifier: GPL-2.0-or-later */

/** \file
 * \ingroup GHOST
 * Declaration of GHOST_SystemMinecraft class.
 *
 * Minecraft as a GHOST platform. Blender runs unchanged on top of it, the way it runs on top of
 * Win32, Wayland or Cocoa: Minecraft is the display server. Windows are surfaces composited by
 * Minecraft inside its own window, input events come from Minecraft, and no native Blender window
 * ever exists.
 */

#pragma once

#include "BlenderMine_Protocol.hh"
#include "GHOST_ContextWGL.hh"
#include "GHOST_SystemWin32.hh"
#include "GHOST_Window.hh"

#include <deque>
#include <string>
#include <vector>

class GHOST_SystemMinecraft;
class GHOST_WindowMinecraft;

/** A memory mapped file of the session directory. */
class BM_Mapping {
 public:
  ~BM_Mapping();
  bool open(const std::wstring &path, size_t size, bool create);
  void close();
  uint8_t *data = nullptr;
  size_t size = 0;

 private:
  HANDLE file_ = INVALID_HANDLE_VALUE;
  HANDLE mapping_ = nullptr;
};

/**
 * An OpenGL context whose default frame-buffer is a texture, read back asynchronously into the
 * shared memory surface of its window.
 */
class GHOST_ContextMinecraft : public GHOST_ContextWGL {
 public:
  GHOST_ContextMinecraft(const GHOST_ContextParams &params,
                         GHOST_WindowMinecraft *window,
                         int minor_version);
  ~GHOST_ContextMinecraft() override;

  GHOST_TSuccess initializeDrawingContext() override;
  GHOST_TSuccess activateDrawingContext() override;
  GHOST_TSuccess swapBufferRelease() override;
  GHOST_TSuccess setSwapInterval(int /*interval*/) override
  {
    return GHOST_kSuccess;
  }
  unsigned int getDefaultFramebuffer() override
  {
    return framebuffer_;
  }

  /** Publish the read-backs that the GPU has finished. Any thread-current context is restored. */
  void poll();
  bool hasPending() const
  {
    return !pending_.empty();
  }

 private:
  struct ReadBack {
    GLuint buffer = 0;
    GLsync fence = nullptr;
    GLsizeiptr capacity = 0;
    int width = 0, height = 0;
    uint32_t view = 0;
    bool busy = false;
  };

  void ensureSize();
  void publishFinished(GLuint64 timeout_ns);

  GHOST_WindowMinecraft *window_;
  GLuint framebuffer_ = 0;
  GLuint color_ = 0;
  int width_ = 0, height_ = 0;
  ReadBack readback_[3];
  std::deque<ReadBack *> pending_;
};

class GHOST_WindowMinecraft : public GHOST_Window {
 public:
  GHOST_WindowMinecraft(GHOST_SystemMinecraft *system,
                        uint32_t id,
                        const char *title,
                        int32_t x,
                        int32_t y,
                        uint32_t width,
                        uint32_t height,
                        GHOST_TDrawingContextType type,
                        const GHOST_ContextParams &context_params,
                        bool is_dialog);
  ~GHOST_WindowMinecraft() override;

  bool getValid() const override;
  void setTitle(const char *title) override;
  std::string getTitle() const override
  {
    return title_;
  }
  void getWindowBounds(GHOST_Rect &bounds) const override;
  void getClientBounds(GHOST_Rect &bounds) const override;
  GHOST_TSuccess setClientWidth(uint32_t width) override
  {
    return setClientSize(width, height_);
  }
  GHOST_TSuccess setClientHeight(uint32_t height) override
  {
    return setClientSize(width_, height);
  }
  GHOST_TSuccess setClientSize(uint32_t width, uint32_t height) override;
  void screenToClient(int32_t inX, int32_t inY, int32_t &outX, int32_t &outY) const override
  {
    outX = inX - x_;
    outY = inY - y_;
  }
  void clientToScreen(int32_t inX, int32_t inY, int32_t &outX, int32_t &outY) const override
  {
    outX = inX + x_;
    outY = inY + y_;
  }
  GHOST_TSuccess setState(GHOST_TWindowState /*state*/) override
  {
    return GHOST_kSuccess;
  }
  GHOST_TWindowState getState() const override
  {
    return GHOST_kWindowStateNormal;
  }
  GHOST_TSuccess invalidate() override;
  GHOST_TSuccess setOrder(GHOST_TWindowOrder order) override;
  bool isDialog() const override
  {
    return is_dialog_;
  }
  uint16_t getDPIHint() override;
  GHOST_TSuccess setModifiedState(bool is_unsaved_changes) override;
  GHOST_TSuccess hasCursorShape(GHOST_TStandardCursor shape) override;
  void getCursorGrabState(GHOST_TGrabCursorMode &mode,
                          GHOST_TAxisFlag &wrap_axis,
                          GHOST_Rect &bounds,
                          bool &use_software_cursor) override;

  /** Write one frame (bottom row first) in the surface and hand it over to Minecraft. */
  void publish(const uint8_t *pixels, int width, int height, uint32_t view);
  /** Set position and size together, and tell Blender. */
  void place(int32_t x, int32_t y, uint32_t width, uint32_t height);

  uint32_t id() const
  {
    return id_;
  }
  void describe(BM_WindowState &r_state) const;
  GHOST_ContextMinecraft *minecraftContext();

  int32_t x_, y_;
  uint32_t width_, height_;
  /** The view of the player that is being drawn. */
  uint32_t view_ = 0;

 protected:
  GHOST_Context *newDrawingContext(GHOST_TDrawingContextType type) override;
  GHOST_TSuccess setWindowCursorVisibility(bool visible) override;
  GHOST_TSuccess setWindowCursorGrab(GHOST_TGrabCursorMode mode) override;
  GHOST_TSuccess setWindowCursorShape(GHOST_TStandardCursor shape) override;
  GHOST_TSuccess setWindowCustomCursorShape(const uint8_t *bitmap,
                                            const uint8_t *mask,
                                            const int size[2],
                                            const int hot_spot[2],
                                            bool can_invert_color) override;
  bool getCursorGrabUseSoftwareDisplay() override
  {
    return GHOST_GRAB_NEEDS_SOFTWARE_CURSOR_FOR_WARP(cursor_grab_);
  }

 private:
  bool ensureSurface(size_t bytes);

  GHOST_SystemMinecraft *system_;
  uint32_t id_;
  std::string title_;
  bool is_dialog_;

  BM_Mapping surface_;
  size_t surface_capacity_ = 0;
  uint32_t surface_generation_ = 0;
  uint32_t back_index_ = 0;
  uint32_t frame_sequence_ = 0;
};

class GHOST_SystemMinecraft : public GHOST_SystemWin32 {
 public:
  GHOST_SystemMinecraft();
  ~GHOST_SystemMinecraft() override;

  /**
   * True when Minecraft started this process. Reads and clears the `BLENDERMINE_SESSION`
   * environment variable, so processes started by Blender use their normal platform.
   */
  static bool requested();

  bool processEvents(bool waitForEvent) override;
  GHOST_TCapabilityFlag getCapabilities() const override;

  uint8_t getNumDisplays() const override
  {
    return 1;
  }
  void getMainDisplayDimensions(uint32_t &width, uint32_t &height) const override;
  void getAllDisplayDimensions(uint32_t &width, uint32_t &height) const override;

  GHOST_IWindow *createWindow(const char *title,
                              int32_t left,
                              int32_t top,
                              uint32_t width,
                              uint32_t height,
                              GHOST_TWindowState state,
                              GHOST_GPUSettings gpu_settings,
                              const bool exclusive,
                              const bool is_dialog,
                              const GHOST_IWindow *parent_window) override;
  GHOST_IWindow *getWindowUnderCursor(int32_t x, int32_t y) override;

  GHOST_TSuccess getCursorPosition(int32_t &x, int32_t &y) const override;
  GHOST_TSuccess setCursorPosition(int32_t x, int32_t y) override;
  GHOST_TSuccess getModifierKeys(GHOST_ModifierKeys &keys) const override;
  GHOST_TSuccess getButtons(GHOST_Buttons &buttons) const override;
  GHOST_TSuccess getPixelAtCursor(float /*r_color*/[3]) const override
  {
    return GHOST_kFailure;
  }
  bool setConsoleWindowState(GHOST_TConsoleWindowState /*action*/) override
  {
    return false;
  }

  /* For the windows. */

  void windowRemoved(GHOST_WindowMinecraft *window);
  void raise(GHOST_WindowMinecraft *window);
  void lower(GHOST_WindowMinecraft *window);
  void grabChanged(GHOST_WindowMinecraft *window, GHOST_TGrabCursorMode mode);
  void cursorChanged(GHOST_TStandardCursor shape);
  void cursorImage(const uint8_t *rgba, int width, int height, int hot_x, int hot_y);
  /** The next window shows the world to the player: it is out of the desktop, and takes no input. */
  void expectGameWindow(int32_t width, int32_t height);
  void setGameView(uint32_t view);
  /** Copy the state to the shared memory, for Minecraft to read. */
  void publishState();
  GHOST_WindowMinecraft *mainWindow() const;
  const std::wstring &directory() const
  {
    return directory_;
  }
  int dpi() const
  {
    return dpi_;
  }
  int titlebarHeight() const
  {
    return 26 * dpi_ / 96;
  }

  static GHOST_SystemMinecraft *instance;

 private:
  enum class Part { None, Client, Title, Close, Resize };

  GHOST_WindowMinecraft *pick(int32_t x, int32_t y, Part *r_part) const;
  void activate(GHOST_WindowMinecraft *window);
  bool readInput();
  void handle(const BM_InputEvent &event);
  void handleMotion(int32_t x, int32_t y);
  void handleButton(GHOST_TButton button, bool down);
  void handleKey(uint32_t usage, bool down, bool repeat, uint32_t locks);
  void handleText(uint32_t code);
  /** The pen of the moment, given with every motion and button: GHOST_TABLET_DATA_NONE for a mouse. */
  GHOST_TabletData tablet_ = GHOST_TABLET_DATA_NONE;
  void handleDesktop(int32_t width, int32_t height, int32_t dpi);
  void releaseAll();
  void watchMinecraft();

  static std::wstring requested_directory_;

  std::wstring directory_;
  BM_Mapping control_;
  BM_Header *header_ = nullptr;
  BM_State *state_ = nullptr;

  std::vector<GHOST_WindowMinecraft *> stack_; /* Bottom to top. */
  GHOST_WindowMinecraft *game_ = nullptr;
  bool expect_game_ = false;
  int32_t game_width_ = 0, game_height_ = 0;
  GHOST_WindowMinecraft *focus_ = nullptr;
  GHOST_WindowMinecraft *capture_ = nullptr;
  uint32_t next_window_id_ = 1;

  int32_t desktop_width_ = 1280, desktop_height_ = 720, dpi_ = 96;
  int32_t cursor_x_ = 0, cursor_y_ = 0;
  int32_t grab_x_ = 0, grab_y_ = 0;
  uint32_t epoch_ = 1;
  GHOST_TGrabCursorMode grab_mode_ = GHOST_kGrabDisable;
  GHOST_TStandardCursor cursor_shape_ = GHOST_kStandardCursorDefault;
  bool cursor_visible_ = true;
  bool over_decoration_ = false;
  uint32_t cursor_image_version_ = 0;
  int cursor_image_size_[2] = {0, 0}, cursor_hot_[2] = {0, 0};

  uint32_t buttons_ = 0;
  bool keys_[256] = {};
  Part drag_ = Part::None;
  int32_t drag_x_ = 0, drag_y_ = 0;

  HANDLE minecraft_process_ = nullptr;
  uint64_t minecraft_lost_ = 0, last_watch_ = 0;

  friend class GHOST_WindowMinecraft;
};
