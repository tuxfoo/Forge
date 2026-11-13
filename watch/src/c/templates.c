// SPDX-License-Identifier: GPL-3.0-or-later

#include "templates.h"
#include "protocol.h"

#define PKEY_TPL_COUNT 1
#define PKEY_TPL_BASE  10   // 10..25

// Built-in list so the watch works before the first phone sync.
// Negative ids never collide with phone-assigned ids.
static const char *const DEFAULT_TEMPLATES[] = {
  "-1|0|HIIT",
  "-2|1|Strength / Circuit",
  "-3|7|Spin",
  "-4|8|Dance",
  "-5|2|Yoga",
  "-6|3|Pilates",
  "-7|5|Stretching",
  "-8|6|Other workout",
};

static Template s_templates[MAX_TEMPLATES];
static char s_wire[MAX_TEMPLATES][TPL_WIRE_LEN];
static int s_count = 0;

static int s_pending_count = -1;
static bool s_pending_received[MAX_TEMPLATES];

static const char *const ACT_NAMES[ACT_COUNT] = {
  "HIIT", "Strength", "Yoga", "Pilates", "Calisthenics", "Stretching", "Workout", "Spin", "Dance"
};

const char *activity_name(uint8_t type) {
  return type < ACT_COUNT ? ACT_NAMES[type] : ACT_NAMES[ACT_OTHER];
}

static void take_field(const char **p, char delim, char *out, size_t out_len) {
  size_t i = 0;
  while (**p && **p != delim) {
    if (out && i + 1 < out_len) out[i++] = **p;
    (*p)++;
  }
  if (out && out_len) out[i] = '\0';
  if (**p == delim) (*p)++;
}

bool template_parse(const char *wire, Template *out) {
  if (!wire || !out) return false;
  memset(out, 0, sizeof(*out));
  const char *p = wire;
  char buf[12];
  take_field(&p, '|', buf, sizeof(buf));
  out->id = (int32_t)atoi(buf);
  take_field(&p, '|', buf, sizeof(buf));
  int type = atoi(buf);
  out->type = (type >= 0 && type < ACT_COUNT) ? (uint8_t)type : ACT_OTHER;
  take_field(&p, '|', out->name, sizeof(out->name));
  if (!out->name[0]) strncpy(out->name, activity_name(out->type), TPL_NAME_LEN - 1);
  return true;
}

static void store_wire(int index, const char *wire) {
  strncpy(s_wire[index], wire, TPL_WIRE_LEN - 1);
  s_wire[index][TPL_WIRE_LEN - 1] = '\0';
  template_parse(s_wire[index], &s_templates[index]);
}

void templates_load(void) {
  s_count = 0;
  int stored = persist_exists(PKEY_TPL_COUNT) ? persist_read_int(PKEY_TPL_COUNT) : 0;
  if (stored > MAX_TEMPLATES) stored = MAX_TEMPLATES;
  for (int i = 0; i < stored; i++) {
    char buf[TPL_WIRE_LEN];
    if (persist_read_string(PKEY_TPL_BASE + i, buf, sizeof(buf)) > 0) store_wire(s_count++, buf);
  }
  if (s_count == 0) {
    for (unsigned i = 0; i < ARRAY_LENGTH(DEFAULT_TEMPLATES) && s_count < MAX_TEMPLATES; i++) {
      store_wire(s_count++, DEFAULT_TEMPLATES[i]);
    }
  }
}

int templates_count(void) { return s_count; }

const Template *templates_get(int index) {
  return (index >= 0 && index < s_count) ? &s_templates[index] : NULL;
}

const char *templates_name_for(int32_t id, uint8_t type) {
  for (int i = 0; i < s_count; i++) {
    if (s_templates[i].id == id) return s_templates[i].name;
  }
  return activity_name(type);
}

void templates_begin_update(int count) {
  if (count < 0) count = 0;
  if (count > MAX_TEMPLATES) count = MAX_TEMPLATES;
  s_pending_count = count;
  memset(s_pending_received, 0, sizeof(s_pending_received));
}

void templates_set_item(int index, const char *wire) {
  if (s_pending_count < 0 || index < 0 || index >= s_pending_count || !wire) return;
  // Buffered in memory; persisted only once the whole list has arrived.
  strncpy(s_wire[index], wire, TPL_WIRE_LEN - 1);
  s_wire[index][TPL_WIRE_LEN - 1] = '\0';
  s_pending_received[index] = true;
}

void templates_end_update(void) {
  if (s_pending_count < 0) return;
  for (int i = 0; i < s_pending_count; i++) {
    if (!s_pending_received[i]) {
      APP_LOG(APP_LOG_LEVEL_WARNING, "Class sync incomplete (item %d missing)", i);
      s_pending_count = -1;
      templates_load();
      return;
    }
  }
  for (int i = 0; i < s_pending_count; i++) persist_write_string(PKEY_TPL_BASE + i, s_wire[i]);
  for (int i = s_pending_count; i < MAX_TEMPLATES; i++) persist_delete(PKEY_TPL_BASE + i);
  persist_write_int(PKEY_TPL_COUNT, s_pending_count);
  s_pending_count = -1;
  templates_load();
}
