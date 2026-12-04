package com.tt66yy.reader

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tt66yy.reader.ui.debug.Stage2DebugScreen
import com.tt66yy.reader.ui.debug.Stage2DebugViewModel
import com.tt66yy.reader.ui.theme.TT66YYTheme
import com.tt66yy.reader.ui.theme.ThemeMode
import com.tt66yy.reader.ui.theme.resolveDarkTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as TT66YYApplication
        val repository = app.appContainer.repository

        setContent {
            var themeMode by rememberSaveable { mutableStateOf(ThemeMode.SYSTEM) }
            val useDarkTheme = resolveDarkTheme(themeMode)

            DisposableEffect(useDarkTheme) {
                val barStyle = if (useDarkTheme) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                onDispose {}
            }

            TT66YYTheme(themeMode = themeMode) {
                val debugViewModel: Stage2DebugViewModel = viewModel(
                    factory = Stage2DebugViewModel.Factory(repository),
                )
                Stage2DebugScreen(
                    viewModel = debugViewModel,
                    themeMode = themeMode,
                    onThemeModeChange = { themeMode = it },
                )
            }
        }
    }
}
