// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>
#include "hrlog_format.h"

// App-side control of the HR log and the background worker that fills it.

// Claim a buffer for a new session and start the worker. Returns the buffer index.
int hrlog_begin(int32_t session_id);
// Make sure the worker is recording (after the app was reopened mid-workout).
void hrlog_ensure_worker(int32_t session_id);
// Ask the worker to flush; `cb` gets the number of slots covered (or -1 on timeout).
typedef void (*HrlogFlushedCb)(int32_t covered_slots);
void hrlog_request_flush(HrlogFlushedCb cb);
// Stop the worker and fill gaps from the firmware's per-minute HR history.
void hrlog_end(int32_t session_id, int32_t end_ts);

int hrlog_buffer_for(int32_t session_id);       // -1 if none
int hrlog_read(int buf, int start_slot, uint8_t *out, int count);   // returns slots read
void hrlog_release(int32_t session_id);          // phone has everything: free the buffer

// Buffers not holding a class. 0 means starting a class overwrites hrlog_oldest_session().
int hrlog_free_buffers(void);
int32_t hrlog_oldest_session(void);              // 0 if a buffer is free
// Free buffers whose session `keep` says is no longer needed (e.g. left over after a crash).
void hrlog_release_orphans(bool (*keep)(int32_t session_id));
