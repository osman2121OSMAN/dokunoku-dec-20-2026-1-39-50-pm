package com.example

import com.example.core.EventDebounceFilter
import com.example.core.NodeHierarchyResolver
import com.example.core.NoiseFilter
import com.example.core.PasswordSpeakMode
import com.example.core.ReaderSettings
import com.example.core.SemanticNode
import com.example.core.SingleTapPolicy
import com.example.core.SmartContentFilter
import com.example.core.UnlabeledIconPolicy
import com.example.core.VerbosityProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DokunOkuCoreTest {

    @Test
    fun liteDefaults_disableScrollSpamAndEnableLiveCaption() {
        val defaults = ReaderSettings()
        assertFalse(defaults.announceScrollPosition)
        assertTrue(defaults.liveCaptionEnabled)
        assertTrue(defaults.greenFocusBoxEnabled)
        assertTrue(defaults.clickSoundEnabled)
        assertEquals("tr-TR", defaults.languageTag)
    }

    @Test
    fun singleTapPolicy_neverEnablesTouchExploration() {
        val policy = SingleTapPolicy()
        assertFalse(policy.touchExplorationFlagEnabled)

        var executed = false
        policy.handleTap(
            settings = ReaderSettings(optionalFocusModeEnabled = false),
            nodeId = "btn1",
            currentFocusedNodeId = null,
            onFocusOnly = { error("Should not focus-only in single-tap mode") },
            onExecuteAndSpeak = { executed = true }
        )
        assertTrue(executed)
    }

    @Test
    fun optionalFocusMode_focusesFirstThenActivates() {
        val policy = SingleTapPolicy()
        var focusCount = 0
        var execCount = 0
        val settings = ReaderSettings(optionalFocusModeEnabled = true)

        policy.handleTap(settings, "btn1", null, { focusCount++ }, { execCount++ })
        assertEquals(1, focusCount)
        assertEquals(0, execCount)

        policy.handleTap(settings, "btn1", "btn1", { focusCount++ }, { execCount++ })
        assertEquals(1, focusCount)
        assertEquals(1, execCount)
    }

    @Test
    fun debounceFilter_suppressesRapidDuplicates() {
        val filter = EventDebounceFilter()
        assertTrue(filter.shouldAllow("Kaydet", 1000L, 500))
        assertFalse(filter.shouldAllow("Kaydet", 1200L, 500))
        assertTrue(filter.shouldAllow("Kaydet", 1600L, 500))
        assertTrue(filter.shouldAllow("İptal", 1650L, 500))
    }

    @Test
    fun hierarchyResolver_extractsChildAndCustomLabel() {
        val resolver = NodeHierarchyResolver()
        val nested = SemanticNode(
            id = "parent_box",
            text = "",
            contentDescription = "",
            children = listOf(SemanticNode(id = "child_txt", text = "Devam Et"))
        )
        val resolvedChild = resolver.resolveLabel(nested) { null }
        assertEquals("Devam Et", resolvedChild.text)
        assertFalse(resolvedChild.isUnlabeled)

        val resolvedCustom = resolver.resolveLabel(nested) { if (it == "parent_box") "Özel Buton" else null }
        assertEquals("Özel Buton", resolvedCustom.text)
        assertTrue(resolvedCustom.isCustomLabel)
    }

    @Test
    fun contentFilter_protectsPasswordsAndFormatsStateAndIndex() {
        val filter = SmartContentFilter()
        val pwdNode = SemanticNode(id = "pwd", text = "Gizli1234", isPassword = true)
        val pwdRes = filter.formatNodeSpeech(
            pwdNode,
            NodeHierarchyResolver.ResolvedLabel("Gizli1234", false, false),
            ReaderSettings(passwordSpeakMode = PasswordSpeakMode.LABEL_ONLY)
        )
        assertEquals("Şifre alanı", pwdRes.speech)
        assertFalse(pwdRes.speech.contains("Gizli1234"))

        val switchNode = SemanticNode(
            id = "sw_1",
            text = "Wi-Fi",
            stateLabel = "Açık",
            collectionIndex = 2,
            collectionCount = 5
        )
        val switchRes = filter.formatNodeSpeech(
            switchNode,
            NodeHierarchyResolver.ResolvedLabel("Wi-Fi", false, false),
            ReaderSettings(verbosityProfile = VerbosityProfile.MEDIUM, announceCollectionIndex = true)
        )
        assertEquals("Wi-Fi. Açık. 2/5", switchRes.speech)

        val unlabeled = SemanticNode("u1", "", roleLabel = "Simge")
        val silent = filter.formatNodeSpeech(
            unlabeled,
            NodeHierarchyResolver.ResolvedLabel("", false, true),
            ReaderSettings(unlabeledIconPolicy = UnlabeledIconPolicy.SILENT)
        )
        assertFalse(silent.shouldSpeak)
    }

    @Test
    fun noiseFilter_blocksImeWindowsAndSelectionToolbar() {
        val ownPkg = "com.aistudio.dokunoku.pfrxkt"

        assertTrue(NoiseFilter.isKeyboardOrImePackage("com.google.android.inputmethod.latin"))
        assertTrue(NoiseFilter.isKeyboardOrImePackage("com.miui.ime"))
        assertFalse(NoiseFilter.isKeyboardOrImePackage("com.whatsapp"))

        assertTrue(NoiseFilter.isNoisyWindowTransition("com.google.android.inputmethod.latin", "Gboard", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.whatsapp", "Klavye", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.whatsapp", "Sağ el", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition(ownPkg, "Ayarlar", ownPkg))
        assertFalse(NoiseFilter.isNoisyWindowTransition("com.whatsapp", "WhatsApp", ownPkg))

        assertTrue(NoiseFilter.isActionModeToolbarLabel("Tümünü seç"))
        assertTrue(NoiseFilter.isActionModeToolbarLabel("Kes"))
        assertTrue(NoiseFilter.isActionModeToolbarLabel("Kopyala"))
        assertTrue(NoiseFilter.isActionModeToolbarLabel("Tümünü seç Kes Kopyala"))
        assertTrue(
            NoiseFilter.isActionModeToolbarLabel(
                "Eylem",
                viewId = "android:id/floating_toolbar_menu_item"
            )
        )
        assertFalse(NoiseFilter.isActionModeToolbarLabel("Ayarlar"))
    }
}
