// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import dev.tuxfoo.forge.ForgeApp
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object Classes : Screen
    data object Settings : Screen
    data class Session(val id: Long) : Screen
}

private val Orange = Color(0xFFE8501E)

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ForgeApp
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) darkColorScheme(primary = Orange, secondary = Color(0xFF4CAF50))
            else lightColorScheme(primary = Orange, secondary = Color(0xFF2E7D32))
            MaterialTheme(colorScheme = scheme) {
                var stack by remember { mutableStateOf(listOf<Screen>(Screen.Home)) }
                val nav = Nav(
                    go = { stack = stack + it },
                    back = { if (stack.size > 1) stack = stack.dropLast(1) },
                )
                BackHandler(enabled = stack.size > 1) { nav.back() }
                when (val s = stack.last()) {
                    Screen.Home -> HomeScreen(app, nav, resumeTick.intValue)
                    Screen.Classes -> ClassesScreen(app, nav)
                    Screen.Settings -> SettingsScreen(app, nav)
                    is Screen.Session -> SessionScreen(app, nav, s.id)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        val app = application as ForgeApp
        // Read body metrics automatically whenever Forge comes to the foreground (reads only).
        app.scope.launch { app.recorder.refreshProfileQuietly() }
    }
}

class Nav(val go: (Screen) -> Unit, val back: () -> Unit)
