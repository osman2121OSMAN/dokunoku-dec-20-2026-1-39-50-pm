package com.master.sandbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.master.sandbox.core.compat.ApiCompatAuditReport
import com.master.sandbox.core.compat.CompatCheckCategory
import com.master.sandbox.core.compat.CompatCheckResult
import com.master.sandbox.core.compat.CompatCheckStatus
import com.master.sandbox.core.crash.RecoverySummaryReport
import com.master.sandbox.core.crash.SandboxCrashReport
import com.master.sandbox.core.hook.HookEvent
import com.master.sandbox.core.hook.HookEventLevel
import com.master.sandbox.core.ipc.IpcCallRecord
import com.master.sandbox.core.net.GlobalNetStatsSnapshot
import com.master.sandbox.core.net.SandboxNetworkMode
import com.master.sandbox.core.net.SlotNetStats
import com.master.sandbox.core.performance.SandboxCacheStats
import com.master.sandbox.core.security.VaultLockState
import com.master.sandbox.domain.model.LogSeverity
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.domain.model.SandboxLogRecord
import com.master.sandbox.ui.SandboxUiState
import com.master.sandbox.ui.screens.logs.DebugConsoleScreen
import com.master.sandbox.ui.screens.sandbox.SlotControlsCallbacks
import com.master.sandbox.ui.screens.sandbox.SlotControlsSnapshot
import com.master.sandbox.ui.screens.sandbox.SlotDetailsSheet
import com.master.sandbox.ui.screens.security.SecurityLockScreen
import com.master.sandbox.ui.theme.MasterSandboxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DebugConsoleAndLockUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun debugConsoleScreen_switchesTabsFiltersAndExportsReport() {
        var selectedSeverity: LogSeverity? = null
        var exportedFeedback: String? = null

        val logs = listOf(
            SandboxLogRecord(
                id = 1L,
                category = "RUNTIME",
                title = "Slot #0 initialized",
                detail = "ARM64 16KB verified",
                severity = LogSeverity.INFO,
                nativeElapsedUs = 120L,
                createdAtMs = 1_700_000_000_000L
            )
        )
        val hooks = listOf(
            HookEvent(
                timestampMs = 1_700_000_000_000L,
                tag = "InstrumentationHook",
                level = HookEventLevel.INFO,
                message = "Intent wrapped for StubActivity1"
            )
        )
        val ipc = listOf(
            IpcCallRecord(
                timestampMs = 1_700_000_000_100L,
                serviceName = "package",
                methodName = "getPackageName",
                rewrittenResult = true,
                summary = "Mapped to com.demo.app"
            )
        )
        val crashes = listOf(
            SandboxCrashReport(
                crashId = "crash-1",
                slotId = 0,
                packageName = "com.demo.app",
                processName = "com.master.sandbox:p1",
                threadName = "main",
                exceptionClass = "java.lang.IllegalStateException",
                message = "Test contained crash",
                stackTrace = "trace",
                timestampMs = 1_700_000_000_200L,
                reportFilePath = null,
                containedInSandbox = true,
                slotTerminated = true
            )
        )
        val netStats = GlobalNetStatsSnapshot(
            totalAdsBlocked = 5L,
            totalGmsBlocked = 3L,
            totalOfflineBlocked = 1L,
            perSlotStats = mapOf(
                "com.demo.app#0" to SlotNetStats(
                    packageName = "com.demo.app",
                    slotId = 0,
                    mode = SandboxNetworkMode.ADBLOCK_ONLY,
                    gmsBlockEnabled = true,
                    adsBlockedCount = 5L,
                    gmsBlockedCount = 3L,
                    offlineBlockedCount = 1L
                )
            )
        )

        composeRule.setContent {
            MasterSandboxTheme {
                DebugConsoleScreen(
                    uiState = SandboxUiState(logs = logs, totalLogCount = 1),
                    hookEvents = hooks,
                    ipcCalls = ipc,
                    netStats = netStats,
                    crashReports = crashes,
                    onSearchQueryChange = {},
                    onSelectSeverity = { selectedSeverity = it },
                    onAddManualLog = { _, _, _ -> },
                    onDeleteLog = {},
                    onClearAllLogs = {},
                    onExportFeedback = { exportedFeedback = it }
                )
            }
        }

        composeRule.onNodeWithText("Live Debug Console").assertIsDisplayed()
        composeRule.onNodeWithTag("filter_severity_error").performClick()
        assertEquals(LogSeverity.ERROR, selectedSeverity)

        composeRule.onNodeWithTag("console_tab_hooks").performClick()
        composeRule.onNodeWithTag("debug_console_list")
            .performScrollToNode(hasTestTag("console_tab_hooks"))
        composeRule.onNodeWithText("Intent wrapped for StubActivity1").assertIsDisplayed()

        composeRule.onNodeWithTag("console_tab_net_gms").performClick()
        composeRule.onNodeWithText("Ads: 5").assertIsDisplayed()

        composeRule.onNodeWithTag("console_tab_crashes").performClick()
        composeRule.onNodeWithText("com.demo.app (Slot #0)").assertIsDisplayed()

        composeRule.onNodeWithTag("export_logs_button").performClick()
        assertTrue(exportedFeedback?.contains("copied & saved") == true)
    }

    @Test
    fun securityLockScreen_entersPinSubmitsAndTriggersBiometric() {
        var submittedPin: String? = null
        var biometricTriggered = false

        composeRule.setContent {
            MasterSandboxTheme {
                SecurityLockScreen(
                    vaultState = VaultLockState(
                        isLockEnabled = true,
                        hasPinConfigured = true,
                        isLocked = true,
                        isBiometricEnabled = true,
                        isBiometricHardwareAvailable = true,
                        usesKeystoreEncryption = true,
                        lastError = "Incorrect PIN (4 attempt(s) left)"
                    ),
                    onSubmitPin = { submittedPin = it },
                    onTriggerBiometric = { biometricTriggered = true }
                )
            }
        }

        composeRule.onNodeWithTag("security_lock_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_error_text").assertIsDisplayed()

        composeRule.onNodeWithTag("pin_key_2").performScrollTo().performClick()
        composeRule.onNodeWithTag("pin_key_4").performScrollTo().performClick()
        composeRule.onNodeWithTag("pin_key_6").performScrollTo().performClick()
        composeRule.onNodeWithTag("pin_key_8").performScrollTo().performClick()
        composeRule.onNodeWithTag("pin_unlock_button").performScrollTo().performClick()
        assertEquals("2468", submittedPin)

        composeRule.onNodeWithTag("pin_biometric_button").performScrollTo().performClick()
        assertTrue(biometricTriggered)
    }

    @Test
    fun slotDetailsSheet_rendersAllManagerControlsAndFiresSafeMode() {
        var safeModeClicked = false
        var backupClicked = false

        val app = SandboxApp(
            packageName = "com.heavy.game",
            appName = "Heavy Game",
            versionName = "2.0.0",
            sandboxDir = "/tmp/slot_0",
            slotId = 0
        )
        val controls = SlotControlsSnapshot(
            cacheStats = SandboxCacheStats(
                hardwareProfile = "Standard",
                totalDeviceRamMb = 8192L,
                highMemoryTier = true,
                dexMetadata = com.master.sandbox.core.performance.CachePartitionStats("dex", 2, 1024L, 10_000L, 8L, 2L, 0L),
                soMetadata = com.master.sandbox.core.performance.CachePartitionStats("so", 4, 2048L, 20_000L, 4L, 1L, 0L),
                icons = com.master.sandbox.core.performance.CachePartitionStats("icons", 1, 512L, 10_000L, 5L, 0L, 0L)
            ),
            compatReport = ApiCompatAuditReport(
                packageName = app.packageName,
                slotId = 0,
                deviceApiLevel = 36,
                hostTargetSdk = 37,
                overallStatus = CompatCheckStatus.PASS,
                checks = listOf(
                    CompatCheckResult(
                        category = CompatCheckCategory.ELF_16KB_PAGE_ALIGNMENT,
                        status = CompatCheckStatus.PASS,
                        summary = "16 KB aligned"
                    )
                )
            ),
            recoveryReport = RecoverySummaryReport(
                packageName = app.packageName,
                slotId = 0,
                totalCrashCount = 1,
                latestCrash = null,
                recentExceptions = listOf("IllegalStateException"),
                crashLogFileCount = 1,
                safeModeRecommended = true,
                safeModeActive = false,
                summaryText = "1 crash found; Safe Mode recommended."
            ),
            backupCount = 1
        )

        composeRule.setContent {
            MasterSandboxTheme {
                SlotDetailsSheet(
                    app = app,
                    controls = controls,
                    callbacks = object : SlotControlsCallbacks {
                        override fun onCreateBackup(app: SandboxApp) {
                            backupClicked = true
                        }

                        override fun onLaunchSafeMode(app: SandboxApp) {
                            safeModeClicked = true
                        }
                    },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("slot_details_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("slot_backup_now_button").performScrollTo().performClick()
        assertTrue(backupClicked)

        composeRule.onNodeWithTag("slot_safe_mode_button").performScrollTo().performClick()
        assertTrue(safeModeClicked)
    }
}
