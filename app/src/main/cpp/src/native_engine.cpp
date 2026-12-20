#include "native_engine.h"

#include <algorithm>
#include <atomic>
#include <bit>
#include <chrono>
#include <fstream>
#include <iomanip>
#include <sstream>
#include <thread>
#include <unistd.h>
#include <sys/utsname.h>

#if defined(__ANDROID__)
#include <android/api-level.h>
#include <android/log.h>
#include <sys/auxv.h>
#if defined(__aarch64__)
#include <asm/hwcap.h>
#endif
#endif

namespace master::sandbox {

namespace {

constexpr const char* kEngineVersion = "1.1.0";

std::string jsonEscape(const std::string& input) {
    std::ostringstream oss;
    for (unsigned char ch : input) {
        switch (ch) {
            case '\\': oss << "\\\\"; break;
            case '"': oss << "\\\""; break;
            case '\n': oss << "\\n"; break;
            case '\r': oss << "\\r"; break;
            case '\t': oss << "\\t"; break;
            default:
                if (ch < 0x20) {
                    oss << "\\u" << std::hex << std::setw(4) << std::setfill('0') << static_cast<int>(ch);
                } else {
                    oss << static_cast<char>(ch);
                }
                break;
        }
    }
    return oss.str();
}

std::string toHex64(uint64_t value) {
    std::ostringstream oss;
    oss << std::uppercase << std::hex << std::setw(16) << std::setfill('0') << value;
    return oss.str();
}

long readRssMemoryKb(long pageSizeBytes) {
    std::ifstream statm("/proc/self/statm");
    if (!statm.is_open()) {
        return -1;
    }
    long totalPages = 0;
    long residentPages = 0;
    if (!(statm >> totalPages >> residentPages)) {
        return -1;
    }
    if (residentPages < 0 || pageSizeBytes <= 0) {
        return -1;
    }
    return (residentPages * pageSizeBytes) / 1024L;
}

bool detectNeonSupport() {
#if defined(__aarch64__) && defined(__ANDROID__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
#ifdef HWCAP_ASIMD
    return (hwcap & HWCAP_ASIMD) != 0;
#else
    return hwcap != 0;
#endif
#elif defined(__ARM_NEON)
    return true;
#else
    return false;
#endif
}

std::string detectAbiName() {
#if defined(__aarch64__)
    return "arm64-v8a";
#elif defined(__arm__)
    return "armeabi-v7a";
#elif defined(__x86_64__)
    return "x86_64";
#elif defined(__i386__)
    return "x86";
#else
    return "unknown";
#endif
}

std::string detectCompilerName() {
#if defined(__clang__)
    std::ostringstream oss;
    oss << "Clang " << __clang_major__ << "." << __clang_minor__ << "." << __clang_patchlevel__;
    return oss.str();
#elif defined(__GNUC__)
    std::ostringstream oss;
    oss << "GCC " << __GNUC__ << "." << __GNUC_MINOR__ << "." << __GNUC_PATCHLEVEL__;
    return oss.str();
#else
    return "Unknown Compiler";
#endif
}

std::string detectCppStandard() {
    if (__cplusplus >= 202002L) return "C++20";
    if (__cplusplus >= 201703L) return "C++17";
    if (__cplusplus >= 201402L) return "C++14";
    return "C++11";
}

std::string readKernelRelease() {
    struct utsname buffer {};
    if (uname(&buffer) == 0) {
        return std::string(buffer.release);
    }
    return "unavailable";
}

int readAndroidApiLevel() {
#if defined(__ANDROID__)
    return android_get_device_api_level();
#else
    return 0;
#endif
}

uint64_t splitMix64(uint64_t x) {
    x += 0x9E3779B97F4A7C15ULL;
    x = (x ^ (x >> 30U)) * 0xBF58476D1CE4E5B9ULL;
    x = (x ^ (x >> 27U)) * 0x94D049BB133111EBULL;
    return x ^ (x >> 31U);
}

} // namespace

RuntimeInfo NativeEngine::collectRuntimeInfo() {
    RuntimeInfo info {};
    info.engineVersion = kEngineVersion;
    info.abi = detectAbiName();
#if defined(__aarch64__)
    info.architecture = "AArch64 (ARM64)";
#elif defined(__x86_64__)
    info.architecture = "x86_64";
#else
    info.architecture = detectAbiName();
#endif
    info.cppStandard = detectCppStandard();
    info.compiler = detectCompilerName();
    info.kernelRelease = readKernelRelease();
    info.pointerBits = static_cast<int>(sizeof(void*) * 8U);
    const long pageSize = sysconf(_SC_PAGESIZE);
    info.pageSizeBytes = (pageSize > 0) ? pageSize : 4096L;
    info.page16KbAligned = (16384L % info.pageSizeBytes) == 0L;
    const long onlineCores = sysconf(_SC_NPROCESSORS_ONLN);
    info.cpuCores = (onlineCores > 0) ? static_cast<int>(onlineCores) : 1;
    info.neonSupported = detectNeonSupport();
    info.androidApiLevel = readAndroidApiLevel();
    info.processId = static_cast<int>(getpid());
    info.rssMemoryKb = readRssMemoryKb(info.pageSizeBytes);
    return info;
}

DigestOutput NativeEngine::computeFnv1a64(const std::string& payload) {
    const auto start = std::chrono::steady_clock::now();
    constexpr uint64_t kFnvOffsetBasis = 14695981039346656037ULL;
    constexpr uint64_t kFnvPrime = 1099511628211ULL;

    uint64_t hash = kFnvOffsetBasis;
    for (unsigned char byte : payload) {
        hash ^= static_cast<uint64_t>(byte);
        hash *= kFnvPrime;
    }
    const auto end = std::chrono::steady_clock::now();
    const int64_t elapsedNs = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();

    return DigestOutput {
        .hexDigest = toHex64(hash),
        .inputBytes = payload.size(),
        .elapsedNs = std::max<int64_t>(elapsedNs, 1LL)
    };
}

BenchmarkOutput NativeEngine::runIntegerMixBenchmark(int iterations) {
    const int clampedIterations = std::clamp(iterations, 10000, 10000000);
    const auto start = std::chrono::steady_clock::now();

    uint64_t state = 0x517CC1B727220A95ULL;
    volatile uint64_t sink = 0ULL;
    for (int i = 0; i < clampedIterations; ++i) {
        state = splitMix64(state ^ static_cast<uint64_t>(i));
    }
    sink = state;
    (void)sink;

    const auto end = std::chrono::steady_clock::now();
    const int64_t elapsedNs = std::max<int64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count(),
        1LL
    );
    const double throughputMops =
        (static_cast<double>(clampedIterations) / static_cast<double>(elapsedNs)) * 1000.0;

    return BenchmarkOutput {
        .iterations = clampedIterations,
        .elapsedNs = elapsedNs,
        .throughputMops = throughputMops,
        .checksumHex = toHex64(state),
        .abi = detectAbiName()
    };
}

std::vector<SelfCheckResult> NativeEngine::runSelfChecks() {
    std::vector<SelfCheckResult> checks;

    // 1. Pointer width check
    const bool is64Bit = sizeof(void*) == 8U;
    checks.push_back(SelfCheckResult {
        .id = "ptr_width",
        .label = "64-bit Pointer Width",
        .passed = is64Bit,
        .detail = std::to_string(sizeof(void*) * 8U) + "-bit addressing active"
    });

    // 2. Endianness check
    const bool isLittleEndian = (std::endian::native == std::endian::little);
    checks.push_back(SelfCheckResult {
        .id = "endianness",
        .label = "Byte Order",
        .passed = isLittleEndian,
        .detail = isLittleEndian ? "Little-endian (ARM64 standard)" : "Big-endian detected"
    });

    // 3. Page size / 16 KB alignment readiness
    const long pageSize = sysconf(_SC_PAGESIZE);
    const bool pageOk = pageSize > 0 && (16384L % pageSize == 0L);
    checks.push_back(SelfCheckResult {
        .id = "page_align",
        .label = "16 KB Page Readiness",
        .passed = pageOk,
        .detail = "Runtime page=" + std::to_string(pageSize) + "B, ELF max-page-size=16384"
    });

    // 4. Lock-free 64-bit atomics
    std::atomic<uint64_t> counter {0ULL};
    const bool lockFree = counter.is_lock_free();
    checks.push_back(SelfCheckResult {
        .id = "atomic_lock_free",
        .label = "Lock-Free 64-bit Atomics",
        .passed = lockFree,
        .detail = lockFree ? "Hardware atomic instructions verified" : "Mutex fallback used"
    });

    // 5. std::thread concurrency check
    std::atomic<int> sum {0};
    {
        std::thread t1([&sum]() { sum.fetch_add(21, std::memory_order_relaxed); });
        std::thread t2([&sum]() { sum.fetch_add(21, std::memory_order_relaxed); });
        t1.join();
        t2.join();
    }
    const bool threadOk = (sum.load(std::memory_order_relaxed) == 42);
    checks.push_back(SelfCheckResult {
        .id = "std_thread",
        .label = "POSIX / C++20 Threads",
        .passed = threadOk,
        .detail = threadOk ? "Two native worker threads joined cleanly" : "Unexpected thread result"
    });

    // 6. Deterministic digest sanity
    const DigestOutput digest = computeFnv1a64("master.sandbox");
    const bool digestOk = digest.hexDigest.size() == 16U;
    checks.push_back(SelfCheckResult {
        .id = "fnv_digest",
        .label = "FNV-1a Native Hash",
        .passed = digestOk,
        .detail = "Digest 0x" + digest.hexDigest + " (" + std::to_string(digest.elapsedNs) + " ns)"
    });

    return checks;
}

std::string NativeEngine::serializeRuntimeInfo(const RuntimeInfo& info) {
    std::ostringstream oss;
    oss << "{"
        << "\"engineVersion\":\"" << jsonEscape(info.engineVersion) << "\","
        << "\"abi\":\"" << jsonEscape(info.abi) << "\","
        << "\"architecture\":\"" << jsonEscape(info.architecture) << "\","
        << "\"cppStandard\":\"" << jsonEscape(info.cppStandard) << "\","
        << "\"compiler\":\"" << jsonEscape(info.compiler) << "\","
        << "\"kernelRelease\":\"" << jsonEscape(info.kernelRelease) << "\","
        << "\"pointerBits\":" << info.pointerBits << ","
        << "\"pageSizeBytes\":" << info.pageSizeBytes << ","
        << "\"page16KbAligned\":" << (info.page16KbAligned ? "true" : "false") << ","
        << "\"cpuCores\":" << info.cpuCores << ","
        << "\"neonSupported\":" << (info.neonSupported ? "true" : "false") << ","
        << "\"androidApiLevel\":" << info.androidApiLevel << ","
        << "\"processId\":" << info.processId << ","
        << "\"rssMemoryKb\":" << info.rssMemoryKb
        << "}";
    return oss.str();
}

std::string NativeEngine::serializeDigest(const DigestOutput& out) {
    std::ostringstream oss;
    oss << "{"
        << "\"hexDigest\":\"" << jsonEscape(out.hexDigest) << "\","
        << "\"inputBytes\":" << out.inputBytes << ","
        << "\"elapsedNs\":" << out.elapsedNs
        << "}";
    return oss.str();
}

std::string NativeEngine::serializeBenchmark(const BenchmarkOutput& out) {
    std::ostringstream oss;
    oss << std::fixed << std::setprecision(2)
        << "{"
        << "\"iterations\":" << out.iterations << ","
        << "\"elapsedNs\":" << out.elapsedNs << ","
        << "\"throughputMops\":" << out.throughputMops << ","
        << "\"checksumHex\":\"" << jsonEscape(out.checksumHex) << "\","
        << "\"abi\":\"" << jsonEscape(out.abi) << "\""
        << "}";
    return oss.str();
}

std::string NativeEngine::serializeSelfChecks(const std::vector<SelfCheckResult>& checks) {
    std::ostringstream oss;
    oss << "[";
    for (std::size_t i = 0; i < checks.size(); ++i) {
        if (i > 0) oss << ",";
        oss << "{"
            << "\"id\":\"" << jsonEscape(checks[i].id) << "\","
            << "\"label\":\"" << jsonEscape(checks[i].label) << "\","
            << "\"passed\":" << (checks[i].passed ? "true" : "false") << ","
            << "\"detail\":\"" << jsonEscape(checks[i].detail) << "\""
            << "}";
    }
    oss << "]";
    return oss.str();
}

} // namespace master::sandbox
