package com.moalfarras.moplayer.data.network

import com.moalfarras.moplayerpro.BuildConfig
import java.net.URI
import java.util.Locale

object WebApiEndpoint {
    private const val PRIMARY_DOMAIN_FALLBACK_BASE_URL = "https://moalfarras.de"
    private const val VERCEL_FALLBACK_BASE_URL = "https://mohammad-alfarras.vercel.app"

    @Volatile private var runtimeOrigin: String? = null
    @Volatile private var runtimeActivationUrl: String? = null

    val primaryBaseUrl: String
        get() = BuildConfig.WEB_API_BASE_URL.trimEnd('/')

    fun preferredOrigin(): String =
        runtimeOrigin ?: primaryBaseUrl.ifBlank { PRIMARY_DOMAIN_FALLBACK_BASE_URL }

    fun hasRuntimeOrigin(): Boolean = !runtimeOrigin.isNullOrBlank()

    fun rememberWorkingOrigin(urlOrOrigin: String?) {
        val normalized = normalizeOrigin(urlOrOrigin) ?: return
        runtimeOrigin = normalized
    }

    fun rememberActivationUrl(url: String?) {
        val clean = url?.trim()?.takeIf { it.isNotBlank() } ?: return
        if (normalizeOrigin(clean) == null) return
        runtimeActivationUrl = clean
    }

    internal fun clearRuntimeOverrides() {
        runtimeOrigin = null
        runtimeActivationUrl = null
    }

    fun candidateUrls(pathAndQuery: String): List<String> {
        val normalizedPath = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"
        return listOfNotNull(
            runtimeOrigin?.let { "$it$normalizedPath" },
            primaryBaseUrl.takeIf { it.isNotBlank() }?.let { "$it$normalizedPath" },
            "$PRIMARY_DOMAIN_FALLBACK_BASE_URL$normalizedPath",
            "$VERCEL_FALLBACK_BASE_URL$normalizedPath",
        ).distinct()
    }

    fun activationUrl(productSlug: String = BuildConfig.APP_PRODUCT_SLUG): String {
        runtimeActivationUrl?.let { return it }
        val configuredOrigin = normalizeOrigin(BuildConfig.ACTIVATION_URL)
        val activeOrigin = runtimeOrigin
        return if (activeOrigin != null && activeOrigin != configuredOrigin) {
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

    internal fun normalizeOrigin(urlOrOrigin: String?): String? {
        val trimmed = urlOrOrigin?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val portPart = if (uri.port != -1 && !((scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80))) {
            ":${uri.port}"
        } else {
            ""
        }
        return "$scheme://$host$portPart"
    }
}
