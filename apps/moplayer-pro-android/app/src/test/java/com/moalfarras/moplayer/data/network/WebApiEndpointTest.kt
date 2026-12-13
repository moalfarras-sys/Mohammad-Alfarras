package com.moalfarras.moplayer.data.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class WebApiEndpointTest {
    private val productionKeys = WebApiEndpoint.manifestKeys
    private val testKey: KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    @After
    fun tearDown() {
        WebApiEndpoint.clearRuntimeOverrides()
        WebApiEndpoint.resetManifestForTest(productionKeys)
    }

    @Test
    fun defaultsToNewPrimaryDomainWithVercelFallback() {
        val urls = WebApiEndpoint.candidateUrls("/api/app/config?product=moplayer2")
        assertTrue(urls.first().startsWith("https://moalfarras.de/"))
        assertTrue(urls.any { it == "https://mohammad-alfarras.vercel.app/api/app/config?product=moplayer2" })
        assertTrue(urls.none { "moalfarras.space" in it })
        assertTrue(WebApiEndpoint.activationUrl("moplayer2").startsWith("https://moalfarras.de/activate"))
        assertEquals("www.moalfarras.de", WebApiEndpoint.displayHost())
    }

    @Test
    fun aConfigCannotIntroduceANewDomainWithoutASignedManifest() {
        WebApiEndpoint.rememberWorkingOrigin("https://next-domain.example/some/path")
        WebApiEndpoint.rememberActivationUrl("https://next-domain.example/ar/activate?product=moplayer2")

        assertEquals("https://moalfarras.de", WebApiEndpoint.preferredOrigin())
        assertTrue(WebApiEndpoint.activationUrl("moplayer2").startsWith("https://moalfarras.de/activate"))
        assertFalse(WebApiEndpoint.isManagedWebHost("next-domain.example"))
        assertFalse(WebApiEndpoint.isUsableOrigin("https://next-domain.example"))
    }

    @Test
    fun aSignedManifestMovesTheAppToANewDomain() {
        WebApiEndpoint.resetManifestForTest(listOf(testKey.public))
        assertTrue(
            WebApiEndpoint.acceptManifest(
                envelope(serial = 5, origins = listOf("https://next-domain.example", "https://moalfarras.de")),
            ),
        )
        WebApiEndpoint.rememberWorkingOrigin("https://next-domain.example/some/path")
        WebApiEndpoint.rememberActivationUrl("https://next-domain.example/ar/activate?product=moplayer2")

        assertEquals("https://next-domain.example", WebApiEndpoint.preferredOrigin())
        assertEquals(
            "https://next-domain.example/api/app/config?product=moplayer2",
            WebApiEndpoint.candidateUrls("/api/app/config?product=moplayer2").first(),
        )
        assertEquals("https://next-domain.example/ar/activate?product=moplayer2", WebApiEndpoint.activationUrl("moplayer2"))
        assertEquals("next-domain.example", WebApiEndpoint.displayHost())
        assertTrue(WebApiEndpoint.isManagedWebHost("www.next-domain.example"))
        assertTrue(WebApiEndpoint.isManagedWebHost("moalfarras.de"))
        assertFalse(WebApiEndpoint.isManagedWebHost("evil.example"))
    }

    @Test
    fun aRetiredOriginIsNeverContactedAgain() {
        WebApiEndpoint.resetManifestForTest(listOf(testKey.public))
        WebApiEndpoint.rememberWorkingOrigin("https://mohammad-alfarras.vercel.app")
        assertTrue(
            WebApiEndpoint.acceptManifest(
                envelope(
                    serial = 7,
                    origins = listOf("https://moalfarras.de"),
                    retired = listOf("https://mohammad-alfarras.vercel.app"),
                ),
            ),
        )

        val urls = WebApiEndpoint.candidateUrls("/api/app/config")
        assertEquals(listOf("https://moalfarras.de/api/app/config"), urls)
        assertFalse(WebApiEndpoint.isUsableOrigin("https://mohammad-alfarras.vercel.app"))
        WebApiEndpoint.rememberWorkingOrigin("https://moalfarras.space")
        assertEquals("https://moalfarras.de", WebApiEndpoint.preferredOrigin())
    }

    @Test
    fun refusesReplayedForeignTamperedAndUnsignedManifests() {
        WebApiEndpoint.resetManifestForTest(listOf(testKey.public))
        assertTrue(WebApiEndpoint.acceptManifest(envelope(serial = 10, origins = listOf("https://moalfarras.de"))))
        // An older serial cannot bring back a previous list.
        assertFalse(WebApiEndpoint.acceptManifest(envelope(serial = 9, origins = listOf("https://old.example"))))
        assertEquals(10L, WebApiEndpoint.manifestSerial())
        // Another product's manifest does not apply to MoPlayer Pro.
        assertFalse(WebApiEndpoint.acceptManifest(envelope(serial = 11, origins = listOf("https://x.example"), products = listOf("moplayer"))))
        // Changing the payload after signing breaks the signature.
        val signed = envelope(serial = 12, origins = listOf("https://moalfarras.de"))
        val forged = signed.replace(Regex("\"payload\":\"[^\"]+\""), "\"payload\":\"${b64(payloadJson(12, listOf("https://evil.example")))}\"")
        assertFalse(WebApiEndpoint.acceptManifest(forged))
        // A manifest signed by any other key is ignored.
        WebApiEndpoint.resetManifestForTest(productionKeys)
        assertFalse(WebApiEndpoint.acceptManifest(envelope(serial = 99, origins = listOf("https://evil.example"))))
        assertFalse(WebApiEndpoint.acceptManifest("<html>parked</html>"))
    }

    @Test
    fun manifestAndLearnedOriginsMustUseTls() {
        WebApiEndpoint.resetManifestForTest(listOf(testKey.public))
        assertFalse(WebApiEndpoint.acceptManifest(envelope(serial = 3, origins = listOf("http://moalfarras.de"))))
        WebApiEndpoint.rememberWorkingOrigin("http://moalfarras.de")
        WebApiEndpoint.rememberActivationUrl("http://moalfarras.de/activate")
        assertEquals("https://moalfarras.de", WebApiEndpoint.preferredOrigin())
        assertTrue(WebApiEndpoint.activationUrl("moplayer2").startsWith("https://"))
    }

    @Test
    fun subdomainsOfTheSiteStayTrusted() {
        WebApiEndpoint.rememberWorkingOrigin("https://migrated.moalfarras.de")
        assertEquals("https://migrated.moalfarras.de", WebApiEndpoint.preferredOrigin())
        assertTrue(WebApiEndpoint.isUsableOrigin("https://www.moalfarras.de/en"))
    }

    @Test
    fun ignoresInvalidOrNonHttpOrigins() {
        WebApiEndpoint.rememberWorkingOrigin("javascript:alert(1)")
        WebApiEndpoint.rememberWorkingOrigin("not a url")
        WebApiEndpoint.rememberActivationUrl("ftp://example.com/activate")

        assertTrue(WebApiEndpoint.preferredOrigin().startsWith("https://moalfarras.de"))
        assertTrue(WebApiEndpoint.activationUrl("moplayer2").startsWith("https://moalfarras.de"))
    }

    /** The exact file the website and the mirrors serve must verify with the key this app ships. */
    @Test
    fun theCommittedSignedManifestVerifiesWithTheShippedKey() {
        val file = File("../../../packages/shared/src/moplayer-endpoints.signed.json")
        assertTrue("signed manifest missing at ${file.absolutePath}", file.isFile)
        val manifest = EndpointManifestCodec.verify(file.readText(), productionKeys, "moplayer2")
        assertNotNull(manifest)
        assertEquals("https://moalfarras.de", manifest!!.origins.first())
        assertTrue("https://moalfarras.space" in manifest.retiredOrigins)
        assertNull(EndpointManifestCodec.verify(file.readText(), listOf(testKey.public), "moplayer2"))
    }

    private fun payloadJson(
        serial: Long,
        origins: List<String>,
        retired: List<String> = emptyList(),
        products: List<String> = listOf("moplayer", "moplayer2"),
    ): String = buildString {
        append("{\"schema\":1,\"serial\":").append(serial)
        append(",\"issuedAt\":\"2026-12-14T00:00:00Z\",\"products\":").append(products.json())
        append(",\"origins\":").append(origins.json())
        append(",\"retiredOrigins\":").append(retired.json()).append('}')
    }

    private fun envelope(
        serial: Long,
        origins: List<String>,
        retired: List<String> = emptyList(),
        products: List<String> = listOf("moplayer", "moplayer2"),
    ): String {
        val payload = payloadJson(serial, origins, retired, products).toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(testKey.private)
            update(payload)
            sign()
        }
        return "{\"format\":\"moalfarras-endpoints\",\"version\":1,\"keyId\":\"test\"," +
            "\"payload\":\"${b64(payload)}\",\"signature\":\"${b64(signature)}\"}"
    }

    private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun b64(text: String): String = b64(text.toByteArray())

    private fun List<String>.json(): String = joinToString(",", "[", "]") { "\"$it\"" }
}
