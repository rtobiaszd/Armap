package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.AppScreen
import com.example.ui.MainViewModel
import com.example.ui.ScannerScreen
import com.example.ui.ViewerScreen
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.RoomScanTheme
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.TextPrimary
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )

        setContent {
            RoomScanTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()

                LaunchedEffect(uiState.snackMessage) {
                    val message = uiState.snackMessage ?: return@LaunchedEffect
                    snackbarHostState.showSnackbar(message)
                    viewModel.clearSnackMessage()
                }

                Scaffold(
                    containerColor = BackgroundAbyss,
                    contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier
                                .navigationBarsPadding()
                                .padding(bottom = 12.dp),
                        ) { data ->
                            Snackbar(
                                snackbarData = data,
                                containerColor = SurfaceElevated,
                                contentColor = TextPrimary,
                                actionColor = CyanAccent,
                            )
                        }
                    },
                ) { _ ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(BackgroundAbyss),
                    ) {
                        Crossfade(
                            targetState = uiState.currentScreen,
                            animationSpec = tween(durationMillis = 220),
                            label = "screen_transition",
                        ) { screen ->
                            when (screen) {
                                AppScreen.Scanner -> {
                                    ScannerScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                    )
                                }

                                AppScreen.Viewer -> {
                                    val rec = uiState.reconstruction
                                    if (rec != null) {
                                        ViewerScreen(
                                            uiState = uiState,
                                            reconstruction = rec,
                                            onBack = viewModel::navigateBackToScanner,
                                            onToggleHeatmap = viewModel::toggleHeatmap,
                                            onExportJson = { success, info ->
                                                scope.launch {
                                                    snackbarHostState.showSnackbar(
                                                        if (success) "JSON exportado: $info" else "Erro: $info"
                                                    )
                                                }
                                            },
                                            viewModel = viewModel,
                                        )
                                    } else {
                                        ScannerScreen(
                                            uiState = uiState,
                                            viewModel = viewModel,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.startTelemetry()
    }

    override fun onPause() {
        viewModel.stopTelemetry()
        super.onPause()
    }
}
