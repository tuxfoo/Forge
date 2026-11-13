// SPDX-License-Identifier: GPL-3.0-or-later

#include "workout_window.h"
#include "workout.h"
#include "comm.h"
#include "protocol.h"
#include "hrlog.h"
#include "settings.h"

// The background worker records HR into the log; this screen only displays it and sends the
// newest part of the log to the phone for live calories.
#define LIVE_EVERY_S        30

static Window *s_window;
static Layer *s_canvas;
static WorkoutWindowCallbacks s_cb;

static int32_t s_kcal = -1;
static int32_t s_avg_hr = 0;
static int32_t s_hr = 0;
static bool s_has_hr = false;
static uint32_t s_tick_count = 0;
static int s_live_sent_slots = 0;

// ---------- action menu (BACK) ----------
static Window *s_menu_window;
static MenuLayer *s_menu_layer;
static Window *s_confirm_window;
static MenuLayer *s_confirm_layer;

enum { ACT_ROW_PAUSE = 0, ACT_ROW_FINISH, ACT_ROW_DISCARD, ACT_ROW_COUNT };

// ---------- helpers ----------
static void format_elapsed(char *buf, size_t len, int32_t secs) {
  if (secs < 0) secs = 0;
  if (secs >= 3600) {
    snprintf(buf, len, "%d:%02d:%02d", (int)(secs / 3600), (int)((secs / 60) % 60), (int)(secs % 60));
  } else {
    snprintf(buf, len, "%d:%02d", (int)(secs / 60), (int)(secs % 60));
  }
}

static void feedback(bool resumed) {
  static const uint32_t PAUSE[] = { 80 };
  static const uint32_t RESUME[] = { 120, 100, 120 };
  vibes_cancel();
  vibes_enqueue_custom_pattern(resumed
      ? (VibePattern){ .durations = RESUME, .num_segments = ARRAY_LENGTH(RESUME) }
      : (VibePattern){ .durations = PAUSE, .num_segments = ARRAY_LENGTH(PAUSE) });
  light_enable_interaction();
}

#if defined(PBL_HEALTH)
// Subscribing is required: without it peek() returns 0 for heart rate.
static void health_handler(HealthEventType event, void *ctx) {}
#endif

// ---------- drawing ----------
static void draw_text(GContext *ctx, const char *text, const char *font_key, GRect r, GTextAlignment align) {
  graphics_draw_text(ctx, text, fonts_get_system_font(font_key), r,
                     GTextOverflowModeTrailingEllipsis, align, NULL);
}

static void draw_select_hint(GContext *ctx, GRect b, GColor fg) {
#if !defined(PBL_ROUND)
  // SELECT: pause bars while running, play triangle while paused.
  int x = b.size.w - 7;
  int y = b.size.h / 2;
  graphics_context_set_fill_color(ctx, fg);
  if (workout_is_paused()) {
    GPoint pts[] = { {x - 3, y - 6}, {x + 4, y}, {x - 3, y + 6} };
    GPathInfo info = { .num_points = 3, .points = pts };
    GPath *path = gpath_create(&info);
    gpath_draw_filled(ctx, path);
    gpath_destroy(path);
  } else {
    graphics_fill_rect(ctx, GRect(x - 3, y - 6, 3, 12), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(x + 2, y - 6, 3, 12), 0, GCornerNone);
  }
#endif
}

static void canvas_update(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  bool paused = workout_is_paused();
  const Template *t = workout_template();

  GColor bg = PBL_IF_COLOR_ELSE(paused ? GColorDarkGray : GColorBlack, GColorBlack);
  GColor fg = GColorWhite;
  GColor accent = PBL_IF_COLOR_ELSE(GColorOrange, GColorWhite);
  GColor heart = PBL_IF_COLOR_ELSE(GColorFolly, GColorWhite);
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, b, 0, GCornerNone);

  bool big = b.size.w >= 200;
  int inset = PBL_IF_ROUND_ELSE(b.size.w / 8, 4);
  int right_pad = PBL_IF_ROUND_ELSE(0, 12);
  int cw = b.size.w - inset * 2 - right_pad;
  int y = PBL_IF_ROUND_ELSE(b.size.h / 12, 0);

  bool large_clock = settings_layout() == LAYOUT_LARGE_CLOCK;

  // Clock
  char clock_buf[8];
  clock_copy_time_string(clock_buf, sizeof(clock_buf));
  graphics_context_set_text_color(ctx, fg);
  if (large_clock) {
    // Big digits; the class name below gets a smaller font on small screens to make room.
    draw_text(ctx, clock_buf, big ? FONT_KEY_LECO_42_NUMBERS : FONT_KEY_LECO_32_BOLD_NUMBERS,
              GRect(inset, y, cw, big ? 48 : 34), GTextAlignmentCenter);
    y += big ? 48 : 34;
  } else {
    draw_text(ctx, clock_buf, FONT_KEY_GOTHIC_18_BOLD, GRect(inset, y, cw, 22), GTextAlignmentCenter);
    y += 22;
  }

  // Class name, or PAUSED
  bool small_name = large_clock && !big;
  graphics_context_set_text_color(ctx, paused ? fg : accent);
  draw_text(ctx, paused ? "PAUSED" : (t ? t->name : "Workout"),
            small_name ? FONT_KEY_GOTHIC_18_BOLD : FONT_KEY_GOTHIC_24_BOLD,
            GRect(inset, y, cw, small_name ? 22 : 28), GTextAlignmentCenter);
  y += small_name ? 22 : 30;

  // Elapsed active time
  char timer_buf[16];
  int32_t secs = workout_active_seconds();
  format_elapsed(timer_buf, sizeof(timer_buf), secs);
  const char *tfont = (big && secs < 3600) ? FONT_KEY_LECO_42_NUMBERS : FONT_KEY_LECO_36_BOLD_NUMBERS;
  graphics_context_set_text_color(ctx, fg);
  draw_text(ctx, timer_buf, tfont, GRect(inset, y, cw, 50), GTextAlignmentCenter);
  y += big ? 56 : 46;

  // Heart rate
  char hr_buf[12];
  if (s_has_hr && s_hr >= 30) snprintf(hr_buf, sizeof(hr_buf), "%d", (int)s_hr);
  else snprintf(hr_buf, sizeof(hr_buf), "--");
  graphics_context_set_text_color(ctx, heart);
  draw_text(ctx, hr_buf, FONT_KEY_LECO_36_BOLD_NUMBERS, GRect(inset, y, cw / 2 + 14, 44), GTextAlignmentRight);
  draw_text(ctx, "bpm", FONT_KEY_GOTHIC_18_BOLD, GRect(inset + cw / 2 + 20, y + 14, cw / 2 - 20, 22),
            GTextAlignmentLeft);
  y += big ? 44 : 38;

  // Calories (+ average HR where there is room)
  char kcal_buf[24];
  if (s_kcal >= 0) snprintf(kcal_buf, sizeof(kcal_buf), "%d kcal", (int)s_kcal);
  else snprintf(kcal_buf, sizeof(kcal_buf), "-- kcal");
  int by = b.size.h - PBL_IF_ROUND_ELSE(b.size.h / 5, big ? 34 : 28);
  if (by < y) by = y;
  graphics_context_set_text_color(ctx, fg);
  draw_text(ctx, kcal_buf, big ? FONT_KEY_GOTHIC_28_BOLD : FONT_KEY_GOTHIC_24_BOLD,
            GRect(inset, by, cw, big ? 32 : 28), GTextAlignmentCenter);
  if (b.size.h >= 200 && s_avg_hr > 0) {
    char avg_buf[20];
    snprintf(avg_buf, sizeof(avg_buf), "avg %d bpm", (int)s_avg_hr);
    draw_text(ctx, avg_buf, FONT_KEY_GOTHIC_14, GRect(inset, by - 12, cw, 16), GTextAlignmentCenter);
  }

  draw_select_hint(ctx, b, fg);
}

// ---------- action menu ----------
static uint16_t act_rows(MenuLayer *ml, uint16_t section, void *ctx) { return ACT_ROW_COUNT; }

static void act_draw(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  switch (idx->row) {
    case ACT_ROW_PAUSE:
      menu_cell_basic_draw(ctx, cell, workout_is_paused() ? "Resume" : "Pause", NULL, NULL);
      break;
    case ACT_ROW_FINISH: menu_cell_basic_draw(ctx, cell, "Finish & save", "Sync to companion app", NULL); break;
    case ACT_ROW_DISCARD: menu_cell_basic_draw(ctx, cell, "Discard", "Nothing is saved", NULL); break;
  }
}

static uint16_t confirm_rows(MenuLayer *ml, uint16_t section, void *ctx) { return 2; }

static void confirm_draw(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  menu_cell_basic_draw(ctx, cell, idx->row == 0 ? "Keep workout" : "Yes, discard", NULL, NULL);
}

static void close_workout_ui(void) {
  if (s_confirm_window) window_stack_remove(s_confirm_window, false);
  if (s_menu_window) window_stack_remove(s_menu_window, false);
  if (s_window) window_stack_remove(s_window, false);
}

static int32_t s_finished_session = 0;
static int32_t s_finished_secs = 0;

// Closing windows from inside their own MenuLayer callback is unsafe, so defer it.
static void deferred_finished(void *ctx) {
  close_workout_ui();
  if (s_cb.on_finished) s_cb.on_finished(s_finished_session, s_finished_secs);
}

static void deferred_discarded(void *ctx) {
  close_workout_ui();
  if (s_cb.on_discarded) s_cb.on_discarded();
}

static void confirm_select(MenuLayer *ml, MenuIndex *idx, void *ctx) {
  if (idx->row == 0) {
    window_stack_pop(true);
    return;
  }
  workout_discard();
  app_timer_register(0, deferred_discarded, NULL);
}

static void confirm_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_confirm_layer = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_confirm_layer, NULL, (MenuLayerCallbacks){
    .get_num_rows = confirm_rows, .draw_row = confirm_draw, .select_click = confirm_select });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_confirm_layer, GColorRed, GColorWhite);
#endif
  menu_layer_set_click_config_onto_window(s_confirm_layer, w);
  layer_add_child(root, menu_layer_get_layer(s_confirm_layer));
}

static void confirm_unload(Window *w) {
  menu_layer_destroy(s_confirm_layer);
  s_confirm_layer = NULL;
  window_destroy(w);
  s_confirm_window = NULL;
}

static void act_select(MenuLayer *ml, MenuIndex *idx, void *ctx) {
  switch (idx->row) {
    case ACT_ROW_PAUSE:
      workout_toggle_pause();
      window_stack_pop(true);
      break;
    case ACT_ROW_FINISH:
      s_finished_session = workout_session_id();
      s_finished_secs = workout_active_seconds();
      workout_finish();
      app_timer_register(0, deferred_finished, NULL);
      break;
    case ACT_ROW_DISCARD:
      s_confirm_window = window_create();
      window_set_window_handlers(s_confirm_window, (WindowHandlers){ .load = confirm_load, .unload = confirm_unload });
      window_stack_push(s_confirm_window, true);
      break;
  }
}

static void act_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_menu_layer = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_menu_layer, NULL, (MenuLayerCallbacks){
    .get_num_rows = act_rows, .draw_row = act_draw, .select_click = act_select });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_menu_layer, GColorOrange, GColorWhite);
#endif
  menu_layer_set_click_config_onto_window(s_menu_layer, w);
  layer_add_child(root, menu_layer_get_layer(s_menu_layer));
  // BACK at the end of a class almost always means "I'm done".
  menu_layer_set_selected_index(s_menu_layer, (MenuIndex){ 0, ACT_ROW_FINISH }, MenuRowAlignCenter, false);
}

static void act_unload(Window *w) {
  menu_layer_destroy(s_menu_layer);
  s_menu_layer = NULL;
  window_destroy(w);
  s_menu_window = NULL;
}

// ---------- buttons ----------
static void select_click(ClickRecognizerRef r, void *ctx) {
  workout_toggle_pause();
  feedback(!workout_is_paused());
  layer_mark_dirty(s_canvas);
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  if (s_menu_window) return;
  s_menu_window = window_create();
  window_set_window_handlers(s_menu_window, (WindowHandlers){ .load = act_load, .unload = act_unload });
  window_stack_push(s_menu_window, true);
}

static void click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

// ---------- lifecycle ----------
static void window_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_canvas = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);
#if defined(PBL_HEALTH)
  HealthServiceAccessibilityMask mask =
      health_service_metric_accessible(HealthMetricHeartRateBPM, time(NULL), time(NULL));
  s_has_hr = (mask & HealthServiceAccessibilityMaskAvailable) != 0;
  health_service_events_subscribe(health_handler, NULL);
#endif
  s_tick_count = 0;
  s_live_sent_slots = 0;
}

static void window_unload(Window *w) {
#if defined(PBL_HEALTH)
  health_service_events_unsubscribe();
#endif
  layer_destroy(s_canvas);
  s_canvas = NULL;
  window_destroy(w);
  s_window = NULL;
}

void workout_window_push(WorkoutWindowCallbacks callbacks) {
  s_cb = callbacks;
  s_kcal = -1;
  s_avg_hr = 0;
  s_window = window_create();
  window_set_click_config_provider(s_window, click_config);
  window_set_window_handlers(s_window, (WindowHandlers){ .load = window_load, .unload = window_unload });
  window_stack_push(s_window, true);
}

bool workout_window_is_open(void) { return s_window != NULL; }

void workout_window_set_live(int32_t session_id, int32_t kcal, int32_t avg_hr) {
  if (session_id != workout_session_id()) return;
  s_kcal = kcal;
  s_avg_hr = avg_hr;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void send_live(int32_t covered_slots) {
  if (!workout_is_active() || covered_slots <= s_live_sent_slots) return;
  comm_send_hr_live(workout_session_id(), hrlog_buffer_for(workout_session_id()), s_live_sent_slots, covered_slots);
  // Best effort: anything missed here is in the full upload at finish.
  s_live_sent_slots = covered_slots;
}

void workout_window_tick(void) {
  if (!s_window || !workout_is_active()) return;
  s_tick_count++;

#if defined(PBL_HEALTH)
  if (s_has_hr) {
    // Raw follows the sensor second by second (we request 1 s sampling); the filtered value lags.
    HealthValue v = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
    if (v < 30 || v > 250) v = health_service_peek_current_value(HealthMetricHeartRateBPM);
    s_hr = (v >= 30 && v <= 250) ? v : 0;
  }
#endif
  if ((s_tick_count % LIVE_EVERY_S) == 0) hrlog_request_flush(send_live);

  if (s_canvas) layer_mark_dirty(s_canvas);
}
