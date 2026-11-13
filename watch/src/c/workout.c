// SPDX-License-Identifier: GPL-3.0-or-later

#include "workout.h"
#include "protocol.h"
#include "comm.h"
#include "hrlog.h"

#define PKEY_WORKOUT_STATE 4
#define STATE_VERSION      3

typedef struct {
  uint8_t version;
  uint8_t active;
  uint8_t paused;
  uint8_t finishing;       // finish requested; HR log upload not queued yet
  int32_t session_id;      // == start timestamp
  int32_t pause_started;
  int32_t paused_total;
  int32_t end_ts;
  Template tpl;
} WorkoutState;

_Static_assert(sizeof(WorkoutState) <= PERSIST_DATA_MAX_LENGTH, "workout state must fit in one persist key");

static WorkoutState s_state;

bool workout_is_active(void) { return s_state.active; }
bool workout_is_paused(void) { return s_state.active && s_state.paused; }
const Template *workout_template(void) { return s_state.active ? &s_state.tpl : NULL; }
int32_t workout_session_id(void) { return s_state.session_id; }

int32_t workout_active_seconds(void) {
  if (!s_state.active) return 0;
  int32_t now = (int32_t)time(NULL);
  int32_t paused = s_state.paused_total + (s_state.paused ? (now - s_state.pause_started) : 0);
  int32_t active = now - s_state.session_id - paused;
  return active < 0 ? 0 : active;
}

void workout_save(void) {
  if (s_state.active || s_state.finishing) persist_write_data(PKEY_WORKOUT_STATE, &s_state, sizeof(s_state));
  else persist_delete(PKEY_WORKOUT_STATE);
}

// Second half of finishing: the worker has flushed (or timed out), so stop it, fill gaps from
// the firmware's minute history and queue the full upload followed by FINISH.
static void complete_finish(int32_t covered_slots) {
  if (!s_state.finishing) return;
  int32_t session = s_state.session_id;
  int32_t end_ts = s_state.end_ts;
  hrlog_end(session, end_ts);
  int buf = hrlog_buffer_for(session);
  int total_slots = (end_ts - session) / HRLOG_SLOT_SECS + 1;
  int max_slots = hrlog_max_chunks() * HRLOG_CHUNK_SLOTS;
  if (total_slots > max_slots) total_slots = max_slots;
  comm_send_finish(session, end_ts, s_state.paused_total, s_state.tpl.id, s_state.tpl.type, buf, total_slots);
  s_state.finishing = 0;
  workout_save();
}

bool workout_restore(void) {
  memset(&s_state, 0, sizeof(s_state));
  if (!persist_exists(PKEY_WORKOUT_STATE)) return false;
  persist_read_data(PKEY_WORKOUT_STATE, &s_state, sizeof(s_state));
  if (s_state.version != STATE_VERSION) {
    memset(&s_state, 0, sizeof(s_state));
    persist_delete(PKEY_WORKOUT_STATE);
    return false;
  }
  if (s_state.finishing) {
    // The app was closed during the finish handshake: complete it now.
    complete_finish(-1);
    return false;
  }
  if (!s_state.active) return false;
  hrlog_ensure_worker(s_state.session_id);
  return true;
}

void workout_start(int template_index) {
  const Template *t = templates_get(template_index);
  if (!t) return;
  memset(&s_state, 0, sizeof(s_state));
  s_state.version = STATE_VERSION;
  s_state.active = 1;
  s_state.session_id = (int32_t)time(NULL);
  memcpy(&s_state.tpl, t, sizeof(Template));
  workout_save();
  hrlog_begin(s_state.session_id);
  comm_send_start(s_state.session_id, s_state.session_id, t->id, t->type);
}

void workout_toggle_pause(void) {
  if (!s_state.active) return;
  int32_t now = (int32_t)time(NULL);
  if (s_state.paused) {
    s_state.paused_total += now - s_state.pause_started;
    s_state.paused = 0;
    comm_send_resume(s_state.session_id, now, s_state.paused_total);
  } else {
    s_state.paused = 1;
    s_state.pause_started = now;
    comm_send_pause(s_state.session_id, now);
  }
  workout_save();
}

void workout_finish(void) {
  if (!s_state.active) return;
  int32_t now = (int32_t)time(NULL);
  if (s_state.paused) {
    s_state.paused_total += now - s_state.pause_started;
    s_state.paused = 0;
  }
  s_state.active = 0;
  s_state.finishing = 1;
  s_state.end_ts = now;
  workout_save();
  hrlog_request_flush(complete_finish);
}

void workout_discard(void) {
  if (!s_state.active) return;
  int32_t session = s_state.session_id;
  if (app_worker_is_running()) app_worker_kill();
  hrlog_release(session);
  persist_delete(PKEY_HRLOG_ACTIVE_BUF);
  comm_send_discard(session, time(NULL));
  s_state.active = 0;
  workout_save();
}
