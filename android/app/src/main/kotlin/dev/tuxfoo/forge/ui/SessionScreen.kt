// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.tuxfoo.forge.ForgeApp
import dev.tuxfoo.forge.calc.Usual
import dev.tuxfoo.forge.model.CompletedSession
import dev.tuxfoo.forge.model.HrSample
import dev.tuxfoo.forge.model.SyncState
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionScreen(app: ForgeApp, nav: Nav, id: Long) {
    val history by app.store.history.collectAsState()
    val writer = rememberHealthConnectWriter(app)
    val s = history.firstOrNull { it.sessionId == id }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }

    if (s == null) {
        LaunchedEffect(Unit) { nav.back() }
        return
    }

    ForgeScaffold(
        title = s.title,
        onBack = nav.back,
        actions = {
            IconButton(enabled = !busy, onClick = { editing = true }) { Icon(Icons.Default.Edit, "Edit") }
            IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard("Summary") {
                KeyValue("Date", formatDate(s.start))
                s.recorded?.let { KeyValue("Times", "edited (watch: ${formatDate(it.start)}, ${formatDuration(it.end - it.start)})") }
                KeyValue("Type", s.type.label)
                KeyValue("Active time", formatDuration(s.activeSeconds))
                KeyValue("Paused", formatDuration((s.end - s.start) - s.activeSeconds))
                KeyValue("Active calories", "${s.calories.activeKcal.roundToInt()} kcal")
                KeyValue("Total calories", "${s.calories.totalKcal.roundToInt()} kcal")
                KeyValue("Average HR", s.calories.avgHr?.let { "$it bpm" } ?: "--")
                KeyValue("Max HR", s.calories.maxHr?.let { "$it bpm" } ?: "--")
                KeyValue("HR coverage", "${(s.calories.hrCoverage * 100).roundToInt()} %")
                Text(s.calories.method, style = MaterialTheme.typography.bodySmall)
            }

            val comparison = remember(s, history) { Usual.compare(s, history) }
            if (comparison != null && comparison.messages.isNotEmpty()) {
                SectionCard("Compared to usual") { UsualNote(comparison) }
            }

            EffortCard(s, enabled = !busy) { rpe ->
                busy = true
                scope.launch { app.recorder.rate(s.sessionId, rpe); busy = false }
            }

            // The log is in its own file; reload it when the class changes (late HR, edited times).
            val hr = remember(s) { app.store.hrLog(s.sessionId).filter { it.ts in s.start..s.end } }
            if (hr.size >= 2) SectionCard("Heart rate") { HrChart(s, hr) }


            SectionCard("Health Connect") {
                KeyValue("Status", when (s.syncState) {
                    SyncState.LOCAL, SyncState.PENDING -> "kept in Forge only"
                    SyncState.SYNCED -> "in Health Connect"
                    SyncState.FAILED -> "write failed"
                })
                if (s.syncMessage.isNotEmpty()) Text(s.syncMessage, style = MaterialTheme.typography.bodySmall)
                fun act(block: suspend () -> Unit) {
                    busy = true
                    scope.launch { block(); busy = false }
                }
                // FlowRow: the second button wraps to its own line instead of squashing its label.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (s.syncState) {
                        SyncState.SYNCED -> OutlinedButton(enabled = !busy, onClick = { act { app.recorder.unsync(s.sessionId) } }) {
                            Text("Remove from Health Connect")
                        }
                        else -> Button(enabled = !busy && !writer.busy, onClick = { writer.write(s.sessionId) }) {
                            Text(if (s.syncState == SyncState.FAILED) "Retry write" else "Write to Health Connect")
                        }
                    }
                    OutlinedButton(enabled = !busy, onClick = { act { app.recorder.recalculate(s.sessionId) } }) {
                        Text("Recalculate")
                    }
                }
                Text("Recalculate re-runs the calories with your latest body metrics" +
                    (if (s.syncState == SyncState.SYNCED) " and updates Health Connect." else "."),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (editing) {
        EditSessionDialog(s, onDismiss = { editing = false }) { e ->
            editing = false
            busy = true
            scope.launch { app.recorder.edit(s.sessionId, e.title, e.type, e.start, e.end); busy = false }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete workout?") },
            text = { Text(if (s.syncState == SyncState.SYNCED) "Removes it from Forge and from Health Connect."
                else "Removes it from Forge.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch { app.recorder.delete(s.sessionId) }
                    nav.back()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EffortCard(s: CompletedSession, enabled: Boolean, onRate: (Int?) -> Unit) {
    SectionCard("Intensity") {
        IntensityPicker(s, enabled = enabled, onRate = { onRate(it) })
        Text(
            "This only changes the parts of the class where your heart rate stayed low; when your heart " +
                "rate was up, calories already come from it.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun HrChart(s: CompletedSession, hr: List<HrSample>) {
    val line = MaterialTheme.colorScheme.primary
    val pauseColor = Color(0x44888888)
    val minHr = (hr.minOf { it.bpm } - 10).coerceAtLeast(30)
    val maxHr = hr.maxOf { it.bpm } + 10
    Canvas(Modifier.fillMaxWidth().height(160.dp)) {
        val span = (s.end - s.start).coerceAtLeast(1).toFloat()
        fun x(t: Long) = (t - s.start) / span * size.width
        fun y(b: Int) = size.height - (b - minHr).toFloat() / (maxHr - minHr) * size.height
        s.segments.filter { it.paused }.forEach { seg ->
            drawRect(pauseColor, topLeft = Offset(x(seg.start), 0f), size = Size(x(seg.end) - x(seg.start), size.height))
        }
        val path = Path()
        var last: Long? = null
        hr.forEach { h ->
            val px = x(h.ts)
            val py = y(h.bpm)
            if (last == null || h.ts - last!! > 60) path.moveTo(px, py) else path.lineTo(px, py)
            last = h.ts
        }
        drawPath(path, line, style = Stroke(width = 2.dp.toPx()))
    }
    Text("${minHr + 10}–${maxHr - 10} bpm · grey = paused", style = MaterialTheme.typography.bodySmall)
}
