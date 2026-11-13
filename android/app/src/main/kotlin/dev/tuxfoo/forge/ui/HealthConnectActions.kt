// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.*
import androidx.health.connect.client.PermissionController
import dev.tuxfoo.forge.ForgeApp
import kotlinx.coroutines.launch

/**
 * Returns an action that writes one class to Health Connect. Writing is always user-initiated; the
 * first time, this asks for the write permissions and then completes the write once granted.
 * [busy] is true while a write is in progress.
 */
class HealthConnectWriter(val write: (Long) -> Unit, val busy: Boolean)

@Composable
fun rememberHealthConnectWriter(app: ForgeApp): HealthConnectWriter {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var waitingFor by remember { mutableStateOf<Long?>(null) }

    fun doWrite(id: Long) {
        busy = true
        scope.launch {
            app.recorder.sync(id)
            busy = false
        }
    }

    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        val id = waitingFor
        waitingFor = null
        // Write even if only some were granted: the result tells the user what was missing.
        if (id != null && granted.isNotEmpty()) doWrite(id)
    }

    return HealthConnectWriter(
        write = { id ->
            scope.launch {
                val needed = app.health.writePermissions
                if (app.health.grantedPermissions().containsAll(needed)) {
                    doWrite(id)
                } else {
                    waitingFor = id
                    launcher.launch(app.health.allPermissions())
                }
            }
        },
        busy = busy,
    )
}
