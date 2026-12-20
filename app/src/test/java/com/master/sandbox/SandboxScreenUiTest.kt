package com.master.sandbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.master.sandbox.core.net.GlobalNetStatsSnapshot
import com.master.sandbox.core.net.SandboxNetworkMode
import com.master.sandbox.core.net.SlotNetStats
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.ui.SandboxAppsUiState
import com.master.sandbox.ui.screens.sandbox.SandboxScreen
import com.master.sandbox.ui.theme.MasterSandboxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sandboxScreen_rendersSandboxedAppCardNetworkModesAndLiveBlockedCounters() {
        val sampleApp = SandboxApp(
            packageName = "com.demo.render",
            appName = "Render Game",
            versionName = "4.2.0",
            sandboxDir = "/data/user/0/com.master.sandbox/files/sandbox/com.demo.render/slot_0",
            iconPath = null,
            totalSizeBytes = 12_582_912L,
            slotId = 0,
            adBlockEnabled = true,
            gmsBlockEnabled = false,
            offlineOnly = true,
            lastLaunchedAt = 0L
        )
        val slotStats = SlotNetStats(
            packageName = sampleApp.packageName,
            slotId = 0,
            mode = SandboxNetworkMode.OFFLINE_ONLY,
            gmsBlockEnabled = false,
            adsBlockedCount = 7L,
            gmsBlockedCount = 2L,
            offlineBlockedCount = 4L
        )
        val state = SandboxAppsUiState(
            sandboxApps = listOf(sampleApp),
            totalSandboxedCount = 1,
            totalDiskUsageBytes = sampleApp.totalSizeBytes,
            netStats = GlobalNetStatsSnapshot(
                totalAdsBlocked = 7L,
                totalGmsBlocked = 2L,
                totalOfflineBlocked = 4L,
                perSlotStats = mapOf("${sampleApp.packageName}#0" to slotStats)
            )
        )

        var selectedMode: SandboxNetworkMode? = null

        composeRule.setContent {
            MasterSandboxTheme {
                SandboxScreen(
                    uiState = state,
                    onDashboardSearchChange = {},
                    onOpenAppPicker = {},
                    onCloseAppPicker = {},
                    onPickerSearchChange = {},
                    onToggleHideSystem = {},
                    onToggleGamesOnly = {},
                    onRescanInstalled = {},
                    onStartImport = { _, _, _, _ -> },
                    onCancelImport = {},
                    onRetryImport = {},
                    onDismissImportError = {},
                    onPrepareClonePreview = {},
                    onCloneSlot = { _, _ -> },
                    onResetSlotData = {},
                    onDeleteSlot = {},
                    onUpdatePolicy = { _, _, _, _ -> },
                    onSelectNetworkMode = { _, mode -> selectedMode = mode },
                    onRecalculateSizes = {},
                    onRetryAction = {},
                    onDismissActionError = {}
                )
            }
        }

        composeRule.onNodeWithTag("add_sandbox_app_button").assertIsDisplayed()
        composeRule.onNodeWithTag("global_net_telemetry_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("sandbox_lazy_column")
            .performScrollToNode(hasTestTag("sandbox_app_card_com.demo.render_0"))
        composeRule.onNodeWithTag("sandbox_app_card_com.demo.render_0").assertIsDisplayed()
        composeRule.onNodeWithText("Render Game").assertIsDisplayed()
        composeRule.onNodeWithText("Slot #0").assertIsDisplayed()
        composeRule.onNodeWithText("AdBlock: ON").assertIsDisplayed()
        composeRule.onNodeWithText("GMS Block: OFF").assertIsDisplayed()
        composeRule.onNodeWithText("Offline Only: ON").assertIsDisplayed()
        composeRule.onNodeWithText("Blocked Ads: 7").assertIsDisplayed()
        composeRule.onNodeWithText("GMS: 2").assertIsDisplayed()
        composeRule.onNodeWithText("Offline: 4").assertIsDisplayed()

        composeRule.onNodeWithTag("mode_adblock_only_com.demo.render_0").performClick()
        assertEquals(SandboxNetworkMode.ADBLOCK_ONLY, selectedMode)
    }
}
