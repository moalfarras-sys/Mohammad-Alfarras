package com.mo.moplayer

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.ui.settings.SettingsActivity
import com.mo.moplayer.ui.weather.WeatherDetailsOverlay
import org.junit.Assert.assertTrue
import com.mo.moplayer.ui.widgets.weather.FullScreenWeatherOverlay
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WeatherOverlayLifecycleTest {
    @Test fun forecastsKeepTheSelectedDayAndFocusAcrossRefresh() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val overlay = WeatherDetailsOverlay(activity)
                root.addView(overlay)
                val days = (0 until 5).map {
                    WeatherService.DailyForecast(1700000000000L + it * 86400000L, 19, 8, "Day $it", 1003, "")
                }
                val data = WeatherService.WeatherData(
                    15, 14, "Cloudy", 1003, "", "Test", 70, 5.0, 90, 8.0, 0.0, 60, true,
                    1700000000000L, forecast = days
                )
                try {
                    overlay.show(data)
                    val strip = overlay.findViewById<ViewGroup>(R.id.forecastStripContainer)
                    val summary = overlay.findViewById<TextView>(R.id.forecastSummary)
                    val day = strip.getChildAt(2)
                    assertTrue(day.requestFocusFromTouch())
                    assertTrue(summary.text.contains("Day 2"))
                    overlay.update(data.copy(temperature = 16))
                    assertTrue(day.hasFocus() && day.isSelected)
                    overlay.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                    assertTrue(overlay.findViewById<View>(R.id.btnWeatherDetailsClose).hasFocus())
                    overlay.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
                    assertTrue(day.hasFocus())
                    overlay.update(data.copy(forecast = emptyList()))
                    assertFalse(summary.isShown)
                    assertTrue(overlay.findViewById<View>(R.id.btnWeatherDetailsClose).hasFocus())
                } finally {
                    root.removeView(overlay)
                }
            }
        }
    }

    @Test fun offReducedAndHiddenWeatherCannotRestartItsFrameLoop() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val overlay = FullScreenWeatherOverlay(activity)
                root.addView(overlay, ViewGroup.LayoutParams(240, 135))
                val running = FullScreenWeatherOverlay::class.java.getDeclaredField("animationRunning").apply { isAccessible = true }
                try {
                    overlay.setEffectSettings(WeatherService.EFFECT_QUALITY_OFF, false, false)
                    repeat(3) { overlay.startAnimation() }
                    assertFalse("Quality OFF kept posting frames", running.getBoolean(overlay))
                    overlay.setEffectSettings(WeatherService.EFFECT_QUALITY_LOW, true, false)
                    overlay.startAnimation()
                    assertFalse("Reduced motion kept posting frames", running.getBoolean(overlay))
                    overlay.visibility = View.GONE
                    overlay.setEffectSettings(WeatherService.EFFECT_QUALITY_LOW, false, false)
                    overlay.startAnimation()
                    assertFalse("Hidden overlay restarted", running.getBoolean(overlay))
                } finally { root.removeView(overlay) }
                assertFalse("Detached overlay kept posting frames", running.getBoolean(overlay))
            }
        }
    }
}
