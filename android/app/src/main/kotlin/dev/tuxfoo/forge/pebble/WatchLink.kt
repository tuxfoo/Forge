// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.pebble

import android.content.Context
import android.util.Log
import dev.tuxfoo.forge.model.WorkoutClass
import io.rebble.pebblekit2.client.DefaultPebbleAndroidAppPicker
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import io.rebble.pebblekit2.model.ConnectedWatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Phone -> watch messaging over PebbleKit2 (works with Gravel, Cobble and the Core app). */
class WatchLink(private val context: Context) {

    private val sender by lazy { DefaultPebbleSender(context) }
    private val mutex = Mutex()

    @Volatile var lastWatch: WatchIdentifier? = null

    fun pebbleApps(): List<String> = DefaultPebbleAndroidAppPicker.getInstance(context).getAllEligibleApps()

    fun connectedWatches(): Flow<List<ConnectedWatch>> = try {
        DefaultPebbleInfoRetriever(context).getConnectedWatches().catch { emit(emptyList()) }
    } catch (e: Exception) {
        flowOf(emptyList())
    }

    private suspend fun send(data: PebbleDictionary, label: String): Boolean = mutex.withLock {
        val targets = lastWatch?.let { listOf(it) }
        val results = try {
            sender.sendDataToPebble(Protocol.WATCHAPP_UUID, data, targets)
        } catch (e: Exception) {
            Log.w(TAG, "$label: send threw", e)
            null
        }
        if (results == null) {
            Log.w(TAG, "$label: no Pebble app reachable")
            return false
        }
        val ok = results.values.any { it == TransmissionResult.Success }
        if (!ok) Log.w(TAG, "$label: $results")
        // A stale watch id (e.g. after re-pairing) should not block future broadcasts.
        if (!ok && targets != null && results.values.all { it == TransmissionResult.FailedWatchNotConnected }) lastWatch = null
        ok
    }

    private fun i(v: Int) = PebbleDictionaryItem.Int32(v)

    suspend fun pushClasses(classes: List<WorkoutClass>): Boolean {
        val list = classes.take(Protocol.MAX_TEMPLATES)
        if (!send(mapOf(Protocol.KEY_CMD to i(Protocol.CMD_TPL_BEGIN), Protocol.KEY_TPL_COUNT to i(list.size)), "tpl-begin")) return false
        list.forEachIndexed { idx, t ->
            val ok = send(
                mapOf(
                    Protocol.KEY_CMD to i(Protocol.CMD_TPL_ITEM),
                    Protocol.KEY_TPL_INDEX to i(idx),
                    Protocol.KEY_TPL_DATA to PebbleDictionaryItem.Text(Protocol.encodeClass(t)),
                ),
                "tpl-item",
            )
            if (!ok) return false
        }
        return send(mapOf(Protocol.KEY_CMD to i(Protocol.CMD_TPL_END), Protocol.KEY_TPL_COUNT to i(list.size)), "tpl-end")
    }

    suspend fun sendLive(sessionId: Long, kcal: Int, avgHr: Int?) = send(
        mapOf(
            Protocol.KEY_CMD to i(Protocol.CMD_LIVE),
            Protocol.KEY_SESSION_ID to i(sessionId.toInt()),
            Protocol.KEY_KCAL to i(kcal),
            Protocol.KEY_AVG_HR to i(avgHr ?: 0),
        ),
        "live",
    )

    suspend fun sendResult(sessionId: Long, kcal: Int, message: String) = send(
        mapOf(
            Protocol.KEY_CMD to i(Protocol.CMD_RESULT),
            Protocol.KEY_SESSION_ID to i(sessionId.toInt()),
            Protocol.KEY_KCAL to i(kcal),
            Protocol.KEY_MSG to PebbleDictionaryItem.Text(Protocol.sanitize(message, 60)),
        ),
        "result",
    )

    suspend fun openWatchApp(): Boolean = try {
        sender.startAppOnTheWatch(Protocol.WATCHAPP_UUID)?.values?.any { it == TransmissionResult.Success } == true
    } catch (e: Exception) {
        Log.w(TAG, "startAppOnTheWatch failed", e)
        false
    }

    companion object {
        private const val TAG = "ForgeWatch"
    }
}
