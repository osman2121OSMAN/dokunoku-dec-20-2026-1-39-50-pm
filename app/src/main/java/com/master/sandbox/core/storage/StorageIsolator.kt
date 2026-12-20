package com.master.sandbox.core.storage

import android.content.Context
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.util.Xml
import com.master.sandbox.core.importer.ApkImporter
import com.master.sandbox.core.io.IoRedirectBridge
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

data class IsolatedSlotStorage(
    val packageName: String,
    val slotId: Int,
    val slotRootDir: File,
    val dataDir: File,
    val filesDir: File,
    val cacheDir: File,
    val codeCacheDir: File,
    val noBackupFilesDir: File,
    val sharedPrefsDir: File,
    val databasesDir: File,
    val externalDataDir: File,
    val externalFilesDir: File,
    val obbDir: File
)

class StorageIsolator(
    private val context: Context,
    private val ioRedirectBridge: IoRedirectBridge? = null
) {

    private val prefsCache = ConcurrentHashMap<String, IsolatedXmlSharedPreferences>()

    private val sandboxRootDir: File
        get() = File(context.filesDir, ApkImporter.SANDBOX_ROOT_DIR_NAME).canonicalFile

    fun getSlotStorage(packageName: String, slotId: Int): IsolatedSlotStorage {
        val cleanPkg = validatePackageName(packageName)
        require(slotId >= 0) { "slotId must be >= 0, was $slotId" }
        val pkgDir = File(sandboxRootDir, cleanPkg)
        val slotRoot = enforcePathConfinement(
            candidate = File(pkgDir, "slot_$slotId"),
            expectedRoot = sandboxRootDir,
            label = "slotRoot"
        )
        val dataDir = enforcePathConfinement(File(slotRoot, "data"), slotRoot, "dataDir")
        val filesDir = enforcePathConfinement(File(dataDir, "files"), slotRoot, "filesDir")
        val cacheDir = enforcePathConfinement(File(slotRoot, "cache"), slotRoot, "cacheDir")
        val codeCacheDir = enforcePathConfinement(File(slotRoot, "code_cache"), slotRoot, "codeCacheDir")
        val noBackupDir = enforcePathConfinement(File(dataDir, "no_backup"), slotRoot, "noBackupFilesDir")
        val sharedPrefsDir = enforcePathConfinement(File(dataDir, "shared_prefs"), slotRoot, "sharedPrefsDir")
        val databasesDir = enforcePathConfinement(File(dataDir, "databases"), slotRoot, "databasesDir")
        val externalDataDir = enforcePathConfinement(File(slotRoot, "ext_data"), slotRoot, "externalDataDir")
        val externalFilesDir = enforcePathConfinement(File(externalDataDir, "files"), slotRoot, "externalFilesDir")
        val obbDir = enforcePathConfinement(File(slotRoot, "obb"), slotRoot, "obbDir")

        return IsolatedSlotStorage(
            packageName = cleanPkg,
            slotId = slotId,
            slotRootDir = slotRoot,
            dataDir = dataDir,
            filesDir = filesDir,
            cacheDir = cacheDir,
            codeCacheDir = codeCacheDir,
            noBackupFilesDir = noBackupDir,
            sharedPrefsDir = sharedPrefsDir,
            databasesDir = databasesDir,
            externalDataDir = externalDataDir,
            externalFilesDir = externalFilesDir,
            obbDir = obbDir
        )
    }

    fun prepareSlotStorage(
        packageName: String,
        slotId: Int,
        registerIoRedirect: Boolean = true
    ): IsolatedSlotStorage {
        val layout = getSlotStorage(packageName, slotId)
        val dirs = listOf(
            layout.slotRootDir,
            layout.dataDir,
            layout.filesDir,
            layout.cacheDir,
            layout.codeCacheDir,
            layout.noBackupFilesDir,
            layout.sharedPrefsDir,
            layout.databasesDir,
            layout.externalDataDir,
            layout.externalFilesDir,
            layout.obbDir
        )
        dirs.forEach { dir ->
            if (!dir.exists() && !dir.mkdirs()) {
                throw SecurityException("Could not initialize isolated storage directory: ${dir.absolutePath}")
            }
        }
        if (registerIoRedirect) {
            ioRedirectBridge?.registerSlotRules(layout.packageName, layout.slotId)
        }
        return layout
    }

    fun resolveConfinedFile(
        packageName: String,
        slotId: Int,
        relativePath: String
    ): File {
        val layout = prepareSlotStorage(packageName, slotId, registerIoRedirect = false)
        val normalizedRel = relativePath.trim()
        require(normalizedRel.isNotEmpty() && !normalizedRel.startsWith("/") && !normalizedRel.contains("\\")) {
            "Relative sandbox path required, got: $relativePath"
        }
        if (normalizedRel.contains("..")) {
            throw SecurityException("Path traversal '..' blocked inside isolated slot: $relativePath")
        }
        return enforcePathConfinement(
            candidate = File(layout.slotRootDir, normalizedRel),
            expectedRoot = layout.slotRootDir,
            label = "slot file"
        )
    }

    fun getIsolatedSharedPrefsFile(
        packageName: String,
        slotId: Int,
        prefsName: String
    ): File {
        val layout = prepareSlotStorage(packageName, slotId, registerIoRedirect = false)
        val safeName = sanitizeSingleComponentName(prefsName, "prefsName")
        val fileName = if (safeName.endsWith(".xml")) safeName else "$safeName.xml"
        return enforcePathConfinement(
            candidate = File(layout.sharedPrefsDir, fileName),
            expectedRoot = layout.sharedPrefsDir,
            label = "shared_prefs"
        )
    }

    fun openIsolatedSharedPreferences(
        packageName: String,
        slotId: Int,
        prefsName: String
    ): SharedPreferences {
        val xmlFile = getIsolatedSharedPrefsFile(packageName, slotId, prefsName)
        return prefsCache.getOrPut(xmlFile.canonicalPath) {
            IsolatedXmlSharedPreferences(xmlFile)
        }
    }

    fun deleteIsolatedSharedPreferences(
        packageName: String,
        slotId: Int,
        prefsName: String
    ): Boolean {
        val xmlFile = getIsolatedSharedPrefsFile(packageName, slotId, prefsName)
        prefsCache.remove(xmlFile.canonicalPath)
        val backup = File("${xmlFile.path}.bak")
        backup.delete()
        return !xmlFile.exists() || xmlFile.delete()
    }

    fun getIsolatedDatabasePath(
        packageName: String,
        slotId: Int,
        dbName: String
    ): File {
        val layout = prepareSlotStorage(packageName, slotId, registerIoRedirect = false)
        val safeDbName = sanitizeSingleComponentName(dbName, "databaseName")
        return enforcePathConfinement(
            candidate = File(layout.databasesDir, safeDbName),
            expectedRoot = layout.databasesDir,
            label = "database"
        )
    }

    fun openOrCreateIsolatedDatabase(
        packageName: String,
        slotId: Int,
        dbName: String,
        factory: SQLiteDatabase.CursorFactory? = null,
        errorHandler: DatabaseErrorHandler? = null
    ): SQLiteDatabase {
        val dbFile = getIsolatedDatabasePath(packageName, slotId, dbName)
        return if (errorHandler != null) {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                factory,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
                errorHandler
            )
        } else {
            SQLiteDatabase.openOrCreateDatabase(dbFile, factory)
        }
    }

    fun deleteIsolatedDatabase(packageName: String, slotId: Int, dbName: String): Boolean {
        val dbFile = getIsolatedDatabasePath(packageName, slotId, dbName)
        val deletedMain = SQLiteDatabase.deleteDatabase(dbFile)
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
        File("${dbFile.path}-journal").delete()
        return deletedMain || !dbFile.exists()
    }

    fun listIsolatedDatabases(packageName: String, slotId: Int): List<String> {
        val layout = getSlotStorage(packageName, slotId)
        if (!layout.databasesDir.exists()) return emptyList()
        return layout.databasesDir.listFiles()
            .orEmpty()
            .filter {
                it.isFile &&
                    !it.name.endsWith("-journal") &&
                    !it.name.endsWith("-wal") &&
                    !it.name.endsWith("-shm")
            }
            .map { it.name }
            .sorted()
    }

    fun clearMutableStorage(packageName: String, slotId: Int): Boolean {
        val layout = getSlotStorage(packageName, slotId)
        val cleanPkg = layout.packageName

        prefsCache.keys
            .filter { it.startsWith("${layout.sharedPrefsDir.canonicalPath}${File.separator}") }
            .forEach { prefsCache.remove(it) }

        val mutableDirs = listOf(
            layout.filesDir,
            layout.cacheDir,
            layout.codeCacheDir,
            layout.noBackupFilesDir,
            layout.sharedPrefsDir,
            layout.databasesDir,
            layout.externalDataDir
        )
        var allCleared = true
        mutableDirs.forEach { dir ->
            if (dir.exists() && !deleteRecursively(dir)) {
                allCleared = false
            }
        }
        prepareSlotStorage(cleanPkg, slotId, registerIoRedirect = false)
        return allCleared
    }

    private fun enforcePathConfinement(candidate: File, expectedRoot: File, label: String): File {
        val rootCanonical = expectedRoot.canonicalFile
        val candidateCanonical = candidate.canonicalFile
        val rootPath = rootCanonical.path.trimEnd(File.separatorChar)
        val candidatePath = candidateCanonical.path
        val isWithin = candidatePath == rootPath ||
            candidatePath.startsWith("$rootPath${File.separatorChar}")
        if (!isWithin) {
            throw SecurityException(
                "Storage isolation violation for $label: $candidatePath escapes $rootPath"
            )
        }
        return candidateCanonical
    }

    private fun sanitizeSingleComponentName(raw: String, fieldLabel: String): String {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "$fieldLabel must not be blank" }
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) {
            throw SecurityException("Blocked path escape characters in $fieldLabel: $raw")
        }
        return trimmed
    }

    private fun validatePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(
            clean.isNotEmpty() &&
                !clean.contains("/") &&
                !clean.contains("\\") &&
                !clean.contains("..")
        ) {
            "Invalid packageName: $packageName"
        }
        return clean
    }

    private fun deleteRecursively(dir: File): Boolean {
        if (!dir.exists()) return true
        val children = dir.listFiles()
        if (children != null) {
            for (child in children) {
                if (child.isDirectory) {
                    deleteRecursively(child)
                } else {
                    child.setWritable(true, true)
                    child.delete()
                }
            }
        }
        dir.setWritable(true, true)
        return dir.delete()
    }
}

private class IsolatedXmlSharedPreferences(
    private val file: File
) : SharedPreferences {

    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()
    private val values = linkedMapOf<String, Any?>()

    init {
        loadFromDiskLocked()
    }

    override fun getAll(): MutableMap<String, *> {
        synchronized(lock) {
            return LinkedHashMap(values)
        }
    }

    override fun getString(key: String?, defValue: String?): String? {
        synchronized(lock) {
            return (values[key] as? String) ?: defValue
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        synchronized(lock) {
            val stored = values[key] as? Set<String> ?: return defValues
            return LinkedHashSet(stored)
        }
    }

    override fun getInt(key: String?, defValue: Int): Int {
        synchronized(lock) {
            return (values[key] as? Number)?.toInt() ?: defValue
        }
    }

    override fun getLong(key: String?, defValue: Long): Long {
        synchronized(lock) {
            return (values[key] as? Number)?.toLong() ?: defValue
        }
    }

    override fun getFloat(key: String?, defValue: Float): Float {
        synchronized(lock) {
            return (values[key] as? Number)?.toFloat() ?: defValue
        }
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        synchronized(lock) {
            return (values[key] as? Boolean) ?: defValue
        }
    }

    override fun contains(key: String?): Boolean {
        synchronized(lock) {
            return key != null && values.containsKey(key)
        }
    }

    override fun edit(): SharedPreferences.Editor = EditorImpl()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        if (listener != null) listeners += listener
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        if (listener != null) listeners -= listener
    }

    private fun applyChanges(
        modified: Map<String, Any?>,
        clearAll: Boolean
    ): Boolean {
        val changedKeys = mutableListOf<String>()
        val persisted: Boolean
        synchronized(lock) {
            if (clearAll) {
                changedKeys.addAll(values.keys)
                values.clear()
            }
            for ((k, v) in modified) {
                if (v == REMOVED_SENTINEL) {
                    if (values.containsKey(k)) {
                        values.remove(k)
                        changedKeys += k
                    }
                } else {
                    if (values[k] != v) {
                        values[k] = v
                        changedKeys += k
                    }
                }
            }
            persisted = writeToDiskLocked()
        }
        changedKeys.distinct().forEach { key ->
            listeners.forEach { listener ->
                listener.onSharedPreferenceChanged(this, key)
            }
        }
        return persisted
    }

    private fun loadFromDiskLocked() {
        if (!file.exists() || !file.isFile) return
        runCatching {
            FileInputStream(file).use { fis ->
                val parser = Xml.newPullParser()
                parser.setInput(fis, Charsets.UTF_8.name())
                var eventType = parser.eventType
                var currentSetKey: String? = null
                var currentSet: MutableSet<String>? = null
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    if (eventType == XmlPullParser.START_TAG) {
                        val tag = parser.name
                        val nameAttr = parser.getAttributeValue(null, "name")
                        when (tag) {
                            "string" -> if (nameAttr != null) {
                                values[nameAttr] = parser.nextText()
                            } else if (currentSet != null) {
                                currentSet.add(parser.nextText())
                            }
                            "int" -> if (nameAttr != null) {
                                values[nameAttr] = parser.getAttributeValue(null, "value")?.toIntOrNull() ?: 0
                            }
                            "long" -> if (nameAttr != null) {
                                values[nameAttr] = parser.getAttributeValue(null, "value")?.toLongOrNull() ?: 0L
                            }
                            "float" -> if (nameAttr != null) {
                                values[nameAttr] = parser.getAttributeValue(null, "value")?.toFloatOrNull() ?: 0f
                            }
                            "boolean" -> if (nameAttr != null) {
                                values[nameAttr] = parser.getAttributeValue(null, "value")?.toBooleanStrictOrNull() ?: false
                            }
                            "set" -> if (nameAttr != null) {
                                currentSetKey = nameAttr
                                currentSet = linkedSetOf()
                            }
                        }
                    } else if (eventType == XmlPullParser.END_TAG && parser.name == "set") {
                        val key = currentSetKey
                        val set = currentSet
                        if (key != null && set != null) {
                            values[key] = set
                        }
                        currentSetKey = null
                        currentSet = null
                    }
                    eventType = parser.next()
                }
            }
        }
    }

    private fun writeToDiskLocked(): Boolean {
        return runCatching {
            file.parentFile?.mkdirs()
            val tempFile = File("${file.path}.tmp")
            FileOutputStream(tempFile).use { fos ->
                val serializer = Xml.newSerializer()
                serializer.setOutput(fos, Charsets.UTF_8.name())
                serializer.startDocument(Charsets.UTF_8.name(), true)
                serializer.startTag(null, "map")
                for ((key, value) in values) {
                    when (value) {
                        is String -> {
                            serializer.startTag(null, "string")
                            serializer.attribute(null, "name", key)
                            serializer.text(value)
                            serializer.endTag(null, "string")
                        }
                        is Int -> {
                            serializer.startTag(null, "int")
                            serializer.attribute(null, "name", key)
                            serializer.attribute(null, "value", value.toString())
                            serializer.endTag(null, "int")
                        }
                        is Long -> {
                            serializer.startTag(null, "long")
                            serializer.attribute(null, "name", key)
                            serializer.attribute(null, "value", value.toString())
                            serializer.endTag(null, "long")
                        }
                        is Float -> {
                            serializer.startTag(null, "float")
                            serializer.attribute(null, "name", key)
                            serializer.attribute(null, "value", value.toString())
                            serializer.endTag(null, "float")
                        }
                        is Boolean -> {
                            serializer.startTag(null, "boolean")
                            serializer.attribute(null, "name", key)
                            serializer.attribute(null, "value", value.toString())
                            serializer.endTag(null, "boolean")
                        }
                        is Set<*> -> {
                            serializer.startTag(null, "set")
                            serializer.attribute(null, "name", key)
                            value.filterIsInstance<String>().forEach { item ->
                                serializer.startTag(null, "string")
                                serializer.text(item)
                                serializer.endTag(null, "string")
                            }
                            serializer.endTag(null, "set")
                        }
                    }
                }
                serializer.endTag(null, "map")
                serializer.endDocument()
                serializer.flush()
            }
            if (file.exists()) {
                file.delete()
            }
            if (!tempFile.renameTo(file)) {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            }
            true
        }.getOrDefault(false)
    }

    private inner class EditorImpl : SharedPreferences.Editor {
        private val editLock = Any()
        private val pending = linkedMapOf<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) { pending[key] = value ?: REMOVED_SENTINEL }
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) {
                pending[key] = values?.let { LinkedHashSet(it) } ?: REMOVED_SENTINEL
            }
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) { pending[key] = value }
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) { pending[key] = value }
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) { pending[key] = value }
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) { pending[key] = value }
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) synchronized(editLock) { pending[key] = REMOVED_SENTINEL }
        }

        override fun clear(): SharedPreferences.Editor = apply {
            synchronized(editLock) { clearRequested = true }
        }

        override fun commit(): Boolean {
            val snapshot: Map<String, Any?>
            val shouldClear: Boolean
            synchronized(editLock) {
                snapshot = LinkedHashMap(pending)
                shouldClear = clearRequested
                pending.clear()
                clearRequested = false
            }
            return applyChanges(snapshot, shouldClear)
        }

        override fun apply() {
            commit()
        }
    }

    private companion object {
        val REMOVED_SENTINEL = Any()
    }
}
