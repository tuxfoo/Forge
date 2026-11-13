// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.tuxfoo.forge.model.ActivityType
import dev.tuxfoo.forge.model.CompletedSession

/**
 * "How intense was it?" 1-10 on one common scale (1 very easy, 10 all-out). The class type's
 * usual intensity is highlighted and used until the user picks something else, so a normal yoga
 * class isn't rated like a HIIT session.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntensityPicker(s: CompletedSession, enabled: Boolean, onRate: (Int) -> Unit) {
    val usual = s.type.defaultIntensity
    val current = s.rpe ?: usual
    val kind = s.type.label.lowercase()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("How intense was it?", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            (ActivityType.EFFORT_MIN..ActivityType.EFFORT_MAX).forEach { n ->
                val isUsual = n == usual
                FilterChip(
                    selected = current == n,
                    enabled = enabled,
                    onClick = { onRate(n) },
                    label = { Text(if (isUsual) "$n usual" else "$n") },
                    border = if (isUsual) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                )
            }
        }
        Text(
            "1 = very easy, 10 = all-out. " + when {
                s.rpe == null -> "Using $usual, usual for $kind. Only change it if this class was clearly easier or harder."
                s.rpe == usual -> "Usual for $kind."
                s.rpe < usual -> "Easier than usual for $kind."
                else -> "Harder than usual for $kind."
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
