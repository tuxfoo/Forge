// SPDX-License-Identifier: GPL-3.0-or-later

#include <pebble.h>
#include "protocol.h"
#include "templates.h"
#include "comm.h"
#include "workout.h"
#include "workout_window.h"
#include "hrlog.h"
#include "settings.h"
#include "pending_window.h"

#define HELLO_RETRY_MS 5000
#define RESULT_TIMEOUT_S 30

static Window *s_main_window;
static MenuLayer *s_menu;
static AppTimer *s_hello_timer;
static bool s_templates_synced = false;

// ---------- result window ----------
static Window *s_result_window;
static TextLayer *s_result_title;
static TextLayer *s_result_body;
static char s_result_text[96];
static int32_t s_result_session = 0;
static int32_t s_result_active_secs = 0;
static int s_result_wait = 0;
static bool s_result_done = false;
static bool s_result_acked = false;   // phone confirmed it stored the class

static void result_set(const char *title, const char *body) {
  if (!s_result_window) return;
  text_layer_set_text(s_result_title, title);
  strncpy(s_result_text, body, sizeof(s_result_text) - 1);
  s_result_text[sizeof(s_result_text) - 1] = '\0';
  text_layer_set_text(s_result_body, s_result_text);
}

static void result_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  GRect b = layer_get_bounds(root);
  int inset = PBL_IF_ROUND_ELSE(b.size.w / 8, 6);
#if defined(PBL_COLOR)
  window_set_background_color(w, GColorOxfordBlue);
#endif
  s_result_title = text_layer_create(GRect(inset, b.size.h / 6, b.size.w - inset * 2, 36));
  text_layer_set_font(s_result_title, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD));
  text_layer_set_text_alignment(s_result_title, GTextAlignmentCenter);
  text_layer_set_background_color(s_result_title, GColorClear);
  text_layer_set_text_color(s_result_title, PBL_IF_COLOR_ELSE(GColorWhite, GColorBlack));
  layer_add_child(root, text_layer_get_layer(s_result_title));

  s_result_body = text_layer_create(GRect(inset, b.size.h / 6 + 40, b.size.w - inset * 2, b.size.h));
  text_layer_set_font(s_result_body, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD));
  text_layer_set_text_alignment(s_result_body, GTextAlignmentCenter);
  text_layer_set_background_color(s_result_body, GColorClear);
  text_layer_set_text_color(s_result_body, PBL_IF_COLOR_ELSE(GColorWhite, GColorBlack));
  layer_add_child(root, text_layer_get_layer(s_result_body));
}

static void result_unload(Window *w) {
  text_layer_destroy(s_result_title);
  text_layer_destroy(s_result_body);
  window_destroy(w);
  s_result_window = NULL;
}

static void show_result_window(int32_t session_id, int32_t active_secs) {
  s_result_session = session_id;
  s_result_active_secs = active_secs;
  s_result_wait = 0;
  s_result_done = false;
  s_result_acked = false;
  s_result_window = window_create();
  window_set_window_handlers(s_result_window, (WindowHandlers){ .load = result_load, .unload = result_unload });
  window_stack_push(s_result_window, true);
  char body[48];
  snprintf(body, sizeof(body), "%d:%02d active\nCalculating calories...",
           (int)(active_secs / 60), (int)(active_secs % 60));
  result_set("Saving", body);
}

static void result_tick(void) {
  if (!s_result_window || s_result_done) return;
  if (++s_result_wait >= RESULT_TIMEOUT_S) {
    s_result_done = true;
    if (s_result_acked) {
      result_set("Sent", "The phone app has the class.\nNo result came back - check Forge on the phone.");
    } else {
      result_set("Queued", "Saved on the watch.\nIt will send when the phone app is reachable.");
    }
  }
}

// ---------- comm callbacks ----------
static void on_templates_updated(void) {
  s_templates_synced = true;
  if (s_menu) menu_layer_reload_data(s_menu);
}

static void on_live(int32_t session_id, int32_t kcal, int32_t avg_hr) {
  workout_window_set_live(session_id, kcal, avg_hr);
}

static void on_result(int32_t session_id, int32_t kcal, const char *msg) {
  if (!s_result_window || session_id != s_result_session) return;
  s_result_done = true;
  char body[96];
  snprintf(body, sizeof(body), "%d kcal\n%d:%02d active\n%s", (int)kcal,
           (int)(s_result_active_secs / 60), (int)(s_result_active_secs % 60), msg);
  result_set("Saved", body);
  vibes_short_pulse();
}

static void on_finish_acked(int32_t session_id) {
  // The phone has stored the session including the full HR log.
  hrlog_release(session_id);
  if (s_result_window && session_id == s_result_session) s_result_acked = true;
}

static void on_connection(bool seen) {
  if (s_menu) menu_layer_reload_data(s_menu);
  pending_window_refresh();
}

static void on_queue_changed(void) {
  if (s_menu) menu_layer_reload_data(s_menu);
  pending_window_refresh();
}

// ---------- workout window callbacks ----------
static void on_workout_finished(int32_t session_id, int32_t active_secs) {
  show_result_window(session_id, active_secs);
}

static void on_workout_discarded(void) {
  if (s_menu) menu_layer_reload_data(s_menu);
}

static void open_workout_window(void) {
  workout_window_push((WorkoutWindowCallbacks){
    .on_finished = on_workout_finished,
    .on_discarded = on_workout_discarded,
  });
}

// ---------- main menu ----------
enum { SECTION_PENDING = 0, SECTION_CLASSES, SECTION_SETTINGS, SECTION_COUNT };

#define MAX_PENDING 8

static uint16_t menu_sections(MenuLayer *ml, void *ctx) { return SECTION_COUNT; }

static uint16_t menu_rows(MenuLayer *ml, uint16_t section, void *ctx) {
  switch (section) {
    case SECTION_PENDING: {
      PendingClass p[MAX_PENDING];
      return comm_pending_classes(p, MAX_PENDING) > 0 ? 1 : 0;   // only while something waits
    }
    case SECTION_SETTINGS: return 1;
    default: return (uint16_t)templates_count();
  }
}

static int16_t menu_header_height(MenuLayer *ml, uint16_t section, void *ctx) {
  return section == SECTION_PENDING ? 0 : MENU_CELL_BASIC_HEADER_HEIGHT;
}

static void menu_draw_header(GContext *ctx, const Layer *cell, uint16_t section, void *data) {
  if (section == SECTION_PENDING) return;
  if (section == SECTION_SETTINGS) {
    menu_cell_basic_header_draw(ctx, cell, "Settings");
    return;
  }
  const char *status = comm_phone_seen() ? (s_templates_synced ? "Forge - synced" : "Forge - phone ok")
                                         : "Forge - phone offline";
  menu_cell_basic_header_draw(ctx, cell, status);
}

static void menu_draw_row(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  if (idx->section == SECTION_PENDING) {
    PendingClass p[MAX_PENDING];
    int n = comm_pending_classes(p, MAX_PENDING);
    char title[24];
    snprintf(title, sizeof(title), "%d waiting to sync", n);
    menu_cell_basic_draw(ctx, cell, title, comm_last_send_failed() ? "Phone app not reachable" : "Sending...",
                         NULL);
    return;
  }
  if (idx->section == SECTION_SETTINGS) {
    menu_cell_basic_draw(ctx, cell, "Workout screen", settings_layout_name(settings_layout()), NULL);
    return;
  }
  const Template *t = templates_get(idx->row);
  if (!t) return;
  const char *type = activity_name(t->type);
  menu_cell_basic_draw(ctx, cell, t->name, strcmp(type, t->name) == 0 ? NULL : type, NULL);
}

static int s_start_index = 0;

static void start_selected_class(void) {
  workout_start(s_start_index);
  open_workout_window();
  static const uint32_t GO[] = { 120, 100, 120 };
  vibes_enqueue_custom_pattern((VibePattern){ .durations = GO, .num_segments = ARRAY_LENGTH(GO) });
  if (s_menu) menu_layer_reload_data(s_menu);
}

static void menu_select(MenuLayer *ml, MenuIndex *idx, void *ctx) {
  if (idx->section == SECTION_SETTINGS) {
    // Two choices, so SELECT just switches between them.
    settings_set_layout((settings_layout() + 1) % LAYOUT_COUNT);
    menu_layer_reload_data(ml);
    return;
  }
  if (idx->section == SECTION_PENDING) {
    pending_window_push();
    return;
  }
  if (workout_is_active()) {
    open_workout_window();
    return;
  }
  s_start_index = idx->row;
  // Both HR logs hold classes the phone doesn't have yet: starting would erase the oldest.
  int32_t oldest = hrlog_oldest_session();
  if (hrlog_free_buffers() == 0 && oldest != 0) {
    start_warning_push(oldest, start_selected_class);
    return;
  }
  start_selected_class();
}

static void main_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_menu = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_menu, NULL, (MenuLayerCallbacks){
    .get_num_sections = menu_sections,
    .get_num_rows = menu_rows,
    .get_header_height = menu_header_height,
    .draw_header = menu_draw_header,
    .draw_row = menu_draw_row,
    .select_click = menu_select,
  });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_menu, GColorOrange, GColorWhite);
#endif
  menu_layer_set_click_config_onto_window(s_menu, w);
  layer_add_child(root, menu_layer_get_layer(s_menu));
}

static void main_unload(Window *w) {
  menu_layer_destroy(s_menu);
  s_menu = NULL;
}

// ---------- ticking / lifecycle ----------
static void hello_retry(void *ctx) {
  s_hello_timer = NULL;
  static int tries = 0;
  if (!s_templates_synced && tries++ < 12) {
    comm_send_hello();
    s_hello_timer = app_timer_register(HELLO_RETRY_MS, hello_retry, NULL);
  }
}

static void tick_handler(struct tm *t, TimeUnits changed) {
  workout_window_tick();
  result_tick();
}

static bool keep_hr_log(int32_t session_id) {
  return comm_session_queued(session_id) || (workout_is_active() && workout_session_id() == session_id);
}

static void init(void) {
  settings_load();
  templates_load();
  comm_init((CommCallbacks){
    .on_templates_updated = on_templates_updated,
    .on_live = on_live,
    .on_result = on_result,
    .on_connection = on_connection,
    .on_finish_acked = on_finish_acked,
    .on_queue_changed = on_queue_changed,
  });

  s_main_window = window_create();
  window_set_window_handlers(s_main_window, (WindowHandlers){ .load = main_load, .unload = main_unload });
  window_stack_push(s_main_window, false);

  if (workout_restore()) open_workout_window();
  // Free HR logs of classes that are neither in progress nor waiting to upload.
  hrlog_release_orphans(keep_hr_log);

  tick_timer_service_subscribe(SECOND_UNIT, tick_handler);
  s_hello_timer = app_timer_register(300, hello_retry, NULL);
}

static void deinit(void) {
  tick_timer_service_unsubscribe();
  if (s_hello_timer) app_timer_cancel(s_hello_timer);
  workout_save();
  comm_deinit();
  window_destroy(s_main_window);
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
