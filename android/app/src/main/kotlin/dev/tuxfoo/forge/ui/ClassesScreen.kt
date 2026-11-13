// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.tuxfoo.forge.ForgeApp
import dev.tuxfoo.forge.model.ActivityType
import dev.tuxfoo.forge.model.WorkoutClass
import dev.tuxfoo.forge.pebble.Protocol
import kotlinx.coroutines.launch

/** The list shown on the watch: a name (e.g. "BodyPump") and the activity type used for calories / Health Connect. */
@Composable
fun ClassesScreen(app: ForgeApp, nav: Nav) {
    val classes by app.store.classes.collectAsState()
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<WorkoutClass?>(null) }

    fun move(i: Int, d: Int) {
        val j = i + d
        if (j !in classes.indices) return
        val l = classes.toMutableList()
        l[i] = l[j].also { l[j] = l[i] }
        app.store.setClasses(l)
    }

    ForgeScaffold(
        title = "Classes",
        onBack = nav.back,
        actions = {
            IconButton(onClick = {
                scope.launch {
                    msg = if (app.watch.pushClasses(classes)) "Sent to watch" else "Open Forge on the watch, then try again"
                }
            }) { Icon(Icons.Default.Watch, "Send to watch") }
        },
        fab = {
            if (classes.size < Protocol.MAX_TEMPLATES) {
                FloatingActionButton(onClick = {
                    editing = WorkoutClass(app.store.nextClassId(), "", ActivityType.HIIT)
                }) { Icon(Icons.Default.Add, "Add class") }
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "Shown on the watch in this order (max ${Protocol.MAX_TEMPLATES}). Add your gym's class names; " +
                        "the type sets the Health Connect exercise and the fallback when heart rate is low. " +
                        "Changes reach the watch the next time Forge opens there.",
                    style = MaterialTheme.typography.bodySmall,
                )
                msg?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
            itemsIndexed(classes, key = { _, c -> c.id }) { i, c ->
                OutlinedCard(Modifier.fillMaxWidth().clickable { editing = c }) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                            Text(c.name, fontWeight = FontWeight.SemiBold)
                            Text(c.type.label, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { move(i, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Up") }
                        IconButton(onClick = { move(i, 1) }, enabled = i < classes.lastIndex) {
                            Icon(Icons.Default.KeyboardArrowDown, "Down")
                        }
                    }
                }
            }
            item {
                TextButton(onClick = { app.store.setClasses(WorkoutClass.DEFAULTS) }) { Text("Reset to defaults") }
            }
        }
    }

    editing?.let { c ->
        ClassDialog(
            initial = c,
            isNew = classes.none { it.id == c.id },
            onDismiss = { editing = null },
            onSave = { updated ->
                val list = app.store.classes.value
                app.store.setClasses(if (list.any { it.id == updated.id }) list.map { if (it.id == updated.id) updated else it } else list + updated)
                editing = null
            },
            onDelete = {
                app.store.setClasses(app.store.classes.value.filter { it.id != c.id })
                editing = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClassDialog(
    initial: WorkoutClass,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (WorkoutClass) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var type by remember { mutableStateOf(initial.type) }
    var menu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add class" else "Edit class") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, label = { Text("Name on watch") },
                    placeholder = { Text("e.g. BodyPump") }, singleLine = true)
                ExposedDropdownMenuBox(expanded = menu, onExpandedChange = { menu = it }) {
                    OutlinedTextField(
                        value = type.label, onValueChange = {}, readOnly = true, label = { Text("Type") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menu) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    )
                    ExposedDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        ActivityType.entries.forEach { t ->
                            DropdownMenuItem(text = { Text(t.label) }, onClick = { type = t; menu = false })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(initial.copy(name = name.trim().ifEmpty { type.label }, type = type)) }) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = onDelete) { Text("Delete") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
