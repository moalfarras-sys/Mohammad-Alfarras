package com.moalfarras.moplayer.data.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okio.ByteString.Companion.decodeBase64
import java.net.URI
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Locale

/**
 * The owner-signed list of website origins ("where is the MoPlayer site today?"), published at
 * `/.well-known/moplayer-endpoints.json` and mirrored on hosts that do not depend on the domain.
 * Only a manifest signed by the key this app ships with is accepted, so a lost or expired domain
 * can be retired, and a new one introduced, without trusting whoever serves the file.
 */
data class EndpointManifest(
    val serial: Long,
    /** Trusted https origins, best first. */
    val origins: List<String>,
    /** Origins that must never be contacted again (an expired domain, for example). */
    val retiredOrigins: Set<String>,
    val issuedAt: String,
)

internal object EndpointManifestCodec {
    private const val FORMAT = "moalfarras-endpoints"
    private const val ENVELOPE_VERSION = 1L
    private const val SCHEMA = 1L
    private const val MAX_PAYLOAD_BYTES = 16 * 1024
    private const val MAX_ORIGINS = 12

    /**
     * The manifest inside [envelope] when one of [keys] signed it and it names [product], else null.
     * Never throws: a malformed or foreign file is simply not a manifest.
     */
    fun verify(envelope: String, keys: List<PublicKey>, product: String): EndpointManifest? {
        if (keys.isEmpty() || envelope.length > MAX_PAYLOAD_BYTES * 2) return null
        val root = runCatching { Json.parseToJsonElement(envelope) }.getOrNull() as? JsonObject ?: return null
        if (root.string("format") != FORMAT || root.long("version") != ENVELOPE_VERSION) return null
        val payload = root.string("payload")?.decodeBase64()?.toByteArray() ?: return null
        val signature = root.string("signature")?.decodeBase64()?.toByteArray() ?: return null
        if (payload.isEmpty() || payload.size > MAX_PAYLOAD_BYTES) return null
        if (keys.none { key -> signatureMatches(key, payload, signature) }) return null
        val body = runCatching { Json.parseToJsonElement(payload.decodeToString()) }.getOrNull() as? JsonObject ?: return null
        if (body.long("schema") != SCHEMA) return null
        val serial = body.long("serial")?.takeIf { it > 0L } ?: return null
        val products = body.strings("products")
        if (products != null && product !in products) return null
        val retired = body.strings("retiredOrigins").orEmpty().mapNotNull(::trustedOrigin).toSet()
        val origins = body.strings("origins").orEmpty()
            .mapNotNull(::trustedOrigin)
            .filterNot { it in retired }
            .distinct()
            .take(MAX_ORIGINS)
        if (origins.isEmpty()) return null
        return EndpointManifest(serial, origins, retired, body.string("issuedAt").orEmpty())
    }

    /** X.509 SubjectPublicKeyInfo (base64) of an EC P-256 key, or null when it cannot be read. */
    fun publicKey(spkiBase64: String): PublicKey? = runCatching {
        val der = spkiBase64.trim().decodeBase64()?.toByteArray() ?: return null
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
    }.getOrNull()

    private fun signatureMatches(key: PublicKey, payload: ByteArray, signature: ByteArray): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(payload)
            verify(signature)
        }
    }.getOrDefault(false)

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    private fun JsonObject.strings(key: String): List<String>? =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
}

/**
 * `https://host[:port]` in lowercase for a bare https origin (a trailing slash is tolerated), else
 * null. Manifest and learned origins must use TLS: the app permits cleartext for IPTV streams, so
 * an http origin would expose QR activation to anyone on the network path.
 */
internal fun trustedOrigin(value: String?): String? {
    val trimmed = value?.trim()?.removeSuffix("/")?.takeIf { it.isNotEmpty() } ?: return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
    if (uri.rawUserInfo != null || !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null) return null
    val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    return "https://$host$port"
}
