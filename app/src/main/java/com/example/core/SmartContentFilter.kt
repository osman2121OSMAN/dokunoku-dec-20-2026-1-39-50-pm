package com.example.core

/**
 * Sadeleştirilmiş konuşma biçimlendirici:
 * Dokunulan öğenin metni, durumu (Açık/Kapalı) ve isteğe bağlı liste sırasını üretir.
 */
class SmartContentFilter {

    fun formatNodeSpeech(
        node: SemanticNode,
        resolved: NodeHierarchyResolver.ResolvedLabel,
        settings: ReaderSettings
    ): FormatResult {
        if (node.isPassword) {
            return FormatResult(
                speech = when (settings.passwordSpeakMode) {
                    PasswordSpeakMode.LABEL_ONLY -> "Şifre alanı"
                    PasswordSpeakMode.DOT_COUNT -> {
                        val len = node.text?.length ?: 0
                        if (len > 0) "Şifre alanı, $len karakter" else "Şifre alanı, boş"
                    }
                    PasswordSpeakMode.SILENT -> ""
                },
                playClickCueOnly = false,
                shouldSpeak = settings.passwordSpeakMode != PasswordSpeakMode.SILENT
            )
        }

        if (resolved.isUnlabeled) {
            return when (settings.unlabeledIconPolicy) {
                UnlabeledIconPolicy.SILENT -> FormatResult("", playClickCueOnly = false, shouldSpeak = false)
                UnlabeledIconPolicy.CLICK_SOUND_ONLY -> FormatResult("", playClickCueOnly = true, shouldSpeak = false)
                UnlabeledIconPolicy.ANNOUNCE_ROLE_POSITION -> {
                    val posPart = if (node.collectionIndex != null && node.collectionCount != null && node.collectionCount > 0) {
                        ". ${node.collectionIndex}/${node.collectionCount}"
                    } else ""
                    FormatResult("Etiketsiz ${node.roleLabel.lowercase()}$posPart", false, true)
                }
            }
        }

        val parts = mutableListOf<String>()
        parts += resolved.text

        if (settings.verbosityProfile != VerbosityProfile.LOW && !node.stateLabel.isNullOrBlank()) {
            parts += node.stateLabel
        }
        if (settings.announceElementRole && node.roleLabel.isNotBlank() && node.roleLabel != "Öğe" && node.roleLabel != "Metin") {
            parts += node.roleLabel
        }
        if (settings.announceCollectionIndex && settings.verbosityProfile != VerbosityProfile.LOW) {
            if (node.collectionIndex != null && node.collectionCount != null && node.collectionCount > 0) {
                parts += "${node.collectionIndex}/${node.collectionCount}"
            }
        }
        return FormatResult(parts.joinToString(". "), playClickCueOnly = false, shouldSpeak = true)
    }

    data class FormatResult(
        val speech: String,
        val playClickCueOnly: Boolean,
        val shouldSpeak: Boolean
    )
}
