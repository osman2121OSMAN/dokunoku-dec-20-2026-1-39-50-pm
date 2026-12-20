package com.example

import com.example.core.EventDebounceFilter
import com.example.core.FocusBoxDuration
import com.example.core.NodeHierarchyResolver
import com.example.core.NoiseFilter
import com.example.core.PasswordSpeakMode
import com.example.core.ReaderSettings
import com.example.core.ScanHelpers
import com.example.core.SemanticNode
import com.example.core.SentenceSplitter
import com.example.core.SingleTapPolicy
import com.example.core.SmartContentFilter
import com.example.core.TtsTextNormalizer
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
    fun liteDefaults_matchV150Requirements() {
        val defaults = ReaderSettings()
        assertFalse(defaults.announceScrollPosition)
        assertFalse(defaults.announceWindowTransitions)
        assertTrue(defaults.sentenceBySentenceLongText)
        assertTrue(defaults.liveCaptionEnabled)
        assertTrue(defaults.greenFocusBoxEnabled)
        assertTrue(defaults.clickSoundEnabled)
        assertEquals("tr-TR", defaults.languageTag)
        assertEquals(700, defaults.debounceWindowMs)
        assertEquals(FocusBoxDuration.TWO_SEC.durationMs, defaults.focusBoxDurationMs)
        assertEquals(4, FocusBoxDuration.entries.size)
        assertEquals(-1L, FocusBoxDuration.UNTIL_NEXT_TAP.durationMs)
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
    fun debounceFilter_suppressesRapidDuplicatesAndSameNodeStateToggleWithin700ms() {
        val filter = EventDebounceFilter()
        val key = "com.android.settings|adsız bluetooth cihazlarını göster"
        assertTrue(filter.shouldAllow("Adsız Bluetooth cihazlarını göster. Kapalı", 1000L, 700, nodeKey = key))
        assertFalse(filter.shouldAllow("Adsız Bluetooth cihazlarını göster. Açık", 1250L, 700, nodeKey = key))
        assertFalse(filter.shouldAllow("Adsız Bluetooth cihazlarını göster. Açık", 1650L, 700, nodeKey = key))
        // After 700ms a deliberate second tap is allowed again
        assertTrue(filter.shouldAllow("Adsız Bluetooth cihazlarını göster. Kapalı", 1750L, 700, nodeKey = key))
        // Different item is allowed immediately
        assertTrue(filter.shouldAllow("İptal", 1800L, 700, nodeKey = "com.android.settings|iptal"))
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
    fun noiseFilter_blocksSystemUiImeWindowsAndSelectionToolbar() {
        val ownPkg = "com.aistudio.dokunoku.pfrxkt"

        assertTrue(NoiseFilter.isKeyboardOrImePackage("com.google.android.inputmethod.latin"))
        assertTrue(NoiseFilter.isKeyboardOrImePackage("com.miui.ime"))
        assertFalse(NoiseFilter.isKeyboardOrImePackage("com.whatsapp"))

        assertTrue(NoiseFilter.isNoisyWindowTransition("com.android.systemui", "Sistem Arayüzü", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.miui.home", "Sistem Arayüzü", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.google.android.inputmethod.latin", "Gboard", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.whatsapp", "Klavye", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.whatsapp", "Sağ el", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition(ownPkg, "Ayarlar", ownPkg))
        assertFalse(NoiseFilter.isNoisyWindowTransition("com.google.android.apps.messaging", "Mesajlar", ownPkg))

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
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.miui.home", "App finder", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.android.launcher", "Uygulama bulucu", ownPkg))
        assertFalse(NoiseFilter.isActionModeToolbarLabel("Ayarlar"))
    }

    @Test
    fun scanHelpers_windowFilteringAllowsOwnMainActivityButSkipsOwnOverlays() {
        val ownPkg = "com.aistudio.dokunoku.pfrxkt"

        assertFalse(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_ACCESSIBILITY_OVERLAY, "com.android.settings", ownPkg))
        assertFalse(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_INPUT_METHOD, "com.google.android.inputmethod.latin", ownPkg))
        assertFalse(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_SYSTEM, "com.android.systemui", ownPkg))
        assertFalse(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, "com.google.android.inputmethod.latin", ownPkg))

        // DokunOku overlay titles must be skipped
        assertFalse(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, ownPkg, ownPkg, "DokunOku Overlay Tara Açık"))
        assertFalse(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, ownPkg, ownPkg, "Tara Açık"))

        // DokunOku MainActivity (TYPE_APPLICATION) MUST be scannable!
        assertTrue(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, ownPkg, ownPkg, "DokunOku"))
        assertTrue(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, "com.android.settings", ownPkg))
        assertTrue(ScanHelpers.shouldInspectWindow(ScanHelpers.WINDOW_TYPE_APPLICATION, "com.google.android.apps.messaging", ownPkg))
    }

    @Test
    fun scanHelpers_focusBoxBoundsRejectsEmptyStatusBarAndFullScreen() {
        // Normal app row
        assertTrue(ScanHelpers.isValidFocusBoxBounds(24, 300, 1056, 420, 1080, 2400, 110, hasLabel = true))
        // Empty label
        assertFalse(ScanHelpers.isValidFocusBoxBounds(24, 300, 1056, 420, 1080, 2400, 110, hasLabel = false))
        // Inside status bar (top-right stray box)
        assertFalse(ScanHelpers.isValidFocusBoxBounds(900, 12, 1060, 96, 1080, 2400, 110, hasLabel = true))
        // Full-screen wrapper
        assertFalse(ScanHelpers.isValidFocusBoxBounds(0, 0, 1080, 2400, 1080, 2400, 110, hasLabel = true))
        // Tiny/empty bounds
        assertFalse(ScanHelpers.isValidFocusBoxBounds(100, 200, 104, 204, 1080, 2400, 110, hasLabel = true))
    }

    @Test
    fun scanHelpers_shortTapAndTwoFingerSwipeClassifiersWork() {
        assertTrue(ScanHelpers.isShortTapGesture(maxMoveDistancePx = 0f, durationMs = 80L))
        assertTrue(ScanHelpers.isShortTapGesture(maxMoveDistancePx = 17.5f, durationMs = 249L))
        assertFalse(ScanHelpers.isShortTapGesture(maxMoveDistancePx = 18f, durationMs = 100L))
        assertFalse(ScanHelpers.isShortTapGesture(maxMoveDistancePx = 4f, durationMs = 251L))
        assertFalse(ScanHelpers.isShortTapGesture(maxMoveDistancePx = 65f, durationMs = 120L))

        assertTrue(ScanHelpers.isValidSwipeDistance(120f))
        assertFalse(ScanHelpers.isValidSwipeDistance(20f))
    }

    @Test
    fun scanHelpers_rectSelectionReturnsOnlyIntersectingItemsSortedTopToBottom() {
        val items = listOf(
            ScanHelpers.IntersectedTextItem("Akbank Başlık", 20, 100, 400, 160),
            ScanHelpers.IntersectedTextItem("Kartınızla 450 TL işlem yapıldı.", 40, 520, 900, 620),
            ScanHelpers.IntersectedTextItem("14:32", 800, 630, 920, 670),
            ScanHelpers.IntersectedTextItem("Bir sonraki mesaj özeti", 40, 300, 880, 400),
            ScanHelpers.IntersectedTextItem("Kartınızla 450 TL işlem yapıldı.", 40, 520, 900, 620)
        )
        val matched = ScanHelpers.filterAndSortIntersecting(
            selectionLeft = 100,
            selectionTop = 280,
            selectionRight = 600,
            selectionBottom = 600,
            items = items
        )
        assertEquals(
            listOf("Bir sonraki mesaj özeti", "Kartınızla 450 TL işlem yapıldı."),
            matched.map { it.text }
        )
    }

    @Test
    fun scanHelpers_flickVelocityDirectionAndExpandedBoundsWork() {
        // Natural vertical scroll (>= 60 px, >= 350 px/s) passes through to underlying app
        assertTrue(ScanHelpers.isFlickGesture(distancePx = 190f, durationMs = 180L, velocityX = 40f, velocityY = -1450f))
        assertTrue(ScanHelpers.isFlickGesture(distancePx = 85f, durationMs = 240L, velocityX = 10f, velocityY = -420f))
        assertTrue(ScanHelpers.isFlickGesture(distancePx = 60f, durationMs = 160L, velocityX = 0f, velocityY = 360f))
        // Slow drag for reading items (< 350 px/s) must NOT become a scroll pass-through
        assertFalse(ScanHelpers.isFlickGesture(distancePx = 220f, durationMs = 680L, velocityX = 10f, velocityY = -320f))
        assertFalse(ScanHelpers.isFlickGesture(distancePx = 120f, durationMs = 500L, velocityX = 10f, velocityY = -280f))
        // Short jitter (< 60 px) must NOT become a scroll pass-through
        assertFalse(ScanHelpers.isFlickGesture(distancePx = 30f, durationMs = 90L, velocityX = 10f, velocityY = -1200f))

        // Direction mapping: finger up (dy < 0) scrolls content DOWN / forward
        assertEquals(ScanHelpers.ScrollDirection.DOWN, ScanHelpers.classifySwipeDirection(15f, -200f))
        assertTrue(ScanHelpers.isForwardScroll(ScanHelpers.ScrollDirection.DOWN))
        assertEquals(ScanHelpers.ScrollDirection.UP, ScanHelpers.classifySwipeDirection(10f, 220f))
        assertFalse(ScanHelpers.isForwardScroll(ScanHelpers.ScrollDirection.UP))
        assertEquals(ScanHelpers.ScrollDirection.RIGHT, ScanHelpers.classifySwipeDirection(-240f, 25f))
        assertTrue(ScanHelpers.isForwardScroll(ScanHelpers.ScrollDirection.RIGHT))
        assertEquals(ScanHelpers.ScrollDirection.LEFT, ScanHelpers.classifySwipeDirection(240f, 25f))
        assertFalse(ScanHelpers.isForwardScroll(ScanHelpers.ScrollDirection.LEFT))

        // Expanded swipe end extends a short vertical flick inside safe screen margins
        val (_, expandedY) = ScanHelpers.computeExpandedSwipeEnd(
            startX = 540f,
            startY = 1400f,
            endX = 540f,
            endY = 1220f,
            screenWidth = 1080,
            screenHeight = 2400
        )
        assertTrue(expandedY < 1000f && expandedY >= 28f)
    }

    @Test
    fun ttsTextNormalizer_fixesTurkishAllCapsPreservesAcronymsAndShortensUrls() {
        assertEquals("Hepsiburada", TtsTextNormalizer.normalizeForSpeech("HEPSIBURADA"))
        assertEquals("Yurtdışı", TtsTextNormalizer.normalizeForSpeech("YURTDISI"))
        assertEquals("Akbank", TtsTextNormalizer.normalizeForSpeech("AKBANK"))
        assertEquals("Güvenlik", TtsTextNormalizer.normalizeForSpeech("GÜVENLİK"))

        // Real acronyms stay uppercase
        assertEquals("SMS URL PDF TL GB IBAN", TtsTextNormalizer.normalizeForSpeech("SMS URL PDF TL GB IBAN"))

        // Long SMS with URL & Mersis gets cleanly shortened by default
        val sms = "HEPSIBURADA kargonuz yolda. Takip: https://hb.biz/abc12345. Mersis:0265123456789012"
        val spoken = TtsTextNormalizer.normalizeForSpeech(sms, shortenUrls = true)
        assertEquals("Hepsiburada kargonuz yolda. Takip: bağlantı. Mersis", spoken)

        // With shortenUrls = false, URL stays intact while all-caps still reads naturally
        val rawUrlSpoken = TtsTextNormalizer.normalizeForSpeech(sms, shortenUrls = false)
        assertTrue(rawUrlSpoken.startsWith("Hepsiburada kargonuz yolda."))
        assertTrue(rawUrlSpoken.contains("https://hb.biz/abc12345"))

        // SHA-256 hash, truncated hash, markdown symbols, equals, and bare arrows
        val tech = "### *SHA* `67d69d986ab9262bc627b6f3fef1a5e727916e1bddf6bea170251d7f55794f38` | versionCode=10 | 67d69d98...94f38 ▲"
        val techSpoken = TtsTextNormalizer.normalizeForSpeech(tech)
        assertFalse(techSpoken.contains("#"))
        assertFalse(techSpoken.contains("*"))
        assertFalse(techSpoken.contains("`"))
        assertFalse(techSpoken.contains("="))
        assertFalse(techSpoken.contains("|"))
        assertFalse(techSpoken.contains("▲"))
        assertTrue(techSpoken.contains("uzun kod"))
        assertTrue(techSpoken.contains("versionCode 10"))
    }

    @Test
    fun sentenceSplitter_splitsTurkishTextSafelyWithoutBreakingVersionsOrDates() {
        val longMsg = "DokunOku v1.9.0 sürümü 02.05.2026 tarihinde hazırlandı ve boyutu 12,65 MB oldu. İkinci cümle burada başlıyor! Üçüncü soru nedir?\nDördüncü satır • Beşinci madde"
        assertTrue(SentenceSplitter.isLongTextBlock(longMsg))
        val slices = SentenceSplitter.splitSentences(longMsg)
        assertEquals(5, slices.size)
        assertTrue(slices[0].text.contains("v1.9.0") && slices[0].text.contains("02.05.2026") && slices[0].text.contains("12,65 MB"))
        assertEquals("İkinci cümle burada başlıyor!", slices[1].text)
        assertEquals("Üçüncü soru nedir?", slices[2].text)
        assertEquals("Dördüncü satır", slices[3].text)
        assertEquals("Beşinci madde", slices[4].text)

        assertEquals(slices[0], SentenceSplitter.pickSentenceByCharIndex(slices, 12))
        assertEquals(slices[1], SentenceSplitter.pickSentenceByCharIndex(slices, slices[1].startChar + 3))
        assertEquals(slices[0], SentenceSplitter.pickSentenceByVerticalFraction(slices, 0.05f))
        assertEquals(slices[4], SentenceSplitter.pickSentenceByVerticalFraction(slices, 0.95f))
    }

    @Test
    fun noiseFilter_windowPolicyBlocksDefaultOffSamePackageCooldownAndRecorderToasts() {
        val ownPkg = "com.aistudio.dokunoku.pfrxkt"

        // Default OFF suppresses every transition
        assertFalse(
            NoiseFilter.shouldAnnounceWindowTransition(
                announceEnabled = false,
                packageName = "com.android.settings",
                windowTitle = "Ayarlar",
                ownPackage = ownPkg,
                lastAnnouncedPackage = "",
                lastAnnouncedTimeMs = 0L,
                nowMs = 10_000L
            )
        )

        // Screen recorder & toast messages always suppressed
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.miui.screenrecorder", "Kayıt durduruldu", ownPkg))
        assertTrue(NoiseFilter.isNoisyWindowTransition("com.android.systemui", "Ekran görüntüsü kaydedildi", ownPkg))
        assertFalse(
            NoiseFilter.shouldAnnounceWindowTransition(
                announceEnabled = true,
                packageName = "com.miui.screenrecorder",
                windowTitle = "Kayıt durduruldu",
                ownPackage = ownPkg,
                lastAnnouncedPackage = "",
                lastAnnouncedTimeMs = 0L,
                nowMs = 10_000L
            )
        )

        // Enabled: first app allowed
        assertTrue(
            NoiseFilter.shouldAnnounceWindowTransition(
                announceEnabled = true,
                packageName = "com.android.settings",
                windowTitle = "Ayarlar",
                ownPackage = ownPkg,
                lastAnnouncedPackage = "",
                lastAnnouncedTimeMs = 0L,
                nowMs = 10_000L
            )
        )

        // Enabled: same package sub-screen/back suppressed even after 10 seconds
        assertFalse(
            NoiseFilter.shouldAnnounceWindowTransition(
                announceEnabled = true,
                packageName = "com.android.settings",
                windowTitle = "Ekran ve parlaklık",
                ownPackage = ownPkg,
                lastAnnouncedPackage = "com.android.settings",
                lastAnnouncedTimeMs = 10_000L,
                nowMs = 25_000L
            )
        )

        // Enabled: different package inside 5s cooldown suppressed
        assertFalse(
            NoiseFilter.shouldAnnounceWindowTransition(
                announceEnabled = true,
                packageName = "com.google.android.apps.messaging",
                windowTitle = "Mesajlar",
                ownPackage = ownPkg,
                lastAnnouncedPackage = "com.android.settings",
                lastAnnouncedTimeMs = 10_000L,
                nowMs = 13_500L
            )
        )

        // Enabled: different package after 5s cooldown allowed
        assertTrue(
            NoiseFilter.shouldAnnounceWindowTransition(
                announceEnabled = true,
                packageName = "com.google.android.apps.messaging",
                windowTitle = "Mesajlar",
                ownPackage = ownPkg,
                lastAnnouncedPackage = "com.android.settings",
                lastAnnouncedTimeMs = 10_000L,
                nowMs = 15_500L
            )
        )
    }
}
