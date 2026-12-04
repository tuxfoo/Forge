// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge

import dev.tuxfoo.forge.data.HistoryFiles
import dev.tuxfoo.forge.data.JsonCodec
import dev.tuxfoo.forge.model.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistoryFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun session(id: Long) = CompletedSession(
        sessionId = id, title = "Spin", type = ActivityType.SPIN, start = id, end = id + 600,
        activeSeconds = 600, segments = listOf(Segment(id, id + 600)),
        calories = CalorieResult(80.0, 90.0, 10.0, 140, 160, 1.0, "test"),
    )

    private fun hr(id: Long) = (0L..600L step 5).map { HrSample(id + it, 120 + (it % 30).toInt()) }

    /** history.json as older builds wrote it: each class with its HR log inline. */
    private fun writeLegacy(dir: File, sessions: List<CompletedSession>) {
        val a = JSONArray()
        sessions.forEach { s ->
            val o: JSONObject = JSONArray(JsonCodec.completedList(listOf(s))).getJSONObject(0)
            a.put(o.put("hr", JSONArray(JsonCodec.hrLog(hr(s.sessionId)))))
        }
        File(dir, HistoryFiles.HISTORY).writeText(a.toString())
    }

    @Test fun legacyHistoryIsMigratedWithBackup() {
        val dir = tmp.newFolder()
        val sessions = listOf(session(2000), session(1000))
        writeLegacy(dir, sessions)
        val original = File(dir, HistoryFiles.HISTORY).readText()

        val files = HistoryFiles(dir)
        assertEquals(sessions, files.loadHistory())
        sessions.forEach { assertEquals(hr(it.sessionId), files.readHr(it.sessionId)) }
        assertFalse("HR logs moved out of history.json", File(dir, HistoryFiles.HISTORY).readText().contains("\"hr\""))
        assertEquals(original, File(dir, HistoryFiles.BACKUP).readText())
    }

    @Test fun loadingAgainChangesNothing() {
        val dir = tmp.newFolder()
        writeLegacy(dir, listOf(session(1000)))
        HistoryFiles(dir).loadHistory()
        val after = File(dir, HistoryFiles.HISTORY).readText()
        val again = HistoryFiles(dir)
        assertEquals(listOf(session(1000)), again.loadHistory())
        assertEquals(after, File(dir, HistoryFiles.HISTORY).readText())
        assertEquals(hr(1000), again.readHr(1000))
    }

    @Test fun interruptedMigrationKeepsEverySample() {
        // Crash after writing part of a log but before history.json was rewritten.
        val dir = tmp.newFolder()
        writeLegacy(dir, listOf(session(1000)))
        HistoryFiles(dir).writeHr(1000, hr(1000).take(10))
        val files = HistoryFiles(dir)
        files.loadHistory()
        assertEquals(hr(1000), files.readHr(1000))
    }

    @Test fun summariesAndLogsRoundTrip() {
        val files = HistoryFiles(tmp.newFolder())
        files.writeHr(1000, hr(1000))
        files.saveHistory(listOf(session(1000)))
        assertEquals(listOf(session(1000)), files.loadHistory())
        assertEquals(hr(1000), files.readHr(1000))
        files.deleteHr(1000)
        assertEquals(emptyList<HrSample>(), files.readHr(1000))
        assertEquals(emptyList<HrSample>(), files.readHr(42))
    }
}
