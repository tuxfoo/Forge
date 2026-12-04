// SPDX-License-Identifier: GPL-3.0-or-later

#include "settings.h"

#define PKEY_LAYOUT 7

// Large clock is the default; a layout the user has picked is kept.
static WorkoutLayout s_layout = LAYOUT_LARGE_CLOCK;

void settings_load(void) {
  int32_t v = persist_exists(PKEY_LAYOUT) ? persist_read_int(PKEY_LAYOUT) : LAYOUT_LARGE_CLOCK;
  s_layout = (v >= 0 && v < LAYOUT_COUNT) ? (WorkoutLayout)v : LAYOUT_LARGE_CLOCK;
}

WorkoutLayout settings_layout(void) { return s_layout; }

void settings_set_layout(WorkoutLayout layout) {
  if ((int)layout >= LAYOUT_COUNT) return;
  s_layout = layout;
  persist_write_int(PKEY_LAYOUT, layout);
}

const char *settings_layout_name(WorkoutLayout layout) {
  return layout == LAYOUT_LARGE_CLOCK ? "Large clock" : "Compact";
}
