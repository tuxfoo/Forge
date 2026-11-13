// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge

import android.app.Application
import dev.tuxfoo.forge.data.Store
import dev.tuxfoo.forge.health.HealthRepo
import dev.tuxfoo.forge.pebble.WatchLink
import dev.tuxfoo.forge.workout.SessionRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ForgeApp : Application() {
    /** Outlives the PebbleKit2 binding so a finishing workout can complete its Health Connect write. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var store: Store
        private set
    lateinit var health: HealthRepo
        private set
    lateinit var watch: WatchLink
        private set
    lateinit var recorder: SessionRecorder
        private set

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        health = HealthRepo(this)
        watch = WatchLink(this)
        recorder = SessionRecorder(store, health, watch, scope)
    }
}
