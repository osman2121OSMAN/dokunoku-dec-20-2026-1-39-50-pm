package com.master.sandbox

import com.example.BuildConfig
import com.master.sandbox.domain.model.LogSeverity
import com.master.sandbox.domain.model.SandboxApp
import com.master.sandbox.domain.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxDomainTest {

    @Test
    fun applicationId_isMasterSandbox() {
        assertEquals("com.master.sandbox", BuildConfig.APPLICATION_ID)
    }

    @Test
    fun versionCode_isIncremented() {
        assertTrue(BuildConfig.VERSION_CODE >= 17)
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
    }

    @Test
    fun logSeverity_parsesCaseInsensitiveAndFallsBackToInfo() {
        assertEquals(LogSeverity.PASS, LogSeverity.fromString("pass"))
        assertEquals(LogSeverity.ERROR, LogSeverity.fromString("ERROR"))
        assertEquals(LogSeverity.WARN, LogSeverity.fromString("Warn"))
        assertEquals(LogSeverity.INFO, LogSeverity.fromString("unknown_value"))
    }

    @Test
    fun themeMode_parsesSafelyAndDefaultsToDark() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromString("light"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromString("SYSTEM"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromString(null))
        assertEquals(ThemeMode.DARK, ThemeMode.fromString("invalid"))
    }

    @Test
    fun sandboxApp_defaultValuesAreSafe() {
        val app = SandboxApp(
            packageName = "org.example.demo",
            appName = "Demo",
            versionName = "1.0.0",
            sandboxDir = "/data/user/0/com.master.sandbox/sandboxes/slot0/org.example.demo"
        )
        assertNull(app.iconPath)
        assertEquals(0L, app.totalSizeBytes)
        assertEquals(0, app.slotId)
        assertEquals(true, app.adBlockEnabled)
        assertEquals(false, app.gmsBlockEnabled)
        assertEquals(false, app.offlineOnly)
        assertEquals(0L, app.lastLaunchedAt)
    }
}
