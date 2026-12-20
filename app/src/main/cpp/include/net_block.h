#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <netdb.h>
#include <string>
#include <sys/socket.h>
#include <unordered_set>
#include <vector>

namespace master::sandbox::net {

enum class BlockVerdict {
    ALLOW = 0,
    BLOCK_AD = 1,
    BLOCK_OFFLINE = 2
};

struct IpCidrRule {
    bool isV6 = false;
    std::uint32_t v4Address = 0;
    std::uint32_t v4Mask = 0;
    std::array<std::uint8_t, 16> v6Address{};
    int prefixLength = 0;
    std::string rawPattern;
};

struct NetEvaluateResult {
    bool blocked = false;
    BlockVerdict verdict = BlockVerdict::ALLOW;
    std::string normalizedTarget;
    std::string matchedRule;
    std::string reason;
};

struct NetBlockStats {
    bool hooksInstalled = false;
    bool adBlockEnabled = true;
    bool offlineOnly = false;
    std::uint64_t domainRuleCount = 0;
    std::uint64_t ipRuleCount = 0;
    std::uint64_t totalEvaluations = 0;
    std::uint64_t allowedCount = 0;
    std::uint64_t blockedAdCount = 0;
    std::uint64_t blockedOfflineCount = 0;
    std::uint64_t blockedIpCount = 0;
    std::uint64_t getaddrinfoCalls = 0;
    std::uint64_t connectCalls = 0;
};

class NetBlockEngine {
public:
    static NetBlockEngine& instance();

    void setPolicy(bool adBlockEnabled, bool offlineOnly);
    bool addBlockedDomain(const std::string& domain);
    std::size_t addBlockedDomains(const std::vector<std::string>& domains);
    bool addBlockedIpRule(const std::string& ipOrCidr);
    void clearBlockedDomains();
    void clearBlockedIps();

    NetEvaluateResult evaluateDomain(const std::string& domain);
    NetEvaluateResult evaluateIp(const std::string& ipAddress);

    bool installNetHooks();
    bool uninstallNetHooks();
    bool areNetHooksInstalled() const;

    int hookGetaddrinfo(
        const char* node,
        const char* service,
        const struct addrinfo* hints,
        struct addrinfo** res
    );

    int hookConnect(
        int sockfd,
        const struct sockaddr* addr,
        socklen_t addrlen
    );

    NetBlockStats getStats() const;
    void resetStats();

    static std::string serializeEvaluateJson(const NetEvaluateResult& result);
    static std::string serializeStatsJson(const NetBlockStats& stats);

private:
    NetBlockEngine() = default;

    static std::string normalizeHost(const std::string& raw);
    static bool parseIpRule(const std::string& rawRule, IpCidrRule& outRule);
    static bool parseIpv4HostOrder(const std::string& ipStr, std::uint32_t& outAddr);
    static bool parseIpv6Bytes(const std::string& ipStr, std::array<std::uint8_t, 16>& outBytes);
    static bool matchesCidr(const IpCidrRule& rule, const std::string& ipStr);

    mutable std::mutex mutex_;
    std::unordered_set<std::string> blockedDomains_;
    std::vector<IpCidrRule> blockedIpRules_;

    std::atomic<bool> adBlockEnabled_{true};
    std::atomic<bool> offlineOnly_{false};
    std::atomic<bool> hooksInstalled_{false};

    std::atomic<std::uint64_t> totalEvaluations_{0};
    std::atomic<std::uint64_t> allowedCount_{0};
    std::atomic<std::uint64_t> blockedAdCount_{0};
    std::atomic<std::uint64_t> blockedOfflineCount_{0};
    std::atomic<std::uint64_t> blockedIpCount_{0};
    std::atomic<std::uint64_t> getaddrinfoCalls_{0};
    std::atomic<std::uint64_t> connectCalls_{0};
};

} // namespace master::sandbox::net
