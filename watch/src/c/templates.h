// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <pebble.h>

// "Classes": the list of workouts shown on the watch (name + activity type).
#define MAX_TEMPLATES    16
#define TPL_NAME_LEN     21
#define TPL_WIRE_LEN     64

typedef struct {
  int32_t id;
  uint8_t type;       // ACT_*
  char name[TPL_NAME_LEN];
} Template;

// Wire / storage format: "id|type|name"
bool template_parse(const char *wire, Template *out);

void templates_load(void);
int templates_count(void);
const Template *templates_get(int index);
// Name of the class with this id, or the activity type name if it is no longer in the list.
const char *templates_name_for(int32_t id, uint8_t type);

// Receiving a fresh list from the phone.
void templates_begin_update(int count);
void templates_set_item(int index, const char *wire);
void templates_end_update(void);

const char *activity_name(uint8_t type);
