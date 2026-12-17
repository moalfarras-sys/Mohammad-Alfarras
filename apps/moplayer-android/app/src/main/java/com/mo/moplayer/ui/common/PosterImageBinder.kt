package com.mo.moplayer.ui.common

import android.view.View
import android.widget.ImageView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.GlideHelper
import kotlin.math.roundToInt

/** One image owner per card. Metadata and adapter-position changes keep the current cover. */
internal class PosterImageBinder(private val image: ImageView) {
    private var hasBinding = false
    private var itemId: String? = null
    private var url: String? = null
    private var requestedWidth = 0
    private var requestedHeight = 0
    private val lowTier = DevicePerformance.isLow(image.context)
    private val maximumWidth = if (lowTier) 320 else 640
    private val loadSettledPoster = Runnable { if (image.isAttachedToWindow) loadAtCurrentSize() }

    init {
        if (lowTier) {
            image.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = scheduleLoad()
                override fun onViewDetachedFromWindow(v: View) {
                    v.removeCallbacks(loadSettledPoster)
                }
            })
        }
        image.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) scheduleLoad()
        }
    }

    private var placeholder: android.graphics.drawable.Drawable? = null

    /** [title] picks the branded cover shown while loading and when the provider has no artwork. */
    fun bind(id: String?, posterUrl: String?, title: String? = null) {
        if (hasBinding && itemId == id && url == posterUrl) return
        clearRequest()
        hasBinding = true
        itemId = id
        url = posterUrl
        requestedWidth = 0; requestedHeight = 0
        placeholder = PosterPlaceholderDrawable(title)
        image.setImageDrawable(placeholder)
        scheduleLoad()
    }

    private fun scheduleLoad() {
        if (!lowTier) {
            loadAtCurrentSize()
            return
        }
        // Off-screen prefetch and short-lived rows should not queue expensive decodes.
        image.removeCallbacks(loadSettledPoster)
        if (hasBinding && !url.isNullOrBlank() && image.isAttachedToWindow) {
            image.postDelayed(loadSettledPoster, 160L)
        }
    }

    private fun loadAtCurrentSize() {
        val source = url?.takeIf { it.isNotBlank() } ?: return
        if (!hasBinding || image.width <= 0 || image.height <= 0 || !GlideHelper.isValidContextForGlide(image.context)) return
        val width = image.width.coerceAtMost(maximumWidth)
        val height = (width.toFloat() * image.height / image.width).roundToInt().coerceIn(1, maximumWidth * 3 / 2)
        if (width == requestedWidth && height == requestedHeight) return
        requestedWidth = width; requestedHeight = height
        // Glide's view target cancels the previous owner; no position-based callback can
        // discard a valid cover merely because the same movie moved in a refreshed list.
        Glide.with(image.context).asBitmap().load(source)
            .override(width, height).centerCrop().dontAnimate()
            .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
            .placeholder(placeholder).error(placeholder)
            .into(image)
    }

    fun clear() {
        hasBinding = false
        itemId = null; url = null
        clearRequest()
        image.setImageDrawable(null)
    }

    private fun clearRequest() {
        image.removeCallbacks(loadSettledPoster)
        if (requestedWidth == 0) return
        requestedWidth = 0
        requestedHeight = 0
        // Clearing remains safe after the holder's Activity has been destroyed.
        Glide.with(image.context.applicationContext).clear(image)
    }
}
