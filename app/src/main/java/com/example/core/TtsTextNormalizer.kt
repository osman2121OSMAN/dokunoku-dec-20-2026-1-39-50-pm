package com.example.core

import java.util.Locale

/**
 * DokunOku Lite v1.8.0 — Saf Kotlin (unit test edilebilir) Türkçe TTS metin normalleştirici.
 * - 4+ harfli tamamen BÜYÜK harfli kelimeleri (HEPSIBURADA, YURTDISI, AKBANK vb.)
 *   doğal okunuşa çevirir; gerçek kısaltmaları (SMS, URL, PDF, TL, GB, IBAN vb.) korur.
 * - Varsayılan açık seçenekle uzun URL'leri "bağlantı", Mersis numaralarını "Mersis" diye kısaltır.
 */
object TtsTextNormalizer {
    private val TR_LOCALE = Locale.forLanguageTag("tr-TR")
    private const val TURKISH_SPECIAL_CHARS = "ÇĞİÖŞÜçğıöşü"

    private val PRESERVED_ACRONYMS = setOf(
        "IBAN", "TCKN", "IMEI", "HDMI", "HTTP", "HTTPS", "JPEG", "MPEG", "WIFI", "USSD",
        "HTML", "JSON", "NATO", "TBMM", "SGK", "PTT", "MNG", "YDS", "ALF", "DGS", "KPSS"
    )

    // ASCII ile yazılmış yaygın Türkçe büyük harfli SMS/uygulama kelimelerinin doğru Türkçe biçimleri
    private val TURKISH_ASCII_WORD_OVERRIDES = mapOf(
        "YURTDISI" to "Yurtdışı",
        "MUSTERI" to "Müşteri",
        "SIPARIS" to "Sipariş",
        "ILETISIM" to "İletişim",
        "BILGI" to "Bilgi",
        "BILGILER" to "Bilgiler",
        "ISLEM" to "İşlem",
        "ISLEMINIZ" to "İşleminiz",
        "GIRIS" to "Giriş",
        "CIKIS" to "Çıkış",
        "ODEME" to "Ödeme",
        "INDIRIM" to "İndirim",
        "TURKIYE" to "Türkiye",
        "KREDI" to "Kredi",
        "FATURA" to "Fatura",
        "SIFRE" to "Şifre",
        "DOGRULAMA" to "Doğrulama",
        "ONAYLA" to "Onayla",
        "GUVENLIK" to "Güvenlik",
        "HIZMET" to "Hizmet",
        "UYELIK" to "Üyelik",
        "MESAJI" to "Mesajı",
        "GONDERILDI" to "Gönderildi",
        "TESLIM" to "Teslim",
        "TESLIMAT" to "Teslimat",
        "DAGITIM" to "Dağıtım"
    )

    private val URL_REGEX = Regex("""(?i)\b(?:https?://|www\.)\S+""")
    private val MERSIS_REGEX = Regex("""(?i)\bmers[iİı]s(?:\s*(?:no|numaras[ıi]))?\s*[:\-]?\s*\d[\d\s\-]{5,}""")
    private val TRUNCATED_HASH_REGEX = Regex("""(?i)\b[0-9a-f]{6,}\s*(?:\.{2,}|…)\s*[0-9a-f]{4,}\b""")
    private val LONG_HEX_HASH_REGEX = Regex("""(?i)\b(?=[0-9a-f]*[a-f])(?=[0-9a-f]*\d)[0-9a-f]{12,}\b""")
    private val MARKDOWN_SYMBOLS_REGEX = Regex("""[*#`_|▲▼]+""")
    private val EQUALS_REGEX = Regex("""\s*=\s*""")
    private val ALL_CAPS_WORD_REGEX = Regex("""\b[\p{Lu}]{4,}\b""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")

    fun normalizeForSpeech(rawText: String, shortenUrls: Boolean = true): String {
        var text = rawText.trim()
        if (text.isEmpty()) return ""

        if (shortenUrls) {
            text = URL_REGEX.replace(text) { match ->
                val trailingPunct = match.value.takeLastWhile { it in ".,;:!?)}\"]'" }
                "bağlantı$trailingPunct"
            }
            text = MERSIS_REGEX.replace(text) { match ->
                val trailingPunct = match.value.takeLastWhile { it in ".,;:!?)" }
                "Mersis$trailingPunct"
            }
        }

        // SHA-256 ve kısaltılmış hash dizilerini doğal oku ("67d69d98...94f38" -> "uzun kod")
        text = TRUNCATED_HASH_REGEX.replace(text, "uzun kod")
        text = LONG_HEX_HASH_REGEX.replace(text, "uzun kod")

        // Markdown / kod sembollerini ve çıplak üçgen ok karakterlerini temizle
        text = MARKDOWN_SYMBOLS_REGEX.replace(text, " ")

        // Teknik çiftlerde "=" işaretini doğal boşlukla oku ("versionCode=10" -> "versionCode 10")
        text = EQUALS_REGEX.replace(text, " ")

        text = ALL_CAPS_WORD_REGEX.replace(text) { match ->
            normalizeAllCapsWord(match.value)
        }

        return MULTI_SPACE_REGEX.replace(text, " ").trim()
    }

    private fun normalizeAllCapsWord(word: String): String {
        if (word.length < 4) return word
        val asciiUpper = word.uppercase(Locale.ROOT)
        if (asciiUpper in PRESERVED_ACRONYMS || word in PRESERVED_ACRONYMS) {
            return word
        }
        TURKISH_ASCII_WORD_OVERRIDES[asciiUpper]?.let { return it }

        // Sadece Türkçe karakter içeren kelimelerde tr-TR küçültme kullan;
        // ASCII büyük kelimelerde (HEPSIBURADA -> Hepsiburada) dotless 'ı' hatasını önlemek için ROOT kullan.
        val hasTurkishChar = word.any { it in TURKISH_SPECIAL_CHARS }
        val locale = if (hasTurkishChar) TR_LOCALE else Locale.ROOT
        val lower = word.lowercase(locale)
        return lower.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
        }
    }
}
