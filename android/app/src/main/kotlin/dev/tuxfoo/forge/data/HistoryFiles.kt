// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.data

import dev.tuxfoo.forge.model.CompletedSession
import dev.tuxfoo.forge.model.HrSample
import java.io.File

/**
 * History on disk: `history.json` holds one small summary per class, and each class's heart-rate
 * log is in `hr/<sessionId>.json`. At 7 classes a week the logs add up to a few MB a year, so
 * keeping them out of history.json keeps startup and every save fast. Logs are only read when a
 * class is opened, recalculated or written to Health Connect.
 *
 * Plain java.io (no Android types) so it can be unit tested.
 */
class HistoryFiles(private val dir: File, private val onCorrupt: (String, Exception) -> Unit = { _, _ -> }) {
    private val hrDir = File(dir, "hr")
    private val historyFile = File(dir, HISTORY)

    /**
     * Loads the class summaries. History written by older builds still has each HR log inline; those
     * logs are moved to their own files first, and only then is history.json rewritten without them,
     * so an interrupted migration just runs again. The original file is kept as [BACKUP].
     */
    fun loadHistory(): List<CompletedSession> {
        if (!historyFile.exists()) return emptyList()
        val entries = try {
            JsonCodec.completedListWithLegacyHr(historyFile.readText())
        } catch (e: Exception) {
            historyFile.copyTo(File(dir, "$HISTORY.corrupt"), overwrite = true)
            onCorrupt(HISTORY, e)
            return emptyList()
        }
        val sessions = entries.map { it.first }.sortedByDescending { it.start }
        val legacy = entries.filter { it.second.isNotEmpty() }
        if (legacy.isNotEmpty()) {
            val backup = File(dir, BACKUP)
            if (!backup.exists()) historyFile.copyTo(backup)
            legacy.forEach { (c, hr) -> writeHr(c.sessionId, (hr + readHr(c.sessionId)).distinctBy { it.ts }.sortedBy { it.ts }) }
            saveHistory(sessions)
        }
        return sessions
    }

    fun saveHistory(list: List<CompletedSession>) = writeAtomic(historyFile, JsonCodec.completedList(list))

    fun readHr(sessionId: Long): List<HrSample> {
        val f = hrFile(sessionId)
        if (!f.exists()) return emptyList()
        return try {
            JsonCodec.hrLog(f.readText())
        } catch (e: Exception) {
            f.copyTo(File(hrDir, "${f.name}.corrupt"), overwrite = true)
            onCorrupt(f.name, e)
            emptyList()
        }
    }

    fun writeHr(sessionId: Long, hr: List<HrSample>) {
        hrDir.mkdirs()
        writeAtomic(hrFile(sessionId), JsonCodec.hrLog(hr))
    }

    fun deleteHr(sessionId: Long) {
        hrFile(sessionId).delete()
    }

    private fun hrFile(sessionId: Long) = File(hrDir, "$sessionId.json")

    private fun writeAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }

    companion object {
        const val HISTORY = "history.json"
        /** Copy of history.json as it was before the HR logs were moved out (older builds). */
        const val BACKUP = "history.before-hr-split.json"
    }
}
