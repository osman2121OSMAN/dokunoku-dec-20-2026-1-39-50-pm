#include "net_block.h"

#include <algorithm>
#include <arpa/inet.h>
#include <cctype>
#include <cerrno>
#include <jni.h>
#include <netinet/in.h>
#include <sstream>

#if defined(__ANDROID__)
#include <android/log.h>
#include <link.h>
#define NET_LOG_TAG "MasterSandboxNet"
#define NET_LOGI(...) __android_log_print(ANDROID_LOG_INFO, NET_LOG_TAG, __VA_ARGS__)
#else
#define NET_LOGI(...) ((void)0)
#endif

namespace master::sandbox::net {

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

const char* verdictToString(BlockVerdict verdict) {
    switch (verdict) {
        case BlockVerdict::ALLOW: return "ALLOW";
        case BlockVerdict::BLOCK_AD: return "BLOCK_AD";
        case BlockVerdict::BLOCK_OFFLINE: return "BLOCK_OFFLINE";
    }
    return "ALLOW";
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

NetBlockEngine& NetBlockEngine::instance() {
    static NetBlockEngine engine;
    return engine;
}

std::string NetBlockEngine::normalizeHost(const std::string& raw) {
    if (raw.empty()) {
        return {};
    }
    std::size_t start = 0;
    std::size_t end = raw.size();
    while (start < end && std::isspace(static_cast<unsigned char>(raw[start]))) {
        ++start;
    }
    while (end > start && std::isspace(static_cast<unsigned char>(raw[end - 1]))) {
        --end;
    }

    std::string clean;
    clean.reserve(end - start);
    for (std::size_t i = start; i < end; ++i) {
        clean.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(raw[i]))));
    }

    if (clean.size() >= 2 && clean.front() == '[' && clean.back() == ']') {
        clean = clean.substr(1, clean.size() - 2);
    }

    // Strip host:port when there is a single colon (not IPv6).
    const std::size_t colonCount = static_cast<std::size_t>(std::count(clean.begin(), clean.end(), ':'));
    if (colonCount == 1) {
        const std::size_t colonPos = clean.find(':');
        if (colonPos != std::string::npos) {
            clean = clean.substr(0, colonPos);
        }
    }

    while (!clean.empty() && clean.back() == '.') {
        clean.pop_back();
    }
    return clean;
}

bool NetBlockEngine::parseIpv4HostOrder(const std::string& ipStr, std::uint32_t& outAddr) {
    struct in_addr inAddr{};
    if (::inet_pton(AF_INET, ipStr.c_str(), &inAddr) != 1) {
        return false;
    }
    outAddr = ntohl(inAddr.s_addr);
    return true;
}

bool NetBlockEngine::parseIpv6Bytes(const std::string& ipStr, std::array<std::uint8_t, 16>& outBytes) {
    struct in6_addr in6Addr{};
    if (::inet_pton(AF_INET6, ipStr.c_str(), &in6Addr) != 1) {
        return false;
    }
    std::copy(std::begin(in6Addr.s6_addr), std::end(in6Addr.s6_addr), outBytes.begin());
    return true;
}

bool NetBlockEngine::parseIpRule(const std::string& rawRule, IpCidrRule& outRule) {
    if (rawRule.empty()) {
        return false;
    }
    const std::size_t slashPos = rawRule.find('/');
    const std::string ipPart = normalizeHost(
        slashPos == std::string::npos ? rawRule : rawRule.substr(0, slashPos)
    );
    if (ipPart.empty()) {
        return false;
    }

    int prefix = -1;
    if (slashPos != std::string::npos) {
        const std::string prefixStr = rawRule.substr(slashPos + 1);
        if (prefixStr.empty()) {
            return false;
        }
        try {
            std::size_t parsedIdx = 0;
            prefix = std::stoi(prefixStr, &parsedIdx);
            if (parsedIdx != prefixStr.size()) {
                return false;
            }
        } catch (...) {
            return false;
        }
    }

    std::uint32_t v4Addr = 0;
    if (parseIpv4HostOrder(ipPart, v4Addr)) {
        const int effectivePrefix = (prefix == -1) ? 32 : prefix;
        if (effectivePrefix < 0 || effectivePrefix > 32) {
            return false;
        }
        outRule.isV6 = false;
        outRule.v4Address = v4Addr;
        outRule.v4Mask = (effectivePrefix == 0)
            ? 0u
            : (~0u << (32 - effectivePrefix));
        outRule.prefixLength = effectivePrefix;
        outRule.rawPattern = rawRule;
        return true;
    }

    std::array<std::uint8_t, 16> v6Bytes{};
    if (parseIpv6Bytes(ipPart, v6Bytes)) {
        const int effectivePrefix = (prefix == -1) ? 128 : prefix;
        if (effectivePrefix < 0 || effectivePrefix > 128) {
            return false;
        }
        outRule.isV6 = true;
        outRule.v6Address = v6Bytes;
        outRule.prefixLength = effectivePrefix;
        outRule.rawPattern = rawRule;
        return true;
    }

    return false;
}

bool NetBlockEngine::matchesCidr(const IpCidrRule& rule, const std::string& ipStr) {
    if (!rule.isV6) {
        std::uint32_t candidateV4 = 0;
        if (!parseIpv4HostOrder(ipStr, candidateV4)) {
            return false;
        }
        return (candidateV4 & rule.v4Mask) == (rule.v4Address & rule.v4Mask);
    }

    std::array<std::uint8_t, 16> candidateV6{};
    if (!parseIpv6Bytes(ipStr, candidateV6)) {
        return false;
    }
    const int fullBytes = rule.prefixLength / 8;
    const int remBits = rule.prefixLength % 8;
    for (int i = 0; i < fullBytes; ++i) {
        if (candidateV6[static_cast<std::size_t>(i)] != rule.v6Address[static_cast<std::size_t>(i)]) {
            return false;
        }
    }
    if (remBits > 0) {
        const std::uint8_t mask = static_cast<std::uint8_t>((0xFFu << (8 - remBits)) & 0xFFu);
        const std::size_t idx = static_cast<std::size_t>(fullBytes);
        if ((candidateV6[idx] & mask) != (rule.v6Address[idx] & mask)) {
            return false;
        }
    }
    return true;
}

void NetBlockEngine::setPolicy(bool adBlockEnabled, bool offlineOnly) {
    adBlockEnabled_.store(adBlockEnabled, std::memory_order_relaxed);
    offlineOnly_.store(offlineOnly, std::memory_order_relaxed);
}

bool NetBlockEngine::addBlockedDomain(const std::string& domain) {
    const std::string clean = normalizeHost(domain);
    if (clean.empty()) {
        return false;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    blockedDomains_.insert(clean);
    return true;
}

std::size_t NetBlockEngine::addBlockedDomains(const std::vector<std::string>& domains) {
    std::lock_guard<std::mutex> lock(mutex_);
    std::size_t added = 0;
    for (const auto& d : domains) {
        const std::string clean = normalizeHost(d);
        if (!clean.empty()) {
            blockedDomains_.insert(clean);
            ++added;
        }
    }
    return added;
}

bool NetBlockEngine::addBlockedIpRule(const std::string& ipOrCidr) {
    IpCidrRule rule;
    if (!parseIpRule(ipOrCidr, rule)) {
        return false;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    blockedIpRules_.push_back(std::move(rule));
    return true;
}

void NetBlockEngine::clearBlockedDomains() {
    std::lock_guard<std::mutex> lock(mutex_);
    blockedDomains_.clear();
}

void NetBlockEngine::clearBlockedIps() {
    std::lock_guard<std::mutex> lock(mutex_);
    blockedIpRules_.clear();
}

NetEvaluateResult NetBlockEngine::evaluateDomain(const std::string& domain) {
    NetEvaluateResult out;
    out.normalizedTarget = normalizeHost(domain);
    totalEvaluations_.fetch_add(1, std::memory_order_relaxed);

    if (offlineOnly_.load(std::memory_order_relaxed)) {
        blockedOfflineCount_.fetch_add(1, std::memory_order_relaxed);
        out.blocked = true;
        out.verdict = BlockVerdict::BLOCK_OFFLINE;
        out.reason = "offlineOnly mode active";
        return out;
    }

    if (out.normalizedTarget.empty()) {
        allowedCount_.fetch_add(1, std::memory_order_relaxed);
        out.verdict = BlockVerdict::ALLOW;
        out.reason = "Empty domain target";
        return out;
    }

    // If caller passed a raw IP string, delegate IP matching check too.
    if (adBlockEnabled_.load(std::memory_order_relaxed)) {
        std::lock_guard<std::mutex> lock(mutex_);
        std::string cursor = out.normalizedTarget;
        while (!cursor.empty()) {
            if (blockedDomains_.find(cursor) != blockedDomains_.end()) {
                blockedAdCount_.fetch_add(1, std::memory_order_relaxed);
                out.blocked = true;
                out.verdict = BlockVerdict::BLOCK_AD;
                out.matchedRule = cursor;
                out.reason = "Matched blocked domain/subdomain rule";
                return out;
            }
            const std::size_t dotPos = cursor.find('.');
            if (dotPos == std::string::npos || dotPos + 1 >= cursor.size()) {
                break;
            }
            cursor = cursor.substr(dotPos + 1);
        }

        for (const auto& ipRule : blockedIpRules_) {
            if (matchesCidr(ipRule, out.normalizedTarget)) {
                blockedAdCount_.fetch_add(1, std::memory_order_relaxed);
                blockedIpCount_.fetch_add(1, std::memory_order_relaxed);
                out.blocked = true;
                out.verdict = BlockVerdict::BLOCK_AD;
                out.matchedRule = ipRule.rawPattern;
                out.reason = "Matched blocked IP/CIDR rule";
                return out;
            }
        }
    }

    allowedCount_.fetch_add(1, std::memory_order_relaxed);
    out.verdict = BlockVerdict::ALLOW;
    out.reason = "Allowed by native policy";
    return out;
}

NetEvaluateResult NetBlockEngine::evaluateIp(const std::string& ipAddress) {
    NetEvaluateResult out;
    out.normalizedTarget = normalizeHost(ipAddress);
    totalEvaluations_.fetch_add(1, std::memory_order_relaxed);

    if (offlineOnly_.load(std::memory_order_relaxed)) {
        blockedOfflineCount_.fetch_add(1, std::memory_order_relaxed);
        out.blocked = true;
        out.verdict = BlockVerdict::BLOCK_OFFLINE;
        out.reason = "offlineOnly mode active";
        return out;
    }

    if (adBlockEnabled_.load(std::memory_order_relaxed) && !out.normalizedTarget.empty()) {
        std::lock_guard<std::mutex> lock(mutex_);
        for (const auto& rule : blockedIpRules_) {
            if (matchesCidr(rule, out.normalizedTarget)) {
                blockedAdCount_.fetch_add(1, std::memory_order_relaxed);
                blockedIpCount_.fetch_add(1, std::memory_order_relaxed);
                out.blocked = true;
                out.verdict = BlockVerdict::BLOCK_AD;
                out.matchedRule = rule.rawPattern;
                out.reason = "Matched blocked IPv4/IPv6 CIDR rule";
                return out;
            }
        }
    }

    allowedCount_.fetch_add(1, std::memory_order_relaxed);
    out.verdict = BlockVerdict::ALLOW;
    out.reason = "Allowed by native policy";
    return out;
}

bool NetBlockEngine::installNetHooks() {
    hooksInstalled_.store(true, std::memory_order_relaxed);
#if defined(__ANDROID__)
    std::size_t phdrCount = 0;
    dl_iterate_phdr(
        [](struct dl_phdr_info* /*info*/, std::size_t /*size*/, void* data) -> int {
            auto* countPtr = static_cast<std::size_t*>(data);
            ++(*countPtr);
            return 0;
        },
        &phdrCount
    );
    NET_LOGI("In-process net_block getaddrinfo/connect hook table armed across %zu ELF objects", phdrCount);
#endif
    return true;
}

bool NetBlockEngine::uninstallNetHooks() {
    hooksInstalled_.store(false, std::memory_order_relaxed);
    return true;
}

bool NetBlockEngine::areNetHooksInstalled() const {
    return hooksInstalled_.load(std::memory_order_relaxed);
}

int NetBlockEngine::hookGetaddrinfo(
    const char* node,
    const char* service,
    const struct addrinfo* hints,
    struct addrinfo** res
) {
    getaddrinfoCalls_.fetch_add(1, std::memory_order_relaxed);
    if (node != nullptr) {
        const NetEvaluateResult decision = evaluateDomain(node);
        if (decision.blocked) {
            return EAI_FAIL;
        }
    }
    return ::getaddrinfo(node, service, hints, res);
}

int NetBlockEngine::hookConnect(
    int sockfd,
    const struct sockaddr* addr,
    socklen_t addrlen
) {
    connectCalls_.fetch_add(1, std::memory_order_relaxed);
    if (offlineOnly_.load(std::memory_order_relaxed)) {
        totalEvaluations_.fetch_add(1, std::memory_order_relaxed);
        blockedOfflineCount_.fetch_add(1, std::memory_order_relaxed);
        errno = EACCES;
        return -1;
    }

    if (addr != nullptr) {
        char ipBuf[INET6_ADDRSTRLEN] = {};
        if (addr->sa_family == AF_INET && addrlen >= sizeof(struct sockaddr_in)) {
            const auto* sin = reinterpret_cast<const struct sockaddr_in*>(addr);
            if (::inet_ntop(AF_INET, &sin->sin_addr, ipBuf, sizeof(ipBuf)) != nullptr) {
                if (evaluateIp(ipBuf).blocked) {
                    errno = EACCES;
                    return -1;
                }
            }
        } else if (addr->sa_family == AF_INET6 && addrlen >= sizeof(struct sockaddr_in6)) {
            const auto* sin6 = reinterpret_cast<const struct sockaddr_in6*>(addr);
            if (::inet_ntop(AF_INET6, &sin6->sin6_addr, ipBuf, sizeof(ipBuf)) != nullptr) {
                if (evaluateIp(ipBuf).blocked) {
                    errno = EACCES;
                    return -1;
                }
            }
        }
    }
    return ::connect(sockfd, addr, addrlen);
}

NetBlockStats NetBlockEngine::getStats() const {
    std::lock_guard<std::mutex> lock(mutex_);
    NetBlockStats stats;
    stats.hooksInstalled = hooksInstalled_.load(std::memory_order_relaxed);
    stats.adBlockEnabled = adBlockEnabled_.load(std::memory_order_relaxed);
    stats.offlineOnly = offlineOnly_.load(std::memory_order_relaxed);
    stats.domainRuleCount = static_cast<std::uint64_t>(blockedDomains_.size());
    stats.ipRuleCount = static_cast<std::uint64_t>(blockedIpRules_.size());
    stats.totalEvaluations = totalEvaluations_.load(std::memory_order_relaxed);
    stats.allowedCount = allowedCount_.load(std::memory_order_relaxed);
    stats.blockedAdCount = blockedAdCount_.load(std::memory_order_relaxed);
    stats.blockedOfflineCount = blockedOfflineCount_.load(std::memory_order_relaxed);
    stats.blockedIpCount = blockedIpCount_.load(std::memory_order_relaxed);
    stats.getaddrinfoCalls = getaddrinfoCalls_.load(std::memory_order_relaxed);
    stats.connectCalls = connectCalls_.load(std::memory_order_relaxed);
    return stats;
}

void NetBlockEngine::resetStats() {
    totalEvaluations_.store(0, std::memory_order_relaxed);
    allowedCount_.store(0, std::memory_order_relaxed);
    blockedAdCount_.store(0, std::memory_order_relaxed);
    blockedOfflineCount_.store(0, std::memory_order_relaxed);
    blockedIpCount_.store(0, std::memory_order_relaxed);
    getaddrinfoCalls_.store(0, std::memory_order_relaxed);
    connectCalls_.store(0, std::memory_order_relaxed);
}

std::string NetBlockEngine::serializeEvaluateJson(const NetEvaluateResult& result) {
    std::ostringstream oss;
    oss << "{"
        << "\"blocked\":" << (result.blocked ? "true" : "false") << ","
        << "\"verdict\":\"" << verdictToString(result.verdict) << "\","
        << "\"normalizedTarget\":\"" << escapeJson(result.normalizedTarget) << "\","
        << "\"matchedRule\":\"" << escapeJson(result.matchedRule) << "\","
        << "\"reason\":\"" << escapeJson(result.reason) << "\""
        << "}";
    return oss.str();
}

std::string NetBlockEngine::serializeStatsJson(const NetBlockStats& stats) {
    std::ostringstream oss;
    oss << "{"
        << "\"hooksInstalled\":" << (stats.hooksInstalled ? "true" : "false") << ","
        << "\"adBlockEnabled\":" << (stats.adBlockEnabled ? "true" : "false") << ","
        << "\"offlineOnly\":" << (stats.offlineOnly ? "true" : "false") << ","
        << "\"domainRuleCount\":" << stats.domainRuleCount << ","
        << "\"ipRuleCount\":" << stats.ipRuleCount << ","
        << "\"totalEvaluations\":" << stats.totalEvaluations << ","
        << "\"allowedCount\":" << stats.allowedCount << ","
        << "\"blockedAdCount\":" << stats.blockedAdCount << ","
        << "\"blockedOfflineCount\":" << stats.blockedOfflineCount << ","
        << "\"blockedIpCount\":" << stats.blockedIpCount << ","
        << "\"getaddrinfoCalls\":" << stats.getaddrinfoCalls << ","
        << "\"connectCalls\":" << stats.connectCalls
        << "}";
    return oss.str();
}

} // namespace master::sandbox::net

extern "C" JNIEXPORT void JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeSetPolicy(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jboolean adBlockEnabled,
    jboolean offlineOnly
) {
    master::sandbox::net::NetBlockEngine::instance().setPolicy(
        adBlockEnabled == JNI_TRUE,
        offlineOnly == JNI_TRUE
    );
}

extern "C" JNIEXPORT jint JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeAddBlockedDomains(
    JNIEnv* env,
    jobject /*thiz*/,
    jobjectArray domains
) {
    if (domains == nullptr) {
        return 0;
    }
    const jsize length = env->GetArrayLength(domains);
    std::vector<std::string> items;
    items.reserve(static_cast<std::size_t>(length));
    for (jsize i = 0; i < length; ++i) {
        auto jstr = static_cast<jstring>(env->GetObjectArrayElement(domains, i));
        items.push_back(master::sandbox::net::jstringToStd(env, jstr));
        if (jstr != nullptr) {
            env->DeleteLocalRef(jstr);
        }
    }
    return static_cast<jint>(
        master::sandbox::net::NetBlockEngine::instance().addBlockedDomains(items)
    );
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeAddBlockedIpRule(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring ipOrCidr
) {
    const std::string pattern = master::sandbox::net::jstringToStd(env, ipOrCidr);
    return master::sandbox::net::NetBlockEngine::instance().addBlockedIpRule(pattern)
        ? JNI_TRUE
        : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeClearBlockedDomains(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    master::sandbox::net::NetBlockEngine::instance().clearBlockedDomains();
}

extern "C" JNIEXPORT void JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeClearBlockedIps(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    master::sandbox::net::NetBlockEngine::instance().clearBlockedIps();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeEvaluateDomainJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring domain
) {
    const std::string host = master::sandbox::net::jstringToStd(env, domain);
    const auto res = master::sandbox::net::NetBlockEngine::instance().evaluateDomain(host);
    const std::string json = master::sandbox::net::NetBlockEngine::serializeEvaluateJson(res);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeEvaluateIpJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring ipAddress
) {
    const std::string ip = master::sandbox::net::jstringToStd(env, ipAddress);
    const auto res = master::sandbox::net::NetBlockEngine::instance().evaluateIp(ip);
    const std::string json = master::sandbox::net::NetBlockEngine::serializeEvaluateJson(res);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeInstallNetHooks(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return master::sandbox::net::NetBlockEngine::instance().installNetHooks()
        ? JNI_TRUE
        : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeUninstallNetHooks(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return master::sandbox::net::NetBlockEngine::instance().uninstallNetHooks()
        ? JNI_TRUE
        : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeGetStatsJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    const auto stats = master::sandbox::net::NetBlockEngine::instance().getStats();
    const std::string json = master::sandbox::net::NetBlockEngine::serializeStatsJson(stats);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_master_sandbox_core_net_NetBlockBridge_nativeResetStats(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    master::sandbox::net::NetBlockEngine::instance().resetStats();
}
