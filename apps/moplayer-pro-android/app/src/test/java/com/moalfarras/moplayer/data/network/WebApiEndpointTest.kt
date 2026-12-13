package com.moalfarras.moplayer.data.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiEndpointTest {
    @After
    fun tearDown() {
        WebApiEndpoint.clearRuntimeOverrides()
    }

    @Test
    fun defaultsToNewPrimaryDomainWithVercelFallback() {
        val urls = WebApiEndpoint.candidateUrls("/api/app/config?product=moplayer2")
        assertTrue(urls.first().startsWith("https://moalfarras.de/"))
        assertTrue(urls.any { it == "https://mohammad-alfarras.vercel.app/api/app/config?product=moplayer2" })
        assertTrue(WebApiEndpoint.activationUrl("moplayer2").startsWith("https://moalfarras.de/activate"))
        assertEquals("www.moalfarras.de", WebApiEndpoint.displayHost())
    }

    @Test
    fun remembersRuntimeOriginAndActivationUrlWhenDomainChanges() {
        WebApiEndpoint.rememberWorkingOrigin("https://next-domain.example/some/path")
        WebApiEndpoint.rememberActivationUrl("https://next-domain.example/ar/activate?product=moplayer2")

        assertEquals("https://next-domain.example", WebApiEndpoint.preferredOrigin())
        assertEquals(
            "https://next-domain.example/api/app/config?product=moplayer2",
            WebApiEndpoint.candidateUrls("/api/app/config?product=moplayer2").first(),
        )
        assertEquals(
            "https://next-domain.example/ar/activate?product=moplayer2",
            WebApiEndpoint.activationUrl("moplayer2"),
        )
        assertEquals("next-domain.example", WebApiEndpoint.displayHost())
        assertTrue(WebApiEndpoint.isManagedWebHost("www.next-domain.example"))
        assertTrue(WebApiEndpoint.isManagedWebHost("moalfarras.de"))
        assertFalse(WebApiEndpoint.isManagedWebHost("evil.example"))
    }

    @Test
    fun ignoresInvalidOrNonHttpOrigins() {
        WebApiEndpoint.rememberWorkingOrigin("javascript:alert(1)")
        WebApiEndpoint.rememberWorkingOrigin("not a url")
        WebApiEndpoint.rememberActivationUrl("ftp://example.com/activate")

        assertTrue(WebApiEndpoint.preferredOrigin().startsWith("https://moalfarras.de"))
        assertTrue(WebApiEndpoint.activationUrl("moplayer2").startsWith("https://moalfarras.de"))
    }
}
