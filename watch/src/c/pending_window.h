// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>

// "Waiting to sync": finished classes the phone hasn't confirmed yet, with Send now.
void pending_window_push(void);
void pending_window_refresh(void);      // call when the queue or connection changes

// Shown before starting a class when the watch has no free HR log: starting would erase the
// heart rate of the oldest unsent class. `on_start` runs if the user chooses to start anyway.
void start_warning_push(int32_t oldest_session, void (*on_start)(void));

// "Tue 9:13 · 45 min" for a pending class.
void pending_format_when(int32_t start_ts, int32_t active_secs, char *buf, size_t len);
