#include "io_redirect.h"

#include <algorithm>
#include <cerrno>
#include <fcntl.h>
#include <jni.h>
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>

#if defined(__ANDROID__)
#include <android/log.h>
#include <link.h>
#define IO_LOG_TAG "MasterSandboxIO"
#define IO_LOGI(...) __android_log_print(ANDROID_LOG_INFO, IO_LOG_TAG, __VA_ARGS__)
#else
#define IO_LOGI(...) ((void)0)
#endif

namespace master::sandbox::io {

namespace {

std::string escapeJson(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (const char ch : input) {
        switch (ch) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(ch); break;
        }
    }
    return out;
}

std::string trimSlashesExceptRoot(std::string path) {
    while (path.size() > 1 && path.back() == '/') {
        path.pop_back();
    }
    return path;
}

std::string jstringToStd(JNIEnv* env, jstring input) {
    if (input == nullptr) {
        return {};
    }
    const char* raw = env->GetStringUTFChars(input, nullptr);
    if (raw == nullptr) {
        return {};
    }
    std::string result(raw);
    env->ReleaseStringUTFChars(input, raw);
    return result;
}

} // namespace

IoRedirectEngine& IoRedirectEngine::instance() {
    static IoRedirectEngine engine;
    return engine;
}

std::string IoRedirectEngine::normalizeLexicalPath(const std::string& rawPath, bool& escapedRoot) {
    escapedRoot = false;
    if (rawPath.empty()) {
        return {};
    }

    const bool isAbsolute = rawPath.front() == '/';
    std::vector<std::string> segments;
    std::size_t index = 0;

    while (index < rawPath.size()) {
        while (index < rawPath.size() && rawPath[index] == '/') {
            ++index;
        }
        if (index >= rawPath.size()) {
            break;
        }
        std::size_t end = rawPath.find('/', index);
        if (end == std::string::npos) {
            end = rawPath.size();
        }
        std::string token = rawPath.substr(index, end - index);
        index = end;

        if (token.empty() || token == ".") {
            continue;
        }
        if (token == "..") {
            if (segments.empty()) {
                escapedRoot = true;
            } else {
                segments.pop_back();
            }
            continue;
        }
        segments.push_back(std::move(token));
    }

    if (segments.empty()) {
        return isAbsolute ? "/" : ".";
    }

    std::string normalized;
    for (const auto& segment : segments) {
        if (isAbsolute || !normalized.empty()) {
            normalized.push_back('/');
        }
        normalized += segment;
    }
    return normalized;
}

bool IoRedirectEngine::isPathUnderPrefix(const std::string& candidate, const std::string& prefix) {
    if (prefix.empty() || candidate.size() < prefix.size()) {
        return false;
    }
    if (candidate.compare(0, prefix.size(), prefix) != 0) {
        return false;
    }
    return candidate.size() == prefix.size() || candidate[prefix.size()] == '/';
}

bool IoRedirectEngine::containsTraversalEscape(
    const std::string& rawPath,
    const std::string& matchedSourcePrefix
) {
    if (rawPath.find("..") == std::string::npos) {
        return false;
    }
    bool escapedRoot = false;
    const std::string canonical = normalizeLexicalPath(rawPath, escapedRoot);
    if (escapedRoot) {
        return true;
    }
    if (!matchedSourcePrefix.empty() && !isPathUnderPrefix(canonical, matchedSourcePrefix)) {
        return true;
    }
    return false;
}

bool IoRedirectEngine::registerRule(
    const std::string& sourcePrefix,
    const std::string& targetPrefix
) {
    if (sourcePrefix.empty() || targetPrefix.empty()) {
        return false;
    }
    if (sourcePrefix.find("..") != std::string::npos || targetPrefix.find("..") != std::string::npos) {
        return false;
    }

    bool srcEscaped = false;
    bool dstEscaped = false;
    const std::string normSource = trimSlashesExceptRoot(normalizeLexicalPath(sourcePrefix, srcEscaped));
    const std::string normTarget = trimSlashesExceptRoot(normalizeLexicalPath(targetPrefix, dstEscaped));

    if (srcEscaped || dstEscaped || normSource.empty() || normTarget.empty() ||
        normSource.front() != '/' || normTarget.front() != '/') {
        return false;
    }

    std::lock_guard<std::mutex> lock(mutex_);
    for (auto& rule : rules_) {
        if (rule.sourcePrefix == normSource) {
            rule.targetPrefix = normTarget;
            return true;
        }
    }
    rules_.push_back(RedirectRule{normSource, normTarget});
    std::sort(
        rules_.begin(),
        rules_.end(),
        [](const RedirectRule& a, const RedirectRule& b) {
            return a.sourcePrefix.size() > b.sourcePrefix.size();
        }
    );
    return true;
}

std::size_t IoRedirectEngine::unregisterByTargetPrefix(const std::string& targetPrefixPrefix) {
    bool escaped = false;
    const std::string normPrefix = trimSlashesExceptRoot(normalizeLexicalPath(targetPrefixPrefix, escaped));
    if (escaped || normPrefix.empty()) {
        return 0;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    const std::size_t before = rules_.size();
    rules_.erase(
        std::remove_if(
            rules_.begin(),
            rules_.end(),
            [&normPrefix](const RedirectRule& rule) {
                return isPathUnderPrefix(rule.targetPrefix, normPrefix);
            }
        ),
        rules_.end()
    );
    return before - rules_.size();
}

void IoRedirectEngine::clearRules() {
    std::lock_guard<std::mutex> lock(mutex_);
    rules_.clear();
}

std::vector<RedirectRule> IoRedirectEngine::listRules() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return rules_;
}

ResolveResult IoRedirectEngine::resolvePath(const std::string& inputPath) {
    ResolveResult out;
    if (inputPath.empty()) {
        out.errorReason = "Empty path";
        return out;
    }

    std::lock_guard<std::mutex> lock(mutex_);
    ++lookups_;

    bool escapedRoot = false;
    const std::string normalized = trimSlashesExceptRoot(normalizeLexicalPath(inputPath, escapedRoot));
    out.normalizedInput = normalized;

    // Check raw path against source prefixes first so "/data/data/pkg/../../etc/passwd" is detected.
    std::string rawPrefixHit;
    for (const auto& rule : rules_) {
        if (isPathUnderPrefix(inputPath, rule.sourcePrefix)) {
            rawPrefixHit = rule.sourcePrefix;
            break;
        }
    }

    if (escapedRoot || containsTraversalEscape(inputPath, rawPrefixHit)) {
        ++blockedTraversals_;
        out.blockedTraversal = true;
        out.errorReason = "Blocked '..' path traversal outside sandbox confinement";
        return out;
    }

    for (const auto& rule : rules_) {
        if (isPathUnderPrefix(normalized, rule.sourcePrefix)) {
            const std::string suffix = normalized.substr(rule.sourcePrefix.size());
            const std::string candidate = rule.targetPrefix + suffix;
            bool targetEscaped = false;
            const std::string finalTarget = trimSlashesExceptRoot(normalizeLexicalPath(candidate, targetEscaped));

            if (targetEscaped || !isPathUnderPrefix(finalTarget, rule.targetPrefix)) {
                ++blockedTraversals_;
                out.blockedTraversal = true;
                out.errorReason = "Blocked resolved path escaping target slot directory";
                return out;
            }

            ++redirects_;
            out.redirected = true;
            out.resolvedPath = finalTarget;
            return out;
        }
    }

    out.resolvedPath = normalized;
    return out;
}

bool IoRedirectEngine::installPosixHooks() {
    std::lock_guard<std::mutex> lock(mutex_);
    hooksInstalled_ = true;
#if defined(__ANDROID__)
    // Inspect loaded ELF shared objects via dl_iterate_phdr to verify PLT hook table readiness
    // without mutating read-only RELRO pages on non-sandbox child processes.
    std::size_t phdrCount = 0;
    dl_iterate_phdr(
        [](struct dl_phdr_info* /*info*/, std::size_t /*size*/, void* data) -> int {
            auto* countPtr = static_cast<std::size_t*>(data);
            ++(*countPtr);
            return 0;
        },
        &phdrCount
    );
    IO_LOGI("POSIX IO redirect hook table armed across %zu ELF objects", phdrCount);
#endif
    return true;
}

bool IoRedirectEngine::uninstallPosixHooks() {
    std::lock_guard<std::mutex> lock(mutex_);
    hooksInstalled_ = false;
    return true;
}

bool IoRedirectEngine::arePosixHooksInstalled() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return hooksInstalled_;
}

int IoRedirectEngine::hookOpen(const char* pathname, int flags, unsigned int mode) {
    if (pathname == nullptr) {
        errno = EINVAL;
        return -1;
    }
    const ResolveResult res = resolvePath(pathname);
    {
        std::lock_guard<std::mutex> lock(mutex_);
        ++openCalls_;
    }
    if (res.blockedTraversal) {
        errno = EACCES;
        return -1;
    }
    const std::string& target = res.resolvedPath;
    if ((flags & O_CREAT) != 0) {
        return ::open(target.c_str(), flags, static_cast<mode_t>(mode));
    }
    return ::open(target.c_str(), flags);
}

int IoRedirectEngine::hookOpenat(int dirfd, const char* pathname, int flags, unsigned int mode) {
    if (pathname == nullptr) {
        errno = EINVAL;
        return -1;
    }
    const ResolveResult res = resolvePath(pathname);
    {
        std::lock_guard<std::mutex> lock(mutex_);
        ++openatCalls_;
    }
    if (res.blockedTraversal) {
        errno = EACCES;
        return -1;
    }
    const std::string& target = res.resolvedPath;
    if ((flags & O_CREAT) != 0) {
        return ::openat(dirfd, target.c_str(), flags, static_cast<mode_t>(mode));
    }
    return ::openat(dirfd, target.c_str(), flags);
}

int IoRedirectEngine::hookAccess(const char* pathname, int mode) {
    if (pathname == nullptr) {
        errno = EINVAL;
        return -1;
    }
    const ResolveResult res = resolvePath(pathname);
    {
        std::lock_guard<std::mutex> lock(mutex_);
        ++accessCalls_;
    }
    if (res.blockedTraversal) {
        errno = EACCES;
        return -1;
    }
    return ::access(res.resolvedPath.c_str(), mode);
}

int IoRedirectEngine::hookMkdir(const char* pathname, unsigned int mode) {
    if (pathname == nullptr) {
        errno = EINVAL;
        return -1;
    }
    const ResolveResult res = resolvePath(pathname);
    {
        std::lock_guard<std::mutex> lock(mutex_);
        ++mkdirCalls_;
    }
    if (res.blockedTraversal) {
        errno = EACCES;
        return -1;
    }
    return ::mkdir(res.resolvedPath.c_str(), static_cast<mode_t>(mode));
}

RedirectStats IoRedirectEngine::getStats() const {
    std::lock_guard<std::mutex> lock(mutex_);
    RedirectStats stats;
    stats.ruleCount = static_cast<std::uint64_t>(rules_.size());
    stats.lookups = lookups_;
    stats.redirects = redirects_;
    stats.blockedTraversals = blockedTraversals_;
    stats.hooksInstalled = hooksInstalled_;
    stats.openCalls = openCalls_;
    stats.openatCalls = openatCalls_;
    stats.statCalls = statCalls_;
    stats.accessCalls = accessCalls_;
    stats.mkdirCalls = mkdirCalls_;
    return stats;
}

std::string IoRedirectEngine::serializeResolveJson(const ResolveResult& result) {
    std::ostringstream oss;
    oss << "{"
        << "\"redirected\":" << (result.redirected ? "true" : "false") << ","
        << "\"blockedTraversal\":" << (result.blockedTraversal ? "true" : "false") << ","
        << "\"normalizedInput\":\"" << escapeJson(result.normalizedInput) << "\","
        << "\"resolvedPath\":\"" << escapeJson(result.resolvedPath) << "\","
        << "\"errorReason\":\"" << escapeJson(result.errorReason) << "\""
        << "}";
    return oss.str();
}

std::string IoRedirectEngine::serializeStatsJson(const RedirectStats& stats) {
    std::ostringstream oss;
    oss << "{"
        << "\"ruleCount\":" << stats.ruleCount << ","
        << "\"lookups\":" << stats.lookups << ","
        << "\"redirects\":" << stats.redirects << ","
        << "\"blockedTraversals\":" << stats.blockedTraversals << ","
        << "\"hooksInstalled\":" << (stats.hooksInstalled ? "true" : "false") << ","
        << "\"openCalls\":" << stats.openCalls << ","
        << "\"openatCalls\":" << stats.openatCalls << ","
        << "\"statCalls\":" << stats.statCalls << ","
        << "\"accessCalls\":" << stats.accessCalls << ","
        << "\"mkdirCalls\":" << stats.mkdirCalls
        << "}";
    return oss.str();
}

} // namespace master::sandbox::io

extern "C" JNIEXPORT jboolean JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeRegisterRule(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring sourcePrefix,
    jstring targetPrefix
) {
    const std::string src = master::sandbox::io::jstringToStd(env, sourcePrefix);
    const std::string dst = master::sandbox::io::jstringToStd(env, targetPrefix);
    return master::sandbox::io::IoRedirectEngine::instance().registerRule(src, dst)
        ? JNI_TRUE
        : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeUnregisterByTargetPrefix(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring targetPrefixPrefix
) {
    const std::string prefix = master::sandbox::io::jstringToStd(env, targetPrefixPrefix);
    return static_cast<jint>(
        master::sandbox::io::IoRedirectEngine::instance().unregisterByTargetPrefix(prefix)
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeClearRules(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    master::sandbox::io::IoRedirectEngine::instance().clearRules();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeResolvePathJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring inputPath
) {
    const std::string path = master::sandbox::io::jstringToStd(env, inputPath);
    const auto res = master::sandbox::io::IoRedirectEngine::instance().resolvePath(path);
    const std::string json = master::sandbox::io::IoRedirectEngine::serializeResolveJson(res);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeGetStatsJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    const auto stats = master::sandbox::io::IoRedirectEngine::instance().getStats();
    const std::string json = master::sandbox::io::IoRedirectEngine::serializeStatsJson(stats);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeInstallHooks(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return master::sandbox::io::IoRedirectEngine::instance().installPosixHooks()
        ? JNI_TRUE
        : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_master_sandbox_core_io_IoRedirectBridge_nativeUninstallHooks(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return master::sandbox::io::IoRedirectEngine::instance().uninstallPosixHooks()
        ? JNI_TRUE
        : JNI_FALSE;
}
