package com.master.sandbox.core.compat

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.master.sandbox.core.importer.ApkImporter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile

enum class SignatureCaptureSource {
    INSTALLED_PACKAGE,
    SLOT_BASE_APK,
    MANUAL_OVERRIDE
}

data class SlotSignatureRecord(
    val packageName: String,
    val slotId: Int,
    val versionCode: Long,
    val versionName: String,
    val signingSha256List: List<String>,
    val primarySha256: String,
    val signingAlgorithm: String,
    val hasMultipleSigners: Boolean,
    val hasSigningHistory: Boolean,
    val source: SignatureCaptureSource,
    val capturedAtMs: Long = System.currentTimeMillis()
)

data class SignatureVerificationResult(
    val packageName: String,
    val slotId: Int,
    val recordFound: Boolean,
    val packageMatched: Boolean,
    val signatureMatched: Boolean,
    val expectedPrimarySha256: String?,
    val observedSha256: String?,
    val shouldSpoofVirtualSignature: Boolean,
    val summary: String
)

class SignatureCompatManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val records = ConcurrentHashMap<String, SlotSignatureRecord>()
    private val _recordsFlow = MutableStateFlow<Map<String, SlotSignatureRecord>>(emptyMap())
    val recordsFlow: StateFlow<Map<String, SlotSignatureRecord>> = _recordsFlow.asStateFlow()

    init {
        loadFromPrefs()
    }

    fun captureAndSaveForSlot(
        packageName: String,
        slotId: Int,
        slotBaseApk: File? = resolveDefaultSlotBaseApk(packageName, slotId)
    ): Result<SlotSignatureRecord> = runCatching {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }

        // 1. Try installed package metadata via PackageManager first
        val fromInstalled = readFromInstalledPackage(cleanPkg, slotId)
        val record = if (fromInstalled != null) {
            fromInstalled
        } else if (slotBaseApk != null && slotBaseApk.exists() && slotBaseApk.isFile) {
            readFromApkFile(cleanPkg, slotId, slotBaseApk)
                ?: throw IllegalStateException("No signing certificates found in ${slotBaseApk.name}")
        } else {
            throw IllegalStateException("Package '$cleanPkg' is neither installed nor backed by base.apk")
        }

        saveRecord(record)
        record
    }

    fun saveRecord(record: SlotSignatureRecord): SlotSignatureRecord {
        val cleanPkg = validatePackageName(record.packageName)
        require(record.slotId >= 0) { "slotId must be >= 0, was ${record.slotId}" }
        val normalizedHashes = record.signingSha256List
            .map { normalizeSha256(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        val primary = normalizeSha256(record.primarySha256)
            .ifEmpty { normalizedHashes.firstOrNull().orEmpty() }
        require(primary.isNotEmpty()) { "At least one non-empty signing SHA-256 digest is required" }

        val finalList = if (normalizedHashes.isEmpty()) listOf(primary) else normalizedHashes
        val normalized = record.copy(
            packageName = cleanPkg,
            signingSha256List = finalList,
            primarySha256 = primary,
            hasMultipleSigners = finalList.size > 1,
            capturedAtMs = System.currentTimeMillis()
        )
        val key = storageKey(cleanPkg, record.slotId)
        records[key] = normalized
        persistRecord(key, normalized)
        emitSnapshot()
        return normalized
    }

    fun getRecord(packageName: String, slotId: Int): SlotSignatureRecord? {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        return records[storageKey(cleanPkg, slotId)]
    }

    fun verifyPackageIdentity(
        packageName: String,
        slotId: Int,
        observedPackageName: String,
        observedSha256: String?
    ): SignatureVerificationResult {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val stored = records[storageKey(cleanPkg, slotId)]
            ?: return SignatureVerificationResult(
                packageName = cleanPkg,
                slotId = slotId,
                recordFound = false,
                packageMatched = observedPackageName == cleanPkg,
                signatureMatched = false,
                expectedPrimarySha256 = null,
                observedSha256 = observedSha256?.let(::normalizeSha256),
                shouldSpoofVirtualSignature = false,
                summary = "No stored signature baseline for $cleanPkg#slot_$slotId"
            )

        val pkgMatch = observedPackageName.trim() == stored.packageName
        val normalizedObserved = observedSha256?.let(::normalizeSha256)?.takeIf { it.isNotEmpty() }
        val sigMatch = normalizedObserved != null &&
            stored.signingSha256List.any { it.equals(normalizedObserved, ignoreCase = true) }

        val needsSpoof = !sigMatch
        val summary = when {
            pkgMatch && sigMatch ->
                "Package and SHA-256 signature verified (${stored.primarySha256.take(16)}...)"
            pkgMatch && !sigMatch ->
                "Package matched but runtime signer differs (observed=${normalizedObserved?.take(12) ?: "none"}); apply stored SHA-256 compat"
            else ->
                "Package mismatch (expected=${stored.packageName}, observed=$observedPackageName)"
        }

        return SignatureVerificationResult(
            packageName = cleanPkg,
            slotId = slotId,
            recordFound = true,
            packageMatched = pkgMatch,
            signatureMatched = sigMatch,
            expectedPrimarySha256 = stored.primarySha256,
            observedSha256 = normalizedObserved,
            shouldSpoofVirtualSignature = needsSpoof,
            summary = summary
        )
    }

    fun removeSlotRecord(packageName: String, slotId: Int): Boolean {
        val key = storageKey(validatePackageName(packageName), slotId)
        val removed = records.remove(key) != null
        prefs.edit().remove("$KEY_PREFIX$key").apply()
        if (removed) {
            emitSnapshot()
        }
        return removed
    }

    fun removePackageRecords(packageName: String): Int {
        val cleanPkg = validatePackageName(packageName)
        val matching = records.keys.filter { it.startsWith("$cleanPkg#") }
        val editor = prefs.edit()
        matching.forEach { key ->
            records.remove(key)
            editor.remove("$KEY_PREFIX$key")
        }
        editor.apply()
        if (matching.isNotEmpty()) {
            emitSnapshot()
        }
        return matching.size
    }

    fun clearAll() {
        records.clear()
        prefs.edit().clear().apply()
        emitSnapshot()
    }

    @Suppress("DEPRECATION")
    private fun readFromInstalledPackage(packageName: String, slotId: Int): SlotSignatureRecord? {
        val pm = appContext.packageManager ?: return null
        val pkgInfo = runCatching {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageInfo(packageName, flags)
            }
        }.getOrNull() ?: return null

        return extractRecordFromPackageInfo(
            packageName = packageName,
            slotId = slotId,
            pkgInfo = pkgInfo,
            source = SignatureCaptureSource.INSTALLED_PACKAGE
        )
    }

    @Suppress("DEPRECATION")
    private fun readFromApkFile(packageName: String, slotId: Int, apkFile: File): SlotSignatureRecord? {
        val pm = appContext.packageManager
        if (pm != null) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val pkgInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageArchiveInfo(
                        apkFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(flags.toLong())
                    )
                } else {
                    pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
                }
            }.getOrNull()
            if (pkgInfo != null) {
                val extracted = extractRecordFromPackageInfo(
                    packageName = packageName,
                    slotId = slotId,
                    pkgInfo = pkgInfo,
                    source = SignatureCaptureSource.SLOT_BASE_APK
                )
                if (extracted != null) return extracted
            }
        }

        return extractRecordFromJarSignatures(packageName, slotId, apkFile)
    }

    @Suppress("DEPRECATION")
    private fun extractRecordFromPackageInfo(
        packageName: String,
        slotId: Int,
        pkgInfo: PackageInfo,
        source: SignatureCaptureSource
    ): SlotSignatureRecord? {
        val certs = mutableListOf<Signature>()
        var hasHistory = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            if (signingInfo != null) {
                hasHistory = signingInfo.hasPastSigningCertificates()
                signingInfo.apkContentsSigners?.let { certs.addAll(it) }
                if (certs.isEmpty()) {
                    signingInfo.signingCertificateHistory?.let { certs.addAll(it) }
                }
            }
        }
        if (certs.isEmpty()) {
            pkgInfo.signatures?.let { certs.addAll(it) }
        }
        if (certs.isEmpty()) return null

        val hashes = certs.map { sha256Hex(it.toByteArray()) }.distinct()
        val algorithm = certs.firstOrNull()?.let { detectCertAlgorithm(it.toByteArray()) } ?: "SHA-256"
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            pkgInfo.versionCode.toLong()
        }

        return SlotSignatureRecord(
            packageName = pkgInfo.packageName ?: packageName,
            slotId = slotId,
            versionCode = versionCode,
            versionName = pkgInfo.versionName ?: "unknown",
            signingSha256List = hashes,
            primarySha256 = hashes.first(),
            signingAlgorithm = algorithm,
            hasMultipleSigners = hashes.size > 1,
            hasSigningHistory = hasHistory,
            source = source
        )
    }

    private fun extractRecordFromJarSignatures(
        packageName: String,
        slotId: Int,
        apkFile: File
    ): SlotSignatureRecord? {
        return runCatching {
            val hashes = linkedSetOf<String>()
            var algorithm = "X.509"
            JarFile(apkFile).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val upper = entry.name.uppercase()
                    if (!upper.startsWith("META-INF/")) continue
                    if (!upper.endsWith(".RSA") && !upper.endsWith(".DSA") && !upper.endsWith(".EC")) continue

                    jar.getInputStream(entry).use { input ->
                        val certFactory = CertificateFactory.getInstance("X.509")
                        val certs = runCatching { certFactory.generateCertificates(input) }.getOrNull()
                        certs?.forEach { cert ->
                            hashes += sha256Hex(cert.encoded)
                            if (cert is X509Certificate) {
                                algorithm = cert.sigAlgName
                            }
                        }
                    }
                }
            }
            if (hashes.isEmpty()) return@runCatching null
            val list = hashes.toList()
            SlotSignatureRecord(
                packageName = packageName,
                slotId = slotId,
                versionCode = 1L,
                versionName = "unknown",
                signingSha256List = list,
                primarySha256 = list.first(),
                signingAlgorithm = algorithm,
                hasMultipleSigners = list.size > 1,
                hasSigningHistory = false,
                source = SignatureCaptureSource.SLOT_BASE_APK
            )
        }.getOrNull()
    }

    private fun detectCertAlgorithm(rawCertBytes: ByteArray): String {
        return runCatching {
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(rawCertBytes)) as? X509Certificate
            cert?.sigAlgName ?: "X.509"
        }.getOrDefault("X.509")
    }

    private fun resolveDefaultSlotBaseApk(packageName: String, slotId: Int): File {
        val cleanPkg = validatePackageName(packageName)
        return File(
            File(File(File(appContext.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME), cleanPkg), "slot_$slotId"),
            ApkImporter.BASE_APK_FILENAME
        )
    }

    private fun loadFromPrefs() {
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(KEY_PREFIX) || value !is String) return@forEach
            val mapKey = key.removePrefix(KEY_PREFIX)
            runCatching {
                val json = JSONObject(value)
                val shaArray = json.optJSONArray("signingSha256List") ?: JSONArray()
                val shaList = buildList {
                    for (i in 0 until shaArray.length()) {
                        val item = normalizeSha256(shaArray.optString(i))
                        if (item.isNotEmpty()) add(item)
                    }
                }
                val primary = normalizeSha256(json.optString("primarySha256"))
                    .ifEmpty { shaList.firstOrNull().orEmpty() }
                if (primary.isEmpty()) return@forEach

                val source = runCatching {
                    SignatureCaptureSource.valueOf(json.optString("source"))
                }.getOrDefault(SignatureCaptureSource.SLOT_BASE_APK)

                records[mapKey] = SlotSignatureRecord(
                    packageName = json.getString("packageName"),
                    slotId = json.getInt("slotId"),
                    versionCode = json.optLong("versionCode", 1L),
                    versionName = json.optString("versionName", "unknown"),
                    signingSha256List = if (shaList.isEmpty()) listOf(primary) else shaList,
                    primarySha256 = primary,
                    signingAlgorithm = json.optString("signingAlgorithm", "SHA-256"),
                    hasMultipleSigners = json.optBoolean("hasMultipleSigners", shaList.size > 1),
                    hasSigningHistory = json.optBoolean("hasSigningHistory", false),
                    source = source,
                    capturedAtMs = json.optLong("capturedAtMs", 0L)
                )
            }
        }
        emitSnapshot()
    }

    private fun persistRecord(mapKey: String, record: SlotSignatureRecord) {
        val array = JSONArray()
        record.signingSha256List.forEach { array.put(it) }
        val json = JSONObject().apply {
            put("packageName", record.packageName)
            put("slotId", record.slotId)
            put("versionCode", record.versionCode)
            put("versionName", record.versionName)
            put("signingSha256List", array)
            put("primarySha256", record.primarySha256)
            put("signingAlgorithm", record.signingAlgorithm)
            put("hasMultipleSigners", record.hasMultipleSigners)
            put("hasSigningHistory", record.hasSigningHistory)
            put("source", record.source.name)
            put("capturedAtMs", record.capturedAtMs)
        }
        prefs.edit().putString("$KEY_PREFIX$mapKey", json.toString()).apply()
    }

    private fun emitSnapshot() {
        _recordsFlow.value = records.toMap()
    }

    private fun storageKey(packageName: String, slotId: Int): String = "$packageName#$slotId"

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.isNotEmpty() && !clean.contains("/") && !clean.contains("\\") && !clean.contains("..")) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    companion object {
        private const val PREFS_NAME = "master_sandbox_signature_compat"
        private const val KEY_PREFIX = "sig_"

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val chars = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }

        fun normalizeSha256(raw: String): String {
            return raw.replace(":", "")
                .replace(" ", "")
                .trim()
                .lowercase()
        }
    }
}
