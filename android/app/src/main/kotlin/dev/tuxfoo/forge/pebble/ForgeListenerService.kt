// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.pebble

import android.util.Log
import dev.tuxfoo.forge.ForgeApp
import dev.tuxfoo.forge.model.WatchEvent
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import java.util.UUID

/** Bound by the Pebble phone app (Gravel etc.) while Forge is open on the watch. */
class ForgeListenerService : BasePebbleListenerService() {

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        if (watchappUUID != Protocol.WATCHAPP_UUID) return ReceiveResult.Nack
        val app = application as ForgeApp
        app.watch.lastWatch = watch

        val cmd = data.int(Protocol.KEY_CMD) ?: return ReceiveResult.Ack
        val sessionId = (data.int(Protocol.KEY_SESSION_ID) ?: 0).toLong() and 0xFFFFFFFFL
        val ev = WatchEvent(
            cmd = cmd,
            ts = (data.int(Protocol.KEY_TS) ?: 0).toLong() and 0xFFFFFFFFL,
            pausedSecs = data.int(Protocol.KEY_PAUSED_SECS) ?: 0,
        )
        val hr = (data[Protocol.KEY_HR_BATCH] as? PebbleDictionaryItem.Bytes)?.value
            ?.let { Protocol.decodeHrSlots(sessionId, data.int(Protocol.KEY_HR_SLOT) ?: 0, it) } ?: emptyList()

        return try {
            app.recorder.onWatchMessage(
                cmd = cmd,
                sessionId = sessionId,
                ev = ev,
                classId = data.int(Protocol.KEY_TPL_ID) ?: 0,
                actType = data.int(Protocol.KEY_ACT_TYPE) ?: 6,
                hr = hr,
            )
            // Only ack once the data is on disk: the watch deletes its copy after FINISH is acked.
            ReceiveResult.Ack
        } catch (e: Exception) {
            // Nack makes the watch keep the event queued and retry.
            Log.e("ForgeListener", "failed to handle cmd $cmd", e)
            ReceiveResult.Nack
        }
    }

    private fun PebbleDictionary.int(key: UInt): Int? = when (val v = this[key]) {
        is PebbleDictionaryItem.Int32 -> v.value
        is PebbleDictionaryItem.UInt32 -> v.value.toInt()
        is PebbleDictionaryItem.Int16 -> v.value.toInt()
        is PebbleDictionaryItem.UInt16 -> v.value.toInt()
        is PebbleDictionaryItem.Int8 -> v.value.toInt()
        is PebbleDictionaryItem.UInt8 -> v.value.toInt()
        is PebbleDictionaryItem.Text -> v.value.toIntOrNull()
        else -> null
    }
}
