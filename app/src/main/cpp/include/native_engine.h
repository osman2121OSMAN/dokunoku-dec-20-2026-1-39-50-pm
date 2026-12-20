#ifndef MASTER_SANDBOX_NATIVE_ENGINE_H
#define MASTER_SANDBOX_NATIVE_ENGINE_H

#include <cstdint>
#include <string>
#include <vector>

namespace master::sandbox {

struct RuntimeInfo {
    std::string engineVersion;
    std::string abi;
    std::string architecture;
    std::string cppStandard;
    std::string compiler;
    std::string kernelRelease;
    int pointerBits;
    long pageSizeBytes;
    bool page16KbAligned;
    int cpuCores;
    bool neonSupported;
    int androidApiLevel;
    int processId;
    long rssMemoryKb;
};

struct DigestOutput {
    std::string hexDigest;
    std::size_t inputBytes;
    int64_t elapsedNs;
};

struct BenchmarkOutput {
    int iterations;
    int64_t elapsedNs;
    double throughputMops;
    std::string checksumHex;
    std::string abi;
};

struct SelfCheckResult {
    std::string id;
    std::string label;
    bool passed;
    std::string detail;
};

class NativeEngine {
public:
    static RuntimeInfo collectRuntimeInfo();
    static DigestOutput computeFnv1a64(const std::string& payload);
    static BenchmarkOutput runIntegerMixBenchmark(int iterations);
    static std::vector<SelfCheckResult> runSelfChecks();

    static std::string serializeRuntimeInfo(const RuntimeInfo& info);
    static std::string serializeDigest(const DigestOutput& out);
    static std::string serializeBenchmark(const BenchmarkOutput& out);
    static std::string serializeSelfChecks(const std::vector<SelfCheckResult>& checks);
};

} // namespace master::sandbox

#endif // MASTER_SANDBOX_NATIVE_ENGINE_H
