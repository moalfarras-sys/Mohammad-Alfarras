package com.moalfarras.moplayer.ui.components

import com.moalfarras.moplayer.domain.model.ContentType
import com.moalfarras.moplayer.domain.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class CardsLogicTest {
    @Test
    fun qualityComesFromTheTitleWithWordBoundaries() {
        assertEquals("4K", qualityBadge("Planet Earth 4K"))
        assertEquals("FHD", qualityBadge("Sport 1 FHD"))
        assertEquals("FHD", qualityBadge("Movie 1080p"))
        assertEquals("HD", qualityBadge("MBC 1 HD"))
        assertEquals("", qualityBadge("Happy Birthday"))
        assertEquals("", qualityBadge("4Kids TV"))
        assertEquals("", qualityBadge("Channel 17205"))
    }

    @Test
    fun catchupOnlyForRealArchives() {
        assertFalse(hasCatchup(""))
        assertFalse(hasCatchup("0"))
        assertFalse(hasCatchup(" false "))
        assertTrue(hasCatchup("1"))
        assertTrue(hasCatchup("default"))
    }

    @Test
    fun tmdbPostersAreShrunkAndOtherUrlsStayDirect() {
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", "https://image.tmdb.org/t/p/original/a.jpg".optimizedPosterUrl())
        val provider = "http://panel.example:8080/images/logo.png"
        assertEquals(provider, provider.optimizedPosterUrl())
        assertEquals(provider.optimizedPosterUrl(), provider.optimizedPosterUrl().optimizedPosterUrl())
    }

    @Test
    fun sizeRewritesOnlyTouchTmdbUrls() {
        // A provider CDN whose path happens to contain a TMDB size segment has no w342 variant.
        val providerOriginal = "http://panel.example/images/original/cover.jpg"
        assertEquals(providerOriginal, providerOriginal.optimizedPosterUrl())
        assertEquals("http://panel.example/w500/cover.jpg", "http://panel.example/w500/cover.jpg".optimizedPosterUrl())
        assertEquals(providerOriginal, providerOriginal.downsizedBackdropUrl())
        assertEquals("https://image.tmdb.org/t/p/w1280/b.jpg", "https://image.tmdb.org/t/p/original/b.jpg".downsizedBackdropUrl())
        // Unparseable provider URLs (spaces are common in M3U logos) pass through untouched.
        assertEquals("http://panel.example/logo name.png", " http://panel.example/logo name.png ".optimizedPosterUrl())
        assertFalse(isTmdbUrl("http://tmdb.org.evil.example/original/a.jpg"))
    }

    @Test
    fun proxyUrlOnlyForPublicTmdbArtwork() {
        val base = "https://moalfarras.de"
        val proxied = imageProxyUrl("https://image.tmdb.org/t/p/w342/a.jpg", base)
        assertEquals("https://moalfarras.de/api/app/image?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fa.jpg", proxied)
        assertTrue(imageProxyUrl("https://image.tmdb.org:443/t/p/original/a.jpg", base) != null)
        assertTrue(imageProxyUrl("https://IMAGE.TMDB.ORG/t/p/w600_and_h900_bestv2/a.jpg", base) != null)
        assertNull(imageProxyUrl("https://moalfarras.de/api/app/image?url=x", base))
        assertNull(imageProxyUrl("content://media/1", base))
    }

    @Test
    fun providerAndCredentialBearingArtworkNeverLeavesThroughTheProxy() {
        for (url in listOf(
            "http://panel.example/logo.png",
            "https://panel.example/images/logo.png?token=private",
            "https://viewer:private@panel.example/logo.png",
            "https://image.tmdb.org.evil.example/t/p/w342/a.jpg",
            "https://cdn.image.tmdb.org/t/p/w342/a.jpg",
            "https://image.tmdb.org./t/p/w342/a.jpg",
            "https://image.tmdb.org:8443/t/p/w342/a.jpg",
            "https://viewer:private@image.tmdb.org/t/p/w342/a.jpg",
            "https://image.tmdb.org/t/p/w342/a.jpg?token=private",
            "https://image.tmdb.org/t/p/w342/a.jpg?",
            "https://image.tmdb.org/t/p/w342/a.jpg#private",
            "https://image.tmdb.org/t/p/w342/a.jpg#",
            "https://image.tmdb.org/private/credential.jpg",
            "https://image.tmdb.org/t/p/w342/../private.jpg",
            "https://image.tmdb.org/t/p/w342/%70rivate.jpg",
            "http://image.tmdb.org/t/p/w342/a.jpg",
        )) assertNull("Must stay direct: $url", imageProxyUrl(url))
    }

    @Test
    fun proxyRetryOnlyForBlocksRateLimitsServerAndNetworkErrors() {
        assertTrue(shouldRetryImageViaProxy(403, null))
        assertTrue(shouldRetryImageViaProxy(429, null))
        assertTrue(shouldRetryImageViaProxy(503, null))
        assertFalse(shouldRetryImageViaProxy(404, null))
        assertFalse(shouldRetryImageViaProxy(410, null))
        assertTrue(shouldRetryImageViaProxy(null, UnknownHostException("x")))
        assertTrue(shouldRetryImageViaProxy(null, SocketTimeoutException("x")))
        assertTrue(shouldRetryImageViaProxy(null, IOException("x")))
        assertFalse(shouldRetryImageViaProxy(null, IllegalStateException("decode")))
    }

    @Test
    fun monogramUsesMeaningfulInitials() {
        assertEquals("TS", monogramFor("Tears of Steel"))
        assertEquals("BB", monogramFor("Big Buck Bunny (MP4)"))
        assertEquals("S", monogramFor("Sintel (MP4)"))
        assertEquals("M1", monogramFor("AR: MBC 1 HD"))
        assertEquals("BS", monogramFor("[HD] beIN Sports"))
        assertEquals("ا", monogramFor("الجزيرة"))
        assertEquals("", monogramFor("  -- "))
    }

    @Test
    fun placeholderPaletteIsStableDarkAndVariesByTitle() {
        val a = placeholderPalette("Tears of Steel")
        assertEquals(a.toList(), placeholderPalette(" tears of steel ").toList())
        assertNotEquals(a.toList(), placeholderPalette("Sintel").toList())
        a.forEach { argb ->
            assertEquals(0xFF, argb ushr 24)
            val max = maxOf(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF)
            assertTrue("placeholder colors stay dark for white text", max <= 0x70)
        }
    }

    @Test
    fun hsvConversionMatchesPrimaryColors() {
        assertEquals(0xFFFF0000.toInt(), hsvToArgb(0f, 1f, 1f))
        assertEquals(0xFF00FF00.toInt(), hsvToArgb(120f, 1f, 1f))
        assertEquals(0xFF0000FF.toInt(), hsvToArgb(240f, 1f, 1f))
        assertEquals(0xFF808080.toInt(), hsvToArgb(33f, 0f, 0.5f))
    }

    @Test
    fun decodeSizeFollowsTheSlotAndRespectsThePolicyCap() {
        assertEquals(110, decodeDimensionPx(100f, 640))
        assertEquals(420, decodeDimensionPx(1000f, 420))
        assertEquals(1, decodeDimensionPx(0f, 640))
    }

    @Test
    fun addedLabelUsesTheAppLanguage() {
        val epoch = LocalDate.of(2026, 9, 29).atStartOfDay(ZoneId.systemDefault()).plusHours(12).toInstant().toEpochMilli()
        val item = MediaItem(id = "1", serverId = 1, type = ContentType.MOVIE, categoryId = "c", title = "T", streamUrl = "", addedAt = epoch)
        assertEquals("29 Sep", addedAtLabel(item, Locale.ENGLISH))
        assertTrue(addedAtLabel(item, Locale.forLanguageTag("ar"))!!.contains("سبتمبر"))
        assertNull(addedAtLabel(item.copy(addedAt = 0, lastModifiedAt = 0), Locale.ENGLISH))
    }

    @Test
    fun displayTitleDropsTheTrailingQualityTagTheBadgeAlreadyShows() {
        val movie = com.moalfarras.moplayer.domain.model.ContentType.MOVIE
        val series = com.moalfarras.moplayer.domain.model.ContentType.SERIES
        val live = com.moalfarras.moplayer.domain.model.ContentType.LIVE
        org.junit.Assert.assertEquals("Deep Water", displayTitle("Deep Water - FHD", movie))
        org.junit.Assert.assertEquals("صقر وكناريا", displayTitle("صقر وكناريا - FHD", movie))
        org.junit.Assert.assertEquals("Hokum", displayTitle("Hokum | 4K HEVC", movie))
        org.junit.Assert.assertEquals("The Show", displayTitle("The Show [HD]", series))
        // Part of a word or the whole title is never cut; live channel names keep their quality.
        org.junit.Assert.assertEquals("Mohd", displayTitle("Mohd", movie))
        org.junit.Assert.assertEquals("HD", displayTitle("HD", movie))
        org.junit.Assert.assertEquals("MBC 1 HD", displayTitle("MBC 1 HD", live))
        org.junit.Assert.assertEquals("Ice Cream Man", displayTitle("Ice Cream Man - FHD", movie))
    }

    @Test
    fun weatherMoodFollowsRealAndManualConditionText() {
        assertEquals(WeatherMood.STORM, weatherMood("Thunderstorm"))
        assertEquals(WeatherMood.RAIN, weatherMood("Light rain showers"))
        assertEquals(WeatherMood.SNOW, weatherMood("Snow"))
        assertEquals(WeatherMood.FOG, weatherMood("Mist"))
        assertEquals(WeatherMood.CLOUDY, weatherMood("Overcast clouds"))
        assertEquals(WeatherMood.CLEAR, weatherMood("Sunny"))
        assertEquals(WeatherMood.NONE, weatherMood(""))
    }

    @Test
    fun weatherNightFollowsTheWeatherCityClock() {
        // 18:30 UTC is 19:30 in Berlin (winter) and 21:30 in Riyadh, but still day in New York.
        val evening = java.time.Instant.parse("2026-12-14T18:30:00Z")
        assertTrue(isLocalNight("Europe/Berlin", evening))
        assertTrue(isLocalNight("Asia/Riyadh", evening))
        assertFalse(isLocalNight("America/New_York", evening))
        assertFalse(isLocalNight("Europe/Berlin", java.time.Instant.parse("2026-12-14T11:00:00Z")))
    }
}
