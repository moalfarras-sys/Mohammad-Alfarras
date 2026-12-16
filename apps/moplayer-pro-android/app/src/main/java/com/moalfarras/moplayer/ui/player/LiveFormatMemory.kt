package com.moalfarras.moplayer.ui.player

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID
import com.moalfarras.moplayer.domain.model.MediaItem

private const val MAX_CHANNELS = 256
private const val KEEP_MS = 14L * 24 * 60 * 60 * 1000

// Only an opaque channel key and a signed timestamp (positive HLS, negative TS) persist.
// Never replay a previous request: the provider may have rotated its token, host or headers.
internal fun formatKey(serverId: Long, id: String): String =
    UUID.nameUUIDFromBytes("$serverId:$id".toByteArray()).toString()

internal fun learnedRequest(original: StreamRequest, stamp: Long, now: Long): StreamRequest? {
    if (stamp == 0L || stamp == Long.MIN_VALUE || now - kotlin.math.abs(stamp) !in 0L..KEEP_MS) return null
    val alternate = alternateLiveFormatRequest(original) ?: return null
    return alternate.takeIf { it.uri.hasLiveTsHint() == (stamp < 0L) }
}

internal object LiveFormatMemory {
    private val saved = LinkedHashMap<String, Long>()
    private var preferences: SharedPreferences? = null

    /** Warm the small, private cache on IO during startup. */
    fun load(context: Context) {
        val prefs = context.getSharedPreferences("live_format_v1", Context.MODE_PRIVATE)
        val rows = prefs.all.mapNotNull { (key, value) -> (value as? Long)?.let { key to it } }
            .sortedBy { kotlin.math.abs(it.second) }
        synchronized(this) {
            if (preferences != null) return
            rows.takeLast(MAX_CHANNELS).forEach { (key, stamp) -> saved.putIfAbsent(key, stamp) }
            preferences = prefs
        }
    }

    @Synchronized
    fun get(item: MediaItem, original: StreamRequest): StreamRequest? =
        learnedRequest(original, saved[formatKey(item.serverId, item.id)] ?: 0L, System.currentTimeMillis())

    @Synchronized
    fun confirm(item: MediaItem, original: StreamRequest, changed: StreamRequest?) {
        val key = formatKey(item.serverId, item.id)
        val old = saved[key]
        if (changed == null && old == null) return
        val editor = preferences?.edit()
        if (changed == null) {
            saved.remove(key)
            editor?.remove(key)
        } else {
            if (alternateLiveFormatRequest(original)?.uri != changed.uri) return
            val now = System.currentTimeMillis()
            val stamp = if (changed.uri.hasLiveTsHint()) -now else now
            saved.remove(key)
            saved[key] = stamp
            editor?.putLong(key, stamp)
            while (saved.size > MAX_CHANNELS) {
                val evicted = saved.keys.first()
                saved.remove(evicted)
                editor?.remove(evicted)
            }
        }
        editor?.apply()
    }
}
