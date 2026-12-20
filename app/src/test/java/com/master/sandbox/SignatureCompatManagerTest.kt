package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.compat.SignatureCaptureSource
import com.master.sandbox.core.compat.SignatureCompatManager
import com.master.sandbox.core.compat.SlotSignatureRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SignatureCompatManagerTest {

    private lateinit var context: Context
    private lateinit var manager: SignatureCompatManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = SignatureCompatManager(context)
        manager.clearAll()
    }

    @After
    fun tearDown() {
        manager.clearAll()
    }

    @Test
    fun capturesHostPackageOrSavesAndVerifiesPerSlotSha256Signatures() {
        val sampleDigest = "A1:B2:C3:D4:E5:F6:01:02:03:04:05:06:07:08:09:0A:" +
            "11:12:13:14:15:16:17:18:19:1A:1B:1C:1D:1E:1F:20"
        val saved = manager.saveRecord(
            SlotSignatureRecord(
                packageName = "com.example.target",
                slotId = 1,
                versionCode = 240L,
                versionName = "2.4.0",
                signingSha256List = listOf(sampleDigest),
                primarySha256 = sampleDigest,
                signingAlgorithm = "SHA256withRSA",
                hasMultipleSigners = false,
                hasSigningHistory = false,
                source = SignatureCaptureSource.MANUAL_OVERRIDE
            )
        )

        val expectedHex = "a1b2c3d4e5f60102030405060708090a1112131415161718191a1b1c1d1e1f20"
        assertEquals(expectedHex, saved.primarySha256)

        // Verify persistence across new manager instance
        val reloaded = SignatureCompatManager(context)
        val loaded = reloaded.getRecord("com.example.target", 1)
        assertNotNull(loaded)
        assertEquals(240L, loaded?.versionCode)
        assertEquals(expectedHex, loaded?.primarySha256)

        val matched = reloaded.verifyPackageIdentity(
            packageName = "com.example.target",
            slotId = 1,
            observedPackageName = "com.example.target",
            observedSha256 = expectedHex.uppercase()
        )
        assertTrue(matched.recordFound)
        assertTrue(matched.packageMatched)
        assertTrue(matched.signatureMatched)
        assertFalse(matched.shouldSpoofVirtualSignature)

        val mismatched = reloaded.verifyPackageIdentity(
            packageName = "com.example.target",
            slotId = 1,
            observedPackageName = "com.example.target",
            observedSha256 = "f".repeat(64)
        )
        assertTrue(mismatched.recordFound)
        assertTrue(mismatched.packageMatched)
        assertFalse(mismatched.signatureMatched)
        assertTrue(mismatched.shouldSpoofVirtualSignature)

        // Verify captureAndSaveForSlot works cleanly on Robolectric installed host package
        val hostCapture = reloaded.captureAndSaveForSlot(context.packageName, 0)
        // Robolectric test host package may or may not attach signing certs; ensure call never crashes
        assertNotNull(hostCapture)
    }
}
