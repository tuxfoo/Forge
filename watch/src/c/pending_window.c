// SPDX-License-Identifier: GPL-3.0-or-later

#include "pending_window.h"
#include "comm.h"
#include "templates.h"

#define MAX_SHOWN 8

static Window *s_window;
static MenuLayer *s_menu;
static PendingClass s_items[MAX_SHOWN];
static int s_count;
static bool s_sending;          // Send now pressed, waiting for the outcome

void pending_format_when(int32_t start_ts, int32_t active_secs, char *buf, size_t len) {
  time_t t = start_ts;
  char when[16];
  strftime(when, sizeof(when), clock_is_24h_style() ? "%a %H:%M" : "%a %l:%M%p", localtime(&t));
  int mins = (active_secs + 30) / 60;
  if (mins < 0) mins = 0;
  if (mins >= 60) snprintf(buf, len, "%s, %dh %02dm", when, mins / 60, mins % 60);
  else snprintf(buf, len, "%s, %d min", when, mins);
}

static void reload_items(void) {
  s_count = comm_pending_classes(s_items, MAX_SHOWN);
}

// ---------- pending list ----------
enum { SEC_ACTION = 0, SEC_CLASSES, SEC_COUNT };

static uint16_t num_sections(MenuLayer *ml, void *ctx) { return SEC_COUNT; }

static uint16_t num_rows(MenuLayer *ml, uint16_t section, void *ctx) {
  return section == SEC_ACTION ? 1 : (uint16_t)s_count;
}

static int16_t header_height(MenuLayer *ml, uint16_t section, void *ctx) {
  return section == SEC_CLASSES ? MENU_CELL_BASIC_HEADER_HEIGHT : 0;
}

static void draw_header(GContext *ctx, const Layer *cell, uint16_t section, void *data) {
  if (section != SEC_CLASSES) return;
  menu_cell_basic_header_draw(ctx, cell, s_count ? "Waiting to sync" : "All classes synced");
}

static void draw_row(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  if (idx->section == SEC_ACTION) {
    const char *sub;
    if (s_count == 0) sub = "Nothing waiting";
    else if (s_sending) sub = "Sending...";
    else if (comm_last_send_failed()) sub = "Phone app not reachable";
    else sub = "Retry right away";
    menu_cell_basic_draw(ctx, cell, "Send now", sub, NULL);
    return;
  }
  const PendingClass *p = &s_items[idx->row];
  char sub[32];
  pending_format_when(p->session_id, p->end_ts - p->session_id - p->paused_secs, sub, sizeof(sub));
  menu_cell_basic_draw(ctx, cell, templates_name_for(p->tpl_id, p->act_type), sub, NULL);
}

static void select_row(MenuLayer *ml, MenuIndex *idx, void *ctx) {
  if (idx->section != SEC_ACTION || s_count == 0) return;
  s_sending = true;
  menu_layer_reload_data(ml);
  comm_send_now();
}

static void load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_menu = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_menu, NULL, (MenuLayerCallbacks){
    .get_num_sections = num_sections, .get_num_rows = num_rows,
    .get_header_height = header_height, .draw_header = draw_header,
    .draw_row = draw_row, .select_click = select_row });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_menu, GColorOrange, GColorWhite);
#endif
  menu_layer_set_click_config_onto_window(s_menu, w);
  layer_add_child(root, menu_layer_get_layer(s_menu));
}

static void unload(Window *w) {
  menu_layer_destroy(s_menu);
  s_menu = NULL;
  window_destroy(w);
  s_window = NULL;
}

void pending_window_push(void) {
  if (s_window) return;
  s_sending = false;
  reload_items();
  s_window = window_create();
  window_set_window_handlers(s_window, (WindowHandlers){ .load = load, .unload = unload });
  window_stack_push(s_window, true);
}

void pending_window_refresh(void) {
  if (!s_window) return;
  int before = s_count;
  reload_items();
  // A class went through, or a send failed: either way the attempt is over.
  if (s_count != before || comm_last_send_failed()) s_sending = false;
  if (before > 0 && s_count == 0) vibes_short_pulse();
  if (s_menu) menu_layer_reload_data(s_menu);
}

// ---------- start warning ----------
static Window *s_warn_window;
static TextLayer *s_warn_text;
static MenuLayer *s_warn_menu;
static char s_warn_buf[120];
static void (*s_warn_on_start)(void);

static uint16_t warn_rows(MenuLayer *ml, uint16_t section, void *ctx) { return 2; }

static void warn_draw(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  menu_cell_basic_draw(ctx, cell, idx->row == 0 ? "Cancel" : "Start anyway", NULL, NULL);
}

static void warn_deferred_start(void *ctx) {
  if (s_warn_window) window_stack_remove(s_warn_window, false);
  if (s_warn_on_start) s_warn_on_start();
}

static void warn_select(MenuLayer *ml, MenuIndex *idx, void *ctx) {
  if (idx->row == 0) {
    window_stack_pop(true);
    return;
  }
  // Leaving the window from inside its own menu callback is unsafe, so defer it.
  app_timer_register(0, warn_deferred_start, NULL);
}

static void warn_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  GRect b = layer_get_bounds(root);
  int inset = PBL_IF_ROUND_ELSE(b.size.w / 8, 4);
  int top = PBL_IF_ROUND_ELSE(b.size.h / 10, 0);
  s_warn_text = text_layer_create(GRect(inset, top, b.size.w - inset * 2, b.size.h));
  text_layer_set_font(s_warn_text, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD));
  text_layer_set_text_alignment(s_warn_text, PBL_IF_ROUND_ELSE(GTextAlignmentCenter, GTextAlignmentLeft));
  text_layer_set_text(s_warn_text, s_warn_buf);
  // Shrink the text to what it needs; the two choices get the rest of the screen.
  int text_h = text_layer_get_content_size(s_warn_text).h + 6;
  layer_set_frame(text_layer_get_layer(s_warn_text), GRect(inset, top, b.size.w - inset * 2, text_h));
  layer_add_child(root, text_layer_get_layer(s_warn_text));

  int menu_y = top + text_h;
  s_warn_menu = menu_layer_create(GRect(0, menu_y, b.size.w, b.size.h - menu_y));
  menu_layer_set_callbacks(s_warn_menu, NULL, (MenuLayerCallbacks){
    .get_num_rows = warn_rows, .draw_row = warn_draw, .select_click = warn_select });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_warn_menu, GColorRed, GColorWhite);
#endif
  menu_layer_set_click_config_onto_window(s_warn_menu, w);
  layer_add_child(root, menu_layer_get_layer(s_warn_menu));
}

static void warn_unload(Window *w) {
  menu_layer_destroy(s_warn_menu);
  text_layer_destroy(s_warn_text);
  window_destroy(w);
  s_warn_window = NULL;
}

void start_warning_push(int32_t oldest_session, void (*on_start)(void)) {
  if (s_warn_window) return;
  s_warn_on_start = on_start;
  const char *name = "the oldest class";
  PendingClass items[MAX_SHOWN];
  int n = comm_pending_classes(items, MAX_SHOWN);
  for (int i = 0; i < n; i++) {
    if (items[i].session_id == oldest_session) name = templates_name_for(items[i].tpl_id, items[i].act_type);
  }
  time_t t = oldest_session;
  char when[12];
  strftime(when, sizeof(when), clock_is_24h_style() ? "%H:%M" : "%l:%M%p", localtime(&t));
  snprintf(s_warn_buf, sizeof(s_warn_buf), "Watch full: 2 classes haven't reached the phone. "
           "Starting erases the heart rate of %s (%s).", name, when);
  s_warn_window = window_create();
  window_set_window_handlers(s_warn_window, (WindowHandlers){ .load = warn_load, .unload = warn_unload });
  window_stack_push(s_warn_window, true);
}
