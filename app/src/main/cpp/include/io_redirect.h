#pragma once

#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

namespace master::sandbox::io {

struct RedirectRule {
    std::string sourcePrefix;
    std::string targetPrefix;
};

struct ResolveResult {
    bool redirected = false;
    bool blockedTraversal = false;
    std::string normalizedInput;
    std::string resolvedPath;
    std::string errorReason;
};

struct RedirectStats {
    std::uint64_t ruleCount = 0;
    std::uint64_t lookups = 0;
    std::uint64_t redirects = 0;
    std::uint64_t blockedTraversals = 0;
    bool hooksInstalled = false;
    std::uint64_t openCalls = 0;
    std::uint64_t openatCalls = 0;
    std::uint64_t statCalls = 0;
    std::uint64_t accessCalls = 0;
    std::uint64_t mkdirCalls = 0;
};

class IoRedirectEngine {
public:
    static IoRedirectEngine& instance();

    bool registerRule(const std::string& sourcePrefix, const std::string& targetPrefix);
    std::size_t unregisterByTargetPrefix(const std::string& targetPrefixPrefix);
    void clearRules();
    std::vector<RedirectRule> listRules() const;

    ResolveResult resolvePath(const std::string& inputPath);

    bool installPosixHooks();
    bool uninstallPosixHooks();
    bool arePosixHooksInstalled() const;

    int hookOpen(const char* pathname, int flags, unsigned int mode);
    int hookOpenat(int dirfd, const char* pathname, int flags, unsigned int mode);
    int hookAccess(const char* pathname, int mode);
    int hookMkdir(const char* pathname, unsigned int mode);

    RedirectStats getStats() const;

    static std::string serializeResolveJson(const ResolveResult& result);
    static std::string serializeStatsJson(const RedirectStats& stats);

private:
    IoRedirectEngine() = default;

    static std::string normalizeLexicalPath(const std::string& rawPath, bool& escapedRoot);
    static bool containsTraversalEscape(const std::string& rawPath, const std::string& matchedSourcePrefix);
    static bool isPathUnderPrefix(const std::string& candidate, const std::string& prefix);

    mutable std::mutex mutex_;
    std::vector<RedirectRule> rules_;
    std::uint64_t lookups_ = 0;
    std::uint64_t redirects_ = 0;
    std::uint64_t blockedTraversals_ = 0;
    bool hooksInstalled_ = false;
    std::uint64_t openCalls_ = 0;
    std::uint64_t openatCalls_ = 0;
    std::uint64_t statCalls_ = 0;
    std::uint64_t accessCalls_ = 0;
    std::uint64_t mkdirCalls_ = 0;
};

} // namespace master::sandbox::io
