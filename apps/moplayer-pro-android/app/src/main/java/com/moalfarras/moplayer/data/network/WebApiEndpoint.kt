package com.moalfarras.moplayer.data.network

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.moalfarras.moplayerpro.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URI
import java.security.PublicKey
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Where the MoPlayer website lives. Every web call (QR activation, runtime config, update
 * downloads, trailers, widgets) asks this object for its origins, best first.
 *
 * Trust comes from two places only: the origins built into this release and the owner-signed
 * endpoint manifest ([EndpointManifest]). A config response may pick which trusted origin works
 * best, but it can never introduce a new host; a domain move is published as a new signed
 * manifest, which the app reads from any origin it still reaches or from domain-independent
 * mirrors. Retired origins (such as the expired moalfarras.space) are never contacted.
 */
object WebApiEndpoint {
    private const val PRIMARY_DOMAIN_FALLBACK_BASE_URL = "https://moalfarras.de"
    private const val VERCEL_FALLBACK_BASE_URL = "https://mohammad-alfarras.vercel.app"

    /** Every web origin serves the signed manifest here. */
    const val MANIFEST_PATH = "/.well-known/moplayer-endpoints.json"

    /** ECDSA P-256 public key (X.509 SPKI, base64) of the owner's endpoint-manifest signing key. */
    private const val MANIFEST_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE8QWI8rLcceOZEMRYjvUibmQqBlGgwz5o8JUJOTqmxm6nLRbBex7G3+o69FPr9O4qAgqXMM8zVwCezpfXWkXisA=="

    /** Copies of the signed manifest that do not depend on any MoPlayer domain. */
    private val MIRROR_URLS = listOf(
        "https://raw.githubusercontent.com/moalfarras-sys/Mohammad-alfarras/main/packages/shared/src/moplayer-endpoints.signed.json",
        "https://cdn.jsdelivr.net/gh/moalfarras-sys/Mohammad-alfarras@main/packages/shared/src/moplayer-endpoints.signed.json",
    )

    /** Known lost domains: refused even before any manifest has been read. */
    private val ALWAYS_RETIRED = setOf("https://moalfarras.space", "https://www.moalfarras.space")

    private const val PREFS_NAME = "mo_endpoint_manifest"
    private const val KEY_ENVELOPE = "envelope"
    private const val KEY_CHECKED_AT = "mirrors_checked_at"
    private const val MIRROR_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val FORCED_REFRESH_GAP_MS = 2L * 60L * 1000L
    private const val STARTUP_REFRESH_DELAY_MS = 20_000L
    private const val MAX_MANIFEST_BYTES = 64L * 1024L

    @Volatile private var runtimeOrigin: String? = null
    @Volatile private var runtimeActivationUrl: String? = null
    @Volatile private var manifest: EndpointManifest? = null
    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var lastForcedRefreshAt = 0L
    @Volatile internal var manifestKeys: List<PublicKey> = listOfNotNull(EndpointManifestCodec.publicKey(MANIFEST_PUBLIC_KEY))

    private val lock = Any()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val manifestClient by lazy {
        NetworkModule.okHttp.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val primaryBaseUrl: String
        get() = BuildConfig.WEB_API_BASE_URL.trimEnd('/')

    /**
     * Reads the last verified manifest and, once a day, checks every copy for a newer one. Called
     * from Application.onCreate, before any screen asks for an origin.
     */
    fun install(context: Context) {
        val preferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = preferences
        preferences.getString(KEY_ENVELOPE, null)?.let { stored ->
            EndpointManifestCodec.verify(stored, manifestKeys, BuildConfig.APP_PRODUCT_SLUG)?.let { manifest = it }
        }
        backgroundScope.launch {
            delay(STARTUP_REFRESH_DELAY_MS)
            refreshManifest()
        }
    }

    fun preferredOrigin(): String = origins().firstOrNull() ?: PRIMARY_DOMAIN_FALLBACK_BASE_URL

    fun hasRuntimeOrigin(): Boolean = !runtimeOrigin.isNullOrBlank()

    /** Prefers [urlOrOrigin] for later calls when it is a trusted https origin; anything else is ignored. */
    fun rememberWorkingOrigin(urlOrOrigin: String?) {
        val origin = trustedOrigin(normalizeOrigin(urlOrOrigin)) ?: return
        if (isTrusted(origin)) runtimeOrigin = origin
    }

    /** Uses [url] for the QR code when it is an https page on a trusted origin. */
    fun rememberActivationUrl(url: String?) {
        val clean = url?.trim()?.takeIf { it.isNotBlank() } ?: return
        val origin = trustedOrigin(normalizeOrigin(clean)) ?: return
        if (isTrusted(origin)) runtimeActivationUrl = clean
    }

    internal fun clearRuntimeOverrides() {
        runtimeOrigin = null
        runtimeActivationUrl = null
    }

    /** Test hook: forget the manifest and use [keys] to verify the next one. */
    internal fun resetManifestForTest(keys: List<PublicKey>? = null) {
        synchronized(lock) {
            manifest = null
            prefs = null
            lastForcedRefreshAt = 0L
            if (keys != null) manifestKeys = keys
        }
    }

    /** Every usable origin, best first: the one that answered last, then the manifest, then built-ins. */
    fun origins(): List<String> {
        val current = manifest
        val learned = runtimeOrigin?.takeIf { isTrusted(it) }
        return (listOfNotNull(learned) + current?.origins.orEmpty() + builtInOrigins())
            .filterNot(::isRetired)
            .distinct()
    }

    fun candidateUrls(pathAndQuery: String): List<String> {
        val normalizedPath = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"
        return origins().map { "$it$normalizedPath" }
    }

    fun activationUrl(productSlug: String = BuildConfig.APP_PRODUCT_SLUG): String {
        runtimeActivationUrl
            ?.takeIf { url -> normalizeOrigin(url)?.let { isTrusted(it) && !isRetired(it) } == true }
            ?.let { return it }
        val configuredOrigin = normalizeOrigin(BuildConfig.ACTIVATION_URL)
        val activeOrigin = preferredOrigin()
        return if (configuredOrigin == null || activeOrigin != configuredOrigin || isRetired(configuredOrigin)) {
            "$activeOrigin/activate?product=$productSlug"
        } else {
            BuildConfig.ACTIVATION_URL
        }
    }

    fun isManagedWebHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase(Locale.US)?.removePrefix("www.")?.takeIf { it.isNotBlank() } ?: return false
        return managedHosts().any { it.removePrefix("www.") == clean }
    }

    fun displayHost(): String {
        val host = runCatching { URI(preferredOrigin()).host }.getOrNull().orEmpty().trim()
        if (host.isBlank()) return "www.moalfarras.de"
        return if (host.equals("moalfarras.de", ignoreCase = true)) "www.moalfarras.de" else host
    }

    fun managedHosts(): Set<String> = buildSet {
        candidateUrls("/").forEach { url ->
            runCatching { URI(url).host?.lowercase(Locale.US) }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                add(it)
                add(it.removePrefix("www."))
            }
        }
        listOfNotNull(BuildConfig.ACTIVATION_URL, runtimeActivationUrl).forEach { url ->
            runCatching { URI(url).host?.lowercase(Locale.US) }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                add(it)
                add(it.removePrefix("www."))
            }
        }
    }

    /**
     * Accepts a signed manifest from any source (a config response, the well-known path or a
     * mirror). True when it is valid, newer than the one in use, and now replaces it; an older
     * serial is refused so a replayed manifest cannot bring back a retired domain.
     */
    fun acceptManifest(envelope: String?): Boolean {
        val text = envelope?.takeIf { it.isNotBlank() } ?: return false
        val candidate = EndpointManifestCodec.verify(text, manifestKeys, BuildConfig.APP_PRODUCT_SLUG) ?: return false
        synchronized(lock) {
            if (candidate.serial <= (manifest?.serial ?: 0L)) return false
            manifest = candidate
            prefs?.edit { putString(KEY_ENVELOPE, text) }
        }
        return true
    }

    /** Serial of the manifest in use, 0 when only the built-in origins are known. */
    fun manifestSerial(): Long = manifest?.serial ?: 0L

    /** True for a built-in or manifest origin (or a subdomain of one) that is not retired. */
    fun isUsableOrigin(urlOrOrigin: String?): Boolean = normalizeOrigin(urlOrOrigin)?.let(::isTrusted) == true

    /**
     * Looks for a newer manifest on every known origin and on the mirrors. Without [force] it runs
     * at most once a day; [force] (every origin just failed) is limited to once every two minutes.
     */
    suspend fun refreshManifest(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (force) {
            if (now - lastForcedRefreshAt in 0 until FORCED_REFRESH_GAP_MS) return false
            lastForcedRefreshAt = now
        } else {
            val checkedAt = prefs?.getLong(KEY_CHECKED_AT, 0L) ?: 0L
            if (checkedAt in 1..now && now - checkedAt < MIRROR_INTERVAL_MS) return false
        }
        val urls = candidateUrls(MANIFEST_PATH) + MIRROR_URLS
        val bodies = withContext(Dispatchers.IO) {
            coroutineScope { urls.map { url -> async { fetchSmall(url) } }.awaitAll() }
        }
        var changed = false
        bodies.filterNotNull().forEach { body -> if (acceptManifest(body)) changed = true }
        prefs?.edit { putLong(KEY_CHECKED_AT, System.currentTimeMillis()) }
        return changed
    }

    private fun fetchSmall(url: String): String? = try {
        val request = Request.Builder().url(url).header("Accept", "application/json").header("Cache-Control", "no-cache").build()
        manifestClient.newCall(request).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body.contentLength() > MAX_MANIFEST_BYTES) {
                null
            } else {
                body.source().let { source ->
                    source.request(MAX_MANIFEST_BYTES + 1)
                    if (source.buffer.size > MAX_MANIFEST_BYTES) null else source.buffer.readUtf8()
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun builtInOrigins(): List<String> =
        listOf(primaryBaseUrl, PRIMARY_DOMAIN_FALLBACK_BASE_URL, VERCEL_FALLBACK_BASE_URL).mapNotNull(::normalizeOrigin)

    /** A built-in or manifest origin, or a subdomain of a trusted https host, that is not retired. */
    private fun isTrusted(origin: String): Boolean {
        if (isRetired(origin)) return false
        val trusted = manifest?.origins.orEmpty() + builtInOrigins()
        if (origin in trusted) return true
        val host = hostOf(origin) ?: return false
        if (!origin.startsWith("https://")) return false
        return trusted.filter { it.startsWith("https://") }.mapNotNull(::hostOf).any { host.endsWith(".$it") }
    }

    private fun isRetired(origin: String): Boolean {
        val retired = ALWAYS_RETIRED + manifest?.retiredOrigins.orEmpty()
        if (origin in retired) return true
        val host = hostOf(origin) ?: return false
        return retired.mapNotNull(::hostOf).any { host == it || host.endsWith(".$it") }
    }

    private fun hostOf(origin: String): String? = runCatching { URI(origin).host?.lowercase(Locale.US) }.getOrNull()

    internal fun normalizeOrigin(urlOrOrigin: String?): String? {
        val trimmed = urlOrOrigin?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
        val portPart = if (uri.port != -1 && !((scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80))) {
            ":${uri.port}"
        } else {
            ""
        }
        return "$scheme://$host$portPart"
    }
}
