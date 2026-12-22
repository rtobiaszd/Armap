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
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.HomeScreen
import com.example.ui.LiveArScanScreen
import com.example.ui.ProjectViewerScreen
import com.example.ui.ScanViewModel
import com.example.ui.ScreenRoute
import com.example.ui.SingleObject3DInspectorScreen
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.RoomScanTheme
import com.example.ui.theme.SurfaceWhite

class MainActivity : ComponentActivity() {

    private val viewModel: ScanViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb()),
        )

        setContent {
            RoomScanTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(uiState.toastMessage) {
                    val msg = uiState.toastMessage ?: return@LaunchedEffect
                    snackbarHostState.showSnackbar(msg)
                    viewModel.clearToast()
                }

                Scaffold(
                    containerColor = CanvasLight,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier
                                .navigationBarsPadding()
                                .padding(bottom = 16.dp),
                        ) { data ->
                            Snackbar(
                                snackbarData = data,
                                containerColor = InkPrimary,
                                contentColor = SurfaceWhite,
                            )
                        }
                    },
                ) { _ ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CanvasLight),
                    ) {
                        Crossfade(
                            targetState = uiState.currentRoute,
                            animationSpec = tween(durationMillis = 200),
                            label = "route_transition",
                        ) { route ->
                            when (route) {
                                ScreenRoute.Home -> {
                                    HomeScreen(
                                        savedProjects = uiState.savedProjects,
                                        onStartMapping = viewModel::startNewMapping,
                                        onOpenProject = viewModel::openSavedProject,
                                        onDeleteProject = viewModel::deleteSavedProject,
                                    )
                                }

                                ScreenRoute.LiveArScan -> {
                                    LiveArScanScreen(uiState = uiState, viewModel = viewModel)
                                }

                                ScreenRoute.ProjectViewer -> {
                                    val project = uiState.project
                                    if (project != null) {
                                        ProjectViewerScreen(
                                            uiState = uiState,
                                            project = project,
                                            viewModel = viewModel,
                                        )
                                    } else {
                                        HomeScreen(
                                            savedProjects = uiState.savedProjects,
                                            onStartMapping = viewModel::startNewMapping,
                                            onOpenProject = viewModel::openSavedProject,
                                            onDeleteProject = viewModel::deleteSavedProject,
                                        )
                                    }
                                }

                                ScreenRoute.SingleObjectInspector -> {
                                    val obj = uiState.project?.objects?.firstOrNull {
                                        it.id == uiState.inspectedObjectId
                                    } ?: uiState.scannedObjects.firstOrNull {
                                        it.id == uiState.inspectedObjectId
                                    }
                                    if (obj != null) {
                                        SingleObject3DInspectorScreen(
                                            obj = obj,
                                            onBack = viewModel::navigateBack,
                                            onExportObj = { viewModel.exportObjectObj(this@MainActivity, it) },
                                        )
                                    } else {
                                        HomeScreen(
                                            savedProjects = uiState.savedProjects,
                                            onStartMapping = viewModel::startNewMapping,
                                            onOpenProject = viewModel::openSavedProject,
                                            onDeleteProject = viewModel::deleteSavedProject,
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
        viewModel.startWifiMonitoring()
    }

    override fun onPause() {
        viewModel.stopWifiMonitoring()
        super.onPause()
    }
}
