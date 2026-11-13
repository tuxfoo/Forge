// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>

typedef struct {
  void (*on_templates_updated)(void);
  void (*on_live)(int32_t session_id, int32_t kcal, int32_t avg_hr);
  void (*on_result)(int32_t session_id, int32_t kcal, const char *msg);
  void (*on_connection)(bool phone_seen);
  void (*on_finish_acked)(int32_t session_id);   // phone has stored everything for this session
  void (*on_queue_changed)(void);                // something was queued or delivered
} CommCallbacks;

void comm_init(CommCallbacks callbacks);
void comm_deinit(void);

// Reliable: queued, persisted across app restarts, retried until the phone acks.
void comm_send_start(int32_t session_id, time_t ts, int32_t tpl_id, uint8_t act_type);
void comm_send_pause(int32_t session_id, time_t ts);
void comm_send_resume(int32_t session_id, time_t ts, int32_t paused_secs);
// Uploads the whole HR log (buffer `buf`, `total_slots` slots), then sends FINISH.
void comm_send_finish(int32_t session_id, time_t ts, int32_t paused_secs, int32_t tpl_id, uint8_t act_type,
                      int buf, int total_slots);
void comm_send_discard(int32_t session_id, time_t ts);

// Best effort (live view only; the full log is uploaded at finish).
void comm_send_hello(void);
void comm_send_hr_live(int32_t session_id, int buf, int from_slot, int to_slot);

bool comm_phone_seen(void);
bool comm_has_pending(void);
bool comm_last_send_failed(void);

// Finished classes the phone hasn't confirmed yet, oldest first.
typedef struct {
  int32_t session_id;    // == start time
  int32_t end_ts;
  int32_t paused_secs;
  int32_t tpl_id;
  uint8_t act_type;
} PendingClass;
int comm_pending_classes(PendingClass *out, int max);
bool comm_session_queued(int32_t session_id);   // any queued message for this session
void comm_send_now(void);                        // retry immediately instead of waiting for backoff
