package com.moalfarras.moplayer.ui.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import com.moalfarras.moplayer.domain.model.ContentType
import com.moalfarras.moplayer.domain.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerScreenLiveTest {
    @Test
    fun liveZapTargetWrapsAtEdges() {
        assertEquals(2, liveZapTargetIndex(currentIndex = 0, direction = -1, size = 3))
        assertEquals(0, liveZapTargetIndex(currentIndex = 2, direction = 1, size = 3))
        assertEquals(1, liveZapTargetIndex(currentIndex = 0, direction = 1, size = 3))
        assertNull(liveZapTargetIndex(currentIndex = -1, direction = 1, size = 3))
    }

    @Test
    fun inferMimeTypeCoversCommonIptvFormats() {
        assertEquals(MimeTypes.APPLICATION_M3U8, inferMimeType("https://example.com/live/index.m3u8?token=1"))
        assertEquals(MimeTypes.APPLICATION_M3U8, inferMimeType("https://example.com/live/index.m3u"))
        assertEquals(MimeTypes.APPLICATION_M3U8, inferMimeType("https://example.com/get.php?username=u&password=p&output=m3u8"))
        assertEquals(MimeTypes.APPLICATION_MPD, inferMimeType("https://example.com/manifest.mpd"))
        assertEquals(MimeTypes.APPLICATION_MPD, inferMimeType("https://example.com/stream?id=1&format=dash"))
        assertEquals(MimeTypes.APPLICATION_SS, inferMimeType("https://example.com/Manifest.ism"))
        assertEquals(MimeTypes.VIDEO_MP2T, inferMimeType("https://example.com/channel.ts"))
        assertEquals(MimeTypes.VIDEO_MP2T, inferMimeType("https://example.com/live/1?output=ts"))
        assertEquals(MimeTypes.VIDEO_MP4, inferMimeType("https://example.com/movie.mp4"))
        assertEquals(MimeTypes.VIDEO_MATROSKA, inferMimeType("https://example.com/movie.mkv"))
        assertEquals(MimeTypes.VIDEO_WEBM, inferMimeType("https://example.com/movie.webm"))
        assertEquals(MimeTypes.VIDEO_QUICK_TIME, inferMimeType("https://example.com/movie.mov"))
        assertEquals(MimeTypes.VIDEO_AVI, inferMimeType("https://example.com/legacy.avi"))
        assertEquals(MimeTypes.VIDEO_FLV, inferMimeType("https://example.com/live/legacy.flv"))
        assertEquals(MimeTypes.VIDEO_MPEG, inferMimeType("https://example.com/archive.mpg"))
        assertEquals(MimeTypes.VIDEO_PS, inferMimeType("https://example.com/dvd.vob"))
        assertNull(inferMimeType("rtsp://example.com/live/1"))
    }

    @Test
    fun providerHintsSkipPlaylistMetadataAndDoNotConfuseNamesWithManifests() {
        assertEquals(MimeTypes.APPLICATION_M3U8, inferMimeType("https://example.com/get.php?type=m3u_plus&output=hls"))
        assertEquals(MimeTypes.VIDEO_MP2T, inferMimeType("https://example.com/live?type=live&output=ts"))
        assertEquals(MimeTypes.VIDEO_MP2T, inferMimeType("https://manifest.example.com/live/42.ts#news"))
        assertEquals(MimeTypes.VIDEO_MP4, inferMimeType("https://example.com/movie/Manifest.mp4"))
        assertEquals(MimeTypes.APPLICATION_SS, inferMimeType("https://example.com/show.ism/Manifest"))
        assertFalse("https://example.com/42.ts?output=m3u8".hasLiveTsHint())
    }

    @Test
    fun parseStreamRequestNormalizesHeaders() {
        val request = parseStreamRequest(
            "https://example.com/live/1.m3u8|user-agent=Custom%20UA&http-referrer=https%3A%2F%2Fsite.test&cookie=a%3Db",
        )

        assertEquals("https://example.com/live/1.m3u8", request.uri)
        assertEquals(MimeTypes.APPLICATION_M3U8, request.mimeType)
        assertEquals("Custom UA", request.headers["User-Agent"])
        assertEquals("https://site.test", request.headers["Referer"])
        assertEquals("a=b", request.headers["Cookie"])
    }

    @Test
    fun redirectedLiveTsToHlsUsesFinalPlaylistMimeType() {
        val original = parseStreamRequest("https://example.com/live/1.ts")
        val resolved = redirectedStreamRequest(
            request = original,
            finalUri = "https://cdn.example.com/live/1/playlist.m3u8?token=abc",
            contentType = "application/vnd.apple.mpegurl; charset=utf-8",
        )

        assertEquals("https://cdn.example.com/live/1/playlist.m3u8?token=abc", resolved.uri)
        assertEquals(MimeTypes.APPLICATION_M3U8, resolved.mimeType)
    }

    @Test
    fun redirectedLiveTsKeepsTransportStreamMimeTypeForTokenizedTs() {
        val original = parseStreamRequest("https://example.com/live/1.ts")
        val resolved = redirectedStreamRequest(
            request = original,
            finalUri = "https://cdn.example.com/live/1.ts?token=abc",
            contentType = "video/mp2t",
        )

        assertEquals("https://example.com/live/1.ts", resolved.uri)
        assertEquals(MimeTypes.VIDEO_MP2T, resolved.mimeType)
    }

    @Test
    fun decoderAndContainerErrorsAreFormatFailuresThatAnotherEngineMayPlay() {
        assertEquals(PlaybackFailureClass.FORMAT, classifyPlaybackFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null, null))
        assertEquals(PlaybackFailureClass.FORMAT, classifyPlaybackFailure(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, null, null))
    }

    @Test
    fun networkErrorsAreTransientAndRetryTheSameStream() {
        assertEquals(PlaybackFailureClass.TRANSIENT, classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null, null))
        assertEquals(PlaybackFailureClass.TRANSIENT, classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null, null))
        assertEquals(PlaybackFailureClass.TRANSIENT, classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503, null))
    }

    @Test
    fun vodFallbackRetriesXtreamEpisodeExtensions() {
        val item = MediaItem(
            id = "77",
            serverId = 1,
            type = ContentType.EPISODE,
            categoryId = "series",
            title = "Episode",
            streamUrl = "http://example.test/series/u/p/77.mp4",
            containerExtension = "mp4",
            seriesId = "10",
            seasonNumber = 1,
            episodeNumber = 1,
        )
        val requests = vodFallbackRequests(parseStreamRequest(item.streamUrl), item)

        assertEquals("http://example.test/series/u/p/77.mkv", requests.first().uri)
        assertTrue(requests.any { it.uri.endsWith("/77.ts") })
        assertTrue(requests.any { it.mimeType == MimeTypes.APPLICATION_M3U8 })
    }

    @Test
    fun vodFallbackSkipsAlreadyAttemptedUris() {
        val item = MediaItem(
            id = "88",
            serverId = 1,
            type = ContentType.MOVIE,
            categoryId = "movies",
            title = "Movie",
            streamUrl = "http://example.test/movie/u/p/88.mp4",
            containerExtension = "mp4",
        )
        val base = parseStreamRequest(item.streamUrl)
        val first = nextVodFallbackRequest(base, base, item, attemptedUris = emptySet())
        val second = nextVodFallbackRequest(base, first!!, item, attemptedUris = setOf(base.uri, first.uri))

        assertEquals("http://example.test/movie/u/p/88.mkv", first.uri)
        assertEquals("http://example.test/movie/u/p/88.avi", second?.uri)
    }

    @Test
    fun vodStreamFallbackOnlyWalksExtensionsForWrongContainerErrors() {
        assertTrue(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404, null))
        assertTrue(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 415, null))
        assertTrue(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, null, null))
        // Auth, removal and server errors are not extension problems: no request storm to a dead account.
        assertFalse(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, null))
        assertFalse(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401, null))
        assertFalse(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503, null))
        assertFalse(shouldTryVodStreamFallback(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null, null))
    }

    @Test
    fun vlcFallbackCoversCommonIptvAndVodContainers() {
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("https://example.com/live/1.m3u8")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("https://example.com/movie.mkv")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("https://example.com/legacy.flv")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("https://example.com/archive.avi")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("https://example.com/file.wmv")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("rtsp://example.com/live/1")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("rtmp://example.com/live/1")))
    }

    @Test
    fun extensionlessNetworkLinksCanStillFallBackToVlc() {
        // Xtream output=ts short links, tokenised restreams and bare M3U lines: LibVLC probes them.
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("http://host:8080/user/pass/12345")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("https://cdn.test/play?token=abc")))
        assertTrue(isVlcFriendlyContainer(parseStreamRequest("udp://@239.0.0.1:1234")))
        assertFalse(isVlcFriendlyContainer(parseStreamRequest("file:///sdcard/x")))
        assertFalse(isVlcFriendlyContainer(parseStreamRequest("content://media/external/video/1")))
        assertEquals("mmsh", "MMSH://radio.test/stream".networkScheme())
    }

    @Test
    fun legacyContainersStartWithVlcForFasterFallback() {
        assertTrue(shouldStartWithLibVlc(parseStreamRequest("https://example.com/legacy.flv")))
        assertTrue(shouldStartWithLibVlc(parseStreamRequest("https://example.com/archive.avi")))
        assertTrue(shouldStartWithLibVlc(parseStreamRequest("https://example.com/dvd.vob")))
        assertTrue(shouldStartWithLibVlc(parseStreamRequest("rtmp://example.com/live/1")))
        // Schemes Media3 cannot open at all.
        assertTrue(shouldStartWithLibVlc(parseStreamRequest("rtp://239.0.0.1:5004")))
        assertTrue(shouldStartWithLibVlc(parseStreamRequest("mms://radio.test/live")))
        assertFalse(shouldStartWithLibVlc(parseStreamRequest("udp://@239.0.0.1:1234")))
        assertFalse(shouldStartWithLibVlc(parseStreamRequest("http://host:8080/user/pass/12345")))
    }

    @Test
    fun liveQualityRankComesFromTheChannelLabelNotItsGroup() {
        assertEquals(2, liveItem(id = "1", title = "BEIN SPORTS 1 HD", categoryName = "BEIN SPORT FHD").liveTitleQualityRank())
        // An unlabelled channel in an "FHD" group is not an FHD channel.
        assertEquals(2, liveItem(id = "2", title = "BEIN SPORTS 1", categoryName = "BEIN SPORT FHD").liveTitleQualityRank())
    }

    @Test
    fun liveBaseTitleStripsEventAndQualityNoise() {
        val event = liveItem(id = "1", title = "BEIN SPORTS 4 FHD Event")
        val stable = liveItem(id = "2", title = "BEIN SPORTS 4 HD")

        assertEquals(stable.liveBaseTitle(), event.liveBaseTitle())
    }

    @Test
    fun compatibleLiveAlternativePrefersSaferLowerQualityAndAvoidsVisitedItems() {
        val current = liveItem(id = "current", title = "BEIN SPORTS 4 FHD Event", serverOrder = 10)
        val hd = liveItem(id = "hd", title = "BEIN SPORTS 4 HD", serverOrder = 11)
        val sd = liveItem(id = "sd", title = "BEIN SPORTS 4 SD", serverOrder = 12)
        val other = liveItem(id = "other", title = "BEIN SPORTS 5 SD", serverOrder = 13)

        val first = listOf(current, hd, sd, other).bestCompatibleLiveAlternative(
            current = current,
            maxVideoHeight = 720,
        )
        val second = listOf(current, hd, sd, other).bestCompatibleLiveAlternative(
            current = current,
            maxVideoHeight = 720,
            excludedKeys = setOf("1:hd:http://example.test/live/hd.ts"),
        )

        // FHD falls back to HD before SD, and never to another channel ("BEIN SPORTS 5").
        assertEquals("hd", first?.id)
        assertEquals("sd", second?.id)
        val exhausted = listOf(current, hd, sd, other).bestCompatibleLiveAlternative(
            current = current,
            maxVideoHeight = 720,
            excludedKeys = setOf("1:hd:http://example.test/live/hd.ts", "1:sd:http://example.test/live/sd.ts"),
        )
        assertNull(exhausted)
    }

    @Test
    fun media3UsesTextureViewOnlyOnLegacyAndX86Devices() {
        assertTrue(
            shouldUseTextureViewForMedia3(
                sdkInt = 25,
                isPerformanceMode = false,
                supportedAbis = arrayOf("arm64-v8a"),
            ),
        )
        assertTrue(
            shouldUseTextureViewForMedia3(
                sdkInt = 36,
                isPerformanceMode = false,
                supportedAbis = arrayOf("x86_64"),
            ),
        )
    }

    @Test
    fun media3SurfaceRetryTogglesSurfaceTypeForBlackScreenRecovery() {
        assertEquals(
            true,
            shouldUseTextureViewForMedia3(
                sdkInt = 36,
                isPerformanceMode = false,
                supportedAbis = arrayOf("x86_64"),
                surfaceAttempt = 0,
            ),
        )
        assertEquals(
            false,
            shouldUseTextureViewForMedia3(
                sdkInt = 36,
                isPerformanceMode = false,
                supportedAbis = arrayOf("x86_64"),
                surfaceAttempt = 1,
            ),
        )
        assertEquals(
            true,
            shouldUseTextureViewForMedia3(
                sdkInt = 36,
                isPerformanceMode = false,
                supportedAbis = arrayOf("x86_64"),
                surfaceAttempt = 2,
            ),
        )
    }

    @Test
    fun media3KeepsSurfaceViewForModernArmQualityPlayback() {
        assertEquals(
            false,
            shouldUseTextureViewForMedia3(
                sdkInt = 36,
                isPerformanceMode = true,
                supportedAbis = arrayOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun a4kChannelOnAWeakBoxIsNeverSwappedForAnotherChannel() {
        // Performance mode caps at 720p, but with no same-name feed the user's pick stays as is.
        val current = liveItem(id = "uhd", title = "SPORT ONE 4K", serverOrder = 1)
        val unrelatedSd = liveItem(id = "sd", title = "NEWS 24 SD", serverOrder = 2)
        val unrelatedHd = liveItem(id = "hd", title = "MOVIES HD", serverOrder = 3)

        assertNull(listOf(current, unrelatedSd, unrelatedHd).bestCompatibleLiveAlternative(current, maxVideoHeight = 720))
    }

    @Test
    fun liveBitrateCapsAllowHighBitrate4kSports() {
        assertTrue(liveSafeMaxBitrate(2160) >= 45_000_000)
        assertTrue(liveSafeMaxBitrate(1080) >= 10_000_000)
    }

    @Test
    fun livePlaybackProfileStartsFastInPerformanceMode() {
        val profile = livePlaybackProfile(
            isPerformanceMode = true,
            policyLiveBufferMs = 6_000,
            largeBuffer = true,
            sdkInt = 36,
        )

        assertTrue(profile.bufferForPlaybackMs <= 700)
        assertTrue(profile.targetOffsetMs <= 6_000L)
        assertTrue(profile.maxBufferMs <= 20_000)
    }

    @Test
    fun noVideoWatchdogsAreFastOnWeakDevices() {
        assertTrue(liveNoVideoWatchdogDelayMs(isPerformanceMode = true, sdkInt = 36) <= 2_500)
        assertTrue(liveNoVideoWatchdogDelayMs(isPerformanceMode = false, sdkInt = 25) <= 2_500)
        assertTrue(vodNoVideoWatchdogDelayMs(isPerformanceMode = true, sdkInt = 36) <= 3_800)
    }

    @Test
    fun livePlaybackProfileKeepsRoomForLargeBuffersOnRoomyHeaps() {
        val profile = livePlaybackProfile(
            isPerformanceMode = false,
            policyLiveBufferMs = 10_000,
            largeBuffer = true,
            sdkInt = 36,
        )

        assertTrue(profile.maxBufferMs >= 40_000)
        assertTrue(profile.targetOffsetMs >= 8_000L)
        assertTrue(profile.maxOffsetMs >= 24_000L)
    }

    @Test
    fun theLargeLiveBufferFollowsTheHeapNotThe4kDisplayCap() {
        // A 4K TV box with a 192 MB heap no longer gets the 45 s profile.
        assertFalse(hasRoomForLargeLiveBuffer(memoryClassMb = 192, isLowRam = false))
        assertTrue(hasRoomForLargeLiveBuffer(memoryClassMb = 256, isLowRam = false))
        assertFalse(hasRoomForLargeLiveBuffer(memoryClassMb = 512, isLowRam = true))
        val normal = livePlaybackProfile(isPerformanceMode = false, policyLiveBufferMs = 10_000, largeBuffer = false, sdkInt = 36)
        assertTrue(normal.maxBufferMs <= 30_000)
    }

    @Test
    fun liveTsExtractorFlagsSupportMessyIptvTransportStreams() {
        val normal = liveTsExtractorFlags()
        assertTrue(normal and androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS == 0)
        val flags = liveTsExtractorFlags(detectAccessUnits = true)

        assertTrue(flags and androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES != 0)
        assertTrue(flags and androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS != 0)
    }

    @Test
    fun asyncCodecQueueingTargetsProblematicLegacyMediaCodecApis() {
        assertEquals(true, shouldForceAsyncCodecQueueing(23))
        assertEquals(true, shouldForceAsyncCodecQueueing(30))
        assertEquals(false, shouldForceAsyncCodecQueueing(31))
    }
}

private fun liveItem(
    id: String,
    title: String,
    categoryName: String = "BEIN SPORT FHD",
    serverOrder: Int = 0,
): MediaItem = MediaItem(
    id = id,
    serverId = 1,
    type = ContentType.LIVE,
    categoryId = "bein",
    categoryName = categoryName,
    title = title,
    streamUrl = "http://example.test/live/$id.ts",
    serverOrder = serverOrder,
)
