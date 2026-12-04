// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.tuxfoo.forge.ForgeApp
import dev.tuxfoo.forge.calc.Usual
import dev.tuxfoo.forge.model.CompletedSession
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * All classes, newest first, grouped by month with totals, and filterable by class name.
 * [filter] is a [Usual.classKey] (null = all); it lives in the [Screen] so it survives opening a
 * class and coming back, and [listState] is kept by the caller for the same reason.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(app: ForgeApp, nav: Nav, filter: String?, listState: LazyListState) {
    val history by app.store.history.collectAsState()
    val scope = rememberCoroutineScope()

    // Chips: one per class name, most frequent first.
    val classes = remember(history) {
        history.groupBy { Usual.classKey(it.title) }
            .map { (key, list) -> Triple(key, list.first().title.trim(), list.size) }
            .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.second })
    }
    val shown = remember(history, filter) {
        if (filter == null) history else history.filter { Usual.classKey(it.title) == filter }
    }
    val months = remember(shown) {
        val zone = ZoneId.systemDefault()
        shown.groupBy { YearMonth.from(Instant.ofEpochSecond(it.start).atZone(zone)) }.toList()
    }

    fun select(key: String?) {
        nav.replace(Screen.History(key))
        scope.launch { listState.scrollToItem(0) }
    }

    ForgeScaffold(title = "History", onBack = nav.back) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (classes.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(selected = filter == null, onClick = { select(null) }, label = { Text("All (${history.size})") })
                    }
                    items(classes, key = { it.first }) { (key, name, count) ->
                        FilterChip(selected = filter == key, onClick = { select(key) }, label = { Text("$name ($count)") })
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (shown.isEmpty()) {
                    item { Text("No workouts yet. Start one from Forge on your Pebble.", Modifier.padding(top = 16.dp)) }
                }
                months.forEach { (month, list) ->
                    stickyHeader(key = "month-$month") { MonthHeader(month, list) }
                    items(list, key = { it.sessionId }) { s -> HistoryRow(s) { nav.go(Screen.Session(s.sessionId)) } }
                }
            }
        }
    }
}

private val monthFmt = DateTimeFormatter.ofPattern("MMMM yyyy")

@Composable
private fun MonthHeader(month: YearMonth, list: List<CompletedSession>) {
    val kcal = list.sumOf { it.calories.activeKcal }.roundToInt()
    val secs = list.sumOf { it.activeSeconds }
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
            Text(monthFmt.format(month), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "${list.size} class${if (list.size == 1) "" else "es"} · ${"%,d".format(kcal)} kcal · ${formatHours(secs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "5 h 15 min" / "45 min" for monthly totals. */
fun formatHours(secs: Long): String {
    val h = secs / 3600
    val m = (secs / 60) % 60
    return if (h > 0) "$h h $m min" else "$m min"
}
