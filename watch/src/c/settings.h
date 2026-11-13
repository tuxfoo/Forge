// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>

// Watch-side settings, stored on the watch.
typedef enum {
  LAYOUT_COMPACT = 0,     // original workout screen
  LAYOUT_LARGE_CLOCK = 1, // same, with a much larger time of day
  LAYOUT_COUNT
} WorkoutLayout;

void settings_load(void);
WorkoutLayout settings_layout(void);
void settings_set_layout(WorkoutLayout layout);
const char *settings_layout_name(WorkoutLayout layout);
