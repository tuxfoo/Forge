// SPDX-License-Identifier: GPL-3.0-or-later

#include "comm.h"
#include "protocol.h"
#include "templates.h"
#include "hrlog.h"

#define PKEY_EVENT_QUEUE_OLD 3   // previous queue layout; discarded on upgrade
#define PKEY_EVENT_QUEUE 6

#define QUEUE_CAP        14
#define RETRY_MIN_MS     2000
#define RETRY_MAX_MS     60000
#define HR_CHUNK_SLOTS   200   // slots (bytes) per HR message

typedef struct __attribute__((__packed__)) {
  uint8_t cmd;
  uint8_t act_type;    // START/FINISH: activity type
  uint8_t buf;         // HR upload: log buffer index
  uint8_t _pad;
  int32_t session_id;
  int32_t ts;          // event time; HR upload: total slots
  int32_t a;           // START: class id; RESUME/FINISH: paused secs; HR upload: next slot to send
  int16_t tpl_id;      // FINISH: class id (lets the phone rebuild a session it lost)
} QueuedEvent;

typedef struct __attribute__((__packed__)) {
  uint8_t count;
  QueuedEvent items[QUEUE_CAP];
} EventQueue;

_Static_assert(sizeof(EventQueue) <= PERSIST_DATA_MAX_LENGTH, "event queue must fit in one persist key");

static CommCallbacks s_cb;
static EventQueue s_queue;
static bool s_in_flight = false;
static bool s_in_flight_is_event = false;
static int s_in_flight_hr_slots = 0;     // slots in the in-flight HR upload chunk
static AppTimer *s_retry_timer = NULL;
static uint32_t s_retry_ms = RETRY_MIN_MS;    // backs off while the phone is unreachable
static bool s_phone_seen = false;
static bool s_last_failed = false;

static void pump(void);

static void persist_queue(void) {
  if (s_queue.count == 0) persist_delete(PKEY_EVENT_QUEUE);
  else persist_write_data(PKEY_EVENT_QUEUE, &s_queue, sizeof(s_queue));
}

static void restore_queue(void) {
  memset(&s_queue, 0, sizeof(s_queue));
  persist_delete(PKEY_EVENT_QUEUE_OLD);
  if (persist_exists(PKEY_EVENT_QUEUE)) {
    persist_read_data(PKEY_EVENT_QUEUE, &s_queue, sizeof(s_queue));
    if (s_queue.count > QUEUE_CAP) s_queue.count = 0;
  }
}

static void enqueue(QueuedEvent ev) {
  if (s_queue.count >= QUEUE_CAP) {
    // Make room by dropping the oldest PAUSE/RESUME (never START, FINISH or HR uploads).
    int drop = -1;
    for (int i = (s_in_flight && s_in_flight_is_event) ? 1 : 0; i < s_queue.count; i++) {
      uint8_t c = s_queue.items[i].cmd;
      if (c == CMD_PAUSE || c == CMD_RESUME) { drop = i; break; }
    }
    if (drop < 0) {
      APP_LOG(APP_LOG_LEVEL_ERROR, "event queue full, dropping cmd %d", ev.cmd);
      return;
    }
    memmove(&s_queue.items[drop], &s_queue.items[drop + 1], (s_queue.count - drop - 1) * sizeof(QueuedEvent));
    s_queue.count--;
  }
  s_queue.items[s_queue.count++] = ev;
  persist_queue();
  if (s_cb.on_queue_changed) s_cb.on_queue_changed();
  pump();
}

static void retry_cb(void *ctx) {
  s_retry_timer = NULL;
  pump();
}

static void schedule_retry(void) {
  if (s_retry_timer) return;
  s_retry_timer = app_timer_register(s_retry_ms, retry_cb, NULL);
  s_retry_ms *= 2;
  if (s_retry_ms > RETRY_MAX_MS) s_retry_ms = RETRY_MAX_MS;
}

static void write_hr(DictionaryIterator *it, int32_t session_id, int buf, int from, int count) {
  static uint8_t bytes[HR_CHUNK_SLOTS];
  if (count > HR_CHUNK_SLOTS) count = HR_CHUNK_SLOTS;
  int n = hrlog_read(buf, from, bytes, count);
  dict_write_int32(it, MESSAGE_KEY_CMD, CMD_HR);
  dict_write_int32(it, MESSAGE_KEY_SESSION_ID, session_id);
  dict_write_int32(it, MESSAGE_KEY_HR_SLOT, from);
  if (n > 0) dict_write_data(it, MESSAGE_KEY_HR_BATCH, bytes, n);
}

// Returns the number of HR slots carried (0 for normal events), or -1 if it could not be sent.
static int send_event(const QueuedEvent *ev) {
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) return -1;
  int hr_slots = 0;
  if (ev->cmd == CMD_HR) {
    hr_slots = ev->ts - ev->a;
    if (hr_slots > HR_CHUNK_SLOTS) hr_slots = HR_CHUNK_SLOTS;
    if (hr_slots < 0) hr_slots = 0;
    write_hr(it, ev->session_id, ev->buf, ev->a, hr_slots);
  } else {
    dict_write_int32(it, MESSAGE_KEY_CMD, ev->cmd);
    dict_write_int32(it, MESSAGE_KEY_SESSION_ID, ev->session_id);
    dict_write_int32(it, MESSAGE_KEY_TS, ev->ts);
    switch (ev->cmd) {
      case CMD_START:
        dict_write_int32(it, MESSAGE_KEY_TPL_ID, ev->a);
        dict_write_int32(it, MESSAGE_KEY_ACT_TYPE, ev->act_type);
        break;
      case CMD_FINISH:
        dict_write_int32(it, MESSAGE_KEY_TPL_ID, ev->tpl_id);
        dict_write_int32(it, MESSAGE_KEY_ACT_TYPE, ev->act_type);
        dict_write_int32(it, MESSAGE_KEY_PAUSED_SECS, ev->a);
        break;
      case CMD_RESUME:
        dict_write_int32(it, MESSAGE_KEY_PAUSED_SECS, ev->a);
        break;
      default:
        break;
    }
  }
  return app_message_outbox_send() == APP_MSG_OK ? hr_slots : -1;
}

// An HR upload whose log buffer now belongs to another session must not be sent: it would
// attach that session's heart rate to this one. (Only happens if the buffer was overwritten.)
static void drop_stale_hr_head(void) {
  bool dropped = false;
  while (s_queue.count > 0 && s_queue.items[0].cmd == CMD_HR &&
         hrlog_buffer_for(s_queue.items[0].session_id) != s_queue.items[0].buf) {
    APP_LOG(APP_LOG_LEVEL_WARNING, "dropping HR upload of session %d: log was overwritten",
            (int)s_queue.items[0].session_id);
    memmove(&s_queue.items[0], &s_queue.items[1], (s_queue.count - 1) * sizeof(QueuedEvent));
    s_queue.count--;
    dropped = true;
  }
  if (dropped) persist_queue();
}

static void pump(void) {
  if (s_in_flight) return;
  drop_stale_hr_head();
  if (s_queue.count == 0) return;
  int r = send_event(&s_queue.items[0]);
  if (r >= 0) {
    s_in_flight = true;
    s_in_flight_is_event = true;
    s_in_flight_hr_slots = r;
  } else {
    schedule_retry();
  }
}

static void outbox_sent(DictionaryIterator *it, void *ctx) {
  s_retry_ms = RETRY_MIN_MS;
  s_last_failed = false;
  bool was_seen = s_phone_seen;
  s_phone_seen = true;
  if (!was_seen && s_cb.on_connection) s_cb.on_connection(true);

  if (s_in_flight_is_event && s_queue.count > 0) {
    QueuedEvent *head = &s_queue.items[0];
    bool pop = true;
    if (head->cmd == CMD_HR) {
      head->a += s_in_flight_hr_slots;
      pop = head->a >= head->ts;      // all chunks delivered?
    }
    if (pop) {
      QueuedEvent done = *head;
      memmove(&s_queue.items[0], &s_queue.items[1], (s_queue.count - 1) * sizeof(QueuedEvent));
      s_queue.count--;
      persist_queue();
      // The phone acks FINISH only after storing the session, so the HR log can go.
      if (done.cmd == CMD_FINISH && s_cb.on_finish_acked) s_cb.on_finish_acked(done.session_id);
      if (s_cb.on_queue_changed) s_cb.on_queue_changed();
    } else {
      persist_queue();
    }
  }
  s_in_flight = false;
  s_in_flight_hr_slots = 0;
  pump();
}

static void outbox_failed(DictionaryIterator *it, AppMessageResult reason, void *ctx) {
  APP_LOG(APP_LOG_LEVEL_DEBUG, "outbox failed: %d", (int)reason);
  s_in_flight = false;
  s_in_flight_hr_slots = 0;
  s_last_failed = true;
  if (s_cb.on_queue_changed) s_cb.on_queue_changed();   // lets the pending list show the failure
  if (s_cb.on_connection && s_phone_seen) {
    s_phone_seen = false;
    s_cb.on_connection(false);
  }
  schedule_retry();
}

static int32_t tuple_int(Tuple *t) {
  if (!t) return 0;
  if (t->type == TUPLE_CSTRING) return atoi(t->value->cstring);
  bool is_signed = (t->type == TUPLE_INT);
  switch (t->length) {
    case 1: return is_signed ? t->value->int8 : t->value->uint8;
    case 2: return is_signed ? t->value->int16 : t->value->uint16;
    case 4: return is_signed ? t->value->int32 : (int32_t)t->value->uint32;
    default: return 0;
  }
}

static void inbox_received(DictionaryIterator *it, void *ctx) {
  bool was_seen = s_phone_seen;
  s_phone_seen = true;
  if (!was_seen && s_cb.on_connection) s_cb.on_connection(true);

  Tuple *cmd_t = dict_find(it, MESSAGE_KEY_CMD);
  if (cmd_t) {
    switch (tuple_int(cmd_t)) {
      case CMD_TPL_BEGIN:
        templates_begin_update(tuple_int(dict_find(it, MESSAGE_KEY_TPL_COUNT)));
        break;
      case CMD_TPL_ITEM: {
        Tuple *d = dict_find(it, MESSAGE_KEY_TPL_DATA);
        if (d && d->type == TUPLE_CSTRING) {
          templates_set_item(tuple_int(dict_find(it, MESSAGE_KEY_TPL_INDEX)), d->value->cstring);
        }
        break;
      }
      case CMD_TPL_END:
        templates_end_update();
        if (s_cb.on_templates_updated) s_cb.on_templates_updated();
        break;
      case CMD_LIVE:
        if (s_cb.on_live) {
          s_cb.on_live(tuple_int(dict_find(it, MESSAGE_KEY_SESSION_ID)),
                       tuple_int(dict_find(it, MESSAGE_KEY_KCAL)),
                       tuple_int(dict_find(it, MESSAGE_KEY_AVG_HR)));
        }
        break;
      case CMD_RESULT: {
        Tuple *m = dict_find(it, MESSAGE_KEY_MSG);
        if (s_cb.on_result) {
          s_cb.on_result(tuple_int(dict_find(it, MESSAGE_KEY_SESSION_ID)),
                         tuple_int(dict_find(it, MESSAGE_KEY_KCAL)),
                         (m && m->type == TUPLE_CSTRING) ? m->value->cstring : "");
        }
        break;
      }
      default:
        break;
    }
  }
  // The phone is reachable again: resume anything that was waiting.
  s_retry_ms = RETRY_MIN_MS;
  if (s_retry_timer) {
    app_timer_cancel(s_retry_timer);
    s_retry_timer = NULL;
  }
  pump();
}

void comm_init(CommCallbacks callbacks) {
  s_cb = callbacks;
  restore_queue();
  app_message_register_inbox_received(inbox_received);
  app_message_register_outbox_sent(outbox_sent);
  app_message_register_outbox_failed(outbox_failed);
  uint32_t in_size = app_message_inbox_size_maximum();
  uint32_t out_size = app_message_outbox_size_maximum();
  if (in_size > 1024) in_size = 1024;
  if (out_size > 512) out_size = 512;
  app_message_open(in_size, out_size);
  pump();
}

void comm_deinit(void) {
  if (s_retry_timer) {
    app_timer_cancel(s_retry_timer);
    s_retry_timer = NULL;
  }
  persist_queue();
}

static QueuedEvent make_event(uint8_t cmd, int32_t session_id, int32_t ts) {
  QueuedEvent ev;
  memset(&ev, 0, sizeof(ev));
  ev.cmd = cmd;
  ev.session_id = session_id;
  ev.ts = ts;
  return ev;
}

void comm_send_start(int32_t session_id, time_t ts, int32_t tpl_id, uint8_t act_type) {
  QueuedEvent ev = make_event(CMD_START, session_id, (int32_t)ts);
  ev.a = tpl_id;
  ev.act_type = act_type;
  enqueue(ev);
}

void comm_send_pause(int32_t session_id, time_t ts) {
  enqueue(make_event(CMD_PAUSE, session_id, (int32_t)ts));
}

void comm_send_resume(int32_t session_id, time_t ts, int32_t paused_secs) {
  QueuedEvent ev = make_event(CMD_RESUME, session_id, (int32_t)ts);
  ev.a = paused_secs;
  enqueue(ev);
}

void comm_send_finish(int32_t session_id, time_t ts, int32_t paused_secs, int32_t tpl_id, uint8_t act_type,
                      int buf, int total_slots) {
  // Full HR log first, so the phone has everything when FINISH arrives.
  if (buf >= 0 && total_slots > 0) {
    QueuedEvent up = make_event(CMD_HR, session_id, total_slots);
    up.buf = (uint8_t)buf;
    up.a = 0;
    enqueue(up);
  }
  QueuedEvent ev = make_event(CMD_FINISH, session_id, (int32_t)ts);
  ev.a = paused_secs;
  ev.tpl_id = (int16_t)tpl_id;
  ev.act_type = act_type;
  enqueue(ev);
}

void comm_send_discard(int32_t session_id, time_t ts) {
  enqueue(make_event(CMD_DISCARD, session_id, (int32_t)ts));
}

void comm_send_hello(void) {
  if (s_in_flight) return;
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) return;
  dict_write_int32(it, MESSAGE_KEY_CMD, CMD_HELLO);
  if (app_message_outbox_send() == APP_MSG_OK) {
    s_in_flight = true;
    s_in_flight_is_event = false;
  }
}

void comm_send_hr_live(int32_t session_id, int buf, int from_slot, int to_slot) {
  // Never delay reliable events for the live view.
  if (s_in_flight || s_queue.count > 0 || to_slot <= from_slot || buf < 0) return;
  if (to_slot - from_slot > HR_CHUNK_SLOTS) from_slot = to_slot - HR_CHUNK_SLOTS;
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) return;
  write_hr(it, session_id, buf, from_slot, to_slot - from_slot);
  if (app_message_outbox_send() == APP_MSG_OK) {
    s_in_flight = true;
    s_in_flight_is_event = false;
  }
}

bool comm_phone_seen(void) { return s_phone_seen; }
bool comm_has_pending(void) { return s_queue.count > 0; }
bool comm_last_send_failed(void) { return s_last_failed; }

int comm_pending_classes(PendingClass *out, int max) {
  int n = 0;
  for (int i = 0; i < s_queue.count && n < max; i++) {
    const QueuedEvent *e = &s_queue.items[i];
    if (e->cmd != CMD_FINISH) continue;
    out[n++] = (PendingClass){ .session_id = e->session_id, .end_ts = e->ts, .paused_secs = e->a,
                               .tpl_id = e->tpl_id, .act_type = e->act_type };
  }
  return n;
}

bool comm_session_queued(int32_t session_id) {
  for (int i = 0; i < s_queue.count; i++) {
    if (s_queue.items[i].session_id == session_id) return true;
  }
  return false;
}

void comm_send_now(void) {
  s_retry_ms = RETRY_MIN_MS;
  if (s_retry_timer) {
    app_timer_cancel(s_retry_timer);
    s_retry_timer = NULL;
  }
  pump();
}
