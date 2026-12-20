package com.master.sandbox.core.gms

import android.content.Context
import android.os.Bundle
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class GmsAvailabilityStubResult(
    val statusCode: Int = GmsCompatibilityStub.CONNECTION_SUCCESS,
    val statusLabel: String = "SUCCESS",
    val isAvailable: Boolean = true,
    val apkVersionCode: Int = GmsCompatibilityStub.DEFAULT_GMS_VERSION_CODE
)

data class StubAdvertisingIdInfo(
    val id: String = GmsCompatibilityStub.ZERO_ADVERTISING_ID,
    val nullableId: String? = null,
    val isLimitAdTrackingEnabled: Boolean = true,
    val isStubbed: Boolean = true
)

data class BillingStubResponse(
    val responseCode: Int = GmsCompatibilityStub.BILLING_OK,
    val debugMessage: String = "Sandbox Billing Stub",
    val isFeatureSupported: Boolean = true,
    val purchases: List<String> = emptyList(),
    val products: List<String> = emptyList()
)

data class LicensingStubResponse(
    val responseCode: Int = GmsCompatibilityStub.LICENSED,
    val allowExecution: Boolean = true,
    val signedData: String = "",
    val signature: String = ""
)

data class SignInStubResponse(
    val signedIn: Boolean = false,
    val accountEmail: String? = null,
    val displayName: String = "Sandbox Guest",
    val idToken: String? = null,
    val playerId: String = "sandbox_guest_000",
    val fallbackGuestMode: Boolean = true
)

data class GmsStubStats(
    val totalStubResponses: Long,
    val availabilityChecksStubbed: Long,
    val adIdCallsStubbed: Long,
    val billingCallsStubbed: Long,
    val licensingCallsStubbed: Long,
    val signInCallsStubbed: Long,
    val perCategoryCounts: Map<String, Long>
)

class GmsCompatibilityStub {

    private val totalStubResponses = AtomicLong(0L)
    private val availabilityChecksStubbed = AtomicLong(0L)
    private val adIdCallsStubbed = AtomicLong(0L)
    private val billingCallsStubbed = AtomicLong(0L)
    private val licensingCallsStubbed = AtomicLong(0L)
    private val signInCallsStubbed = AtomicLong(0L)
    private val categoryCounts = ConcurrentHashMap<String, AtomicLong>()

    fun isGooglePlayServicesAvailable(
        context: Context? = null,
        minApkVersion: Int = DEFAULT_GMS_VERSION_CODE
    ): GmsAvailabilityStubResult {
        availabilityChecksStubbed.incrementAndGet()
        recordCategory(CATEGORY_AVAILABILITY)
        return GmsAvailabilityStubResult(
            statusCode = CONNECTION_SUCCESS,
            statusLabel = "SUCCESS",
            isAvailable = true,
            apkVersionCode = maxOf(minApkVersion, DEFAULT_GMS_VERSION_CODE)
        )
    }

    fun getAdvertisingIdInfo(returnNullId: Boolean = false): StubAdvertisingIdInfo {
        adIdCallsStubbed.incrementAndGet()
        recordCategory(CATEGORY_AD_ID)
        return StubAdvertisingIdInfo(
            id = ZERO_ADVERTISING_ID,
            nullableId = if (returnNullId) null else ZERO_ADVERTISING_ID,
            isLimitAdTrackingEnabled = true,
            isStubbed = true
        )
    }

    fun isBillingSupported(apiVersion: Int = 3, billingType: String = "inapp"): BillingStubResponse {
        billingCallsStubbed.incrementAndGet()
        recordCategory(CATEGORY_BILLING)
        return BillingStubResponse(
            responseCode = BILLING_OK,
            debugMessage = "Stubbed $billingType v$apiVersion supported in Sandbox",
            isFeatureSupported = true
        )
    }

    fun queryPurchasesStub(): BillingStubResponse {
        billingCallsStubbed.incrementAndGet()
        recordCategory(CATEGORY_BILLING)
        return BillingStubResponse(
            responseCode = BILLING_OK,
            debugMessage = "No purchases in offline/isolated stub",
            isFeatureSupported = true,
            purchases = emptyList(),
            products = emptyList()
        )
    }

    fun launchBillingFlowStub(): BillingStubResponse {
        billingCallsStubbed.incrementAndGet()
        recordCategory(CATEGORY_BILLING)
        return BillingStubResponse(
            responseCode = BILLING_USER_CANCELED,
            debugMessage = "Purchase flow intercepted cleanly by Master Sandbox",
            isFeatureSupported = false
        )
    }

    fun checkLicenseStub(): LicensingStubResponse {
        licensingCallsStubbed.incrementAndGet()
        recordCategory(CATEGORY_LICENSING)
        return LicensingStubResponse(
            responseCode = LICENSED,
            allowExecution = true,
            signedData = "",
            signature = ""
        )
    }

    fun getSignInFallbackStub(): SignInStubResponse {
        signInCallsStubbed.incrementAndGet()
        recordCategory(CATEGORY_SIGN_IN)
        return SignInStubResponse()
    }

    fun isCompatibilityStubMethod(methodName: String): Boolean {
        return methodName in ALL_COMPAT_METHODS
    }

    fun resolveMethodStubValue(method: Method): Pair<Boolean, Any?> {
        val name = method.name
        if (name !in ALL_COMPAT_METHODS) {
            return false to null
        }

        val returnType = method.returnType
        return when {
            name in AVAILABILITY_METHODS -> {
                val res = isGooglePlayServicesAvailable()
                val value: Any? = when (returnType) {
                    Int::class.javaPrimitiveType, java.lang.Integer::class.java -> res.statusCode
                    Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> res.isAvailable
                    String::class.java -> res.statusLabel
                    GmsAvailabilityStubResult::class.java -> res
                    else -> res.statusCode
                }
                true to value
            }

            name in AD_ID_METHODS -> {
                val info = getAdvertisingIdInfo(returnNullId = true)
                val value: Any? = when {
                    name == "isLimitAdTrackingEnabled" &&
                        (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) -> {
                        info.isLimitAdTrackingEnabled
                    }
                    returnType == String::class.java -> {
                        if (name.lowercase(Locale.ROOT).contains("null")) null else ZERO_ADVERTISING_ID
                    }
                    returnType == StubAdvertisingIdInfo::class.java -> info
                    else -> null
                }
                true to value
            }

            name in BILLING_METHODS -> {
                val lower = name.lowercase(Locale.ROOT)
                val isLaunch = lower.contains("launch") || lower.contains("buy")
                val billing = if (isLaunch) launchBillingFlowStub() else queryPurchasesStub()
                val value: Any? = when (returnType) {
                    Int::class.javaPrimitiveType, java.lang.Integer::class.java -> billing.responseCode
                    Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> billing.isFeatureSupported
                    String::class.java -> billing.debugMessage
                    List::class.java -> billing.purchases
                    Bundle::class.java -> Bundle().apply {
                        putInt("RESPONSE_CODE", billing.responseCode)
                        putStringArrayList("INAPP_PURCHASE_DATA_LIST", ArrayList())
                        putStringArrayList("DETAILS_LIST", ArrayList())
                    }
                    BillingStubResponse::class.java -> billing
                    else -> null
                }
                true to value
            }

            name in LICENSING_METHODS -> {
                val license = checkLicenseStub()
                val value: Any? = when (returnType) {
                    Int::class.javaPrimitiveType, java.lang.Integer::class.java -> license.responseCode
                    Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> license.allowExecution
                    String::class.java -> license.signedData
                    LicensingStubResponse::class.java -> license
                    else -> null
                }
                true to value
            }

            name in SIGN_IN_METHODS -> {
                val signIn = getSignInFallbackStub()
                val value: Any? = when (returnType) {
                    Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> signIn.signedIn
                    String::class.java -> {
                        if (name.lowercase(Locale.ROOT).contains("player")) signIn.playerId else null
                    }
                    Int::class.javaPrimitiveType, java.lang.Integer::class.java -> CONNECTION_SUCCESS
                    SignInStubResponse::class.java -> signIn
                    else -> null
                }
                true to value
            }

            else -> false to null
        }
    }

    fun getStats(): GmsStubStats {
        val breakdown = categoryCounts.entries.associate { (k, v) -> k to v.get() }
        return GmsStubStats(
            totalStubResponses = totalStubResponses.get(),
            availabilityChecksStubbed = availabilityChecksStubbed.get(),
            adIdCallsStubbed = adIdCallsStubbed.get(),
            billingCallsStubbed = billingCallsStubbed.get(),
            licensingCallsStubbed = licensingCallsStubbed.get(),
            signInCallsStubbed = signInCallsStubbed.get(),
            perCategoryCounts = breakdown
        )
    }

    fun resetStats() {
        totalStubResponses.set(0L)
        availabilityChecksStubbed.set(0L)
        adIdCallsStubbed.set(0L)
        billingCallsStubbed.set(0L)
        licensingCallsStubbed.set(0L)
        signInCallsStubbed.set(0L)
        categoryCounts.clear()
    }

    private fun recordCategory(category: String) {
        totalStubResponses.incrementAndGet()
        categoryCounts.computeIfAbsent(category) { AtomicLong(0L) }.incrementAndGet()
    }

    companion object {
        const val CONNECTION_SUCCESS = 0
        const val DEFAULT_GMS_VERSION_CODE = 12451000
        const val ZERO_ADVERTISING_ID = "00000000-0000-0000-0000-000000000000"
        const val BILLING_OK = 0
        const val BILLING_USER_CANCELED = 1
        const val LICENSED = 0

        const val CATEGORY_AVAILABILITY = "availability"
        const val CATEGORY_AD_ID = "advertising_id"
        const val CATEGORY_BILLING = "billing"
        const val CATEGORY_LICENSING = "licensing"
        const val CATEGORY_SIGN_IN = "signin"

        private val AVAILABILITY_METHODS = setOf(
            "isGooglePlayServicesAvailable",
            "isGooglePlayServicesAvailableWithContext",
            "isPlayServicesAvailable"
        )

        private val AD_ID_METHODS = setOf(
            "getAdvertisingIdInfo",
            "getAdvertisingId",
            "getId",
            "isLimitAdTrackingEnabled"
        )

        private val BILLING_METHODS = setOf(
            "isBillingSupported",
            "isFeatureSupported",
            "startConnection",
            "querySkuDetails",
            "queryProductDetails",
            "queryPurchases",
            "getPurchases",
            "getBuyIntent",
            "launchBillingFlow"
        )

        private val LICENSING_METHODS = setOf(
            "checkLicense",
            "verifyLicense",
            "requestIntegrityToken",
            "attest"
        )

        private val SIGN_IN_METHODS = setOf(
            "getLastSignedInAccount",
            "silentSignIn",
            "signIn",
            "getSignInIntent",
            "getCurrentPlayerId"
        )

        private val ALL_COMPAT_METHODS = AVAILABILITY_METHODS +
            AD_ID_METHODS +
            BILLING_METHODS +
            LICENSING_METHODS +
            SIGN_IN_METHODS
    }
}
