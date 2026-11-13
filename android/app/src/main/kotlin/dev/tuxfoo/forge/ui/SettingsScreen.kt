// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.tuxfoo.forge.ForgeApp
import dev.tuxfoo.forge.model.Sex

@Composable
fun SettingsScreen(app: ForgeApp, nav: Nav) {
    val s by app.store.settings.collectAsState()
    var birthYear by remember { mutableStateOf(s.birthYear.toString()) }
    var weight by remember { mutableStateOf(s.fallbackWeightKg.toString()) }
    var height by remember { mutableStateOf(s.fallbackHeightCm.toString()) }

    ForgeScaffold(title = "Settings", onBack = nav.back) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard("Profile") {
                Text("Health Connect has no age or sex, and the heart-rate calorie equations need both.",
                    style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Sex.entries.forEach { sex ->
                        FilterChip(selected = s.sex == sex, onClick = { app.store.setSettings(s.copy(sex = sex)) },
                            label = { Text(sex.name.lowercase().replaceFirstChar { it.uppercase() }) })
                    }
                }
                OutlinedTextField(birthYear, {
                    birthYear = it.filter(Char::isDigit).take(4)
                    birthYear.toIntOrNull()?.takeIf { y -> y in 1920..2020 }?.let { y -> app.store.setSettings(s.copy(birthYear = y)) }
                }, label = { Text("Birth year") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }

            SectionCard("Fallbacks") {
                Text("Used only when Health Connect has no weight or height (e.g. from ScaleLauncher).",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(weight, {
                    weight = it
                    it.toDoubleOrNull()?.takeIf { w -> w in 25.0..300.0 }?.let { w -> app.store.setSettings(s.copy(fallbackWeightKg = w)) }
                }, label = { Text("Weight (kg)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(height, {
                    height = it
                    it.toDoubleOrNull()?.takeIf { h -> h in 100.0..250.0 }?.let { h -> app.store.setSettings(s.copy(fallbackHeightCm = h)) }
                }, label = { Text("Height (cm)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }

            SectionCard("Health Connect") {
                Text(
                    "Body metrics are read automatically. Classes are only written when you tap \"Write to " +
                        "Health Connect\" (home screen or History); each is written as one activity with its own " +
                        "heart rate and calories, so apps like Everfit and SparkyFitness see the HR as part of it. " +
                        "Deleting a class in Forge also removes it from Health Connect.",
                    style = MaterialTheme.typography.bodySmall,
                )
                ToggleRow("Also write total calories", "Active calories are always written. Total (active + resting) " +
                    "can double-count with apps that compute daily totals from BMR.", s.writeTotalCalories) {
                    app.store.setSettings(s.copy(writeTotalCalories = it))
                }
            }

            SectionCard("How calories are calculated") {
                Text(
                    "Every second of active time uses heart rate when it is clearly elevated (Keytel 2005 equations, " +
                        "VO2max variant if available). At low or missing heart rate, Forge uses METs for the " +
                        "activity (2024 Compendium of Physical Activities; light/moderate/vigorous picked from your 1-10 intensity " +
                        "rating; unrated classes use the class type's usual intensity), scaled to your own resting metabolism (BMR from Health Connect, else Katch-McArdle " +
                        "from body fat, else Mifflin-St Jeor). Paused time is excluded. " +
                        "Active calories = total minus resting.\n\nHeart rate comes from the watch: it logs a reading every " +
                        "5 seconds for the whole class (even if you leave the Forge app) and sends the complete log " +
                        "when you finish, resending later if the phone isn't reachable.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(desc, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
