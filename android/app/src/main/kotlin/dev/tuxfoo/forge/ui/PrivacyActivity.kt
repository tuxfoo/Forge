// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Shown by Health Connect when the user asks why Forge needs its permissions. */
class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(24.dp).systemBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Forge and your health data", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Forge reads weight, height, body fat, resting heart rate, basal metabolic rate and " +
                                "VO2max from Health Connect only to estimate the calories you burn during workouts " +
                                "recorded on your Pebble. Only if you turn on writing in Settings does it write those " +
                                "workouts, their calories and the watch's heart rate to Health Connect.\n\n" +
                                "All processing happens on this phone. Forge has no internet permission and sends " +
                                "nothing anywhere except to your watch over Bluetooth via your Pebble app."
                        )
                        Button(onClick = { finish() }) { Text("Close") }
                    }
                }
            }
        }
    }
}
