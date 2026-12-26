/* SPDX-FileCopyrightText: 2026 BlenderMine Authors
 *
 * SPDX-License-Identifier: GPL-2.0-or-later */

/** \file
 * The window that shows the Minecraft world to the player, rendered by Blender.
 *
 * It is a window like the ones of Window > New Window, with a single 3D viewport in it, so every render
 * engine works in it as in any viewport. Minecraft shows it in place of its own world. The Python side of
 * BlenderMine (`game.py`) calls these functions through `ctypes`, in the main thread.
 *
 * Compiled with the flags of `editors/space_view3d`.
 */

#include "BLI_listbase.hh"
#include "BLI_rect.hh"
#include "BLI_vector.hh"

#include "BKE_context.hh"
#include "BKE_lightprobe.h"
#include "BKE_main.hh"
#include "BKE_view3d_runtime.hh"
#include "BKE_workspace.hh"

#include "DNA_ID.h"
#include "DNA_collection_types.h"
#include "DNA_layer_types.h"
#include "DNA_lightprobe_types.h"
#include "DNA_object_types.h"
#include "DNA_scene_types.h"
#include "DNA_screen_types.h"
#include "DNA_space_types.h"
#include "DNA_view3d_types.h"
#include "DNA_windowmanager_types.h"
#include "DNA_workspace_types.h"

#include "DEG_depsgraph.hh"

#include "GPU_shader.hh"

#include "MEM_guardedalloc.h"

#include "RE_engine.h"

#include "WM_api.hh"

/* In `GHOST_SystemMinecraft.cc`. */
void BM_ghost_expect_game_window(int width, int height);
void BM_ghost_set_game_view(unsigned int view);

/* Used by `eevee_shadow.cc`. */
float BM_shadow_scale = 0.25f;

namespace blender {

/* In `view3d_draw.cc`, patched. */
void BM_content_engine_set(const char *idname);

/* In `python/intern/bpy_capi_utils.hh`, which needs the headers of Python. */
bContext *BPY_context_get();

static wmWindow *game_window_find(wmWindowManager *wm, const int winid)
{
  for (wmWindow &win : wm->windows) {
    if (win.winid == winid) {
      return &win;
    }
  }
  return nullptr;
}

static int game_window_open(const int width, const int height)
{
  bContext *C = BPY_context_get();
  wmWindowManager *wm = CTX_wm_manager(C);
  wmWindow *main = wm ? static_cast<wmWindow *>(wm->windows.first_) : nullptr;
  if (main == nullptr) {
    return -1;
  }
  wmWindow *win_prev = CTX_wm_window(C);
  ScrArea *area_prev = CTX_wm_area(C);
  ARegion *region_prev = CTX_wm_region(C);

  CTX_wm_window_set(C, main);
  BM_ghost_expect_game_window(width, height);
  const rcti rect = {0, width, 0, height};
  wmWindow *win = WM_window_open(
      C, nullptr, &rect, SPACE_VIEW3D, false, false, false, WIN_ALIGN_ABSOLUTE, nullptr, nullptr);
  BM_ghost_expect_game_window(0, 0);

  CTX_wm_window_set(C, win_prev);
  CTX_wm_area_set(C, area_prev);
  CTX_wm_region_set(C, region_prev);
  if (win == nullptr) {
    return -1;
  }
  /* It belongs to this session of Minecraft, not to the project. */
  WM_window_get_active_screen(win)->id.tag |= ID_TAG_RUNTIME;
  return win->winid;
}

/* -------------------------------------------------------------------- */
/** \name Light of Minecraft
 *
 * The light that Minecraft worked out for each block, as the baked light of a volume probe: EEVEE then lights with it
 * whatever is inside, and shows the sky only as much as it is seen from there.
 * \{ */

template<typename T> static T *copied(const void *from, const int64_t count)
{
  T *to = MEM_new_array_uninitialized<T>(size_t(count), __func__);
  memcpy(static_cast<void *>(to), from, sizeof(T) * size_t(count));
  return to;
}

/**
 * \param light: spherical harmonics, L0 then the three of L1, each `count` RGB triples.
 * \param sky: the same for how much of the sky is seen, each `count` numbers.
 * \param valid: 255, or 0 inside of a block.
 */
static void light_volume_set(Object *ob, const int size[3], const float *light, const float *sky, const uint8_t *valid)
{
  BKE_lightprobe_cache_free(ob);
  const int64_t count = int64_t(size[0]) * size[1] * size[2];
  if (count > 0) {
    BKE_lightprobe_cache_create(ob);
    LightProbeGridCacheFrame *frame = BKE_lightprobe_grid_cache_frame_create();
    ob->lightprobe_cache->cache_type = LIGHTPROBE_CACHE_TYPE_STATIC;
    ob->lightprobe_cache->grid_static_cache = frame;
    frame->data_layout = LIGHTPROBE_CACHE_UNIFORM_GRID;
    for (int i = 0; i < 3; i++) {
      frame->size[i] = size[i];
    }
    using float3_array = float[3];
    frame->irradiance.L0 = copied<float3_array>(light, count);
    frame->irradiance.L1_a = copied<float3_array>(light + 3 * count, count);
    frame->irradiance.L1_b = copied<float3_array>(light + 6 * count, count);
    frame->irradiance.L1_c = copied<float3_array>(light + 9 * count, count);
    frame->visibility.L0 = copied<float>(sky, count);
    frame->visibility.L1_a = copied<float>(sky + count, count);
    frame->visibility.L1_b = copied<float>(sky + 2 * count, count);
    frame->visibility.L1_c = copied<float>(sky + 3 * count, count);
    frame->connectivity.validity = copied<uint8_t>(valid, count);
  }
  DEG_id_tag_update(&ob->id, ID_RECALC_SYNC_TO_EVAL | ID_RECALC_TRANSFORM | ID_RECALC_SHADING);
}

/** \} */

/* -------------------------------------------------------------------- */
/** \name Saving
 *
 * The window and the blocks of the world are of this session only (#ID_TAG_RUNTIME): Blender does not write
 * them in a file. What points at them is taken out while a file is written, so that no trace is left.
 * Nothing is tagged for an update: for the viewports, nothing happened.
 * \{ */

struct DetachedLink {
  ListBase *list;
  Link *previous;
  Link *link;
};

static Vector<DetachedLink> &detached_links()
{
  static Vector<DetachedLink> links;
  return links;
}

static void detach_link(void *list, void *link)
{
  Link *item = static_cast<Link *>(link);
  detached_links().append({static_cast<ListBase *>(list), item->prev, item});
  BLI_remlink(static_cast<ListBase *>(list), item);
}

static bool is_runtime(const ID *id)
{
  return id && (id->tag & ID_TAG_RUNTIME);
}

static void detach_layer_collections(ListBaseT<LayerCollection> &list)
{
  for (LayerCollection &layer : list.items_mutable()) {
    if (layer.collection && is_runtime(&layer.collection->id)) {
      detach_link(&list, &layer);
    }
    else {
      detach_layer_collections(layer.layer_collections);
    }
  }
}

static void detach(const int winid)
{
  if (!detached_links().is_empty()) {
    return;
  }
  bContext *C = BPY_context_get();
  wmWindowManager *wm = CTX_wm_manager(C);
  if (wmWindow *win = wm ? game_window_find(wm, winid) : nullptr) {
    WorkSpace *workspace = WM_window_get_active_workspace(win);
    detach_link(&workspace->layouts, BKE_workspace_active_layout_get(win->workspace_hook));
    detach_link(&wm->windows, win);
  }
  for (Scene &scene : CTX_data_main(C)->scenes) {
    if (scene.master_collection) {
      for (CollectionChild &child : scene.master_collection->children.items_mutable()) {
        if (child.collection && is_runtime(&child.collection->id)) {
          detach_link(&scene.master_collection->children, &child);
        }
      }
    }
    for (ViewLayer &view_layer : scene.view_layers) {
      detach_layer_collections(view_layer.layer_collections);
      for (Base &base : view_layer.object_bases.items_mutable()) {
        if (base.object && is_runtime(&base.object->id)) {
          detach_link(&view_layer.object_bases, &base);
        }
      }
    }
  }
}

/** Everything goes back exactly where it was. */
static void attach()
{
  Vector<DetachedLink> &links = detached_links();
  while (!links.is_empty()) {
    const DetachedLink item = links.pop_last();
    BLI_insertlinkafter(item.list, item.previous, item.link);
  }
}

/** \} */

}  // namespace blender

extern "C" {

__declspec(dllexport) int blendermine_game_window_open(int width, int height)
{
  return blender::game_window_open(width, height);
}

/** This viewport shows the game to the player. */
__declspec(dllexport) void blendermine_game_space(void *space)
{
  blender::View3D *v3d = static_cast<blender::View3D *>(space);
  v3d->flag2 = blender::eView3D_Flag2(int(v3d->flag2) | (1 << 28));
}

/** With MC Renderer, what draws the objects in the window of the game in Rendered mode. */
__declspec(dllexport) void blendermine_content_engine(const char *idname)
{
  blender::BM_content_engine_set(idname);
}

/** What the engine of a viewport says of its progress ("Rendering Done"); empty for those of Blender itself. */
__declspec(dllexport) const char *blendermine_engine_text(void *region_view)
{
  const blender::RegionView3D *rv3d = static_cast<const blender::RegionView3D *>(region_view);
  if (rv3d->runtime == nullptr || rv3d->runtime->view_render == nullptr) {
    return "";
  }
  const blender::RenderEngine *engine = blender::RE_view_engine_get(rv3d->runtime->view_render);
  return engine ? engine->text : "";
}

/** EEVEE draws nothing but the sky until the materials are compiled. */
__declspec(dllexport) int blendermine_shaders_pending()
{
  return blender::GPU_shader_compiler_has_pending_work();
}

/** During a render, Blender has the engines of its viewports wait. The render needs the one of the game. */
__declspec(dllexport) void blendermine_keep_drawing(void *region_view)
{
  const blender::RegionView3D *rv3d = static_cast<const blender::RegionView3D *>(region_view);
  if (rv3d->runtime == nullptr || rv3d->runtime->view_render == nullptr) {
    return;
  }
  if (blender::RenderEngine *engine = blender::RE_view_engine_get(rv3d->runtime->view_render)) {
    blender::RE_engine_view_auto_pause_set(engine, false);
    blender::RE_engine_view_pause_notify(engine, blender::BPY_context_get());
  }
}

__declspec(dllexport) void blendermine_light_volume(
    void *object, int x, int y, int z, const float *light, const float *sky, const unsigned char *valid)
{
  const int size[3] = {x, y, z};
  blender::light_volume_set(static_cast<blender::Object *>(object), size, light, sky, valid);
}

/** Before and after a file is written. */
__declspec(dllexport) void blendermine_detach(int winid)
{
  blender::detach(winid);
}

__declspec(dllexport) void blendermine_attach()
{
  blender::attach();
}

/** Which view of the player the next frames of the window show. */
__declspec(dllexport) void blendermine_game_view(unsigned int view)
{
  BM_ghost_set_game_view(view);
}

/** How fine EEVEE makes the shadows in the MC Viewports, compared to what the scene asks for. */
__declspec(dllexport) void blendermine_shadow_scale(float scale)
{
  BM_shadow_scale = scale;
}
}
