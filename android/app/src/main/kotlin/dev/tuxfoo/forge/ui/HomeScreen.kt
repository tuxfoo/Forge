// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import dev.tuxfoo.forge.ForgeApp
import dev.tuxfoo.forge.calc.Usual
import dev.tuxfoo.forge.model.CompletedSession
import dev.tuxfoo.forge.model.SyncState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun HomeScreen(app: ForgeApp, nav: Nav, resumeTick: Int) {
    val scope = rememberCoroutineScope()
    val history by app.store.history.collectAsState()
    val active by app.store.active.collectAsState()
    val profile by app.store.profile.collectAsState()
    val settings by app.store.settings.collectAsState()
    val watches by remember { app.watch.connectedWatches() }.collectAsState(initial = emptyList())

    var granted by remember { mutableStateOf<Set<String>>(emptySet()) }
    var wanted by remember { mutableStateOf<Set<String>>(emptySet()) }
    var hcStatus by remember { mutableIntStateOf(app.health.sdkStatus()) }
    var watchMsg by remember { mutableStateOf<String?>(null) }
    var editingId by remember { mutableStateOf<Long?>(null) }

    val writer = rememberHealthConnectWriter(app)

    suspend fun refreshPermissions() {
        hcStatus = app.health.sdkStatus()
        if (hcStatus == HealthConnectClient.SDK_AVAILABLE) {
            // Reads only here; write access is requested the first time you write a class.
            wanted = app.health.readOnlyPermissions()
            granted = app.health.grantedPermissions()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { result ->
        granted = result
        scope.launch {
            refreshPermissions()
            app.recorder.refreshProfileQuietly()
        }
    }

    LaunchedEffect(resumeTick) {
        refreshPermissions()
        // Ask once, automatically, for read access to body metrics; after that it's the button below.
        if (hcStatus == HealthConnectClient.SDK_AVAILABLE && !settings.askedReadPermission &&
            !granted.containsAll(wanted)
        ) {
            app.store.setSettings(settings.copy(askedReadPermission = true))
            permissionLauncher.launch(wanted)
        }
    }

    val toReview = history.filter { !it.reviewed && it.syncState != SyncState.SYNCED }
    // Recomputed on resume too, so classes drop off once they're more than 7 days old.
    val pastWeek = remember(history, resumeTick) {
        val since = System.currentTimeMillis() / 1000 - PAST_DAYS * 86_400L
        history.filter { it.start >= since }
    }

    var nowS by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(active.isNotEmpty()) {
        while (active.isNotEmpty()) {
            nowS = System.currentTimeMillis() / 1000
            delay(1000)
        }
    }

    ForgeScaffold(
        title = "Forge",
        actions = {
            IconButton(onClick = { nav.go(Screen.Classes) }) { Icon(Icons.Default.FitnessCenter, "Classes") }
            IconButton(onClick = { nav.go(Screen.Settings) }) { Icon(Icons.Default.Settings, "Settings") }
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // --- active workouts ---
            items(active, key = { "active-${it.sessionId}" }) { a ->
                val live = remember(a, nowS) { app.recorder.liveCalories(a, nowS) }
                val lastHr = a.hr.lastOrNull()
                SectionCard("Recording: ${a.title}") {
                    KeyValue("Started", formatDate(a.sessionId))
                    KeyValue("Active time", formatDuration(activeSecs(a, nowS)))
                    KeyValue("Calories (active)", "${live.activeKcal.roundToInt()} kcal")
                    KeyValue("Heart rate", lastHr?.let { "${it.bpm} bpm" } ?: "--")
                    Text(
                        "Finish or discard the class on the watch. Only if the watch lost it (e.g. it was reset), " +
                            "save what the phone has received so far; anything the watch sends later is merged in.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = { scope.launch { app.recorder.forceFinish(a.sessionId) } }) { Text("Save now") }
                }
            }

            // --- finished classes waiting for the user ---
            if (toReview.isNotEmpty()) {
                item {
                    Text("Finished classes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                items(toReview, key = { "review-${it.sessionId}" }) { s ->
                    FinishedClassCard(
                        s = s,
                        comparison = remember(s, history) { Usual.compare(s, history) },
                        busy = writer.busy,
                        onRate = { rpe -> scope.launch { app.recorder.rate(s.sessionId, rpe) } },
                        onWrite = { writer.write(s.sessionId) },
                        onKeep = { app.recorder.markReviewed(s.sessionId) },
                        onOpen = { nav.go(Screen.Session(s.sessionId)) },
                        onEdit = { editingId = s.sessionId },
                    )
                }
            }

            // --- Health Connect ---
            item {
                SectionCard("Health Connect") {
                    when (hcStatus) {
                        HealthConnectClient.SDK_AVAILABLE -> {
                            if (wanted.isNotEmpty() && granted.containsAll(wanted)) {
                                Text("Reading body metrics automatically.", style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text(
                                    "Let Forge read weight, body fat, resting HR, BMR and VO2max for better calorie " +
                                        "estimates (${granted.intersect(wanted).size} of ${wanted.size} granted).",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Button(onClick = { permissionLauncher.launch(wanted) }) { Text("Grant read access") }
                            }
                            Text(
                                "Classes are only written when you choose: \"Write to Health Connect\" under Finished " +
                                    "classes or in History. Deleting a class in Forge also removes it from Health Connect.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                            Text("Health Connect needs an update.")
                        else -> Text("Health Connect is not available on this device.")
                    }
                }
            }

            // --- watch ---
            item {
                SectionCard("Watch") {
                    val apps = remember { app.watch.pebbleApps() }
                    KeyValue("Pebble app", apps.joinToString().ifEmpty { "none found" })
                    KeyValue("Connected", watches.joinToString { it.name }.ifEmpty { "no watch" })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch { watchMsg = if (app.watch.openWatchApp()) "Opened on watch" else "Could not reach watch" }
                        }) { Text("Open on watch") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                watchMsg = if (app.watch.pushClasses(app.store.classes.value)) "Classes sent"
                                else "Open Forge on the watch first"
                            }
                        }) { Text("Send classes") }
                    }
                    watchMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }

            // --- body metrics ---
            item {
                SectionCard("Body metrics") {
                    val p = app.recorder.person()
                    KeyValue("Weight", "%.1f kg%s".format(p.weightKg, if (profile.weightKg == null) " (manual)" else ""))
                    KeyValue("Body fat", profile.bodyFatPct?.let { "%.1f %%".format(it) } ?: "--")
                    KeyValue("Resting HR", profile.restingHr?.let { "$it bpm" } ?: "--")
                    KeyValue("BMR", profile.bmrKcalPerDay?.let { "${it.roundToInt()} kcal/day" } ?: "estimated")
                    KeyValue("VO2max", profile.vo2Max?.let { "%.1f".format(it) } ?: "--")
                    KeyValue("Age / sex", "${p.ageYears} / ${settings.sex.name.lowercase()}")
                    TextButton(onClick = { scope.launch { app.recorder.refreshProfileQuietly() } }) {
                        Text("Refresh from Health Connect")
                    }
                }
            }

            // --- the past 7 days; the full list is on the History screen ---
            item {
                Text("Past 7 days", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (pastWeek.isNotEmpty()) {
                    Text(
                        "${pastWeek.size} class${if (pastWeek.size == 1) "" else "es"} · " +
                            "${"%,d".format(pastWeek.sumOf { it.calories.activeKcal }.roundToInt())} kcal · " +
                            formatHours(pastWeek.sumOf { it.activeSeconds }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when {
                history.isEmpty() -> item { Text("No workouts yet. Start one from Forge on your Pebble.") }
                pastWeek.isEmpty() -> item { Text("No classes in the past 7 days.") }
            }
            items(pastWeek, key = { it.sessionId }) { s -> HistoryRow(s) { nav.go(Screen.Session(s.sessionId)) } }
            if (history.isNotEmpty()) {
                item {
                    OutlinedButton(onClick = { nav.go(Screen.History()) }, modifier = Modifier.fillMaxWidth()) {
                        Text("See all history (${history.size} class${if (history.size == 1) "" else "es"})")
                    }
                }
            }
        }
    }

    editingId?.let { id ->
        val s = history.firstOrNull { it.sessionId == id }
        if (s == null) editingId = null
        else EditSessionDialog(s, onDismiss = { editingId = null }) { e ->
            editingId = null
            scope.launch { app.recorder.edit(id, e.title, e.type, e.start, e.end) }
        }
    }
}

private const val PAST_DAYS = 7

private fun activeSecs(a: dev.tuxfoo.forge.model.ActiveSession, nowS: Long): Long =
    dev.tuxfoo.forge.calc.Timeline.activeSeconds(dev.tuxfoo.forge.calc.Timeline.build(a.sessionId, nowS, a.events))

@Composable
internal fun HistoryRow(s: CompletedSession, onClick: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.title, fontWeight = FontWeight.SemiBold)
                Text(
                    "${formatDate(s.start)} · ${formatDuration(s.activeSeconds)}" +
                        (s.calories.avgHr?.let { " · $it bpm" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Intensity: " + (s.rpe?.let { "$it/10" } ?: "${s.type.defaultIntensity}/10 (usual)"),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${s.calories.activeKcal.roundToInt()} kcal", fontWeight = FontWeight.Bold)
                Text(
                    when (s.syncState) {
                        SyncState.LOCAL, SyncState.PENDING -> "in Forge"
                        SyncState.SYNCED -> "in Health Connect"
                        SyncState.FAILED -> "write failed"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when (s.syncState) {
                        SyncState.SYNCED -> MaterialTheme.colorScheme.secondary
                        SyncState.LOCAL, SyncState.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.error
                    },
                )
            }
        }
    }
}

@Composable
private fun FinishedClassCard(
    s: CompletedSession,
    comparison: Usual.Comparison?,
    busy: Boolean,
    onRate: (Int?) -> Unit,
    onWrite: () -> Unit,
    onKeep: () -> Unit,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${formatDate(s.start)} · ${formatDuration(s.activeSeconds)}" +
                            (s.calories.avgHr?.let { " · avg $it bpm" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("${s.calories.activeKcal.roundToInt()} kcal", fontWeight = FontWeight.Bold)
                IconButton(enabled = !busy, onClick = onEdit) { Icon(Icons.Default.Edit, "Edit name, type or times") }
            }
            comparison?.let { UsualNote(it) }
            IntensityPicker(s, enabled = !busy, onRate = { onRate(it) })
            if (s.syncState == SyncState.FAILED && s.syncMessage.isNotEmpty()) {
                Text(s.syncMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = onWrite) { Text("Write to Health Connect") }
                TextButton(onClick = onKeep) { Text("Keep in Forge only") }
            }
        }
    }
}
