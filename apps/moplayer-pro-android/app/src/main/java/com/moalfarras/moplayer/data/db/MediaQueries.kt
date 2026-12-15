package com.moalfarras.moplayer.data.db

import com.moalfarras.moplayer.domain.model.ContentType
import com.moalfarras.moplayer.domain.model.SortOption

/** SQL text plus its bind arguments, built from a whitelist so nothing user-typed reaches the SQL text. */
internal data class MediaSql(val sql: String, val args: List<Any>)

/** A channel of a player zap list: its key plus the text the parental filter checks. */
data class LiveZapKeyRow(
    val serverId: Long,
    val id: String,
    val title: String,
    val categoryId: String,
    val categoryName: String,
    val description: String,
)

/** Number of live channels in one category (see [MediaQueries.liveCategoryCounts]). */
data class LiveCategoryCountRow(
    val categoryId: String,
    val channels: Int,
)

/**
 * Builders for the library queries whose ORDER BY depends on the user's sort option.
 *
 * Every query filters with `serverId = ?` for one source, or `serverId IN (SELECT id FROM servers)`
 * for the merged library, so SQLite can seek the (serverId, type, …) composite indices instead of
 * scanning the table. The previous `(:serverId <= 0 OR serverId = :serverId)` guard and the
 * parameter-dependent CASE ORDER BY defeated every index and re-sorted the whole section on each
 * page. The default SERVER_ORDER sort ends with `rowid` (insertion order), which the
 * (serverId, type, serverOrder) and (serverId, type, categoryId, serverOrder) indices already hold,
 * so the default grids page without a sort step.
 */
internal object MediaQueries {
    const val SEARCH_RESULT_LIMIT = 500

    /** Rows a channel-number lookup reads at most (one per source in a merged library). */
    const val LIVE_BY_NUMBER_LIMIT = 8

    const val ZAP_KEY_COLUMNS = "media.serverId AS serverId, media.id AS id, media.title AS title, " +
        "media.categoryId AS categoryId, media.categoryName AS categoryName, media.description AS description"

    const val ROW_COLUMNS = "media.id AS id, media.serverId AS serverId, media.type AS type, " +
        "media.categoryId AS categoryId, media.categoryName AS categoryName, media.title AS title, " +
        "media.streamUrl AS streamUrl, media.posterUrl AS posterUrl, media.backdropUrl AS backdropUrl, " +
        "media.description AS description, media.rating AS rating, media.durationSecs AS durationSecs, " +
        "media.addedAt AS addedAt, media.lastModifiedAt AS lastModifiedAt, " +
        "media.addedAtUnknown AS addedAtUnknown, media.serverOrder AS serverOrder, " +
        "media.containerExtension AS containerExtension, media.seriesId AS seriesId, " +
        "media.seasonNumber AS seasonNumber, media.episodeNumber AS episodeNumber, " +
        "media.isFavorite AS isFavorite, media.watchPositionMs AS watchPositionMs, " +
        "media.watchDurationMs AS watchDurationMs, media.lastPlayedAt AS lastPlayedAt, " +
        "media.tvgId AS tvgId, media.catchup AS catchup, media.genre AS genre, media.releaseDate AS releaseDate"

    fun sortOptionOf(name: String): SortOption =
        SortOption.entries.firstOrNull { it.name == name } ?: SortOption.SERVER_ORDER

    fun byType(serverId: Long, type: ContentType, sort: SortOption, hideNoLogo: Boolean): MediaSql {
        val args = mutableListOf<Any>()
        val where = buildString {
            append(serverFilter(serverId, args))
            append(" AND media.type = ?")
            args += type.name
            if (hideNoLogo) append(" AND media.posterUrl != ''")
        }
        return MediaSql("SELECT $ROW_COLUMNS FROM media WHERE $where ORDER BY ${orderBy(sort, serverId)}", args)
    }

    fun byCategory(serverId: Long, type: ContentType, categoryId: String, sort: SortOption, hideNoLogo: Boolean): MediaSql {
        val args = mutableListOf<Any>()
        val where = buildString {
            append(serverFilter(serverId, args))
            append(" AND media.type = ? AND media.categoryId = ?")
            args += type.name
            args += categoryId
            if (hideNoLogo) append(" AND media.posterUrl != ''")
        }
        return MediaSql("SELECT $ROW_COLUMNS FROM media WHERE $where ORDER BY ${orderBy(sort, serverId, inCategory = true)}", args)
    }

    /**
     * Ordered keys of a player zap list: one live category ([categoryId]), every live channel
     * (blank), or the live favorites ([favoritesOnly], in the Favorites screen order). There is no
     * row cap: the rows only carry the key plus the text the parental filter checks, and the player
     * loads full rows for a window around the playing channel with [liveRowsByIds]. The order is
     * the one the list on screen uses; the caller reads it once per player session, so history
     * written while zapping cannot reorder it.
     */
    fun liveZapKeys(serverId: Long, categoryId: String, favoritesOnly: Boolean, sort: SortOption, hideNoLogo: Boolean): MediaSql {
        val args = mutableListOf<Any>()
        val where = buildString {
            append(serverFilter(serverId, args))
            append(" AND media.type = ?")
            args += ContentType.LIVE.name
            if (categoryId.isNotEmpty()) {
                append(" AND media.categoryId = ?")
                args += categoryId
            }
            if (favoritesOnly) append(" AND media.isFavorite = 1")
            if (hideNoLogo) append(" AND media.posterUrl != ''")
        }
        val order = if (favoritesOnly) "media.updatedAt DESC, media.rowid" else orderBy(sort, serverId, categoryId.isNotEmpty())
        return MediaSql("SELECT $ZAP_KEY_COLUMNS FROM media WHERE $where ORDER BY $order", args)
    }

    /**
     * Live channels per category id, for the group list of the player's channel panel. The
     * (serverId, type, categoryId, serverOrder) index covers it unless [hideNoLogo] needs the row.
     */
    fun liveCategoryCounts(serverId: Long, hideNoLogo: Boolean): MediaSql =
        categoryCounts(serverId, ContentType.LIVE, hideNoLogo)

    /** Items per category id for one content type: one grouped pass over the category index. */
    fun categoryCounts(serverId: Long, type: ContentType, hideNoLogo: Boolean): MediaSql {
        val args = mutableListOf<Any>()
        val where = buildString {
            append(serverFilter(serverId, args))
            append(" AND media.type = ?")
            args += type.name
            if (hideNoLogo && type == ContentType.LIVE) append(" AND media.posterUrl != ''")
        }
        return MediaSql(
            "SELECT media.categoryId AS categoryId, COUNT(*) AS channels FROM media WHERE $where GROUP BY media.categoryId",
            args,
        )
    }

    /**
     * Live channels carrying the provider number [number] (Xtream `num`, M3U `tvg-chno`), found
     * through the (serverId, type, serverOrder) index. A merged library can hold one per source.
     */
    fun liveByNumber(serverId: Long, number: Int, hideNoLogo: Boolean): MediaSql {
        val args = mutableListOf<Any>()
        val where = buildString {
            append(serverFilter(serverId, args))
            append(" AND media.type = ? AND media.serverOrder = ?")
            args += ContentType.LIVE.name
            args += number
            if (hideNoLogo) append(" AND media.posterUrl != ''")
        }
        return MediaSql("SELECT $ROW_COLUMNS FROM media WHERE $where ORDER BY media.rowid LIMIT $LIVE_BY_NUMBER_LIMIT", args)
    }

    /** Full rows of one source's live channels by id; callers keep [ids] well below 999 variables. */
    fun liveRowsByIds(serverId: Long, ids: List<String>): MediaSql {
        val placeholders = ids.joinToString(",") { "?" }
        return MediaSql(
            "SELECT $ROW_COLUMNS FROM media WHERE media.serverId = ? AND media.type = ? AND media.id IN ($placeholders)",
            listOf<Any>(serverId, ContentType.LIVE.name) + ids,
        )
    }

    /**
     * Ranked search over `media_search`, capped at [SEARCH_RESULT_LIMIT] rows.
     *
     * Candidates come from the FTS4 index (prefix match on every typed word, Arabic article-insensitive).
     * Only when the index has no match for this source does a substring LIKE over the normalized text
     * run, so rare mid-word queries still find something; the LIMIT guard skips that scan entirely
     * whenever FTS already matched. Ranking: title starts with the query, then titles containing every
     * word, then matches in category/genre only; within a rank live channels first, then movies,
     * series and episodes, recently played first, then provider order.
     */
    fun search(serverId: Long, query: String, type: ContentType? = null): MediaSql {
        val normalized = SearchText.canonicalQuery(query)
        val tokens = SearchText.queryTokens(query)
        if (normalized.isEmpty() || tokens.isEmpty()) {
            return MediaSql("SELECT $ROW_COLUMNS FROM media WHERE 0", emptyList())
        }
        val literal = SearchText.normalize(query)
        // One MATCH per spelling, combined with UNION. Android's FTS4 uses the standard query
        // syntax, where OR binds tighter than the implicit AND: "bein* sports* OR بي* ان*" would
        // demand words from both spellings at once and leave the work to the slow LIKE scan.
        val matches = buildList {
            add(SearchText.matchExpression(tokens))
            if (literal != normalized) add(SearchText.matchExpression(SearchText.prefixTokens(literal)))
        }.filter { it.isNotBlank() }.distinct()
        val args = mutableListOf<Any>()
        // CROSS JOIN pins the join order: the FTS index drives and each hit is looked up by rowid.
        // Left to itself the planner scans the whole source by serverId and probes FTS per row.
        val scope = when (type) {
            null -> ""
            ContentType.SERIES -> " AND hit.type IN ('SERIES','EPISODE')"
            else -> " AND hit.type = '${type.name}'"
        }
        fun StringBuilder.appendFtsLookups(column: String) {
            matches.forEachIndexed { index, expression ->
                if (index > 0) append(" UNION ")
                append("SELECT ").append(column).append(" FROM media_search_fts")
                if (serverId > 0 || type != null) append(" CROSS JOIN media_search AS hit ON hit.rowid = media_search_fts.docid")
                append(" WHERE media_search_fts MATCH ?").append(scope)
                args += expression
                if (serverId > 0) {
                    append(" AND hit.serverId = ?")
                    args += serverId
                }
            }
        }
        val candidates = buildString {
            appendFtsLookups("docid")
            append(" UNION ALL SELECT likeRowId FROM (SELECT rowid AS likeRowId FROM media_search AS hit WHERE ")
            if (serverId > 0) {
                append("serverId = ? AND ")
                args += serverId
            }
            append("searchText LIKE ? ESCAPE '\\'").append(scope).append(" LIMIT (SELECT CASE WHEN EXISTS (")
            args += "%$normalized%"
            // The same FTS lookups again (their arguments bound again) so the fallback runs only without hits.
            appendFtsLookups("1")
            append(") THEN 0 ELSE -1 END))")
        }
        val sql = buildString {
            append("SELECT ").append(ROW_COLUMNS)
            append(" FROM media_search CROSS JOIN media ON media.id = media_search.id")
            append(" AND media.serverId = media_search.serverId AND media.type = media_search.type")
            append(" WHERE media_search.rowid IN (").append(candidates).append(")")
            // Numeric boundaries prefer channel 2 over 20/21 while retaining prefix candidates.
            val numbers = tokens.filter { token -> token.all(Char::isDigit) }
            if (numbers.isNotEmpty()) {
                append(" ORDER BY CASE WHEN ")
                numbers.forEachIndexed { index, number ->
                    if (index > 0) append(" AND ")
                    append("(' ' || media_search.searchText || ' ') LIKE ?")
                    args += "% $number %"
                }
                append(" THEN 0 ELSE 1 END,")
            } else append(" ORDER BY ")
            append(" CASE WHEN media_search.title = ? OR REPLACE(media_search.title, ' ', '') = ? THEN 0")
            args += normalized
            args += normalized.replace(" ", "")
            append(" WHEN media_search.title LIKE ? ESCAPE '\\' THEN 1")
            args += "$normalized%"
            append(" WHEN ")
            tokens.forEachIndexed { index, token ->
                if (index > 0) append(" AND ")
                append("media_search.title LIKE ? ESCAPE '\\'")
                args += "%$token%"
            }
            append(" THEN 2 ELSE 3 END,")
            append(" CASE media.type WHEN 'LIVE' THEN 0 WHEN 'MOVIE' THEN 1 WHEN 'SERIES' THEN 2 WHEN 'EPISODE' THEN 3 ELSE 4 END,")
            append(" CASE WHEN media.isFavorite = 1 THEN 0 ELSE 1 END,")
            append(" CASE WHEN media.lastPlayedAt > 0 THEN 0 ELSE 1 END,")
            append(" media.serverId, media.serverOrder, media.rowid")
            append(" LIMIT ").append(SEARCH_RESULT_LIMIT)
        }
        return MediaSql(sql, args)
    }

    /**
     * Recovers the typed text from the legacy `%escaped%` LIKE pattern that older callers of
     * [MediaDao.searchPaging] still pass.
     */
    fun unescapeLikePattern(pattern: String): String {
        val inner = pattern.removePrefix("%").removeSuffix("%")
        val out = StringBuilder(inner.length)
        var escaped = false
        for (ch in inner) {
            if (!escaped && ch == '\\') {
                escaped = true
            } else {
                out.append(ch)
                escaped = false
            }
        }
        return out.toString()
    }

    private fun serverFilter(serverId: Long, args: MutableList<Any>): String =
        if (serverId > 0) {
            args += serverId
            "media.serverId = ?"
        } else {
            "media.serverId IN (SELECT id FROM servers)"
        }

    /**
     * [inCategory]: the query already narrows to one category, which the
     * (serverId, type, categoryId, serverOrder) index finds directly. The unary `+` stops the
     * planner from walking a whole section in sortAddedAt/lastPlayedAt index order instead;
     * sorting a few hundred category rows is far cheaper.
     */
    private fun orderBy(sort: SortOption, serverId: Long, inCategory: Boolean = false): String {
        val tail = if (serverId > 0) "media.serverOrder, media.rowid" else "media.serverId, media.serverOrder, media.rowid"
        val indexed = if (inCategory) "+" else ""
        return when (sort) {
            SortOption.SERVER_ORDER -> tail
            // Ties break on rowid DESC (latest insert first) rather than serverOrder: the sortAddedAt
            // index then yields rows already ordered, so paging and Room's COUNT need no sort at all.
            // Playlists without dates (sortAddedAt 0) list their last entries first.
            SortOption.LATEST_ADDED -> "${indexed}media.sortAddedAt DESC, media.rowid DESC"
            SortOption.TITLE_ASC -> "media.title COLLATE NOCASE ASC, $tail"
            SortOption.TITLE_DESC -> "media.title COLLATE NOCASE DESC, $tail"
            SortOption.RECENTLY_WATCHED -> "${indexed}media.lastPlayedAt DESC, $tail"
            SortOption.FAVORITES_FIRST -> "media.isFavorite DESC, $tail"
            SortOption.RATING -> "CAST(media.rating AS REAL) DESC, $tail"
        }
    }
}
