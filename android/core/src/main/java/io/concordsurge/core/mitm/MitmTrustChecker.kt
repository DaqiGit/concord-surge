package io.concordsurge.core.mitm

import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.shared.model.MitmTrustStatus
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Verifies whether Android's system/user trust store currently trusts Concord's MITM CA
 * by issuing a synthetic leaf certificate and validating it against `AndroidCAStore`.
 *
 * The default trust managers follow this app's own network security config, which for a modern
 * `targetSdk` leaves user-installed CAs out: they would call a correctly installed CA untrusted.
 */
object MitmTrustChecker {
    private const val PROBE_HOST = "trust-check.concordsurge.local"

    private data class CachedProbe(
        val fingerprint: String,
        val status: MitmTrustStatus,
    )

    @Volatile
    private var cachedProbe: CachedProbe? = null

    internal fun clearCache() {
        cachedProbe = null
    }

    suspend fun probe(client: JsonRpcClient): MitmTrustStatus =
        probe(client = client, forceRefresh = false)

    suspend fun probe(client: JsonRpcClient, forceRefresh: Boolean): MitmTrustStatus =
        probe(client = client, forceRefresh = forceRefresh, verifyLeaf = ::verifyLeafChainTrusted)

    internal suspend fun probe(
        client: JsonRpcClient,
        forceRefresh: Boolean,
        verifyLeaf: (String) -> Boolean,
    ): MitmTrustStatus {
        return try {
            val certResp = client.call("mitm.certificate").jsonObject
            val certObj = certResp["certificate"] as? JsonObject
            if (certObj == null || certResp["certificate"] is JsonNull) {
                cachedProbe = null
                return MitmTrustStatus(caExists = false, trusted = false)
            }
            val pem = certObj["pem"]?.jsonPrimitive?.content.orEmpty()
            val fingerprint = certObj["fingerprint"]?.jsonPrimitive?.content.orEmpty()
            val subject = certObj["subject"]?.jsonPrimitive?.content
            val notBefore = certObj["not-before"]?.jsonPrimitive?.content
            val notAfter = certObj["not-after"]?.jsonPrimitive?.content

            if (!forceRefresh && fingerprint.isNotEmpty()) {
                val cached = cachedProbe
                if (cached != null && cached.fingerprint == fingerprint) {
                    return cached.status
                }
            }

            val trusted = try {
                val issueResp = client.call(
                    "mitm.issueCertificate",
                    buildJsonObject { put("host", PROBE_HOST) },
                ).jsonObject
                val leafPem = issueResp["pem"]?.jsonPrimitive?.content.orEmpty()
                if (leafPem.isNotBlank()) verifyLeaf(leafPem) else false
            } catch (_: Throwable) {
                false
            }

            val result = MitmTrustStatus(
                caExists = true,
                trusted = trusted,
                subject = subject,
                fingerprint = fingerprint,
                notBefore = notBefore,
                notAfter = notAfter,
                pem = pem,
            )
            if (fingerprint.isNotEmpty()) {
                cachedProbe = CachedProbe(fingerprint = fingerprint, status = result)
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            MitmTrustStatus(
                caExists = false,
                trusted = false,
                error = t.message ?: "MITM trust check failed",
            )
        }
    }

    fun verifyLeafChainTrusted(leafPem: String): Boolean {
        return runCatching {
            val factory = CertificateFactory.getInstance("X.509")
            val certs = factory.generateCertificates(ByteArrayInputStream(leafPem.toByteArray(Charsets.UTF_8)))
                .filterIsInstance<X509Certificate>()
                .toTypedArray()
            if (certs.isEmpty()) return false

            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(KeyStore.getInstance("AndroidCAStore").apply { load(null) })
            val x509Tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                ?: return false
            val authType = when (certs.first().publicKey.algorithm) {
                "EC" -> "ECDHE_ECDSA"
                else -> "ECDHE_RSA"
            }
            x509Tm.checkServerTrusted(certs, authType)
            true
        }.getOrDefault(false)
    }
}
