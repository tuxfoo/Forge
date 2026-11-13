// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.calc

import dev.tuxfoo.forge.model.Segment
import dev.tuxfoo.forge.model.WatchEvent
import dev.tuxfoo.forge.pebble.Protocol

/** Turns the watch's start/pause/resume/finish log into active and paused segments. */
object Timeline {

    fun build(start: Long, end: Long, events: List<WatchEvent>): List<Segment> {
        if (end <= start) return emptyList()
        val pauses = pauseIntervals(events, end)
            .map { (a, b) -> a.coerceIn(start, end) to b.coerceIn(start, end) }
            .filter { it.second > it.first }

        val out = mutableListOf<Segment>()
        var cursor = start
        for ((ps, pe) in pauses) {
            if (pe <= cursor) continue
            if (ps > cursor) out += Segment(cursor, ps)
            out += Segment(maxOf(ps, cursor), pe, paused = true)
            cursor = pe
        }
        if (cursor < end) out += Segment(cursor, end)
        return out
    }

    fun pauseIntervals(events: List<WatchEvent>, end: Long): List<Pair<Long, Long>> {
        val sorted = events.filter { it.cmd == Protocol.CMD_PAUSE || it.cmd == Protocol.CMD_RESUME }
            .distinctBy { it.cmd to it.ts }
            .sortedBy { it.ts }
        val out = mutableListOf<Pair<Long, Long>>()
        var pausedAt: Long? = null
        for (e in sorted) {
            if (e.cmd == Protocol.CMD_PAUSE && pausedAt == null) pausedAt = e.ts
            else if (e.cmd == Protocol.CMD_RESUME && pausedAt != null) {
                out += pausedAt to e.ts
                pausedAt = null
            }
        }
        pausedAt?.let { out += it to end }
        return out
    }

    /**
     * Moves a session to new start/end times, keeping its pauses where they fall inside the new
     * range. Time added before or after the recorded range counts as active.
     */
    fun retime(recorded: List<Segment>, start: Long, end: Long): List<Segment> {
        val pauses = recorded.filter { it.paused }.flatMap {
            listOf(WatchEvent(Protocol.CMD_PAUSE, it.start), WatchEvent(Protocol.CMD_RESUME, it.end))
        }
        return build(start, end, pauses)
    }

    fun activeSeconds(segments: List<Segment>): Long = segments.filter { !it.paused }.sumOf { it.end - it.start }
}
