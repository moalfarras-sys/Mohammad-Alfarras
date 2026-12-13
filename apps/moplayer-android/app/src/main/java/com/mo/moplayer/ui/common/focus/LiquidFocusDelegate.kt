package com.mo.moplayer.ui.common.focus

import android.animation.ValueAnimator
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import com.mo.moplayer.ui.common.design.LiquidGlassTokens
import com.mo.moplayer.util.DevicePerformance

object LiquidFocusDelegate {

    fun applyCardFocus(
        target: View,
        focusGlow: View? = null,
        focusRing: View? = null,
        focusedElevation: Float = LiquidGlassTokens.FOCUS_ELEVATION_FOCUSED,
        restingElevation: Float = LiquidGlassTokens.FOCUS_ELEVATION_REST
    ) {
        target.setOnFocusChangeListener { _, hasFocus ->
            animateCardFocus(target, hasFocus, focusGlow, focusRing, focusedElevation, restingElevation)
        }
    }

    fun animateButtonFocus(target: View, hasFocus: Boolean) {
        if (DevicePerformance.isLow(target.context)) return
        val scale = if (hasFocus) LiquidGlassTokens.BUTTON_FOCUS_SCALE else 1f
        val duration = if (hasFocus) {
            LiquidGlassTokens.FOCUS_IN_DURATION_MS
        } else {
            LiquidGlassTokens.FOCUS_OUT_DURATION_MS
        }

        target.animate().cancel()
        target.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(duration)
            .setInterpolator(LiquidGlassTokens.SPRING_INTERPOLATOR)
            .start()
    }

    fun animateDockFocus(target: View, hasFocus: Boolean) {
        if (DevicePerformance.isLow(target.context)) return
        val scale = if (hasFocus) LiquidGlassTokens.DOCK_FOCUS_SCALE else 1f
        val ty = if (hasFocus) -3f else 0f
        val duration = if (hasFocus) {
            LiquidGlassTokens.FOCUS_IN_DURATION_MS
        } else {
            LiquidGlassTokens.FOCUS_OUT_DURATION_MS
        }

        target.animate().cancel()
        target.animate()
            .scaleX(scale)
            .scaleY(scale)
            .translationY(ty)
            .setDuration(duration)
            .setInterpolator(LiquidGlassTokens.SPRING_INTERPOLATOR)
            .start()
    }

    fun animateCardFocus(
        target: View,
        hasFocus: Boolean,
        focusGlow: View? = null,
        focusRing: View? = null,
        focusedElevation: Float = LiquidGlassTokens.FOCUS_ELEVATION_FOCUSED,
        restingElevation: Float = LiquidGlassTokens.FOCUS_ELEVATION_REST,
        translationYFocused: Float = LiquidGlassTokens.TRANSLATION_Y_FOCUSED,
        focusedScale: Float = LiquidGlassTokens.FOCUS_SCALE
    ) {
        if (DevicePerformance.isLow(target.context)) {
            focusGlow?.alpha = 0f
            focusRing?.alpha = if (hasFocus) 1f else 0f
            ViewCompat.setElevation(target, 0f)
            return
        }
        val scale = if (hasFocus) focusedScale else 1f
        val ty = if (hasFocus) translationYFocused else 0f
        val duration = if (hasFocus) {
            LiquidGlassTokens.FOCUS_IN_DURATION_MS
        } else {
            LiquidGlassTokens.FOCUS_OUT_DURATION_MS
        }
        val interpolator = if (hasFocus) LiquidGlassTokens.SPRING_INTERPOLATOR else LiquidGlassTokens.FOCUS_INTERPOLATOR

        // A single ViewPropertyAnimator replaces three ObjectAnimators and prevents
        // queued focus animations during rapid D-pad navigation.
        target.animate().cancel()
        if (hasFocus && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())) {
            val (ry, rx) = FocusMotion.entryTilt(6f)
            if (ry != 0f || rx != 0f) {
                target.cameraDistance = 9_000f * target.resources.displayMetrics.density
                target.rotationY = ry
                target.rotationX = rx
            }
        }
        target.animate()
            .scaleX(scale)
            .scaleY(scale)
            .translationY(ty)
            .rotationY(0f)
            .rotationX(0f)
            .setDuration(duration)
            .setInterpolator(interpolator)
            .start()

        ViewCompat.setElevation(target, if (hasFocus) focusedElevation else restingElevation)

        val glowDuration = if (hasFocus) 160L else 200L
        focusGlow?.animate()?.cancel()
        focusGlow?.animate()
            ?.alpha(
                if (hasFocus) LiquidGlassTokens.GLOW_ALPHA_FOCUSED else LiquidGlassTokens.GLOW_ALPHA_REST
            )
            ?.setDuration(glowDuration)
            ?.start()
        focusRing?.animate()?.cancel()
        focusRing?.animate()
            ?.alpha(if (hasFocus) LiquidGlassTokens.GLOW_ALPHA_FOCUSED else LiquidGlassTokens.GLOW_ALPHA_REST)
            ?.setDuration(glowDuration)
            ?.start()
    }
}
