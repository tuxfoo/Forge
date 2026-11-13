// SPDX-License-Identifier: GPL-3.0-or-later

// Background worker: records heart rate for the whole workout, even when the Forge app is not
// on screen. Writes into the shared HR log (see src/c/hrlog_format.h). Launched by the app at
// start, killed by the app after a final flush at finish.
#include <pebble_worker.h>
#include "../../src/c/hrlog_format.h"

#define FLUSH_EVERY_S     30
#define REASSERT_EVERY_S  60

static int s_buf = -1;
static int32_t s_session = 0;
static int s_max_slots = 0;

static uint8_t s_chunk[HRLOG_CHUNK_SLOTS];
static int s_chunk_idx = -1;
static bool s_dirty = false;
static int s_covered = 0;     // slots elapsed so far (recorded or not)
static uint32_t s_ticks = 0;

static void flush(void) {
  if (s_chunk_idx >= 0 && s_dirty) {
    persist_write_data(PKEY_HRLOG_CHUNK(s_buf, s_chunk_idx), s_chunk, sizeof(s_chunk));
    s_dirty = false;
  }
}

static void load_chunk(int idx) {
  flush();
  memset(s_chunk, 0, sizeof(s_chunk));
  uint32_t key = PKEY_HRLOG_CHUNK(s_buf, idx);
  if (persist_exists(key)) persist_read_data(key, s_chunk, sizeof(s_chunk));
  s_chunk_idx = idx;
}

static void health_handler(HealthEventType event, void *ctx) {}  // required for peek() to work

static void tick(struct tm *t, TimeUnits changed) {
  s_ticks++;
  int32_t now = (int32_t)time(NULL);
  int slot = (now - s_session) / HRLOG_SLOT_SECS;
  if (slot >= 0 && slot < s_max_slots) {
    if (slot + 1 > s_covered) s_covered = slot + 1;
    HealthValue v = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
    if (v < 30 || v > 250) v = health_service_peek_current_value(HealthMetricHeartRateBPM);
    if (v >= 30 && v <= 250) {
      int idx = slot / HRLOG_CHUNK_SLOTS;
      if (idx != s_chunk_idx) load_chunk(idx);
      // Latest reading within the slot wins.
      s_chunk[slot % HRLOG_CHUNK_SLOTS] = (uint8_t)v;
      s_dirty = true;
    }
  }
  if ((s_ticks % FLUSH_EVERY_S) == 0) flush();
  if ((s_ticks % REASSERT_EVERY_S) == 0) health_service_set_heart_rate_sample_period(1);
}

static void app_message(uint16_t type, AppWorkerMessage *data) {
  if (type == WORKER_MSG_FLUSH) {
    flush();
    AppWorkerMessage reply = { .data0 = (uint16_t)s_covered };
    app_worker_send_message(WORKER_MSG_FLUSHED, &reply);
  }
}

int main(void) {
  if (!persist_exists(PKEY_HRLOG_ACTIVE_BUF)) return 0;
  s_buf = persist_read_int(PKEY_HRLOG_ACTIVE_BUF);
  if (s_buf < 0 || s_buf >= HRLOG_BUFFERS) return 0;
  s_session = persist_read_int(PKEY_HRLOG_SESSION(s_buf));
  if (s_session == 0) return 0;
  s_max_slots = hrlog_max_chunks() * HRLOG_CHUNK_SLOTS;

  health_service_events_subscribe(health_handler, NULL);
  health_service_set_heart_rate_sample_period(1);
  app_worker_message_subscribe(app_message);
  tick_timer_service_subscribe(SECOND_UNIT, tick);
  worker_event_loop();

  flush();
  health_service_set_heart_rate_sample_period(0);
  return 0;
}
