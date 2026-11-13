// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.pebble

import dev.tuxfoo.forge.model.HrSample
import dev.tuxfoo.forge.model.WorkoutClass
import java.text.Normalizer
import java.util.UUID

/** Mirrors watch/src/c/protocol.h and the messageKeys in watch/package.json. */
object Protocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("17479572-c73b-45cc-9c05-5a8bb13be91c")

    // Message keys
    const val KEY_CMD = 1u
    const val KEY_TS = 2u
    const val KEY_TPL_ID = 3u
    const val KEY_HR_BATCH = 7u
    const val KEY_KCAL = 8u
    const val KEY_TPL_COUNT = 9u
    const val KEY_TPL_INDEX = 10u
    const val KEY_TPL_DATA = 11u
    const val KEY_MSG = 12u
    const val KEY_ACT_TYPE = 13u
    const val KEY_PAUSED_SECS = 14u
    const val KEY_SESSION_ID = 15u
    const val KEY_AVG_HR = 16u
    const val KEY_HR_SLOT = 17u

    /** The watch logs one HR byte per 5-second slot since the workout started (0 = no reading). */
    const val HR_SLOT_SECS = 5

    // watch -> phone
    const val CMD_HELLO = 1
    const val CMD_START = 2
    const val CMD_PAUSE = 3
    const val CMD_RESUME = 4
    // 5 reserved (was PHASE)
    const val CMD_FINISH = 6
    const val CMD_DISCARD = 7
    const val CMD_HR = 8

    // phone -> watch
    const val CMD_TPL_BEGIN = 20
    const val CMD_TPL_ITEM = 21
    const val CMD_TPL_END = 22
    const val CMD_LIVE = 23
    const val CMD_RESULT = 24

    const val MAX_TEMPLATES = 16
    private const val NAME_LEN = 20

    /** Watch strings: ASCII only (system fonts), no protocol separators. */
    fun sanitize(s: String, max: Int): String {
        val ascii = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .map { if (it in "|;:") ' ' else it }
            .filter { it.code in 32..126 }
            .joinToString("")
            .replace(Regex(" {2,}"), " ")
            .trim()
        return ascii.take(max).trim()
    }

    /** `id|type|name` (see watch/src/c/templates.h). */
    fun encodeClass(c: WorkoutClass): String =
        "${c.id}|${c.type.code}|" + sanitize(c.name, NAME_LEN).ifEmpty { c.type.label.take(NAME_LEN) }

    /** Slot bytes starting at [startSlot] -> samples (empty slots skipped). */
    fun decodeHrSlots(sessionId: Long, startSlot: Int, bytes: ByteArray): List<HrSample> =
        bytes.withIndex().mapNotNull { (i, b) ->
            val bpm = b.toInt() and 0xFF
            if (bpm in 30..250) HrSample(sessionId + (startSlot + i).toLong() * HR_SLOT_SECS, bpm) else null
        }
}
