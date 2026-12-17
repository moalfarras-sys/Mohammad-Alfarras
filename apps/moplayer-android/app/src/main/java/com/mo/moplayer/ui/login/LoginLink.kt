package com.mo.moplayer.ui.login

import com.mo.moplayer.data.util.ProviderSourceUrlParser
import java.net.URI

/** Local, non-submitting preview. Never put the original link into an error or log. */
internal sealed class LoginLink {
    class Account(val credentials: ProviderSourceUrlParser.XtreamCredentials) : LoginLink()
    class Playlist(val url: String) : LoginLink()
    class Server(val url: String) : LoginLink()
    object Incomplete : LoginLink()
    object Invalid : LoginLink()

    companion object {
        fun read(input: String): LoginLink {
            val text = input.trim()
            if (text.isEmpty() || text.length > 16_384 || text.any { it.isWhitespace() }) return Invalid
            val url = if ("://" in text) text else "http://$text"
            val uri = runCatching { URI(url) }.getOrNull() ?: return Invalid
            if (uri.scheme.lowercase() !in setOf("http", "https") || uri.host == null ||
                uri.rawUserInfo != null || uri.port == 0 || uri.port > 65535) return Invalid
            if ("://" !in text && '.' !in uri.host && uri.port == -1) return Invalid
            if (ProviderSourceUrlParser.isXtreamUrl(url)) {
                return ProviderSourceUrlParser.parseXtream(url)?.let(::Account) ?: Incomplete
            }
            return if (uri.path.isNullOrEmpty() || uri.path == "/") Server(url) else Playlist(url)
        }
    }
}
