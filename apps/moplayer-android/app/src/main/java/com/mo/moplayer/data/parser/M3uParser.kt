package com.mo.moplayer.data.parser

import com.mo.moplayer.data.local.entity.CategoryEntity
import com.mo.moplayer.data.local.entity.ChannelEntity
import com.mo.moplayer.data.local.entity.EpisodeEntity
import com.mo.moplayer.data.local.entity.MovieEntity
import com.mo.moplayer.data.local.entity.SeriesEntity
import com.mo.moplayer.data.util.ImageUrlNormalizer
import com.mo.moplayer.data.util.MediaSourceFormat
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

/**
 * M3U/M3U8 Playlist Parser
 * 
 * Supports extended M3U format with:
 * - #EXTINF tags
 * - group-title for categories
 * - tvg-logo for icons
 * - tvg-id for EPG mapping
 */
class M3uParser {
    
    data class M3uItem(
        val name: String,
        val url: String,
        val logo: String? = null,
        val group: String? = null,
        val tvgId: String? = null,
        val tvgName: String? = null,
        val duration: Int = -1,
        val isLive: Boolean = true,
        val extras: Map<String, String> = emptyMap(),
        val isSeries: Boolean = false
    )

    data class ParsedEpisodeInfo(
        val seriesName: String,
        val seasonNumber: Int,
        val episodeNumber: Int,
        val episodeTitle: String
    )
    
    data class ParseResult(
        val items: List<M3uItem>,
        val categories: Set<String>,
        val totalLines: Int = 0,
        val skippedEntries: Int = 0,
        val duplicateEntries: Int = 0
    )

    data class StreamingParseResult(
        val categories: Set<String>,
        val totalLines: Int = 0,
        val skippedEntries: Int = 0,
        val duplicateEntries: Int = 0,
        val itemCount: Int = 0,
        /** XMLTV guide announced by the playlist header (`url-tvg` / `x-tvg-url`), if any. */
        val epgUrl: String? = null
    )
    
    companion object {
        private val EXTINF_PATTERN = Regex("#EXTINF:(-?\\d+)\\s*,?(.*)$")
        private val ATTRIBUTE_PATTERN = Regex("([a-zA-Z0-9_-]+)=\"([^\"]*)\"")
        private val GROUP_PATTERN = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        private val LOGO_PATTERN = Regex("tvg-logo=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        private val TVG_ID_PATTERN = Regex("tvg-id=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        private val TVG_NAME_PATTERN = Regex("tvg-name=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        private val HEADER_EPG_PATTERN = Regex("(?:url-tvg|x-tvg-url)=\"([^\"]+)\"", RegexOption.IGNORE_CASE)

        private val SERIES_SXEX_PATTERN = Regex("""(?i)(?:^|[\s.\-_|/(\[])S(\d{1,3})\s*[.\-_xX]?\s*E(\d{1,4})(?:\b|(?=[\s.\-_)\]:]))""")
        private val SERIES_LONG_PATTERN = Regex("""(?i)\bSeason\s*(\d{1,3})\s*[-:|]?\s*Episode\s*(\d{1,4})\b""")
        private val SERIES_X_PATTERN = Regex("""(?i)(?:^|[\s.\-_])(\d{1,2})x(\d{1,4})(?:\b|(?=[\s.\-_]))""")
        private val SERIES_ARABIC_FULL_PATTERN = Regex("""(?:الموسم|ج)\s*(\d{1,3})\s*[-:|]?\s*(?:الحلقة|ح)\s*(\d{1,4})""")
        private val SERIES_ARABIC_EP_PATTERN = Regex("""(?:الحلقة|حلقة|ح)\s*(\d{1,4})""")

        /** First guide URL of an `#EXTM3U url-tvg="a.xml,b.xml"` header line. */
        fun headerEpgUrl(headerLine: String): String? =
            HEADER_EPG_PATTERN.find(headerLine)?.groupValues?.getOrNull(1)
                ?.split(',')
                ?.map { it.trim() }
                ?.firstOrNull { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }
    
    fun parse(content: String): ParseResult {
        val lines = content.lines()
        return parseLines(lines)
    }
    
    fun parse(inputStream: InputStream): ParseResult {
        return BufferedReader(InputStreamReader(inputStream)).useLines { lines ->
            parseLines(lines)
        }
    }

    suspend fun parseStreaming(
        inputStream: InputStream,
        onItem: suspend (M3uItem) -> Unit
    ): StreamingParseResult {
        return BufferedReader(InputStreamReader(inputStream)).useLines { lines ->
            parseStreamingLines(lines, onItem)
        }
    }
    
    private fun parseLines(lines: Iterable<String>): ParseResult = parseLines(lines.asSequence())

    private fun parseLines(lines: Sequence<String>): ParseResult {
        val items = mutableListOf<M3uItem>()
        val categories = mutableSetOf<String>()
        val seenStreamFingerprints = hashSetOf<Long>()
        var skippedEntries = 0
        var duplicateEntries = 0
        var totalLines = 0
        
        var currentInfo: String? = null
        
        for (line in lines) {
            totalLines += 1
            val trimmedLine = line.trim()
            
            when {
                trimmedLine.isEmpty() || trimmedLine.startsWith("#EXTM3U") -> {
                    // Skip empty lines and header
                }
                trimmedLine.startsWith("#EXTINF:") -> {
                    currentInfo = trimmedLine
                }
                trimmedLine.startsWith("#") -> {
                    // Skip other comments/tags
                }
                trimmedLine.isNotEmpty() && currentInfo != null -> {
                    if (!isPotentialStreamUrl(trimmedLine)) {
                        skippedEntries += 1
                        currentInfo = null
                        continue
                    }
                    val normalizedUrl = trimmedLine.trim()
                    if (!markStreamSeen(seenStreamFingerprints, normalizedUrl)) {
                        duplicateEntries += 1
                        currentInfo = null
                        continue
                    }
                    val item = parseExtInf(currentInfo, normalizedUrl)
                    items.add(item)
                    item.group?.let { categories.add(it) }
                    currentInfo = null
                }
                trimmedLine.isNotEmpty() && currentInfo == null && isPotentialStreamUrl(trimmedLine) -> {
                    val normalizedUrl = trimmedLine.trim()
                    if (!markStreamSeen(seenStreamFingerprints, normalizedUrl)) {
                        duplicateEntries += 1
                        continue
                    }
                    val isSeries = inferIsSeries(normalizedUrl)
                    val isLive = !isSeries && inferIsLive(normalizedUrl, -1)
                    val item = M3uItem(
                        name = extractFallbackName(normalizedUrl),
                        url = normalizedUrl,
                        group = "Uncategorized",
                        isLive = isLive,
                        isSeries = isSeries
                    )
                    items.add(item)
                    categories.add("Uncategorized")
                }
                trimmedLine.isNotEmpty() -> {
                    skippedEntries += 1
                }
            }
        }
        
        return ParseResult(
            items = items,
            categories = categories,
            totalLines = totalLines,
            skippedEntries = skippedEntries,
            duplicateEntries = duplicateEntries
        )
    }

    private suspend fun parseStreamingLines(
        lines: Sequence<String>,
        onItem: suspend (M3uItem) -> Unit
    ): StreamingParseResult {
        val categories = mutableSetOf<String>()
        val seenStreamFingerprints = hashSetOf<Long>()
        var skippedEntries = 0
        var duplicateEntries = 0
        var totalLines = 0
        var itemCount = 0

        var currentInfo: String? = null
        var headerEpgUrl: String? = null

        for (line in lines) {
            totalLines += 1
            val trimmedLine = line.trim()

            when {
                trimmedLine.startsWith("#EXTM3U") -> {
                    if (headerEpgUrl == null) headerEpgUrl = headerEpgUrl(trimmedLine)
                }
                trimmedLine.isEmpty() -> Unit
                trimmedLine.startsWith("#EXTINF:") -> {
                    currentInfo = trimmedLine
                }
                trimmedLine.startsWith("#") -> Unit
                trimmedLine.isNotEmpty() && currentInfo != null -> {
                    if (!isPotentialStreamUrl(trimmedLine)) {
                        skippedEntries += 1
                        currentInfo = null
                        continue
                    }
                    val normalizedUrl = trimmedLine.trim()
                    if (!markStreamSeen(seenStreamFingerprints, normalizedUrl)) {
                        duplicateEntries += 1
                        currentInfo = null
                        continue
                    }
                    val item = parseExtInf(currentInfo, normalizedUrl)
                    onItem(item)
                    item.group?.let { categories.add(it) }
                    itemCount += 1
                    currentInfo = null
                }
                trimmedLine.isNotEmpty() && currentInfo == null && isPotentialStreamUrl(trimmedLine) -> {
                    val normalizedUrl = trimmedLine.trim()
                    if (!markStreamSeen(seenStreamFingerprints, normalizedUrl)) {
                        duplicateEntries += 1
                        continue
                    }
                    val isSeries = inferIsSeries(normalizedUrl)
                    val isLive = !isSeries && inferIsLive(normalizedUrl, -1)
                    val item = M3uItem(
                        name = extractFallbackName(normalizedUrl),
                        url = normalizedUrl,
                        group = "Uncategorized",
                        isLive = isLive,
                        isSeries = isSeries
                    )
                    onItem(item)
                    categories.add("Uncategorized")
                    itemCount += 1
                }
                trimmedLine.isNotEmpty() -> {
                    skippedEntries += 1
                }
            }
        }

        return StreamingParseResult(
            categories = categories,
            totalLines = totalLines,
            skippedEntries = skippedEntries,
            duplicateEntries = duplicateEntries,
            itemCount = itemCount,
            epgUrl = headerEpgUrl
        )
    }
    
    private fun parseExtInf(extinfLine: String, url: String): M3uItem {
        val matchResult = EXTINF_PATTERN.find(extinfLine)
        
        val duration = matchResult?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
        val restOfLine = matchResult?.groupValues?.getOrNull(2) ?: extinfLine
        
        // Extract attributes
        val attributes = mutableMapOf<String, String>()
        ATTRIBUTE_PATTERN.findAll(restOfLine).forEach { match ->
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[2]
            attributes[key] = value
        }
        
        // Extract specific attributes
        val group = GROUP_PATTERN.find(restOfLine)?.groupValues?.getOrNull(1)
        val logo = LOGO_PATTERN.find(restOfLine)?.groupValues?.getOrNull(1)
        val tvgId = TVG_ID_PATTERN.find(restOfLine)?.groupValues?.getOrNull(1)
        val tvgName = TVG_NAME_PATTERN.find(restOfLine)?.groupValues?.getOrNull(1)
        
        // Extract name (last part after comma, or after all attributes)
        val name = extractName(restOfLine)
        
        val isSeries = inferIsSeries(url)
        val isLive = if (isSeries) false else inferIsLive(url, duration)
        
        return M3uItem(
            name = name,
            url = url,
            logo = logo?.takeIf { it.isNotEmpty() },
            group = group?.takeIf { it.isNotEmpty() },
            tvgId = tvgId?.takeIf { it.isNotEmpty() },
            tvgName = tvgName?.takeIf { it.isNotEmpty() },
            duration = duration,
            isLive = isLive,
            extras = attributes,
            isSeries = isSeries
        )
    }
    
    private fun extractName(line: String): String {
        // Find the last comma that's not inside quotes
        var inQuotes = false
        var lastCommaIndex = -1
        
        for (i in line.indices) {
            when (line[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) lastCommaIndex = i
            }
        }
        
        return if (lastCommaIndex >= 0) {
            line.substring(lastCommaIndex + 1).trim()
        } else {
            // Try to get content after all attributes
            val withoutAttributes = line.replace(ATTRIBUTE_PATTERN, "").trim()
            withoutAttributes.trimStart(',').trim()
        }
    }

    private fun isPotentialStreamUrl(value: String): Boolean {
        val lower = value.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtmp://") || lower.startsWith("rtmps://") ||
            lower.startsWith("rtsp://") || lower.startsWith("rtsps://") ||
            lower.startsWith("udp://") ||
            lower.startsWith("rtp://") ||
            lower.startsWith("file://") ||
            lower.startsWith("/")
    }

    private fun inferIsSeries(url: String): Boolean {
        val lower = url.substringBefore('?').lowercase()
        return lower.contains("/series/")
    }

    private fun inferIsLive(url: String, duration: Int): Boolean {
        val lower = url.substringBefore('?').lowercase()
        if (lower.contains("/movie/") || lower.contains("/vod/") || lower.contains("/series/")) {
            return false
        }
        val format = MediaSourceFormat.detect(url)
        return when {
            format == MediaSourceFormat.VIDEO_FILE -> false
            lower.contains("/live/") || format == MediaSourceFormat.MPEG_TS ||
                format == MediaSourceFormat.RTSP || format == MediaSourceFormat.NATIVE_LIVE -> true
            else -> duration <= 0
        }
    }

    private fun markStreamSeen(seen: MutableSet<Long>, url: String): Boolean =
        seen.add(streamFingerprint(url))

    private fun streamFingerprint(value: String): Long {
        var hash = -0x340d631b7bdddcdbL
        for (char in value) {
            hash = hash xor char.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash
    }

    private fun extractFallbackName(url: String): String {
        val cleaned = url.substringBefore('?').trimEnd('/')
        val segment = cleaned.substringAfterLast('/')
        val extension = segment.substringAfterLast('.', missingDelimiterValue = "")
        val withoutExtension =
            if (extension.length in 2..5 && !segment.contains(":")) {
                segment.substringBeforeLast('.')
            } else {
                segment
            }
        val candidate = withoutExtension
            .replace('-', ' ')
            .replace('_', ' ')
            .trim()
        return candidate.ifBlank { "Untitled stream" }
    }

    fun parseSeriesEpisodeInfo(rawName: String): ParsedEpisodeInfo {
        val trimmed = rawName.trim().ifBlank { "Series" }
        val twoPartPatterns = listOf(
            SERIES_SXEX_PATTERN,
            SERIES_LONG_PATTERN,
            SERIES_X_PATTERN,
            SERIES_ARABIC_FULL_PATTERN
        )
        for (pattern in twoPartPatterns) {
            val match = pattern.find(trimmed) ?: continue
            val season = match.groupValues.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val episode = match.groupValues.getOrNull(2)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val before = trimmed.substring(0, match.range.first)
                .trim()
                .trimEnd('-', ':', '|', '•', '.', '_', ' ')
                .trim()
            val after = trimmed.substring((match.range.last + 1).coerceAtMost(trimmed.length))
                .trim()
                .trimStart('-', ':', '|', '•', '.', '_', ' ')
                .trim()
            val seriesName = before.ifBlank { trimmed }
            val episodeTitle = after.ifBlank { "Episode $episode" }
            return ParsedEpisodeInfo(
                seriesName = seriesName,
                seasonNumber = season,
                episodeNumber = episode,
                episodeTitle = episodeTitle
            )
        }

        val arabicEp = SERIES_ARABIC_EP_PATTERN.find(trimmed)
        if (arabicEp != null) {
            val episode = arabicEp.groupValues.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val before = trimmed.substring(0, arabicEp.range.first)
                .trim()
                .trimEnd('-', ':', '|', '•', '.', '_', ' ')
                .trim()
            val after = trimmed.substring((arabicEp.range.last + 1).coerceAtMost(trimmed.length))
                .trim()
                .trimStart('-', ':', '|', '•', '.', '_', ' ')
                .trim()
            val seriesName = before.ifBlank { trimmed }
            val episodeTitle = after.ifBlank { "Episode $episode" }
            return ParsedEpisodeInfo(
                seriesName = seriesName,
                seasonNumber = 1,
                episodeNumber = episode,
                episodeTitle = episodeTitle
            )
        }

        return ParsedEpisodeInfo(
            seriesName = trimmed,
            seasonNumber = 1,
            episodeNumber = 1,
            episodeTitle = trimmed
        )
    }
    
    /**
     * Convert parsed M3U items to database entities
     */
    fun toChannelEntities(
        items: List<M3uItem>,
        serverId: Long,
        categoryMap: Map<String, String> = emptyMap() // group name -> categoryId
    ): List<ChannelEntity> {
        val importTimestamp = System.currentTimeMillis()
        return items.filter { it.isLive }.mapIndexed { index, item ->
            val categoryName = item.group?.takeIf { it.isNotBlank() } ?: "Uncategorized"
            val categoryId = categoryMap[categoryName] ?: "${serverId}_live_${categoryName.hashCode()}"
            
            ChannelEntity(
                channelId = "${serverId}_${index}_${item.name.hashCode()}",
                serverId = serverId,
                streamId = index,
                name = item.name,
                streamUrl = item.url,
                streamIcon = ImageUrlNormalizer.normalize(item.logo),
                categoryId = categoryId,
                epgChannelId = item.tvgId,
                tvArchive = false,
                tvArchiveDuration = 0,
                isAdult = item.group?.contains("adult", ignoreCase = true) == true ||
                         item.group?.contains("xxx", ignoreCase = true) == true,
                addedAt = importTimestamp,
                customOrder = index + 1
            )
        }
    }
    
    fun toMovieEntities(
        items: List<M3uItem>,
        serverId: Long,
        categoryMap: Map<String, String> = emptyMap()
    ): List<MovieEntity> {
        val importTimestamp = System.currentTimeMillis()
        return items.filter { !it.isLive && !it.isSeries }.mapIndexed { index, item ->
            val categoryName = item.group?.takeIf { it.isNotBlank() } ?: "Uncategorized"
            val categoryId = categoryMap[categoryName] ?: "${serverId}_movie_${categoryName.hashCode()}"
            val extension = item.url.substringBefore('?').substringAfterLast('.', "mp4").take(4)
            
            MovieEntity(
                movieId = "${serverId}_${index}_${item.name.hashCode()}",
                serverId = serverId,
                streamId = index,
                name = item.name,
                streamUrl = item.url,
                containerExtension = extension,
                streamIcon = ImageUrlNormalizer.normalize(item.logo),
                categoryId = categoryId,
                addedTimestamp = importTimestamp,
                isAdult = item.group?.contains("adult", ignoreCase = true) == true ||
                         item.group?.contains("xxx", ignoreCase = true) == true,
                serverOrder = index + 1
            )
        }
    }

    fun toSeriesAndEpisodes(
        items: List<M3uItem>,
        serverId: Long,
        categoryMap: Map<String, String> = emptyMap()
    ): Pair<List<SeriesEntity>, List<EpisodeEntity>> {
        val importTimestamp = System.currentTimeMillis()
        val seriesByKey = linkedMapOf<String, SeriesEntity>()
        val episodes = mutableListOf<EpisodeEntity>()
        var seriesCounter = 0

        items.filter { it.isSeries }.forEachIndexed { index, item ->
            val categoryName = item.group?.takeIf { it.isNotBlank() } ?: "Uncategorized"
            val categoryId = categoryMap[categoryName] ?: "${serverId}_series_${categoryName.hashCode()}"
            val info = parseSeriesEpisodeInfo(item.name)
            val key = "$categoryId:${info.seriesName.lowercase(Locale.ROOT)}"
            val normalizedLogo = ImageUrlNormalizer.normalize(item.logo)
            val series = seriesByKey.getOrPut(key) {
                seriesCounter += 1
                SeriesEntity(
                    seriesId = "${serverId}_m3u_series_$seriesCounter",
                    serverId = serverId,
                    originalSeriesId = seriesCounter,
                    name = info.seriesName,
                    cover = normalizedLogo,
                    categoryId = categoryId,
                    lastModified = importTimestamp,
                    isAdult = item.group?.contains("adult", ignoreCase = true) == true ||
                        item.group?.contains("xxx", ignoreCase = true) == true,
                    serverOrder = seriesCounter
                )
            }

            val extension = item.url.substringBefore('?').substringAfterLast('.', "mp4").take(4)
            episodes += EpisodeEntity(
                episodeId = "${series.seriesId}_ep_$index",
                seriesId = series.seriesId,
                seasonNumber = info.seasonNumber,
                episodeNumber = info.episodeNumber,
                title = info.episodeTitle,
                streamId = index,
                streamUrl = item.url,
                containerExtension = extension,
                cover = normalizedLogo
            )
        }

        return seriesByKey.values.toList() to episodes
    }
    
    fun toCategoryEntities(
        categories: Set<String>,
        serverId: Long,
        type: String
    ): List<CategoryEntity> {
        return categories.mapIndexed { index, categoryName ->
            CategoryEntity(
                categoryId = "${serverId}_${categoryName.hashCode()}",
                serverId = serverId,
                originalId = categoryName.hashCode().toString(),
                name = categoryName,
                type = type,
                sortOrder = index
            )
        }
    }
}
