package fr.tducray.mypwdtool.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * Thin client for Lemon Squeezy's **License API** — the Windows/Linux desktop counterpart to
 * Android's Play Billing (`BillingManager.kt`) and Apple's `StoreManager.swift`, for the same
 * sync-group-creation entitlement (see project_roadmap.md's 2026-09-14 "buy a group" plan).
 *
 * Deliberately the *License* API (`/v1/licenses/{activate,validate,deactivate}`), not Lemon
 * Squeezy's main REST API — confirmed via their docs that these three endpoints take only the
 * `license_key` itself, no account-level secret API key, precisely because they're designed to be
 * called directly from distributed client software. The secret key (full account access — list
 * customers/orders, refunds, generate keys) must never appear in this app at all.
 *
 * Built on `HttpURLConnection`, matching `RelayAPIClient`'s own choice (`shared/.../relay/`) over
 * `java.net.http.HttpClient` or a third-party HTTP library, for the same "stay as close to plain
 * JVM APIs as possible" principle — even though this class is desktop-only (Android has no use
 * for it) and so isn't bound by that principle's cross-Android-JVM reasoning, there's no benefit
 * to introducing a second HTTP stack into this codebase for one small client.
 */
class LemonSqueezyLicenseClient {

    companion object {
        private const val BASE_URL = "https://api.lemonsqueezy.com/v1/licenses"
    }

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class LicenseKeyInfo(
        val id: Long? = null,
        val status: String? = null,
        val key: String? = null,
        @SerialName("activation_limit") val activationLimit: Int? = null,
        @SerialName("activation_usage") val activationUsage: Int? = null,
        @SerialName("expires_at") val expiresAt: String? = null,
    )

    @Serializable
    data class LicenseInstanceInfo(
        val id: String? = null,
        val name: String? = null,
    )

    @Serializable
    data class ActivateResponse(
        val activated: Boolean = false,
        val error: String? = null,
        @SerialName("license_key") val licenseKey: LicenseKeyInfo? = null,
        val instance: LicenseInstanceInfo? = null,
    )

    @Serializable
    data class ValidateResponse(
        val valid: Boolean = false,
        val error: String? = null,
        @SerialName("license_key") val licenseKey: LicenseKeyInfo? = null,
        val instance: LicenseInstanceInfo? = null,
    )

    /** Registers this device against [licenseKey], subject to the product's activation limit (5,
     * set 2026-09-14 when the product was created). [instanceName] identifies this specific
     * device/activation in Lemon Squeezy's dashboard — the local device name is a reasonable
     * choice, matching how sync device names are already surfaced elsewhere. */
    suspend fun activate(licenseKey: String, instanceName: String): ActivateResponse {
        val body = postForm("$BASE_URL/activate", mapOf("license_key" to licenseKey, "instance_name" to instanceName))
        return json.decodeFromString(ActivateResponse.serializer(), body)
    }

    /** Re-checks [licenseKey]'s current status against Lemon Squeezy — the subscription's
     * renewal/cancellation state lives entirely on their side, so this must be called
     * periodically (app resume, before allowing group creation), never cached indefinitely after
     * one successful activation. [instanceId] (from a prior [activate] call) scopes the check to
     * this specific device; omit only if it was never obtained. */
    suspend fun validate(licenseKey: String, instanceId: String?): ValidateResponse {
        val params = buildMap {
            put("license_key", licenseKey)
            instanceId?.let { put("instance_id", it) }
        }
        val body = postForm("$BASE_URL/validate", params)
        return json.decodeFromString(ValidateResponse.serializer(), body)
    }

    /** Frees up this device's activation slot — used when a device stops using sync entirely
     * (not currently wired into any UI; kept for completeness alongside activate/validate since
     * all three are one cohesive API). */
    suspend fun deactivate(licenseKey: String, instanceId: String) {
        postForm("$BASE_URL/deactivate", mapOf("license_key" to licenseKey, "instance_id" to instanceId))
    }

    private suspend fun postForm(url: String, params: Map<String, String>): String = withContext(Dispatchers.IO) {
        val body = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val connection = try {
            (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                doOutput = true
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        } catch (e: Exception) {
            throw IllegalStateException("Network error contacting Lemon Squeezy: ${e.message}", e)
        }

        // The License API returns a JSON body describing the actual result (activated/valid/error
        // fields) on both success and "handled" failure responses (invalid key, activation limit
        // reached, etc.) — read whichever stream has content rather than treating a non-2xx
        // status as automatically fatal, so callers can surface Lemon Squeezy's own error message
        // instead of a generic "request failed."
        val statusCode = try {
            connection.responseCode
        } catch (e: Exception) {
            throw IllegalStateException("Network error contacting Lemon Squeezy: ${e.message}", e)
        }
        val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
        return@withContext stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("Lemon Squeezy returned HTTP $statusCode with no body")
    }
}
