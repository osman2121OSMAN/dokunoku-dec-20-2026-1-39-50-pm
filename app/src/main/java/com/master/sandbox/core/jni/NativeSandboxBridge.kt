package com.master.sandbox.core.jni

import com.master.sandbox.domain.model.BenchmarkResult
import com.master.sandbox.domain.model.DigestResult
import com.master.sandbox.domain.model.NativeSelfCheckItem
import com.master.sandbox.domain.model.RuntimeSnapshot
import org.json.JSONArray
import org.json.JSONObject

class NativeSandboxBridge {

    private val libraryLoadState: Result<Unit> = runCatching {
        System.loadLibrary(NATIVE_LIB_NAME)
    }

    val isNativeLoaded: Boolean
        get() = libraryLoadState.isSuccess

    val loadError: String?
        get() = libraryLoadState.exceptionOrNull()?.message

    private external fun nativeGetRuntimeInfoJson(): String
    private external fun nativeComputeDigestJson(payload: String): String
    private external fun nativeRunBenchmarkJson(iterations: Int): String
    private external fun nativeRunSelfChecksJson(): String

    fun getRuntimeSnapshot(): RuntimeSnapshot {
        if (!isNativeLoaded) {
            return RuntimeSnapshot(
                nativeLoaded = false,
                engineVersion = "unavailable",
                abi = "arm64-v8a",
                architecture = "Host JVM / Native library not loaded",
                cppStandard = "C++20",
                compiler = "NDK r28c Clang",
                kernelRelease = "unavailable",
                pointerBits = 64,
                pageSizeBytes = 0L,
                page16KbAligned = false,
                cpuCores = Runtime.getRuntime().availableProcessors(),
                neonSupported = false,
                androidApiLevel = android.os.Build.VERSION.SDK_INT,
                processId = android.os.Process.myPid(),
                rssMemoryKb = -1L,
                errorMessage = loadError ?: "lib$NATIVE_LIB_NAME.so not loaded"
            )
        }
        return runCatching {
            val json = JSONObject(nativeGetRuntimeInfoJson())
            RuntimeSnapshot(
                nativeLoaded = true,
                engineVersion = json.optString("engineVersion", "1.1.0"),
                abi = json.optString("abi", "arm64-v8a"),
                architecture = json.optString("architecture", "AArch64 (ARM64)"),
                cppStandard = json.optString("cppStandard", "C++20"),
                compiler = json.optString("compiler", "Clang"),
                kernelRelease = json.optString("kernelRelease", "unknown"),
                pointerBits = json.optInt("pointerBits", 64),
                pageSizeBytes = json.optLong("pageSizeBytes", 4096L),
                page16KbAligned = json.optBoolean("page16KbAligned", false),
                cpuCores = json.optInt("cpuCores", 1),
                neonSupported = json.optBoolean("neonSupported", false),
                androidApiLevel = json.optInt("androidApiLevel", android.os.Build.VERSION.SDK_INT),
                processId = json.optInt("processId", android.os.Process.myPid()),
                rssMemoryKb = json.optLong("rssMemoryKb", -1L)
            )
        }.getOrElse { error ->
            RuntimeSnapshot(
                nativeLoaded = false,
                engineVersion = "error",
                abi = "arm64-v8a",
                architecture = "JNI read error",
                cppStandard = "C++20",
                compiler = "NDK r28c Clang",
                kernelRelease = "unavailable",
                pointerBits = 64,
                pageSizeBytes = 0L,
                page16KbAligned = false,
                cpuCores = Runtime.getRuntime().availableProcessors(),
                neonSupported = false,
                androidApiLevel = android.os.Build.VERSION.SDK_INT,
                processId = android.os.Process.myPid(),
                rssMemoryKb = -1L,
                errorMessage = error.message
            )
        }
    }

    fun computeDigest(payload: String): Result<DigestResult> {
        if (!isNativeLoaded) {
            return Result.failure(
                IllegalStateException(loadError ?: "Native library lib$NATIVE_LIB_NAME.so is not loaded")
            )
        }
        return runCatching {
            val json = JSONObject(nativeComputeDigestJson(payload))
            DigestResult(
                inputPayload = payload,
                hexDigest = json.getString("hexDigest"),
                inputBytes = json.getInt("inputBytes"),
                elapsedNs = json.getLong("elapsedNs")
            )
        }
    }

    fun runBenchmark(iterations: Int): Result<BenchmarkResult> {
        if (!isNativeLoaded) {
            return Result.failure(
                IllegalStateException(loadError ?: "Native library lib$NATIVE_LIB_NAME.so is not loaded")
            )
        }
        return runCatching {
            val json = JSONObject(nativeRunBenchmarkJson(iterations))
            BenchmarkResult(
                iterations = json.getInt("iterations"),
                elapsedNs = json.getLong("elapsedNs"),
                throughputMops = json.getDouble("throughputMops"),
                checksumHex = json.getString("checksumHex"),
                abi = json.getString("abi")
            )
        }
    }

    fun runSelfChecks(): Result<List<NativeSelfCheckItem>> {
        if (!isNativeLoaded) {
            return Result.failure(
                IllegalStateException(loadError ?: "Native library lib$NATIVE_LIB_NAME.so is not loaded")
            )
        }
        return runCatching {
            val array = JSONArray(nativeRunSelfChecksJson())
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.getJSONObject(index)
                    add(
                        NativeSelfCheckItem(
                            id = obj.getString("id"),
                            label = obj.getString("label"),
                            passed = obj.getBoolean("passed"),
                            detail = obj.getString("detail")
                        )
                    )
                }
            }
        }
    }

    companion object {
        const val NATIVE_LIB_NAME = "master_sandbox_native"
    }
}
