// SPDX-License-Identifier: GPL-3.0-or-later

#include "hrlog.h"

#define FLUSH_TIMEOUT_MS 2000

static HrlogFlushedCb s_flush_cb = NULL;
static AppTimer *s_flush_timer = NULL;

int hrlog_buffer_for(int32_t session_id) {
  if (session_id == 0) return -1;
  for (int b = 0; b < HRLOG_BUFFERS; b++) {
    if (persist_exists(PKEY_HRLOG_SESSION(b)) && persist_read_int(PKEY_HRLOG_SESSION(b)) == session_id) return b;
  }
  return -1;
}

static void clear_buffer(int b) {
  for (int i = 0; i < HRLOG_CHUNKS_LARGE; i++) persist_delete(PKEY_HRLOG_CHUNK(b, i));
  persist_delete(PKEY_HRLOG_SESSION(b));
}

static void worker_message(uint16_t type, AppWorkerMessage *data) {
  if (type != WORKER_MSG_FLUSHED) return;
  if (s_flush_timer) {
    app_timer_cancel(s_flush_timer);
    s_flush_timer = NULL;
  }
  HrlogFlushedCb cb = s_flush_cb;
  s_flush_cb = NULL;
  if (cb) cb(data->data0);
}

static void flush_timeout(void *ctx) {
  s_flush_timer = NULL;
  HrlogFlushedCb cb = s_flush_cb;
  s_flush_cb = NULL;
  if (cb) cb(-1);
}

static void subscribe_once(void) {
  static bool subscribed = false;
  if (!subscribed) {
    app_worker_message_subscribe(worker_message);
    subscribed = true;
  }
}

int hrlog_begin(int32_t session_id) {
  // Prefer a free buffer; if both hold un-uploaded classes, overwrite the older one.
  int pick = -1;
  int32_t oldest = INT32_MAX;
  for (int b = 0; b < HRLOG_BUFFERS; b++) {
    int32_t owner = persist_exists(PKEY_HRLOG_SESSION(b)) ? persist_read_int(PKEY_HRLOG_SESSION(b)) : 0;
    if (owner == 0) { pick = b; break; }
    if (owner < oldest) { oldest = owner; pick = b; }
  }
  if (oldest != INT32_MAX && persist_exists(PKEY_HRLOG_SESSION(pick)) && persist_read_int(PKEY_HRLOG_SESSION(pick)) != 0) {
    APP_LOG(APP_LOG_LEVEL_WARNING, "HR log: overwriting un-uploaded session %d", (int)oldest);
  }
  clear_buffer(pick);
  persist_write_int(PKEY_HRLOG_SESSION(pick), session_id);
  persist_write_int(PKEY_HRLOG_ACTIVE_BUF, pick);
  subscribe_once();
  if (app_worker_is_running()) app_worker_kill();
  app_worker_launch();
  return pick;
}

void hrlog_ensure_worker(int32_t session_id) {
  subscribe_once();
  int b = hrlog_buffer_for(session_id);
  if (b < 0) return;
  persist_write_int(PKEY_HRLOG_ACTIVE_BUF, b);
  if (!app_worker_is_running()) app_worker_launch();
}

void hrlog_request_flush(HrlogFlushedCb cb) {
  subscribe_once();
  if (s_flush_cb) {           // a flush is already pending; just replace the callback
    s_flush_cb = cb;
    return;
  }
  s_flush_cb = cb;
  if (!app_worker_is_running()) {
    s_flush_timer = app_timer_register(1, flush_timeout, NULL);
    return;
  }
  AppWorkerMessage msg = { .data0 = 0 };
  app_worker_send_message(WORKER_MSG_FLUSH, &msg);
  s_flush_timer = app_timer_register(FLUSH_TIMEOUT_MS, flush_timeout, NULL);
}

int hrlog_read(int buf, int start_slot, uint8_t *out, int count) {
  if (buf < 0 || buf >= HRLOG_BUFFERS || start_slot < 0) return 0;
  int max_slots = hrlog_max_chunks() * HRLOG_CHUNK_SLOTS;
  if (start_slot + count > max_slots) count = max_slots - start_slot;
  if (count <= 0) return 0;
  static uint8_t chunk[HRLOG_CHUNK_SLOTS];
  int loaded = -1;
  for (int i = 0; i < count; i++) {
    int slot = start_slot + i;
    int idx = slot / HRLOG_CHUNK_SLOTS;
    if (idx != loaded) {
      memset(chunk, 0, sizeof(chunk));
      uint32_t key = PKEY_HRLOG_CHUNK(buf, idx);
      if (persist_exists(key)) persist_read_data(key, chunk, sizeof(chunk));
      loaded = idx;
    }
    out[i] = chunk[slot % HRLOG_CHUNK_SLOTS];
  }
  return count;
}

#if defined(PBL_HEALTH)
// Fill empty slots from the firmware's own per-minute HR history (covers worker gaps,
// e.g. after a watch reboot). Only empty slots are touched.
static void fill_from_minute_history(int buf, int32_t start_ts, int32_t end_ts) {
  static uint8_t chunk[HRLOG_CHUNK_SLOTS];
  int total_slots = (end_ts - start_ts) / HRLOG_SLOT_SECS + 1;
  int max_slots = hrlog_max_chunks() * HRLOG_CHUNK_SLOTS;
  if (total_slots > max_slots) total_slots = max_slots;
  int chunks = (total_slots + HRLOG_CHUNK_SLOTS - 1) / HRLOG_CHUNK_SLOTS;

  HealthMinuteData minutes[30];
  for (int c = 0; c < chunks; c++) {
    uint32_t key = PKEY_HRLOG_CHUNK(buf, c);
    memset(chunk, 0, sizeof(chunk));
    if (persist_exists(key)) persist_read_data(key, chunk, sizeof(chunk));
    bool changed = false;
    time_t from = start_ts + c * HRLOG_CHUNK_SLOTS * HRLOG_SLOT_SECS;
    time_t chunk_end = from + HRLOG_CHUNK_SLOTS * HRLOG_SLOT_SECS;
    if (chunk_end > end_ts) chunk_end = end_ts;
    while (from < chunk_end) {
      time_t s = from, e = chunk_end;
      uint32_t n = health_service_get_minute_history(minutes, ARRAY_LENGTH(minutes), &s, &e);
      if (n == 0) break;
      for (uint32_t m = 0; m < n; m++) {
        uint8_t bpm = minutes[m].heart_rate_bpm;
        if (minutes[m].is_invalid || bpm < 30) continue;
        time_t mt = s + (time_t)m * SECONDS_PER_MINUTE;
        for (int k = 0; k < SECONDS_PER_MINUTE / HRLOG_SLOT_SECS; k++) {
          int slot = (int)((mt + k * HRLOG_SLOT_SECS - start_ts) / HRLOG_SLOT_SECS) - c * HRLOG_CHUNK_SLOTS;
          if (slot >= 0 && slot < HRLOG_CHUNK_SLOTS && chunk[slot] == 0) {
            chunk[slot] = bpm;
            changed = true;
          }
        }
      }
      time_t next = s + (time_t)n * SECONDS_PER_MINUTE;
      if (next <= from) break;
      from = next;
    }
    if (changed) persist_write_data(key, chunk, sizeof(chunk));
  }
}
#endif

void hrlog_end(int32_t session_id, int32_t end_ts) {
  if (app_worker_is_running()) app_worker_kill();
#if defined(PBL_HEALTH)
  health_service_set_heart_rate_sample_period(0);   // in case the worker could not reset it
#endif
  int b = hrlog_buffer_for(session_id);
#if defined(PBL_HEALTH)
  if (b >= 0) fill_from_minute_history(b, session_id, end_ts);
#endif
  persist_delete(PKEY_HRLOG_ACTIVE_BUF);
}

void hrlog_release(int32_t session_id) {
  int b = hrlog_buffer_for(session_id);
  if (b >= 0) clear_buffer(b);
}

static int32_t owner_of(int b) {
  return persist_exists(PKEY_HRLOG_SESSION(b)) ? persist_read_int(PKEY_HRLOG_SESSION(b)) : 0;
}

int hrlog_free_buffers(void) {
  int n = 0;
  for (int b = 0; b < HRLOG_BUFFERS; b++) if (owner_of(b) == 0) n++;
  return n;
}

int32_t hrlog_oldest_session(void) {
  int32_t oldest = 0;
  for (int b = 0; b < HRLOG_BUFFERS; b++) {
    int32_t o = owner_of(b);
    if (o == 0) return 0;
    if (oldest == 0 || o < oldest) oldest = o;
  }
  return oldest;
}

void hrlog_release_orphans(bool (*keep)(int32_t session_id)) {
  for (int b = 0; b < HRLOG_BUFFERS; b++) {
    int32_t o = owner_of(b);
    if (o != 0 && !keep(o)) {
      APP_LOG(APP_LOG_LEVEL_INFO, "HR log: freeing buffer %d of finished session %d", b, (int)o);
      clear_buffer(b);
    }
  }
}
