package com.master.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.master.sandbox.core.stub.StubRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StubRegistryTest {

    private lateinit var context: Context
    private lateinit var stubRegistry: StubRegistry

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        stubRegistry = StubRegistry(context)
        stubRegistry.releaseAll()
    }

    @Test
    fun verifyManifestRegistration_confirmsAll32StubComponentsExportedFalse() {
        val audit = stubRegistry.verifyManifestRegistration()
        assertTrue(
            "Missing=${audit.missingComponents}, Misconfigured=${audit.misconfiguredComponents}",
            audit.isComplete
        )
        assertEquals(StubRegistry.TOTAL_STUB_COMPONENTS, audit.verifiedCount)
        assertTrue(audit.missingComponents.isEmpty())
        assertTrue(audit.misconfiguredComponents.isEmpty())
    }

    @Test
    fun assign_isIdempotentForSameSlotAndSeparatesDifferentSlots() {
        val a1 = stubRegistry.assign("com.demo.game", 0)
        val a1Again = stubRegistry.assign("com.demo.game", 0)
        val a2 = stubRegistry.assign("com.demo.game", 1)
        val b1 = stubRegistry.assign("com.other.app", 0)

        assertEquals(a1.descriptor.processIndex, a1Again.descriptor.processIndex)
        assertNotEquals(a1.descriptor.processIndex, a2.descriptor.processIndex)
        assertNotEquals(a2.descriptor.processIndex, b1.descriptor.processIndex)
        assertEquals(3, stubRegistry.activeAssignments().size)
        assertEquals(5, stubRegistry.freeProcessIndices().size)
    }

    @Test
    fun assign_evictsLruWhenPoolFull_andRejectsWhenReuseDisabled() {
        for (slot in 0 until StubRegistry.PROCESS_COUNT) {
            stubRegistry.assign("com.pool.app", slot)
        }
        assertTrue(stubRegistry.freeProcessIndices().isEmpty())

        var threwWhenFull = false
        try {
            stubRegistry.assign("com.pool.overflow", 0, reuseLruWhenFull = false)
        } catch (_: IllegalStateException) {
            threwWhenFull = true
        }
        assertTrue(threwWhenFull)

        // Touch slot 0 so slot 1 becomes the least recently used slot.
        Thread.sleep(5)
        stubRegistry.getAssignment("com.pool.app", 0)

        val recycled = stubRegistry.assign("com.pool.overflow", 0, reuseLruWhenFull = true)
        assertEquals(2, recycled.descriptor.processIndex)
        assertNull(stubRegistry.resolveForSlot("com.pool.app", 1))
        assertEquals(1, stubRegistry.resolveForSlot("com.pool.app", 0)?.processIndex)
    }

    @Test
    fun resolveComponents_andRelease_workCorrectly() {
        val activity = stubRegistry.resolveActivityFor("org.sample.app", 2)
        val service = stubRegistry.resolveServiceFor("org.sample.app", 2)
        val receiver = stubRegistry.resolveReceiverFor("org.sample.app", 2)
        val authority = stubRegistry.resolveProviderAuthorityFor("org.sample.app", 2)
        val processName = stubRegistry.resolveProcessNameFor("org.sample.app", 2)

        assertEquals("com.master.sandbox.core.stub.StubActivityP1", activity.className)
        assertEquals("com.master.sandbox.core.stub.StubServiceP1", service.className)
        assertEquals("com.master.sandbox.core.stub.StubBroadcastReceiverP1", receiver.className)
        assertEquals("com.master.sandbox.stub.provider.p1", authority)
        assertEquals("com.master.sandbox:p1", processName)

        val released = stubRegistry.release("org.sample.app", 2)
        assertFalse(released == null)
        assertNull(stubRegistry.resolveForSlot("org.sample.app", 2))
        assertEquals(8, stubRegistry.freeProcessIndices().size)
    }
}
