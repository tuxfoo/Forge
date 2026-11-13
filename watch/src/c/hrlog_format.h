// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
// Heart-rate log shared by the app and the background worker (worker_src includes this file).
//
// One byte per 5-second slot since the workout started (0 = no reading), in chunks of
// 240 slots (20 minutes) stored under separate persist keys. Two buffers exist so a new
// class can start while the previous one is still waiting to upload to the phone.

#define HRLOG_SLOT_SECS      5
#define HRLOG_CHUNK_SLOTS    240
#define HRLOG_BUFFERS        2
#define HRLOG_CHUNKS_LARGE   18     // 6 h when storage allows (current firmware: 1 MB)
#define HRLOG_CHUNKS_SMALL   6      // 2 h on firmware with the classic 4 KB limit
#define HRLOG_KEY_STRIDE     20

#define PKEY_HRLOG_ACTIVE_BUF   89                  // buffer the worker should record into
#define PKEY_HRLOG_SESSION(b)   (90 + (b))          // int32 session id owning buffer b, 0/absent = free
#define PKEY_HRLOG_CHUNK(b, i)  (100 + (b) * HRLOG_KEY_STRIDE + (i))

// app <-> worker messages (AppWorkerMessage.data0 carries the value)
#define WORKER_MSG_FLUSH     1      // app -> worker: write the current chunk now
#define WORKER_MSG_FLUSHED   2      // worker -> app: data0 = number of slots covered so far

static inline int hrlog_max_chunks(void) {
  return persist_get_max_size() >= 32768 ? HRLOG_CHUNKS_LARGE : HRLOG_CHUNKS_SMALL;
}
