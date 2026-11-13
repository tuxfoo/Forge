// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
// Wire protocol shared with the Android companion (see android/.../pebble/Protocol.kt).
// Keep the numeric values in sync with package.json "messageKeys" and Protocol.kt.

// ---- Commands: watch -> phone ----
#define CMD_HELLO        1   // watch app opened; phone replies with the class list (+ live data)
#define CMD_START        2   // SESSION_ID, TS, TPL_ID, ACT_TYPE
#define CMD_PAUSE        3   // SESSION_ID, TS
#define CMD_RESUME       4   // SESSION_ID, TS, PAUSED_SECS
// 5 reserved (was PHASE)
#define CMD_FINISH       6   // SESSION_ID, TS, PAUSED_SECS
#define CMD_DISCARD      7   // SESSION_ID, TS
#define CMD_HR           8   // SESSION_ID, HR_SLOT, HR_BATCH (1 byte bpm per 5 s slot from HR_SLOT, 0 = none)

// ---- Commands: phone -> watch ----
#define CMD_TPL_BEGIN    20  // TPL_COUNT
#define CMD_TPL_ITEM     21  // TPL_INDEX, TPL_DATA
#define CMD_TPL_END      22  // TPL_COUNT
#define CMD_LIVE         23  // SESSION_ID, KCAL, AVG_HR
#define CMD_RESULT       24  // SESSION_ID, KCAL, MSG

// ---- Activity types (mapped to Health Connect exercise types on the phone) ----
#define ACT_HIIT         0
#define ACT_STRENGTH     1
#define ACT_YOGA         2
#define ACT_PILATES      3
#define ACT_CALISTHENICS 4
#define ACT_STRETCHING   5
#define ACT_OTHER        6
#define ACT_SPIN         7
#define ACT_DANCE        8
#define ACT_COUNT        9

