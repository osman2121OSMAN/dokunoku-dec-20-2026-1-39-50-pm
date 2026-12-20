package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.AppTab
import com.example.ui.DokunOkuViewModel
import com.example.ui.screens.DeviceSetupTab
import com.example.ui.screens.HomeTab
import com.example.ui.screens.TtsSettingsTab
import com.example.ui.theme.DokunOkuTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: DokunOkuViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            DokunOkuTheme(darkTheme = settings.darkThemeEnabled) {
                DokunOkuLiteApp(vm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DokunOkuLiteApp(vm: DokunOkuViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val permissions by vm.permissions.collectAsStateWithLifecycle()
    val telemetry by vm.telemetry.collectAsStateWithLifecycle()
    val accessibilityConnected by vm.accessibilityConnected.collectAsStateWithLifecycle()
    val overlayRunning by vm.overlayRunning.collectAsStateWithLifecycle()
    val selectedTab by vm.selectedTab.collectAsStateWithLifecycle()
    val statusBanner by vm.statusBanner.collectAsStateWithLifecycle()
    val showDisableDialog by vm.showDisableDialog.collectAsStateWithLifecycle()

    val lastSpokenText by vm.eventProcessor.lastSpokenText.collectAsStateWithLifecycle()
    val isSpeaking by vm.ttsManager.isSpeaking.collectAsStateWithLifecycle()
    val engines by vm.ttsManager.availableEngines.collectAsStateWithLifecycle()
    val activeEngineLabel by vm.ttsManager.activeEngineLabel.collectAsStateWithLifecycle()
    val ttsStatusMessage by vm.ttsManager.statusMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshSystemStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(statusBanner) {
        val msg = statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.dismissBanner()
    }

    BackHandler(enabled = selectedTab != AppTab.HOME) {
        vm.selectTab(AppTab.HOME)
    }

    val tabItems = listOf(
        Triple(AppTab.HOME, Icons.Rounded.Home, "nav_home"),
        Triple(AppTab.TTS, Icons.Rounded.PlayArrow, "nav_tts"),
        Triple(AppTab.DEVICE, Icons.Rounded.Phone, "nav_device")
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "${stringResource(R.string.app_name)} • ${selectedTab.label}",
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        tabItems.forEach { (tab, icon, tag) ->
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { vm.selectTab(tab) },
                                icon = { Icon(imageVector = icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        tabItems.forEach { (tab, icon: ImageVector, tag) ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { vm.selectTab(tab) },
                                icon = { Icon(imageVector = icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tag)
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 600.dp)
                    ) {
                        when (selectedTab) {
                            AppTab.HOME -> HomeTab(
                                settings = settings,
                                permissions = permissions,
                                accessibilityConnected = accessibilityConnected,
                                overlayRunning = overlayRunning,
                                lastSpokenText = lastSpokenText,
                                isSpeaking = isSpeaking,
                                onMasterToggle = vm::onMasterSwitchRequested,
                                onUpdateSettings = vm::updateSettings,
                                onOverlayToggle = vm::setSystemOverlayEnabled,
                                onStartSelectToSpeak = vm::startSelectToSpeakNow,
                                onStartFingerScan = vm::startFingerScanNow,
                                onReadScreen = vm::readCurrentScreen,
                                onStopSpeech = vm::stopAllSpeech,
                                onOpenDeviceTab = { vm.selectTab(AppTab.DEVICE) }
                            )

                            AppTab.TTS -> TtsSettingsTab(
                                settings = settings,
                                engines = engines,
                                activeEngineLabel = activeEngineLabel,
                                ttsStatusMessage = ttsStatusMessage,
                                onSelectEngine = vm::selectTtsEngine,
                                onSelectLanguage = vm::selectLanguage,
                                onUpdateSettings = vm::updateSettings,
                                onPreview = vm::previewTts,
                                onReset = vm::resetTtsDefaults
                            )

                            AppTab.DEVICE -> DeviceSetupTab(
                                settings = settings,
                                permissions = permissions,
                                telemetry = telemetry,
                                onRefreshPermissions = vm::refreshSystemStatus,
                                onUpdateSettings = vm::updateSettings
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDisableDialog) {
        AlertDialog(
            onDismissRequest = vm::dismissDisableDialog,
            title = { Text(stringResource(R.string.dialog_disable_title)) },
            text = { Text(stringResource(R.string.dialog_disable_body)) },
            confirmButton = {
                TextButton(
                    onClick = vm::confirmDisableEngine,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("dialog_confirm_disable_button")
                ) {
                    Text(stringResource(R.string.dialog_turn_off))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = vm::dismissDisableDialog,
                    modifier = Modifier.testTag("dialog_keep_on_button")
                ) {
                    Text(stringResource(R.string.dialog_keep_on))
                }
            }
        )
    }
}
