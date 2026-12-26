/* SPDX-FileCopyrightText: 2026 BlenderMine Authors
 *
 * SPDX-License-Identifier: GPL-2.0-or-later */

/** \file
 * \ingroup GHOST
 */

#include "GHOST_SystemMinecraft.hh"

#include "GHOST_EventButton.hh"
#include "GHOST_EventCursor.hh"
#include "GHOST_EventKey.hh"
#ifdef WITH_INPUT_NDOF
#  include "GHOST_NDOFManager.hh"
#endif
#include "GHOST_EventManager.hh"
#include "GHOST_EventWheel.hh"
#include "GHOST_TimerManager.hh"
#include "GHOST_WindowManager.hh"

#include "utfconv.hh"

#include <algorithm>
#include <atomic>
#include <cstring>
#include <memory>
#include <thread>
#include <utility>

#include <mmsystem.h>
#include <timeapi.h>

/** Minecraft is gone for this long: Python had its chance to save, leave. */
static constexpr uint64_t ORPHAN_TIMEOUT_MS = 60000;
/** Minecraft is gone and Blender still works (a long save, a bake) without coming back to its events: not for ever. */
static constexpr uint64_t ORPHAN_LIMIT_MS = 30 * 60000;
/** Telling a crash (the log, a window) is short, or stuck. */
static constexpr uint64_t CRASH_TIMEOUT_MS = 30000;

GHOST_SystemMinecraft *GHOST_SystemMinecraft::instance = nullptr;
std::wstring GHOST_SystemMinecraft::requested_directory_;

static bool grab_is_free(GHOST_TGrabCursorMode mode)
{
  return mode == GHOST_kGrabWrap || mode == GHOST_kGrabHide;
}

/* -------------------------------------------------------------------- */
/** \name Guard
 *
 * Nobody sees the process of Blender: one that is stuck would keep its memory until the computer restarts. What the
 * event loop does by itself (#watchMinecraft) is not enough: a stuck Blender has no event loop any more.
 * \{ */

/** Without the end of the libraries (#ExitProcess), which may wait for what is stuck. */
static void leave_now(const DWORD code)
{
  ::TerminateProcess(::GetCurrentProcess(), code);
}

static std::atomic<uint64_t> crashed_at = 0;
static std::atomic<uint64_t> last_loop = 0;
static LPTOP_LEVEL_EXCEPTION_FILTER blender_crash_handler = nullptr;

/**
 * Around the crash handler of Blender, which writes the log. When the graphics driver is what crashed, it may crash again
 * in there: the handler of Blender then waits for itself, for ever.
 */
static LONG WINAPI crash_handler(EXCEPTION_POINTERS *info)
{
  static std::atomic<DWORD> owner = 0;
  const DWORD code = info->ExceptionRecord->ExceptionCode;
  const DWORD thread = ::GetCurrentThreadId();
  DWORD first = 0;
  if (!owner.compare_exchange_strong(first, thread)) {
    if (first == thread) {
      leave_now(code);
    }
    ::Sleep(INFINITE); /* The first one tells it, and ends all. */
  }
  crashed_at = std::max<uint64_t>(::GetTickCount64(), 1);
  if (blender_crash_handler) {
    blender_crash_handler(info);
  }
  leave_now(code);
  return EXCEPTION_EXECUTE_HANDLER;
}

static uint64_t processor_time()
{
  FILETIME created, exited, kernel, user;
  if (!::GetProcessTimes(::GetCurrentProcess(), &created, &exited, &kernel, &user)) {
    return 0;
  }
  return ((uint64_t(kernel.dwHighDateTime) << 32) | kernel.dwLowDateTime) +
         ((uint64_t(user.dwHighDateTime) << 32) | user.dwLowDateTime);
}

static void guard(const HANDLE minecraft)
{
  uint64_t gone_at = 0, worked_at = 0, spent = 0;
  while (true) {
    ::Sleep(1000);
    const uint64_t now = ::GetTickCount64();
    if (crashed_at != 0 && now - crashed_at > CRASH_TIMEOUT_MS) {
      leave_now(5);
    }
    if (minecraft == nullptr || ::WaitForSingleObject(minecraft, 0) != WAIT_OBJECT_0) {
      continue;
    }
    if (gone_at == 0) {
      gone_at = worked_at = now;
    }
    /* A save or a bake uses the processor: more than 5 % of one core. */
    const uint64_t time = processor_time();
    if (time - spent > 500000) {
      worked_at = now;
    }
    spent = time;
    const uint64_t alone = now - std::max<uint64_t>(gone_at, last_loop);
    if ((alone > ORPHAN_TIMEOUT_MS && now - worked_at > ORPHAN_TIMEOUT_MS) || alone > ORPHAN_LIMIT_MS) {
      leave_now(4);
    }
  }
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name System
 * \{ */

bool GHOST_SystemMinecraft::requested()
{
  wchar_t directory[1024];
  const DWORD length = GetEnvironmentVariableW(L"BLENDERMINE_SESSION", directory, 1024);
  if (length == 0 || length >= 1024) {
    return false;
  }
  requested_directory_.assign(directory, length);
  SetEnvironmentVariableW(L"BLENDERMINE_SESSION", nullptr);
  return true;
}

GHOST_SystemMinecraft::GHOST_SystemMinecraft() : directory_(requested_directory_)
{
  instance = this;
  timeBeginPeriod(1);

  if (control_.open(directory_ + L"\\control.bin", BM_CONTROL_SIZE, false)) {
    header_ = reinterpret_cast<BM_Header *>(control_.data);
    state_ = reinterpret_cast<BM_State *>(control_.data + BM_STATE_OFFSET);
  }
  /* Version 2 is the same without pens, 3D mice and composed text: a mod not yet updated still works. */
  if (header_ == nullptr || header_->magic != BM_MAGIC ||
      (header_->version != BM_PROTOCOL_VERSION && header_->version != 2))
  {
    fprintf(stderr, "BlenderMine: the session of Minecraft cannot be opened\n");
    ::ExitProcess(3);
  }
  desktop_width_ = std::max<int32_t>(int32_t(header_->desktop_width), 64);
  desktop_height_ = std::max<int32_t>(int32_t(header_->desktop_height), 64);
  dpi_ = std::clamp<int32_t>(int32_t(header_->desktop_dpi), 48, 480);
  header_->blender_pid = GetCurrentProcessId();
  minecraft_process_ = OpenProcess(SYNCHRONIZE, FALSE, header_->minecraft_pid);
  blender_crash_handler = ::SetUnhandledExceptionFilter(crash_handler);
  /* With a handle of its own: it goes on after this system, while Blender ends. */
  std::thread(guard, OpenProcess(SYNCHRONIZE, FALSE, header_->minecraft_pid)).detach();
  publishState();
}

GHOST_SystemMinecraft::~GHOST_SystemMinecraft()
{
  instance = nullptr;
  if (header_) {
    header_->ready = 0;
  }
  if (minecraft_process_) {
    CloseHandle(minecraft_process_);
  }
  timeEndPeriod(1);
}

GHOST_TCapabilityFlag GHOST_SystemMinecraft::getCapabilities() const
{
  return GHOST_TCapabilityFlag(
      GHOST_SystemWin32::getCapabilities() &
      ~(/* The cursor belongs to Minecraft: as on Wayland, Blender draws it while it wraps. */
        GHOST_kCapabilityCursorWarp |
        /* Only Minecraft sees the desktop. */
        GHOST_kCapabilityDesktopSample |
        /* Minecraft composes the text. */
        GHOST_kCapabilityInputIME | GHOST_kCapabilityWindowDecorationStyles |
        GHOST_kCapabilityMultiMonitorPlacement));
}

void GHOST_SystemMinecraft::getMainDisplayDimensions(uint32_t &width, uint32_t &height) const
{
  width = uint32_t(desktop_width_);
  height = uint32_t(desktop_height_);
}

void GHOST_SystemMinecraft::getAllDisplayDimensions(uint32_t &width, uint32_t &height) const
{
  getMainDisplayDimensions(width, height);
}

GHOST_WindowMinecraft *GHOST_SystemMinecraft::mainWindow() const
{
  GHOST_WindowMinecraft *oldest = nullptr;
  for (GHOST_WindowMinecraft *window : stack_) {
    if (oldest == nullptr || window->id() < oldest->id()) {
      oldest = window;
    }
  }
  return oldest;
}

GHOST_IWindow *GHOST_SystemMinecraft::createWindow(const char *title,
                                                   int32_t left,
                                                   int32_t top,
                                                   uint32_t width,
                                                   uint32_t height,
                                                   GHOST_TWindowState /*state*/,
                                                   GHOST_GPUSettings gpu_settings,
                                                   const bool /*exclusive*/,
                                                   const bool is_dialog,
                                                   const GHOST_IWindow * /*parent_window*/)
{
  const GHOST_ContextParams context_params = GHOST_CONTEXT_PARAMS_FROM_GPU_SETTINGS(gpu_settings);
  const bool is_game = std::exchange(expect_game_, false) && game_ == nullptr;
  if (is_game) {
    left = top = 0;
    width = uint32_t(std::max(game_width_, 64));
    height = uint32_t(std::max(game_height_, 64));
  }
  else if (stack_.empty()) {
    left = top = 0;
    width = uint32_t(desktop_width_);
    height = uint32_t(desktop_height_);
  }
  else {
    const int32_t bar = titlebarHeight();
    width = uint32_t(std::clamp(int32_t(width), 160, std::max(desktop_width_ - 16, 160)));
    height = uint32_t(std::clamp(int32_t(height), 120, std::max(desktop_height_ - bar - 16, 120)));
    left = std::clamp(left, 8, std::max(8, desktop_width_ - int32_t(width) - 8));
    top = std::clamp(top, bar + 8, std::max(bar + 8, desktop_height_ - int32_t(height) - 8));
  }

  GHOST_WindowMinecraft *window = new GHOST_WindowMinecraft(this,
                                                            next_window_id_++,
                                                            title,
                                                            left,
                                                            top,
                                                            width,
                                                            height,
                                                            gpu_settings.context_type,
                                                            context_params,
                                                            is_dialog);
  if (!window->getValid()) {
    fprintf(stderr, "BlenderMine: no OpenGL context for a window\n");
    delete window;
    return nullptr;
  }
  window_manager_->addWindow(window);
  if (is_game) {
    game_ = window;
  }
  else {
    stack_.push_back(window);
    activate(window);
  }
  pushEvent(
      std::make_unique<const GHOST_Event>(getMilliSeconds(), GHOST_kEventWindowSize, window));
  header_->ready = 1;
  publishState();
  return window;
}

void GHOST_SystemMinecraft::expectGameWindow(int32_t width, int32_t height)
{
  expect_game_ = width > 0;
  game_width_ = width;
  game_height_ = height;
}

void GHOST_SystemMinecraft::setGameView(uint32_t view)
{
  if (game_) {
    game_->view_ = view;
  }
}

/* For `minecraft_view.cc`, which is compiled with the editors. */

void BM_ghost_expect_game_window(int width, int height)
{
  if (GHOST_SystemMinecraft::instance) {
    GHOST_SystemMinecraft::instance->expectGameWindow(width, height);
  }
}

void BM_ghost_set_game_view(unsigned int view)
{
  if (GHOST_SystemMinecraft::instance) {
    GHOST_SystemMinecraft::instance->setGameView(view);
  }
}

void GHOST_SystemMinecraft::windowRemoved(GHOST_WindowMinecraft *window)
{
  if (window == game_) {
    game_ = nullptr;
    publishState();
    return;
  }
  if (std::find(stack_.begin(), stack_.end(), window) == stack_.end()) {
    return;
  }
  stack_.erase(std::remove(stack_.begin(), stack_.end(), window), stack_.end());
  if (capture_ == window) {
    capture_ = nullptr;
    drag_ = Part::None;
  }
  if (focus_ == window) {
    if (grab_mode_ != GHOST_kGrabDisable) {
      grab_mode_ = GHOST_kGrabDisable;
      cursor_x_ = std::clamp(cursor_x_, 0, desktop_width_ - 1);
      cursor_y_ = std::clamp(cursor_y_, 0, desktop_height_ - 1);
      epoch_++;
    }
    cursor_visible_ = true;
    focus_ = nullptr;
    if (!stack_.empty()) {
      activate(stack_.back());
    }
  }
  /* The next window takes over the whole desktop. */
  if (GHOST_WindowMinecraft *main = mainWindow()) {
    main->place(0, 0, uint32_t(desktop_width_), uint32_t(desktop_height_));
  }
  publishState();
}

void GHOST_SystemMinecraft::activate(GHOST_WindowMinecraft *window)
{
  if (focus_ == window || (window && window == game_)) {
    return;
  }
  const uint64_t now = getMilliSeconds();
  if (focus_) {
    window_manager_->setWindowInactive(focus_);
    pushEvent(std::make_unique<const GHOST_Event>(now, GHOST_kEventWindowDeactivate, focus_));
  }
  focus_ = window;
  if (window) {
    window_manager_->setActiveWindow(window);
    pushEvent(std::make_unique<const GHOST_Event>(now, GHOST_kEventWindowActivate, window));
  }
}

void GHOST_SystemMinecraft::raise(GHOST_WindowMinecraft *window)
{
  auto found = std::find(stack_.begin(), stack_.end(), window);
  /* The main window is the desktop: it stays under the others. */
  if (found != stack_.end() && window != mainWindow()) {
    std::rotate(found, found + 1, stack_.end());
  }
  activate(window);
  publishState();
}

void GHOST_SystemMinecraft::lower(GHOST_WindowMinecraft *window)
{
  auto found = std::find(stack_.begin(), stack_.end(), window);
  if (found != stack_.end() && window != mainWindow()) {
    stack_.erase(found);
    stack_.insert(stack_.begin() + std::min<size_t>(1, stack_.size()), window);
  }
  publishState();
}

void GHOST_SystemMinecraft::publishState()
{
  if (state_ == nullptr) {
    return;
  }
  volatile LONG *sequence = reinterpret_cast<volatile LONG *>(&header_->state_seq);
  InterlockedIncrement(sequence);

  state_->cursor_shape = over_decoration_ ? int32_t(GHOST_kStandardCursorDefault) :
                                            int32_t(cursor_shape_);
  state_->cursor_visible = cursor_visible_;
  state_->grab_mode = uint32_t(grab_mode_);
  state_->epoch = epoch_;
  state_->cursor_x = cursor_x_;
  state_->cursor_y = cursor_y_;
  state_->cursor_image_version = cursor_image_version_;
  state_->cursor_image_width = uint32_t(cursor_image_size_[0]);
  state_->cursor_image_height = uint32_t(cursor_image_size_[1]);
  state_->cursor_hot_x = uint32_t(cursor_hot_[0]);
  state_->cursor_hot_y = uint32_t(cursor_hot_[1]);
  state_->titlebar_height = uint32_t(titlebarHeight());

  const GHOST_WindowMinecraft *main = mainWindow();
  size_t count = std::min<size_t>(stack_.size(), BM_MAX_WINDOWS - 1);
  for (size_t i = 0; i < count; i++) {
    stack_[i]->describe(state_->windows[i]);
    if (stack_[i] == main) {
      state_->windows[i].flags |= BM_WINDOW_MAIN;
    }
    if (stack_[i] == focus_) {
      state_->windows[i].flags |= BM_WINDOW_ACTIVE;
    }
  }
  if (game_) {
    game_->describe(state_->windows[count]);
    state_->windows[count].flags |= BM_WINDOW_GAME;
    count++;
  }
  state_->window_count = uint32_t(count);

  InterlockedIncrement(sequence);
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Cursor
 * \{ */

GHOST_TSuccess GHOST_SystemMinecraft::getCursorPosition(int32_t &x, int32_t &y) const
{
  x = cursor_x_;
  y = cursor_y_;
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_SystemMinecraft::setCursorPosition(int32_t x, int32_t y)
{
  cursor_x_ = x;
  cursor_y_ = y;
  epoch_++;
  publishState();
  return GHOST_kSuccess;
}

void GHOST_SystemMinecraft::grabChanged(GHOST_WindowMinecraft *window, GHOST_TGrabCursorMode mode)
{
  if (mode != GHOST_kGrabDisable) {
    grab_x_ = cursor_x_;
    grab_y_ = cursor_y_;
  }
  else if (grab_is_free(grab_mode_)) {
    /* While wrapped or hidden the position is unbounded: bring it back on the desktop. */
    if (grab_mode_ == GHOST_kGrabHide) {
      window->getCursorGrabInitPos(cursor_x_, cursor_y_);
      GHOST_Rect client;
      window->getClientBounds(client);
      if (!client.isInside(cursor_x_, cursor_y_) || (cursor_x_ == 0 && cursor_y_ == 0)) {
        cursor_x_ = grab_x_;
        cursor_y_ = grab_y_;
      }
    }
    else {
      GHOST_Rect bounds;
      if (window->getCursorGrabBounds(bounds) && bounds.getWidth() > 0 && bounds.getHeight() > 0) {
        const GHOST_TAxisFlag axis = window->getCursorGrabAxis();
        const int width = bounds.getWidth(), height = bounds.getHeight();
        if (axis & GHOST_kAxisX) {
          cursor_x_ = bounds.l_ + (((cursor_x_ - bounds.l_) % width) + width) % width;
        }
        if (axis & GHOST_kAxisY) {
          cursor_y_ = bounds.t_ + (((cursor_y_ - bounds.t_) % height) + height) % height;
        }
      }
    }
    cursor_x_ = std::clamp(cursor_x_, 0, desktop_width_ - 1);
    cursor_y_ = std::clamp(cursor_y_, 0, desktop_height_ - 1);
  }
  grab_mode_ = mode;
  epoch_++;
  publishState();
}

void GHOST_SystemMinecraft::cursorChanged(GHOST_TStandardCursor shape)
{
  if (shape != cursor_shape_) {
    cursor_shape_ = shape;
    publishState();
  }
}

void GHOST_SystemMinecraft::cursorImage(
    const uint8_t *rgba, int width, int height, int hot_x, int hot_y)
{
  memcpy(control_.data + BM_CURSOR_OFFSET, rgba, size_t(width) * height * 4);
  cursor_image_size_[0] = width;
  cursor_image_size_[1] = height;
  cursor_hot_[0] = hot_x;
  cursor_hot_[1] = hot_y;
  cursor_image_version_++;
  cursor_shape_ = GHOST_kStandardCursorCustom;
  publishState();
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Event Loop
 * \{ */

bool GHOST_SystemMinecraft::processEvents(bool waitForEvent)
{
  bool handled = false;
  do {
    if (getTimerManager()->fireTimers(getMilliSeconds())) {
      handled = true;
    }
    /* Hidden helper windows (OpenGL, COM) still have a message queue. */
    MSG msg;
    while (::PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE) != 0) {
      ::TranslateMessage(&msg);
      ::DispatchMessageW(&msg);
    }
    readInput();
#ifdef WITH_INPUT_NDOF
    if (GHOST_NDOFManager *ndof = getNDOFManager()) {
      ndof->sendMotionEvent();
    }
#endif
    for (GHOST_WindowMinecraft *window : stack_) {
      if (GHOST_ContextMinecraft *context = window->minecraftContext()) {
        context->poll();
      }
    }
    if (game_) {
      if (GHOST_ContextMinecraft *context = game_->minecraftContext()) {
        context->poll();
      }
    }
    watchMinecraft();
    handled |= event_manager_->getNumEvents() > 0;
    if (waitForEvent && !handled) {
      ::Sleep(1);
    }
  } while (waitForEvent && !handled);
  return handled;
}

void GHOST_SystemMinecraft::watchMinecraft()
{
  const uint64_t now = getMilliSeconds();
  header_->heartbeat = uint32_t(now);
  if (now - last_watch_ < 1000) {
    return;
  }
  last_watch_ = now;
  last_loop = ::GetTickCount64();
  if (minecraft_process_ && WaitForSingleObject(minecraft_process_, 0) == WAIT_OBJECT_0) {
    if (minecraft_lost_ == 0) {
      minecraft_lost_ = now;
    }
    else if (now - minecraft_lost_ > ORPHAN_TIMEOUT_MS) {
      fprintf(stderr, "BlenderMine: Minecraft is gone, leaving\n");
      fflush(stderr);
      leave_now(4);
    }
  }
}

bool GHOST_SystemMinecraft::readInput()
{
  const BM_InputEvent *ring = reinterpret_cast<const BM_InputEvent *>(control_.data +
                                                                      BM_INPUT_OFFSET);
  const uint32_t head = uint32_t(InterlockedCompareExchange(
      reinterpret_cast<volatile LONG *>(&header_->input_head), 0, 0));
  uint32_t tail = header_->input_tail;
  const bool any = tail != head;
  while (tail != head) {
    BM_InputEvent event = ring[tail % BM_INPUT_CAPACITY];
    tail++;
    if (event.type == BM_INPUT_DELTA) {
      /* Merge runs of motion: Blender wants the latest position, not the history. */
      while (tail != head) {
        const BM_InputEvent &next = ring[tail % BM_INPUT_CAPACITY];
        if (next.type != BM_INPUT_DELTA || next.c != event.c) {
          break;
        }
        event.a += next.a;
        event.b += next.b;
        tail++;
      }
    }
    handle(event);
  }
  InterlockedExchange(reinterpret_cast<volatile LONG *>(&header_->input_tail), LONG(tail));
  return any;
}

void GHOST_SystemMinecraft::handle(const BM_InputEvent &event)
{
  switch (event.type) {
    case BM_INPUT_MOTION:
      /* Positions sent before Minecraft saw the last grab or warp are out of date. */
      if (!grab_is_free(grab_mode_) && uint32_t(event.c) == epoch_) {
        handleMotion(event.a, event.b);
      }
      break;
    case BM_INPUT_DELTA:
      if (grab_is_free(grab_mode_) && uint32_t(event.c) == epoch_) {
        handleMotion(cursor_x_ + event.a, cursor_y_ + event.b);
      }
      break;
    case BM_INPUT_BUTTON:
      if (event.a >= int32_t(GHOST_kButtonMaskLeft) && event.a < int32_t(GHOST_kButtonNum)) {
        handleButton(GHOST_TButton(event.a), event.b != 0);
      }
      break;
    case BM_INPUT_WHEEL: {
      Part part;
      GHOST_WindowMinecraft *window = capture_ ? capture_ : pick(cursor_x_, cursor_y_, &part);
      if (window == nullptr) {
        break;
      }
      const uint64_t now = getMilliSeconds();
      if (event.b) {
        pushEvent(std::make_unique<const GHOST_EventWheel>(
            now, window, GHOST_kEventWheelAxisVertical, event.b));
      }
      if (event.a) {
        pushEvent(std::make_unique<const GHOST_EventWheel>(
            now, window, GHOST_kEventWheelAxisHorizontal, event.a));
      }
      break;
    }
    case BM_INPUT_KEY:
      handleKey(uint32_t(event.a), event.b != 0, event.c != 0, uint32_t(event.d));
      break;
    case BM_INPUT_DESKTOP:
      handleDesktop(event.a, event.b, event.c);
      break;
    case BM_INPUT_FOCUS:
      if (event.a) {
        if (focus_ == nullptr && !stack_.empty()) {
          activate(stack_.back());
        }
      }
      else {
        releaseAll();
        activate(nullptr);
      }
      publishState();
      break;
    case BM_INPUT_GAME:
      if (game_) {
        game_->place(0, 0, uint32_t(std::max(event.a, 64)), uint32_t(std::max(event.b, 64)));
      }
      break;
    case BM_INPUT_REDRAW:
      for (GHOST_WindowMinecraft *window : stack_) {
        window->invalidate();
      }
      break;
    case BM_INPUT_PEN:
      tablet_.Active = GHOST_TTabletMode(std::clamp(event.d, 0, 2));
      tablet_.Pressure = std::clamp(float(event.a) / 65535.0f, 0.0f, 1.0f);
      tablet_.Xtilt = std::clamp(float(event.b) / 1000.0f, -1.0f, 1.0f);
      tablet_.Ytilt = std::clamp(float(event.c) / 1000.0f, -1.0f, 1.0f);
      if (tablet_.Active == GHOST_kTabletModeNone) {
        tablet_ = GHOST_TABLET_DATA_NONE;
      }
      break;
#ifdef WITH_INPUT_NDOF
    case BM_INPUT_NDOF:
      if (GHOST_NDOFManager *ndof = getNDOFManager()) {
        const int t[3] = {event.a, event.b, event.c};
        const int r[3] = {event.d, event.e, event.f};
        const uint64_t now = getMilliSeconds();
        ndof->updateTranslation(t, now);
        ndof->updateRotation(r, now);
      }
      break;
    case BM_INPUT_NDOF_BUTTON:
      if (GHOST_NDOFManager *ndof = getNDOFManager()) {
        const GHOST_NDOF_ButtonT button = event.a == 0 ? GHOST_NDOF_BUTTON_MENU :
                                          event.a == 1 ? GHOST_NDOF_BUTTON_FIT :
                                                         GHOST_NDOF_ButtonT(GHOST_NDOF_BUTTON_1 + std::clamp(event.a - 2, 0, 9));
        ndof->updateButton(button, event.b != 0, getMilliSeconds());
      }
      break;
#endif
    case BM_INPUT_TEXT:
      handleText(uint32_t(event.a));
      break;
  }
}

void GHOST_SystemMinecraft::handleText(uint32_t code)
{
  GHOST_WindowMinecraft *window = focus_;
  if (window == nullptr || code == 0 || code > 0x10FFFF) {
    return;
  }
  /* What an input method composed has no key: Blender takes the text of the event, as for IME results on Windows. */
  char utf8[sizeof(GHOST_TEventKeyData::utf8_buf)] = {0};
  if (code < 0x80) {
    utf8[0] = char(code);
  }
  else if (code < 0x800) {
    utf8[0] = char(0xC0 | (code >> 6));
    utf8[1] = char(0x80 | (code & 0x3F));
  }
  else if (code < 0x10000) {
    utf8[0] = char(0xE0 | (code >> 12));
    utf8[1] = char(0x80 | ((code >> 6) & 0x3F));
    utf8[2] = char(0x80 | (code & 0x3F));
  }
  else {
    utf8[0] = char(0xF0 | (code >> 18));
    utf8[1] = char(0x80 | ((code >> 12) & 0x3F));
    utf8[2] = char(0x80 | ((code >> 6) & 0x3F));
    utf8[3] = char(0x80 | (code & 0x3F));
  }
  const uint64_t now = getMilliSeconds();
  pushEvent(std::make_unique<const GHOST_EventKey>(now, GHOST_kEventKeyDown, window, GHOST_kKeyUnknown, false, utf8));
  const char none[sizeof(GHOST_TEventKeyData::utf8_buf)] = {0};
  pushEvent(std::make_unique<const GHOST_EventKey>(now, GHOST_kEventKeyUp, window, GHOST_kKeyUnknown, false, none));
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Mouse
 * \{ */

GHOST_WindowMinecraft *GHOST_SystemMinecraft::pick(int32_t x, int32_t y, Part *r_part) const
{
  const GHOST_WindowMinecraft *main = mainWindow();
  const int32_t bar = titlebarHeight();
  const int32_t grip = std::max(4, 5 * dpi_ / 96);
  for (auto it = stack_.rbegin(); it != stack_.rend(); ++it) {
    GHOST_WindowMinecraft *window = *it;
    const int32_t right = window->x_ + int32_t(window->width_);
    const int32_t bottom = window->y_ + int32_t(window->height_);
    if (x >= window->x_ && x < right && y >= window->y_ && y < bottom) {
      *r_part = Part::Client;
      return window;
    }
    if (window == main) {
      continue;
    }
    if (x >= window->x_ && x < right && y >= window->y_ - bar && y < window->y_) {
      *r_part = x >= right - bar ? Part::Close : Part::Title;
      return window;
    }
    if (x >= window->x_ && x < right + grip && y >= window->y_ && y < bottom + grip) {
      *r_part = Part::Resize;
      return window;
    }
  }
  *r_part = Part::None;
  return nullptr;
}

GHOST_IWindow *GHOST_SystemMinecraft::getWindowUnderCursor(int32_t x, int32_t y)
{
  Part part;
  GHOST_WindowMinecraft *window = pick(x, y, &part);
  return part == Part::Client ? window : nullptr;
}

void GHOST_SystemMinecraft::handleMotion(int32_t x, int32_t y)
{
  if (x == cursor_x_ && y == cursor_y_) {
    return;
  }
  cursor_x_ = x;
  cursor_y_ = y;

  if (capture_ && drag_ == Part::Title) {
    const int32_t bar = titlebarHeight();
    capture_->place(x - drag_x_,
                    std::clamp(y - drag_y_, bar, std::max(bar, desktop_height_ - 4)),
                    capture_->width_,
                    capture_->height_);
    return;
  }
  if (capture_ && drag_ == Part::Resize) {
    capture_->place(capture_->x_,
                    capture_->y_,
                    uint32_t(std::max(160, x - capture_->x_ + drag_x_)),
                    uint32_t(std::max(120, y - capture_->y_ + drag_y_)));
    return;
  }

  Part part = Part::Client;
  GHOST_WindowMinecraft *window = capture_;
  if (window == nullptr && grab_mode_ != GHOST_kGrabDisable) {
    window = focus_;
  }
  if (window == nullptr) {
    window = pick(x, y, &part);
    const bool over_decoration = window && part != Part::Client;
    if (over_decoration != over_decoration_) {
      over_decoration_ = over_decoration;
      publishState();
    }
  }
  if (window && part == Part::Client) {
    pushEvent(std::make_unique<const GHOST_EventCursor>(
        getMilliSeconds(), GHOST_kEventCursorMove, window, x, y, tablet_));
  }
}

void GHOST_SystemMinecraft::handleButton(GHOST_TButton button, bool down)
{
  const uint32_t bit = 1u << uint32_t(button);
  if (((buttons_ & bit) != 0) == down) {
    return;
  }
  const uint32_t before = buttons_;
  buttons_ = down ? (buttons_ | bit) : (buttons_ & ~bit);

  if (down && before == 0) {
    Part part = Part::Client;
    GHOST_WindowMinecraft *window = grab_mode_ != GHOST_kGrabDisable ?
                                        focus_ :
                                        pick(cursor_x_, cursor_y_, &part);
    if (window == nullptr) {
      return;
    }
    capture_ = window;
    drag_ = part;
    raise(window);
    if (part == Part::Title) {
      drag_x_ = cursor_x_ - window->x_;
      drag_y_ = cursor_y_ - window->y_;
    }
    else if (part == Part::Resize) {
      drag_x_ = window->x_ + int32_t(window->width_) - cursor_x_;
      drag_y_ = window->y_ + int32_t(window->height_) - cursor_y_;
    }
  }

  GHOST_WindowMinecraft *window = capture_;
  const Part part = drag_;
  if (buttons_ == 0) {
    capture_ = nullptr;
    drag_ = Part::None;
  }
  if (window == nullptr) {
    return;
  }
  const uint64_t now = getMilliSeconds();
  if (part == Part::Client) {
    pushEvent(std::make_unique<const GHOST_EventButton>(
        now,
        down ? GHOST_kEventButtonDown : GHOST_kEventButtonUp,
        window,
        button,
        tablet_));
  }
  else if (part == Part::Close && !down && buttons_ == 0) {
    Part released;
    if (pick(cursor_x_, cursor_y_, &released) == window && released == Part::Close) {
      pushEvent(std::make_unique<const GHOST_Event>(now, GHOST_kEventWindowClose, window));
    }
  }
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Keyboard
 * \{ */

/**
 * USB HID usage (the scan-codes of SDL) to the scan-code set 1 of Windows.
 * 0x100 marks an extended key.
 */
static uint16_t hid_to_windows_scancode(uint32_t usage)
{
  static const uint16_t table[] = {
      /* 0x04: A..Z */
      0x1E,  0x30,  0x2E,  0x20,  0x12,  0x21,  0x22,  0x23,  0x17,  0x24,  0x25,  0x26,  0x32,
      0x31,  0x18,  0x19,  0x10,  0x13,  0x1F,  0x14,  0x16,  0x2F,  0x11,  0x2D,  0x15,  0x2C,
      /* 0x1E: 1..0 */
      0x02,  0x03,  0x04,  0x05,  0x06,  0x07,  0x08,  0x09,  0x0A,  0x0B,
      /* 0x28: Enter, Escape, Backspace, Tab, Space, - = [ ] \ # ; ' ` , . / CapsLock */
      0x1C,  0x01,  0x0E,  0x0F,  0x39,  0x0C,  0x0D,  0x1A,  0x1B,  0x2B,  0x2B,  0x27,  0x28,
      0x29,  0x33,  0x34,  0x35,  0x3A,
      /* 0x3A: F1..F12 */
      0x3B,  0x3C,  0x3D,  0x3E,  0x3F,  0x40,  0x41,  0x42,  0x43,  0x44,  0x57,  0x58,
      /* 0x46: PrintScreen, ScrollLock, Pause, Insert, Home, PageUp, Delete, End, PageDown */
      0x137, 0x46,  0x45,  0x152, 0x147, 0x149, 0x153, 0x14F, 0x151,
      /* 0x4F: Right, Left, Down, Up */
      0x14D, 0x14B, 0x150, 0x148,
      /* 0x53: NumLock, pad / * - + Enter 1..9 0 . */
      0x145, 0x135, 0x37,  0x4A,  0x4E,  0x11C, 0x4F,  0x50,  0x51,  0x4B,  0x4C,  0x4D,  0x47,
      0x48,  0x49,  0x52,  0x53,
      /* 0x64: non-US backslash, 0x65: application */
      0x56,  0x15D,
  };
  static const uint16_t modifiers[] = {0x1D, 0x2A, 0x38, 0x15B, 0x11D, 0x36, 0x138, 0x15C};
  if (usage >= 4 && usage < 4 + sizeof(table) / sizeof(*table)) {
    return table[usage - 4];
  }
  if (usage >= 0xE0 && usage <= 0xE7) {
    return modifiers[usage - 0xE0];
  }
  return 0;
}

/** The virtual key, for the keys whose scan-code alone is ambiguous. 0 for the others. */
static UINT hid_to_fixed_virtual_key(uint32_t usage)
{
  switch (usage) {
    case 0x46:
      return VK_SNAPSHOT;
    case 0x48:
      return VK_PAUSE;
    case 0x49:
      return VK_INSERT;
    case 0x4A:
      return VK_HOME;
    case 0x4B:
      return VK_PRIOR;
    case 0x4C:
      return VK_DELETE;
    case 0x4D:
      return VK_END;
    case 0x4E:
      return VK_NEXT;
    case 0x4F:
      return VK_RIGHT;
    case 0x50:
      return VK_LEFT;
    case 0x51:
      return VK_DOWN;
    case 0x52:
      return VK_UP;
    case 0x53:
      return VK_NUMLOCK;
    case 0x54:
      return VK_DIVIDE;
    case 0x62:
      return VK_NUMPAD0;
    case 0x63:
      return VK_DECIMAL;
    case 0x65:
      return VK_APPS;
    case 0xE3:
      return VK_LWIN;
    case 0xE7:
      return VK_RWIN;
  }
  if (usage >= 0x59 && usage <= 0x61) {
    return VK_NUMPAD1 + (usage - 0x59);
  }
  return 0;
}

void GHOST_SystemMinecraft::handleKey(uint32_t usage, bool down, bool repeat, uint32_t locks)
{
  const uint16_t code = hid_to_windows_scancode(usage);
  if (code == 0) {
    return;
  }
  if (!down && !keys_[usage]) {
    return; /* Pressed before Blender had the focus. */
  }
  const bool is_modifier = usage >= 0xE0;
  if (is_modifier && down && keys_[usage]) {
    return;
  }
  repeat = repeat || (down && keys_[usage]);
  keys_[usage] = down;

  GHOST_WindowMinecraft *window = focus_;
  if (window == nullptr) {
    return;
  }

  /* Follow the keyboard layout of the window that has the focus: Minecraft's. */
  HKL layout = GetKeyboardLayout(GetWindowThreadProcessId(GetForegroundWindow(), nullptr));
  if (layout && layout != keylayout_) {
    keylayout_ = layout;
    lang_id_ = LOWORD(layout);
  }

  const short scan = short(code & 0xFF);
  const bool extended = (code & 0x100) != 0;
  const bool is_pad = usage >= 0x59 && usage <= 0x63;
  UINT vk = hid_to_fixed_virtual_key(usage);
  if (vk == 0) {
    vk = MapVirtualKeyExW(UINT(scan), MAPVK_VSC_TO_VK, keylayout_);
  }
  if (vk == 0) {
    return;
  }
  const GHOST_TKey key = convertKey(short(vk), scan, short(extended));

  char utf8[sizeof(GHOST_TEventKeyData::utf8_buf)] = {0};
  const bool shift = keys_[0xE1] || keys_[0xE5];
  const bool alt_gr = keys_[0xE6];
  const bool ctrl = keys_[0xE0] || keys_[0xE4];
  const bool os = keys_[0xE3] || keys_[0xE7];
  const bool has_text = down && !is_modifier && !os && (!ctrl || alt_gr) &&
                        (!is_pad || (locks & 2)) &&
                        MapVirtualKeyExW(vk, MAPVK_VK_TO_CHAR, keylayout_) != 0;
  if (has_text) {
    BYTE state[256] = {0};
    if (shift) {
      state[VK_SHIFT] = state[VK_LSHIFT] = 0x80;
    }
    if (alt_gr) {
      state[VK_CONTROL] = state[VK_LCONTROL] = state[VK_MENU] = state[VK_RMENU] = 0x80;
    }
    if (locks & 1) {
      state[VK_CAPITAL] = 1;
    }
    if (locks & 2) {
      state[VK_NUMLOCK] = 1;
    }
    wchar_t utf16[4] = {0};
    const int count = ToUnicodeEx(vk, UINT(scan), state, utf16, 3, 0, keylayout_);
    if (count > 0) {
      utf16[std::min(count, 2)] = 0;
      char terminated[sizeof(utf8) + 1] = {0};
      conv_utf_16_to_8(utf16, terminated, sizeof(terminated));
      memcpy(utf8, terminated, sizeof(utf8));
    }
  }
  pushEvent(std::make_unique<const GHOST_EventKey>(getMilliSeconds(),
                                                   down ? GHOST_kEventKeyDown : GHOST_kEventKeyUp,
                                                   window,
                                                   key,
                                                   repeat && down,
                                                   utf8));
}

void GHOST_SystemMinecraft::releaseAll()
{
  for (uint32_t usage = 0; usage < 256; usage++) {
    if (keys_[usage]) {
      handleKey(usage, false, false, 0);
    }
  }
  for (uint32_t button = 0; button < uint32_t(GHOST_kButtonNum); button++) {
    if (buttons_ & (1u << button)) {
      handleButton(GHOST_TButton(button), false);
    }
  }
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Desktop and Queries
 * \{ */

void GHOST_SystemMinecraft::handleDesktop(int32_t width, int32_t height, int32_t dpi)
{
  width = std::max(width, 64);
  height = std::max(height, 64);
  dpi = std::clamp(dpi, 48, 480);
  const bool dpi_changed = dpi != dpi_;
  desktop_width_ = width;
  desktop_height_ = height;
  dpi_ = dpi;
  const GHOST_WindowMinecraft *main = mainWindow();
  const int32_t bar = titlebarHeight();
  for (GHOST_WindowMinecraft *window : std::vector<GHOST_WindowMinecraft *>(stack_)) {
    if (window == main) {
      window->place(0, 0, uint32_t(width), uint32_t(height));
    }
    else {
      window->place(std::min(window->x_, width - 40),
                    std::clamp(window->y_, bar, std::max(bar, height - 4)),
                    window->width_,
                    window->height_);
    }
    if (dpi_changed) {
      pushEvent(std::make_unique<const GHOST_Event>(
          getMilliSeconds(), GHOST_kEventWindowDPIHintChanged, window));
    }
  }
  publishState();
}

GHOST_TSuccess GHOST_SystemMinecraft::getModifierKeys(GHOST_ModifierKeys &keys) const
{
  keys.set(GHOST_kModifierKeyLeftControl, keys_[0xE0]);
  keys.set(GHOST_kModifierKeyLeftShift, keys_[0xE1]);
  keys.set(GHOST_kModifierKeyLeftAlt, keys_[0xE2]);
  keys.set(GHOST_kModifierKeyLeftOS, keys_[0xE3]);
  keys.set(GHOST_kModifierKeyRightControl, keys_[0xE4]);
  keys.set(GHOST_kModifierKeyRightShift, keys_[0xE5]);
  keys.set(GHOST_kModifierKeyRightAlt, keys_[0xE6]);
  keys.set(GHOST_kModifierKeyRightOS, keys_[0xE7]);
  return GHOST_kSuccess;
}

GHOST_TSuccess GHOST_SystemMinecraft::getButtons(GHOST_Buttons &buttons) const
{
  buttons.clear();
  for (int button = GHOST_kButtonMaskLeft; button < GHOST_kButtonNum; button++) {
    if (buttons_ & (1u << button)) {
      buttons.set(GHOST_TButton(button), true);
    }
  }
  return GHOST_kSuccess;
}

/** \} */
