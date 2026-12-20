package com.example.core

/**
 * DokunOku Lite v1.9.0 — Türkçe uyumlu cümle/satır bölme ve konum eşleme yardımcısı.
 * - "v1.9.0", "12,65 MB", "02.05.2026", "Dr.", "vb." gibi noktalarda yanlış bölme yapmaz.
 * - API 26+ karakter konumu (charIndex) veya dikey oran (fraction) ile tam cümleyi seçer.
 */
object SentenceSplitter {

    const val LONG_TEXT_MIN_CHARS = 90
    const val WINDOW_COOLDOWN_MS = 5000L

    data class SentenceSlice(
        val index: Int,
        val text: String,
        val startChar: Int,
        val endChar: Int
    )

    private val SAFE_ABBREVIATIONS = setOf(
        "dr", "prof", "av", "vb", "vs", "ör", "bkz", "no", "tel", "sn", "yy", "st", "cd", "mh", "sk", "apt"
    )

    fun isLongTextBlock(text: String): Boolean {
        val clean = text.trim()
        if (clean.length >= LONG_TEXT_MIN_CHARS) return true
        return splitSentences(clean).size >= 2
    }

    fun splitSentences(rawText: String): List<SentenceSlice> {
        val text = rawText.replace("\r\n", "\n").replace('\r', '\n')
        if (text.isBlank()) return emptyList()

        val result = mutableListOf<SentenceSlice>()
        var segStart = 0

        fun emitSegment(rawStart: Int, rawEnd: Int) {
            var s = rawStart
            var e = rawEnd
            while (s < e && (text[s].isWhitespace() || text[s] == '•')) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (s < e) {
                val piece = text.substring(s, e).trim()
                if (piece.isNotEmpty() && piece.any { it.isLetterOrDigit() }) {
                    result.add(SentenceSlice(result.size, piece, s, e))
                }
            }
        }

        var i = 0
        while (i < text.length) {
            val ch = text[i]

            // Satır sonu veya madde işareti (•) her zaman yeni parça başlatır
            if (ch == '\n' || ch == '•') {
                emitSegment(segStart, i)
                segStart = i + 1
                i++
                continue
            }

            // Satır içi " - " madde ayracı
            if (ch == '-' && i > 0 && text[i - 1] == ' ' && i + 1 < text.length && text[i + 1] == ' ') {
                if (i - segStart > 16) {
                    emitSegment(segStart, i)
                    segStart = i + 1
                    i++
                    continue
                }
            }

            if (ch == '.' || ch == '?' || ch == '!') {
                val isSplitPoint = when (ch) {
                    '?', '!' -> i == text.lastIndex || text[i + 1].isWhitespace()
                    else -> isSentenceEndingDot(text, i)
                }
                if (isSplitPoint) {
                    emitSegment(segStart, i + 1)
                    segStart = i + 1
                }
            }
            i++
        }

        emitSegment(segStart, text.length)
        return result
    }

    private fun isSentenceEndingDot(text: String, dotIndex: Int): Boolean {
        // Sona geldiyse (ör. "Bitti.") ancak sürüm/tarih değilse cümle sonudur
        val nextIsEndOrSpace = dotIndex == text.lastIndex || text[dotIndex + 1].isWhitespace()
        if (!nextIsEndOrSpace) {
            // "v1.9.0", "12.65", "02.05.2026", "hb.biz" -> bölme!
            return false
        }

        val prev = if (dotIndex > 0) text[dotIndex - 1] else ' '
        // "1." gibi liste numarası -> satır başındaysa bölme
        if (prev.isDigit()) {
            val tokenStart = findTokenStart(text, dotIndex)
            val beforeDot = text.substring(tokenStart, dotIndex)
            if (beforeDot.length <= 2 && (tokenStart == 0 || text[tokenStart - 1] == '\n')) {
                return false
            }
            // "v1.9.0." veya "02.05.2026." gibi rakam bitişli tarih/sürüm cümle sonu olabilir
            if (beforeDot.contains('.')) {
                // Noktadan sonra yeni cümle başlamıyorsa bölme
                val nextChar = nextNonWhitespaceChar(text, dotIndex + 1)
                if (nextChar != null && nextChar.isLowerCase()) return false
            }
        }

        // Bilinen Türkçe kısaltmalar ("Dr.", "vb.", "vs.") -> bölme!
        val tokenStart = findTokenStart(text, dotIndex)
        val prevWord = text.substring(tokenStart, dotIndex).lowercase()
        if (prevWord in SAFE_ABBREVIATIONS) {
            return false
        }

        // Sonraki karakter küçük harfse muhtemelen cümle ortasıdır
        val nextChar = nextNonWhitespaceChar(text, dotIndex + 1)
        if (nextChar != null && nextChar.isLowerCase()) {
            return false
        }
        return true
    }

    private fun findTokenStart(text: String, dotIndex: Int): Int {
        var idx = dotIndex
        while (idx > 0 && !text[idx - 1].isWhitespace() && text[idx - 1] != '(' && text[idx - 1] != '•') {
            idx--
        }
        return idx
    }

    private fun nextNonWhitespaceChar(text: String, start: Int): Char? {
        var idx = start
        while (idx < text.length && text[idx].isWhitespace()) idx++
        return if (idx < text.length) text[idx] else null
    }

    fun pickSentenceByCharIndex(slices: List<SentenceSlice>, charIndex: Int): SentenceSlice? {
        if (slices.isEmpty()) return null
        val safeIdx = charIndex.coerceAtLeast(0)
        slices.firstOrNull { safeIdx in it.startChar..it.endChar }?.let { return it }
        return slices.minByOrNull { slice ->
            when {
                safeIdx < slice.startChar -> slice.startChar - safeIdx
                safeIdx > slice.endChar -> safeIdx - slice.endChar
                else -> 0
            }
        }
    }

    fun pickSentenceByVerticalFraction(slices: List<SentenceSlice>, fraction: Float): SentenceSlice? {
        if (slices.isEmpty()) return null
        if (slices.size == 1) return slices[0]
        val clamped = fraction.coerceIn(0f, 0.9999f)
        val idx = (clamped * slices.size).toInt().coerceIn(0, slices.lastIndex)
        return slices[idx]
    }
}
