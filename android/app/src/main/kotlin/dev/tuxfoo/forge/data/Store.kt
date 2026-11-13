// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.data

import android.content.Context
import android.util.Log
import dev.tuxfoo.forge.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * Small file-backed store. Everything is tiny (a handful of classes, a few hundred sessions), so
 * whole-file JSON rewrites are simpler and safer than a database. Writes are atomic (tmp + rename).
 */
class Store(context: Context) {
    private val dir = File(context.filesDir, "forge").apply { mkdirs() }
    private val lock = Any()

    private val _classes = MutableStateFlow(load("classes.json", WorkoutClass.DEFAULTS) { JsonCodec.classes(it) })
    val classes: StateFlow<List<WorkoutClass>> = _classes.asStateFlow()

    private val _settings = MutableStateFlow(load("settings.json", Settings()) { JsonCodec.settings(it) })
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _profile = MutableStateFlow(load("profile.json", HealthProfile()) { JsonCodec.profile(it) })
    val profile: StateFlow<HealthProfile> = _profile.asStateFlow()

    private val _active = MutableStateFlow(load("active.json", emptyList()) { JsonCodec.actives(it) })
    val active: StateFlow<List<ActiveSession>> = _active.asStateFlow()

    private val _history = MutableStateFlow(load("history.json", emptyList()) { JsonCodec.completedList(it) })
    val history: StateFlow<List<CompletedSession>> = _history.asStateFlow()

    private fun <T> load(name: String, default: T, parse: (String) -> T): T {
        val f = File(dir, name)
        if (!f.exists()) return default
        return try {
            parse(f.readText())
        } catch (e: Exception) {
            Log.e("ForgeStore", "Corrupt $name, using defaults", e)
            f.copyTo(File(dir, "$name.corrupt"), overwrite = true)
            default
        }
    }

    private fun save(name: String, content: String) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(File(dir, name))) {
            File(dir, name).writeText(content)
            tmp.delete()
        }
    }

    fun setClasses(list: List<WorkoutClass>) = synchronized(lock) {
        _classes.value = list
        save("classes.json", JsonCodec.classes(list))
    }

    fun nextClassId(): Int = (classes.value.maxOfOrNull { it.id } ?: 0) + 1

    /** Watch built-ins use negative ids (-1..-8) that map onto the phone defaults (1..8). */
    fun findClass(id: Int): WorkoutClass? =
        classes.value.firstOrNull { it.id == id }
            ?: if (id < 0) WorkoutClass.DEFAULTS.firstOrNull { it.id == -id } else null

    fun setSettings(s: Settings) = synchronized(lock) {
        _settings.value = s
        save("settings.json", JsonCodec.settings(s))
    }

    fun setProfile(p: HealthProfile) = synchronized(lock) {
        _profile.value = p
        save("profile.json", JsonCodec.profile(p))
    }

    fun updateActive(sessionId: Long, f: (ActiveSession?) -> ActiveSession?) = synchronized(lock) {
        _active.update { list ->
            val cur = list.firstOrNull { it.sessionId == sessionId }
            val next = f(cur)
            val rest = list.filter { it.sessionId != sessionId }
            if (next == null) rest else rest + next
        }
        save("active.json", JsonCodec.actives(_active.value))
    }

    fun upsertCompleted(c: CompletedSession) = synchronized(lock) {
        _history.update { list -> (list.filter { it.sessionId != c.sessionId } + c).sortedByDescending { it.start } }
        save("history.json", JsonCodec.completedList(_history.value))
    }

    fun deleteCompleted(sessionId: Long) = synchronized(lock) {
        _history.update { list -> list.filter { it.sessionId != sessionId } }
        save("history.json", JsonCodec.completedList(_history.value))
    }
}
