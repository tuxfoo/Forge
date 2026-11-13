// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>

typedef struct {
  void (*on_finished)(int32_t session_id, int32_t active_secs);   // saved -> show result screen
  void (*on_discarded)(void);
} WorkoutWindowCallbacks;

void workout_window_push(WorkoutWindowCallbacks callbacks);
bool workout_window_is_open(void);
void workout_window_tick(void);                 // once per second from main
void workout_window_set_live(int32_t session_id, int32_t kcal, int32_t avg_hr);
