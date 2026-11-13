// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.tuxfoo.forge.model.ActivityType
import dev.tuxfoo.forge.model.CompletedSession
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Result of the edit dialog: epoch seconds for start and end. */
data class SessionEdit(val title: String, val type: ActivityType, val start: Long, val end: Long)

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
private const val MAX_LENGTH_S = 24 * 3600L

/**
 * Edit a finished class: name, type, start and end. The end time is picked as a time of day on
 * the start's date, rolling over to the next day if it's earlier than the start (late classes).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditSessionDialog(s: CompletedSession, onDismiss: () -> Unit, onSave: (SessionEdit) -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val is24h = DateFormat.is24HourFormat(context)
    val timeFmt = remember(is24h) { DateTimeFormatter.ofPattern(if (is24h) "HH:mm" else "h:mm a") }

    var title by remember { mutableStateOf(s.title) }
    var type by remember { mutableStateOf(s.type) }
    var typeMenu by remember { mutableStateOf(false) }
    val startZ = Instant.ofEpochSecond(s.start).atZone(zone)
    val endZ = Instant.ofEpochSecond(s.end).atZone(zone)
    var day by remember { mutableStateOf(startZ.toLocalDate()) }
    var startTime by remember { mutableStateOf(startZ.toLocalTime().withNano(0)) }
    var endTime by remember { mutableStateOf(endZ.toLocalTime().withNano(0)) }

    fun startEpoch(): Long = ZonedDateTime.of(day, startTime, zone).toEpochSecond()
    fun endEpoch(): Long {
        var e = ZonedDateTime.of(day, endTime, zone)
        if (!e.toLocalTime().isAfter(startTime)) e = e.plusDays(1)
        return e.toEpochSecond()
    }
    val start = startEpoch()
    val end = endEpoch()
    val length = end - start
    val now = System.currentTimeMillis() / 1000
    val error = when {
        length <= 0 -> "End must be after start"
        length > MAX_LENGTH_S -> "A class can be at most 24 hours"
        start > now -> "Start is in the future"
        else -> null
    }
    val pausedSecs = s.segments.filter { it.paused }.sumOf { seg ->
        (minOf(seg.end, end) - maxOf(seg.start, start)).coerceAtLeast(0)
    }

    fun pickTime(initial: LocalTime, set: (LocalTime) -> Unit) {
        TimePickerDialog(context, { _, h, m -> set(LocalTime.of(h, m)) }, initial.hour, initial.minute, is24h).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit class") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(title, { title = it.take(60) }, label = { Text("Name") },
                    placeholder = { Text(type.label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                ExposedDropdownMenuBox(expanded = typeMenu, onExpandedChange = { typeMenu = it }) {
                    OutlinedTextField(
                        value = type.label, onValueChange = {}, readOnly = true, label = { Text("Type") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(typeMenu) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    )
                    ExposedDropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                        ActivityType.entries.forEach { t ->
                            DropdownMenuItem(text = { Text(t.label) }, onClick = { type = t; typeMenu = false })
                        }
                    }
                }

                PickerRow("Date", dayFmt.format(day)) {
                    DatePickerDialog(context, { _, y, m, d -> day = LocalDate.of(y, m + 1, d) },
                        day.year, day.monthValue - 1, day.dayOfMonth).show()
                }
                PickerRow("Start", timeFmt.format(startTime)) { pickTime(startTime) { startTime = it } }
                PickerRow("End", timeFmt.format(endTime) + if (length > 0 && Instant.ofEpochSecond(end).atZone(zone)
                        .toLocalDate() != day) " (next day)" else "") { pickTime(endTime) { endTime = it } }

                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Duration ${formatDuration(length)}" +
                        (if (pausedSecs > 0) " · active ${formatDuration(length - pausedSecs)}" else ""),
                        style = MaterialTheme.typography.bodyMedium)
                }

                s.recorded?.let { r ->
                    val rs = Instant.ofEpochSecond(r.start).atZone(zone)
                    val re = Instant.ofEpochSecond(r.end).atZone(zone)
                    TextButton(onClick = {
                        day = rs.toLocalDate(); startTime = rs.toLocalTime().withNano(0); endTime = re.toLocalTime().withNano(0)
                    }) { Text("Restore watch times (${timeFmt.format(rs)}–${timeFmt.format(re)})") }
                }
                Text("Heart rate outside the new times is left out of the calories and Health Connect, " +
                    "but kept, so you can change the times back later.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = error == null, onClick = {
                onSave(SessionEdit(title.trim().ifEmpty { type.label }, type, start, end))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PickerRow(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onClick) { Text(value) }
    }
}
