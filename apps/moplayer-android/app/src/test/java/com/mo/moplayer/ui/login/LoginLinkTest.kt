package com.mo.moplayer.ui.login

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginLinkTest {
    @Test fun smartPastePreservesPlaylistTokensAndLocalAddresses() {
        val link = "https://example.test/PLAYLIST.M3U8?token=x%20y&v=1"
        assertEquals(link, (LoginLink.read("  $link\n") as LoginLink.Playlist).url)
        assertEquals("http://box:8080", (LoginLink.read("box:8080") as LoginLink.Server).url)
        assertTrue(LoginLink.read("https://example.test/") is LoginLink.Server)
    }

    @Test fun smartPasteKeepsRequestedTransportAndDecodesFieldsOnce() {
        val account = LoginLink.read("example.test:88/get.php?username=test%2B1&password=p%26%252F&output=hls")
        val data = (account as LoginLink.Account).credentials
        assertEquals("http://example.test:88", data.serverUrl)
        assertEquals("test+1", data.username)
        assertEquals("p&%2F", data.password)
        assertEquals("m3u8", data.preferredOutputFormat)
    }

    @Test fun unrelatedClipboardTextAndIncompleteProviderLinksDoNotBecomePlaylists() {
        for (text in listOf("", "not a link", "hello", "file:///test", "https://", "abc://host/foo",
            "https://user@example.test", "https://example.test:71111", "https://example.test/a\nb")) {
            assertTrue(LoginLink.read(text) is LoginLink.Invalid)
        }
        assertTrue(LoginLink.read("https://example.test/get.php?username=qa") is LoginLink.Incomplete)
    }
}
