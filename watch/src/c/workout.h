// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>
#include "templates.h"

// A workout is just: started, (paused/resumed), finished. No phases or rounds.

bool workout_restore(void);         // true if an in-progress workout was restored
bool workout_is_active(void);
bool workout_is_paused(void);

void workout_start(int template_index);
void workout_toggle_pause(void);
void workout_finish(void);
void workout_discard(void);
void workout_save(void);            // persist (called on deinit)

const Template *workout_template(void);
int32_t workout_session_id(void);
int32_t workout_active_seconds(void);
