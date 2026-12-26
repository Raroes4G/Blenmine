/* SPDX-FileCopyrightText: 2026 BlenderMine Authors
 *
 * SPDX-License-Identifier: GPL-2.0-or-later */

/** \file
 * \ingroup GHOST
 *
 * The windows of #GHOST_SystemMinecraft, their OpenGL context and their shared memory surface.
 */

#include "GHOST_SystemMinecraft.hh"

#include "GHOST_Event.hh"

#include <algorithm>
#include <cstring>
#include <memory>

/** Bytes per pixel of a surface (RGBA8). */
static constexpr int PIXEL_SIZE = 4;

/* -------------------------------------------------------------------- */
/** \name Shared Memory
 * \{ */

BM_Mapping::~BM_Mapping()
{
  close();
}

bool BM_Mapping::open(const std::wstring &path, size_t map_size, bool create)
{
  close();
  /* "Temporary": the pages live in the cache, the disk is only used under memory pressure. */
  file_ = CreateFileW(path.c_str(),
                      GENERIC_READ | GENERIC_WRITE,
                      FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                      nullptr,
                      create ? CREATE_ALWAYS : OPEN_EXISTING,
                      FILE_ATTRIBUTE_TEMPORARY,
                      nullptr);
  if (file_ == INVALID_HANDLE_VALUE) {
    return false;
  }
  mapping_ = CreateFileMappingW(
      file_, nullptr, PAGE_READWRITE, DWORD(uint64_t(map_size) >> 32), DWORD(map_size), nullptr);
  if (mapping_) {
    data = static_cast<uint8_t *>(MapViewOfFile(mapping_, FILE_MAP_ALL_ACCESS, 0, 0, map_size));
  }
  if (data == nullptr) {
    close();
    return false;
  }
  size = map_size;
  return true;
}

void BM_Mapping::close()
{
  if (data) {
    UnmapViewOfFile(data);
    data = nullptr;
  }
  if (mapping_) {
    CloseHandle(mapping_);
    mapping_ = nullptr;
  }
  if (file_ != INVALID_HANDLE_VALUE) {
    CloseHandle(file_);
    file_ = INVALID_HANDLE_VALUE;
  }
  size = 0;
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Context
 * \{ */

GHOST_ContextMinecraft::GHOST_ContextMinecraft(const GHOST_ContextParams &params,
                                               GHOST_WindowMinecraft *window,
                                               int minor_version)
    : GHOST_ContextWGL(params,
                       true,
                       nullptr,
                       nullptr,
                       WGL_CONTEXT_CORE_PROFILE_BIT_ARB,
                       4,
                       minor_version,
                       (params.is_debug ? WGL_CONTEXT_DEBUG_BIT_ARB : 0),
                       GHOST_OPENGL_WGL_RESET_NOTIFICATION_STRATEGY),
      window_(window)
{
}

GHOST_ContextMinecraft::~GHOST_ContextMinecraft()
{
  if (framebuffer_ == 0) {
    return;
  }
  HGLRC previous = wglGetCurrentContext();
  HDC previous_dc = wglGetCurrentDC();
  GHOST_Context *previous_context = active_context_;
  if (GHOST_ContextWGL::activateDrawingContext()) {
    const bool was_current = previous == wglGetCurrentContext();
    for (ReadBack &readback : readback_) {
      if (readback.fence) {
        glDeleteSync(readback.fence);
      }
      if (readback.buffer) {
        glDeleteBuffers(1, &readback.buffer);
      }
    }
    glDeleteFramebuffers(1, &framebuffer_);
    glDeleteTextures(1, &color_);
    if (!was_current && previous) {
      wglMakeCurrent(previous_dc, previous);
      active_context_ = previous_context;
    }
  }
}

GHOST_TSuccess GHOST_ContextMinecraft::initializeDrawingContext()
{
  if (!GHOST_ContextWGL::initializeDrawingContext()) {
    return GHOST_kFailure;
  }
  glGenTextures(1, &color_);
  glGenFramebuffers(1, &framebuffer_);
  ensureSize();

  glBindFramebuffer(GL_FRAMEBUFFER, framebuffer_);
  glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color_, 0);
  const bool complete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
  glClearColor(0.18f, 0.18f, 0.18f, 1.0f);
  glClear(GL_COLOR_BUFFER_BIT);
  glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
  return complete ? GHOST_kSuccess : GHOST_kFailure;
}

void GHOST_ContextMinecraft::ensureSize()
{
  const int width = std::max<int>(int(window_->width_), 1);
  const int height = std::max<int>(int(window_->height_), 1);
  if (width == width_ && height == height_) {
    return;
  }
  width_ = width;
  height_ = height;
  GLint unpack = 0, bound = 0;
  glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
  glGetIntegerv(GL_TEXTURE_BINDING_2D, &bound);
  glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
  glBindTexture(GL_TEXTURE_2D, color_);
  glTexImage2D(
      GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
  glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
  glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
  glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
  glBindTexture(GL_TEXTURE_2D, GLuint(bound));
  glBindBuffer(GL_PIXEL_UNPACK_BUFFER, GLuint(unpack));
}

GHOST_TSuccess GHOST_ContextMinecraft::activateDrawingContext()
{
  if (!GHOST_ContextWGL::activateDrawingContext()) {
    return GHOST_kFailure;
  }
  if (framebuffer_) {
    ensureSize();
  }
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_ContextMinecraft::swapBufferRelease()
{
  /* Make room: the oldest frame is worth waiting for, it is nearly done. */
  if (pending_.size() == 3) {
    publishFinished(50000000);
  }
  ReadBack *target = nullptr;
  for (ReadBack &readback : readback_) {
    if (!readback.busy) {
      target = &readback;
      break;
    }
  }
  if (target == nullptr) {
    return GHOST_kSuccess; /* The GPU is far behind: drop this frame. */
  }

  GLint read_fbo = 0, pack_buffer = 0, pack_alignment = 4, pack_row = 0, read_buffer = 0;
  glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &read_fbo);
  glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack_buffer);
  glGetIntegerv(GL_PACK_ALIGNMENT, &pack_alignment);
  glGetIntegerv(GL_PACK_ROW_LENGTH, &pack_row);

  if (target->buffer == 0) {
    glGenBuffers(1, &target->buffer);
  }
  const GLsizeiptr bytes = GLsizeiptr(width_) * height_ * PIXEL_SIZE;
  glBindBuffer(GL_PIXEL_PACK_BUFFER, target->buffer);
  if (target->capacity < bytes) {
    glBufferData(GL_PIXEL_PACK_BUFFER, bytes, nullptr, GL_STREAM_READ);
    target->capacity = bytes;
  }
  glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer_);
  glGetIntegerv(GL_READ_BUFFER, &read_buffer);
  glReadBuffer(GL_COLOR_ATTACHMENT0);
  glPixelStorei(GL_PACK_ALIGNMENT, 4);
  glPixelStorei(GL_PACK_ROW_LENGTH, 0);
  glReadPixels(0, 0, width_, height_, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
  glReadBuffer(GLenum(read_buffer));

  target->fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
  target->width = width_;
  target->height = height_;
  target->view = window_->view_;
  target->busy = true;
  pending_.push_back(target);

  glPixelStorei(GL_PACK_ALIGNMENT, pack_alignment);
  glPixelStorei(GL_PACK_ROW_LENGTH, pack_row);
  glBindFramebuffer(GL_READ_FRAMEBUFFER, GLuint(read_fbo));
  glBindBuffer(GL_PIXEL_PACK_BUFFER, GLuint(pack_buffer));

  /* Light frames are done at once: they leave with the least latency. The others are picked up by
   * the event loop. The game window waits: what it shows follows the player, so a frame started behind
   * another one would show a view that is already old. */
  publishFinished(window_->view_ != 0 ? 2000000000 : 4000000);
  return GHOST_kSuccess;
}

void GHOST_ContextMinecraft::publishFinished(GLuint64 timeout_ns)
{
  ReadBack *newest = nullptr;
  while (!pending_.empty()) {
    ReadBack *readback = pending_.front();
    const GLenum status = glClientWaitSync(
        readback->fence, GL_SYNC_FLUSH_COMMANDS_BIT, newest ? 0 : timeout_ns);
    if (status == GL_TIMEOUT_EXPIRED) {
      break;
    }
    glDeleteSync(readback->fence);
    readback->fence = nullptr;
    pending_.pop_front();
    if (newest) {
      newest->busy = false;
    }
    newest = readback;
  }
  if (newest == nullptr) {
    return;
  }
  GLint pack_buffer = 0;
  glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack_buffer);
  glBindBuffer(GL_PIXEL_PACK_BUFFER, newest->buffer);
  const GLsizeiptr bytes = GLsizeiptr(newest->width) * newest->height * PIXEL_SIZE;
  if (const void *pixels = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, bytes, GL_MAP_READ_BIT)) {
    window_->publish(static_cast<const uint8_t *>(pixels), newest->width, newest->height, newest->view);
    glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
  }
  glBindBuffer(GL_PIXEL_PACK_BUFFER, GLuint(pack_buffer));
  newest->busy = false;
}

void GHOST_ContextMinecraft::poll()
{
  if (pending_.empty()) {
    return;
  }
  HGLRC previous = wglGetCurrentContext();
  HDC previous_dc = wglGetCurrentDC();
  GHOST_Context *previous_context = active_context_;
  if (GHOST_ContextWGL::activateDrawingContext()) {
    publishFinished(0);
  }
  if (previous != wglGetCurrentContext()) {
    if (previous) {
      wglMakeCurrent(previous_dc, previous);
    }
    else {
      GHOST_ContextWGL::releaseDrawingContext();
    }
  }
  active_context_ = previous_context;
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Window
 * \{ */

GHOST_WindowMinecraft::GHOST_WindowMinecraft(GHOST_SystemMinecraft *system,
                                             uint32_t id,
                                             const char *title,
                                             int32_t x,
                                             int32_t y,
                                             uint32_t width,
                                             uint32_t height,
                                             GHOST_TDrawingContextType type,
                                             const GHOST_ContextParams &context_params,
                                             bool is_dialog)
    : GHOST_Window(width, height, GHOST_kWindowStateNormal, context_params, false),
      x_(x),
      y_(y),
      width_(width),
      height_(height),
      system_(system),
      id_(id),
      title_(title ? title : ""),
      is_dialog_(is_dialog)
{
  setDrawingContextType(type);
}

GHOST_WindowMinecraft::~GHOST_WindowMinecraft()
{
  if (GHOST_SystemMinecraft::instance) {
    GHOST_SystemMinecraft::instance->windowRemoved(this);
  }
  /* The context publishes through this window: it has to go first. */
  setDrawingContextType(GHOST_kDrawingContextTypeNone);
}

bool GHOST_WindowMinecraft::getValid() const
{
  return GHOST_Window::getValid() && drawing_context_type_ != GHOST_kDrawingContextTypeNone;
}

GHOST_Context *GHOST_WindowMinecraft::newDrawingContext(GHOST_TDrawingContextType type)
{
  if (type != GHOST_kDrawingContextTypeOpenGL) {
    /* Surfaces are OpenGL textures; Minecraft starts Blender with `--gpu-backend opengl`. */
    return nullptr;
  }
  for (int minor = 6; minor >= 3; --minor) {
    GHOST_Context *context = new GHOST_ContextMinecraft(want_context_params_, this, minor);
    if (context->initializeDrawingContext()) {
      return context;
    }
    delete context;
  }
  return nullptr;
}

GHOST_ContextMinecraft *GHOST_WindowMinecraft::minecraftContext()
{
  return drawing_context_type_ == GHOST_kDrawingContextTypeOpenGL ?
             static_cast<GHOST_ContextMinecraft *>(getContext()) :
             nullptr;
}

void GHOST_WindowMinecraft::setTitle(const char *title)
{
  title_ = title ? title : "";
  system_->publishState();
}

void GHOST_WindowMinecraft::getClientBounds(GHOST_Rect &bounds) const
{
  bounds.l_ = x_;
  bounds.t_ = y_;
  bounds.r_ = x_ + int32_t(width_);
  bounds.b_ = y_ + int32_t(height_);
}

void GHOST_WindowMinecraft::getWindowBounds(GHOST_Rect &bounds) const
{
  getClientBounds(bounds);
  if (system_->mainWindow() != this) {
    bounds.t_ -= system_->titlebarHeight();
  }
}

GHOST_TSuccess GHOST_WindowMinecraft::setClientSize(uint32_t width, uint32_t height)
{
  if (system_->mainWindow() == this || system_->game_ == this) {
    return GHOST_kFailure; /* Minecraft decides: the main window fills the desktop. */
  }
  place(x_, y_, width, height);
  return GHOST_kSuccess;
}

void GHOST_WindowMinecraft::place(int32_t x, int32_t y, uint32_t width, uint32_t height)
{
  const bool resized = width != width_ || height != height_;
  const bool moved = x != x_ || y != y_;
  if (!resized && !moved) {
    return;
  }
  x_ = x;
  y_ = y;
  width_ = std::max<uint32_t>(width, 1);
  height_ = std::max<uint32_t>(height, 1);
  system_->pushEvent(std::make_unique<const GHOST_Event>(
      system_->getMilliSeconds(),
      resized ? GHOST_kEventWindowSize : GHOST_kEventWindowMove,
      this));
  system_->publishState();
}

GHOST_TSuccess GHOST_WindowMinecraft::invalidate()
{
  return system_->pushEvent(std::make_unique<const GHOST_Event>(
      system_->getMilliSeconds(), GHOST_kEventWindowUpdate, this));
}

GHOST_TSuccess GHOST_WindowMinecraft::setOrder(GHOST_TWindowOrder order)
{
  if (order == GHOST_kWindowOrderTop) {
    system_->raise(this);
  }
  else {
    system_->lower(this);
  }
  return GHOST_kSuccess;
}

uint16_t GHOST_WindowMinecraft::getDPIHint()
{
  return uint16_t(system_->dpi());
}

GHOST_TSuccess GHOST_WindowMinecraft::setModifiedState(bool is_unsaved_changes)
{
  const bool changed = is_unsaved_changes != is_unsaved_changes_;
  GHOST_Window::setModifiedState(is_unsaved_changes);
  if (changed) {
    system_->publishState();
  }
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_WindowMinecraft::hasCursorShape(GHOST_TStandardCursor shape)
{
  /* The shapes Minecraft can show with a cursor of the operating system. Blender draws the others
   * itself and sends them as images. */
  switch (shape) {
    case GHOST_kStandardCursorDefault:
    case GHOST_kStandardCursorWait:
    case GHOST_kStandardCursorText:
    case GHOST_kStandardCursorStop:
    case GHOST_kStandardCursorHandPoint:
    case GHOST_kStandardCursorUpDown:
    case GHOST_kStandardCursorLeftRight:
    case GHOST_kStandardCursorTopSide:
    case GHOST_kStandardCursorBottomSide:
    case GHOST_kStandardCursorLeftSide:
    case GHOST_kStandardCursorRightSide:
    case GHOST_kStandardCursorTopLeftCorner:
    case GHOST_kStandardCursorTopRightCorner:
    case GHOST_kStandardCursorBottomRightCorner:
    case GHOST_kStandardCursorBottomLeftCorner:
      return GHOST_kSuccess;
    default:
      return GHOST_kFailure;
  }
}

GHOST_TSuccess GHOST_WindowMinecraft::setWindowCursorShape(GHOST_TStandardCursor shape)
{
  if (!hasCursorShape(shape)) {
    return GHOST_kFailure;
  }
  system_->cursorChanged(shape);
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_WindowMinecraft::setWindowCustomCursorShape(const uint8_t *bitmap,
                                                                 const uint8_t *mask,
                                                                 const int size[2],
                                                                 const int hot_spot[2],
                                                                 bool /*can_invert_color*/)
{
  const int width = size[0], height = size[1];
  if (width < 1 || height < 1 || width > BM_CURSOR_MAX || height > BM_CURSOR_MAX) {
    return GHOST_kFailure;
  }
  std::vector<uint8_t> rgba(size_t(width) * height * 4);
  if (mask == nullptr) {
    memcpy(rgba.data(), bitmap, rgba.size());
  }
  else {
    /* XBM pair: one bit per pixel, least significant bit first. */
    const int row = (width + 7) / 8;
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        const int bit = 1 << (x & 7);
        const bool white = bitmap[y * row + x / 8] & bit;
        const bool opaque = mask[y * row + x / 8] & bit;
        uint8_t *pixel = &rgba[size_t(y * width + x) * 4];
        pixel[0] = pixel[1] = pixel[2] = white ? 255 : 0;
        pixel[3] = opaque ? 255 : 0;
      }
    }
  }
  system_->cursorImage(rgba.data(), width, height, hot_spot[0], hot_spot[1]);
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_WindowMinecraft::setWindowCursorVisibility(bool visible)
{
  system_->cursor_visible_ = visible;
  system_->publishState();
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_WindowMinecraft::setWindowCursorGrab(GHOST_TGrabCursorMode mode)
{
  system_->grabChanged(this, mode);
  return GHOST_kSuccess;
}

void GHOST_WindowMinecraft::getCursorGrabState(GHOST_TGrabCursorMode &mode,
                                               GHOST_TAxisFlag &wrap_axis,
                                               GHOST_Rect &bounds,
                                               bool &use_software_cursor)
{
  GHOST_Window::getCursorGrabState(mode, wrap_axis, bounds, use_software_cursor);
  if (mode == GHOST_kGrabWrap) {
    /* Blender draws the cursor in window space. */
    bounds.l_ -= x_;
    bounds.r_ -= x_;
    bounds.t_ -= y_;
    bounds.b_ -= y_;
  }
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Surface
 * \{ */

bool GHOST_WindowMinecraft::ensureSurface(size_t bytes)
{
  if (surface_.data && bytes <= surface_capacity_) {
    return true;
  }
  /* Room to grow: resizing Minecraft should not make a new file at every step. */
  size_t capacity = std::max<size_t>(bytes, size_t(64) * 64 * PIXEL_SIZE);
  capacity = (capacity + capacity / 4 + 65535) & ~size_t(65535);
  const uint32_t generation = surface_generation_ + 1;
  const std::wstring path = system_->directory() + L"\\frame_" + std::to_wstring(id_) + L"_" +
                            std::to_wstring(generation) + L".bin";
  if (!surface_.open(path, BM_FRAME_HEADER_SIZE + capacity * 3, true)) {
    fprintf(
        stderr, "BlenderMine: no surface for window %u (error %lu)\n", id_, GetLastError());
    surface_capacity_ = 0;
    return false;
  }
  BM_FrameHeader *header = reinterpret_cast<BM_FrameHeader *>(surface_.data);
  memset(header, 0, sizeof(*header));
  back_index_ = 0;
  header->mailbox = 1; /* Minecraft starts with buffer 2. */
  surface_capacity_ = capacity;
  surface_generation_ = generation;
  return true;
}

void GHOST_WindowMinecraft::publish(const uint8_t *pixels, int width, int height, uint32_t view)
{
  const size_t bytes = size_t(width) * height * PIXEL_SIZE;
  const uint32_t generation = surface_generation_;
  if (!ensureSurface(bytes)) {
    return;
  }
  BM_FrameHeader *header = reinterpret_cast<BM_FrameHeader *>(surface_.data);
  memcpy(surface_.data + BM_FRAME_HEADER_SIZE + back_index_ * surface_capacity_, pixels, bytes);
  BM_FrameBuffer &buffer = header->buffers[back_index_];
  buffer.width = uint32_t(width);
  buffer.height = uint32_t(height);
  buffer.stride = uint32_t(width) * PIXEL_SIZE;
  buffer.sequence = ++frame_sequence_;
  buffer.view = view;
  const LONG old = InterlockedExchange(reinterpret_cast<volatile LONG *>(&header->mailbox),
                                       LONG(back_index_ | BM_FRAME_FRESH));
  back_index_ = uint32_t(old) & 3;
  if (generation != surface_generation_) {
    system_->publishState();
  }
}

void GHOST_WindowMinecraft::describe(BM_WindowState &r_state) const
{
  memset(&r_state, 0, sizeof(r_state));
  r_state.id = id_;
  r_state.x = x_;
  r_state.y = y_;
  r_state.width = int32_t(width_);
  r_state.height = int32_t(height_);
  r_state.flags = (is_dialog_ ? BM_WINDOW_DIALOG : 0) |
                  (is_unsaved_changes_ ? BM_WINDOW_UNSAVED : 0);
  r_state.surface_generation = surface_generation_;
  r_state.surface_capacity = uint32_t(surface_capacity_);
  strncpy_s(r_state.title, title_.c_str(), _TRUNCATE);
}

/** \} */
