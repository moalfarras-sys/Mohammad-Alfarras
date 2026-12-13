package com.moalfarras.moplayer.ui.player

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises the native fallback itself, with no Media3 or platform-decoder fallback. */
@RunWith(AndroidJUnit4::class)
class LibVlcCodecsInstrumentedTest {
    @Test fun aac() = decode("aac")
    @Test fun ac3() = decode("ac3")
    @Test fun eac3() = decode("eac3")
    @Test fun dts() = decode("dts")
    @Test fun trueHd() = decode("truehd")
    @Test fun trueHdSurround() = decode("truehd-surround")
    @Test fun flac() = decode("flac")
    @Test fun mp3() = decode("mp3")
    @Test fun opus() = decode("opus")

    @Test fun aacOverHttp() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        FixtureServer(mapOf("/sample.mka" to assets.open("ffmpeg-codecs/aac.mka").use { it.readBytes() })).use { server ->
            playAndAssert("HTTP AAC", Uri.parse("${server.baseUrl}/sample.mka"))
            assertTrue("HTTP fixture server failed: ${server.failures}", server.failures.isEmpty())
        }
    }

    @Test fun aacOverHls() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val files = requireNotNull(assets.list("vlc-streams")).filter { it.endsWith(".ts") || it.endsWith(".m3u8") }
            .associate { name -> "/$name" to assets.open("vlc-streams/$name").use { it.readBytes() } }
        FixtureServer(files).use { server ->
            playAndAssert("HLS AAC", Uri.parse("${server.baseUrl}/original-tone.m3u8"))
            assertTrue("HLS fixture server failed: ${server.failures}", server.failures.isEmpty())
        }
    }

    private fun decode(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = File.createTempFile("vlc-$name-", ".mka", context.cacheDir)
        instrumentation.context.assets.open("ffmpeg-codecs/$name.mka").use { input ->
            fixture.outputStream().use { output -> input.copyTo(output) }
        }
        try {
            playAndAssert(name, Uri.fromFile(fixture))
        } finally {
            fixture.delete()
        }
    }

    private fun playAndAssert(name: String, uri: Uri) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // JUnit's instrumentation worker owns every native call. The main-thread event
        // callback only signals completion, matching the app's serial-worker ownership.
        val vlc = LibVLC(context, arrayListOf("--no-video", "--no-spu", "--quiet"))
        val media = Media(vlc, uri)
        val player = MediaPlayer(vlc)
        val finished = CountDownLatch(1)
        val failed = AtomicBoolean(false)
        try {
            player.setEventListener { event ->
                when (event.type) {
                    MediaPlayer.Event.EndReached -> finished.countDown()
                    MediaPlayer.Event.EncounteredError -> {
                        failed.set(true)
                        finished.countDown()
                    }
                }
            }
            player.media = media
            player.play()
            assertTrue("LibVLC did not finish $name", finished.await(20, TimeUnit.SECONDS))
            assertFalse("LibVLC rejected $name", failed.get())
            val stats = requireNotNull(media.stats) { "Missing LibVLC statistics for $name" }
            assertTrue("LibVLC decoded no PCM from $name", stats.decodedAudio > 0)
            assertTrue("LibVLC submitted no audio buffers for $name", stats.playedAbuffers > 0)
        } finally {
            player.setEventListener(null)
            player.stop()
            player.release()
            media.release()
            vlc.release()
        }
    }

    /** Only serves original test assets over loopback; accepts native demuxer range probes. */
    internal class FixtureServer(private val files: Map<String, ByteArray>) : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${listener.localPort}"
        val failures = CopyOnWriteArrayList<String>()
        private val worker = Thread({
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        val request = input.readLine().orEmpty().split(' ')
                        val path = request.getOrNull(1).orEmpty().substringBefore('?')
                        var range = ""
                        while (true) {
                            val header = input.readLine() ?: break
                            if (header.isEmpty()) break
                            if (header.startsWith("Range:", ignoreCase = true)) range = header.substringAfter(':').trim()
                        }
                        val bytes = files[path]
                        val output = socket.getOutputStream()
                        if (bytes == null) {
                            output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            return@use
                        }
                        val match = Regex("bytes=(\\d+)-(\\d*)").matchEntire(range)
                        val start = match?.groupValues?.get(1)?.toInt()?.coerceIn(0, bytes.size - 1) ?: 0
                        val end = match?.groupValues?.get(2)?.toIntOrNull()?.coerceIn(start, bytes.size - 1) ?: bytes.lastIndex
                        val type = when {
                            path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
                            path.endsWith(".ts") -> "video/mp2t"
                            else -> "audio/x-matroska"
                        }
                        val status = if (match != null) "206 Partial Content" else "200 OK"
                        val partial = if (match != null) "Content-Range: bytes $start-$end/${bytes.size}\r\n" else ""
                        output.write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${end - start + 1}\r\n" +
                            "Accept-Ranges: bytes\r\n${partial}Connection: close\r\n\r\n").toByteArray())
                        if (request.firstOrNull() != "HEAD") output.write(bytes, start, end - start + 1)
                        output.flush()
                    }
                } catch (error: Exception) {
                    if (!listener.isClosed && error !is SocketException) failures.add(error.javaClass.simpleName)
                }
            }
        }, "vlc-fixture-http").apply { isDaemon = true; start() }

        override fun close() {
            listener.close()
            worker.join(6_000)
        }
    }
}
