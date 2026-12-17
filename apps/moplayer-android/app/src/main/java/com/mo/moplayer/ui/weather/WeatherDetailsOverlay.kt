package com.mo.moplayer.ui.weather

import android.content.Context
import android.view.View
import android.text.format.DateUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import com.mo.moplayer.R
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.ui.common.BaseThemedActivity
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.ui.common.design.ClassicControlStyle
import com.mo.moplayer.util.FocusStyleHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class WeatherDetailsOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var inflated = false
    private var selectedDay: Long? = null
    private lateinit var summary: TextView
    private lateinit var controls: ClassicControlStyle
    private val actions get() = listOf(btnChangeCity, btnRefresh, btnClose)
    private lateinit var ivIcon: ImageView
    private lateinit var tvCity: TextView
    private lateinit var tvCondition: TextView
    private lateinit var tvTemp: TextView
    private lateinit var tvHighLow: TextView
    private lateinit var tvFeelsLike: TextView
    private lateinit var tvHumidity: TextView
    private lateinit var tvWind: TextView
    private lateinit var tvGust: TextView
    private lateinit var tvPrecip: TextView
    private lateinit var tvCloud: TextView
    private lateinit var tvSun: TextView
    private lateinit var forecastStripContainer: LinearLayout
    private lateinit var tvUpdated: TextView
    private lateinit var tvCredit: TextView
    private lateinit var btnChangeCity: Button
    private lateinit var btnRefresh: Button
    private lateinit var btnClose: Button

    private var onDismiss: (() -> Unit)? = null
    private var onChangeCity: (() -> Unit)? = null
    private var onRefresh: (() -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        visibility = GONE
        alpha = 0f
    }

    private fun ensureInflated() {
        if (inflated) return
        inflated = true
        LayoutInflater.from(context).inflate(R.layout.overlay_weather_details, this, true)

        summary = findViewById(R.id.forecastSummary)
        ivIcon = findViewById(R.id.ivWeatherDetailsIcon)
        tvCity = findViewById(R.id.tvWeatherDetailsCity)
        tvCondition = findViewById(R.id.tvWeatherDetailsCondition)
        tvTemp = findViewById(R.id.tvWeatherDetailsTemp)
        tvHighLow = findViewById(R.id.tvWeatherDetailsHighLow)
        tvFeelsLike = findViewById(R.id.tvWeatherDetailsFeelsLike)
        tvHumidity = findViewById(R.id.tvWeatherDetailsHumidity)
        tvWind = findViewById(R.id.tvWeatherDetailsWind)
        tvGust = findViewById(R.id.tvWeatherDetailsGust)
        tvPrecip = findViewById(R.id.tvWeatherDetailsPrecip)
        tvCloud = findViewById(R.id.tvWeatherDetailsCloud)
        tvSun = findViewById(R.id.tvWeatherDetailsSun)
        forecastStripContainer = findViewById(R.id.forecastStripContainer)
        tvUpdated = findViewById(R.id.tvWeatherDetailsUpdated)
        tvCredit = findViewById(R.id.tvWeatherDetailsCredit)
        btnChangeCity = findViewById(R.id.btnWeatherDetailsChangeCity)
        btnRefresh = findViewById(R.id.btnWeatherDetailsRefresh)
        btnClose = findViewById(R.id.btnWeatherDetailsClose)

        setOnClickListener { hide() }
        btnClose.setOnClickListener { hide() }
        btnChangeCity.setOnClickListener { onChangeCity?.invoke() }
        btnRefresh.setOnClickListener { onRefresh?.invoke() }

    }

    private fun open() {
        ensureInflated()
        if (isVisible) return
        val theme = (context as? BaseThemedActivity)?.themeManager
        val accent = theme?.currentAccentColor?.value ?: ContextCompat.getColor(context, R.color.liquid_accent_primary)
        val look = theme?.appearance?.value ?: ClassicAppearance.LIVING
        controls = ClassicControlStyle(look, accent)
        val card = findViewById<View>(R.id.weatherDetailsCard)
        val h = card.paddingLeft
        val v = card.paddingTop
        card.background = FocusStyleHelper.createPanelSurface(context, accent, look).apply {
            // Keep the forecast readable over busy artwork and the running clock.
            colors = intArrayOf(look.surface, look.background)
        }
        card.setPadding(h, v, h, v)
        actions.forEach { controls.applyTo(it) }
        selectedDay = null
        visibility = VISIBLE
        alpha = 0f
        animate().alpha(1f).setDuration(160).start()
        // A touch on Home may leave focus behind the sheet until the first D-pad event.
        // Leave touch mode here so the first arrow operates on the forecast.
        btnClose.requestFocusFromTouch()
        findViewById<View>(R.id.weatherDetailsScroll).scrollTo(0, 0)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!inflated || !isVisible) return super.dispatchKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) hide()
            return true
        }
        val count = if (forecastStripContainer.isVisible) forecastStripContainer.childCount else 0
        val current = findFocus()
        val day = forecastStripContainer.indexOfChild(current)
        val buttons = actions
        val action = buttons.indexOf(current)
        val target = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val right = event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                val delta = if (right != (layoutDirection == LAYOUT_DIRECTION_RTL)) 1 else -1
                if (day >= 0) forecastStripContainer.getChildAt(day + delta) else buttons.getOrNull(action + delta)
            }
            KeyEvent.KEYCODE_DPAD_UP -> if (day < 0 && count > 0) {
                val selected = (0 until count).firstOrNull { forecastStripContainer.getChildAt(it).isSelected }
                forecastStripContainer.getChildAt(selected ?: 0)
            } else null
            KeyEvent.KEYCODE_DPAD_DOWN -> if (day >= 0) btnClose else null
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) target?.requestFocus()
        return true
    }

    fun setOnDismissListener(listener: (() -> Unit)?) {
        onDismiss = listener
    }

    fun setOnChangeCityListener(listener: (() -> Unit)?) {
        onChangeCity = listener
    }

    fun setOnRefreshListener(listener: (() -> Unit)?) {
        onRefresh = listener
    }

    fun showLoading() {
        open()
        summary.isVisible = false
        ivIcon.setImageDrawable(null)
        tvCity.text = context.getString(R.string.loading)
        tvCondition.text = ""
        tvTemp.text = "--°"
        tvHighLow.isVisible = false
        tvFeelsLike.text = ""
        tvHumidity.text = ""
        tvWind.text = ""
        tvGust.text = ""
        tvPrecip.text = ""
        tvCloud.text = ""
        tvSun.isVisible = false
        forecastStripContainer.isVisible = false
        tvUpdated.text = ""
        tvCredit.isVisible = false
    }

    fun showError(message: String) {
        showLoading()
        tvCity.text = context.getString(R.string.weather_city_unavailable)
        tvCondition.text = message
        tvTemp.text = "--°"
        tvHighLow.isVisible = false
        tvSun.isVisible = false
        forecastStripContainer.isVisible = false
        if (!hasFocus()) btnRefresh.requestFocus()
    }

    fun show(data: WeatherService.WeatherData) {
        open()
        update(data)
    }

    fun update(data: WeatherService.WeatherData) {
        if (!inflated || !isVisible) return
        tvCity.text = data.regionLabel.ifBlank { data.cityName }
            .ifBlank { context.getString(R.string.weather_city_unavailable) }
        tvCondition.text = data.condition
        tvTemp.text = String.format(Locale.ROOT, "%d°", data.temperature)
        ivIcon.setImageResource(resolveWeatherIcon(data.conditionCode, data.isDay))

        if (data.tempMax != null && data.tempMin != null) {
            tvHighLow.isVisible = true
            tvHighLow.text = context.getString(
                R.string.weather_details_high_low_format,
                data.tempMax,
                data.tempMin
            )
        } else {
            tvHighLow.isVisible = false
        }

        tvFeelsLike.text = context.getString(R.string.weather_details_feels_like_format, data.feelsLike)
        tvHumidity.text = context.getString(R.string.weather_details_humidity_format, data.humidity)
        tvWind.text = context.getString(R.string.weather_details_wind_format, data.windSpeed, data.windDegree)
        tvGust.text = context.getString(R.string.weather_details_gust_format, data.gustSpeed)
        tvPrecip.text = context.getString(R.string.weather_details_precip_format, data.precipMm)
        tvCloud.text = context.getString(R.string.weather_details_cloud_format, data.cloud)

        if (data.sunriseEpochMs != null && data.sunsetEpochMs != null) {
            val timeFmt = SimpleDateFormat("HH:mm", Locale.ROOT).apply {
                if (data.timezone.isNotBlank()) {
                    timeZone = TimeZone.getTimeZone(data.timezone)
                }
            }
            tvSun.isVisible = true
            tvSun.text = context.getString(
                R.string.weather_details_sun_format,
                timeFmt.format(Date(data.sunriseEpochMs)),
                timeFmt.format(Date(data.sunsetEpochMs))
            )
        } else {
            tvSun.isVisible = false
        }

        renderForecast(data.forecast, data.timezone)

        val updatedRel = formatRelativeUpdateTime(data.lastUpdatedEpochMs)
        tvUpdated.text = if (updatedRel.isNotEmpty()) {
            context.getString(R.string.weather_details_updated_format, updatedRel)
        } else ""

        if (!data.providerCredit.isNullOrBlank()) {
            tvCredit.isVisible = true
            tvCredit.text = data.providerCredit
        } else {
            tvCredit.isVisible = false
        }
    }

    private fun renderForecast(forecast: List<WeatherService.DailyForecast>, timeZoneId: String) {
        val restoreDay = forecastStripContainer.hasFocus()
        summary.isVisible = forecast.isNotEmpty()
        if (forecast.isEmpty() && restoreDay) btnClose.requestFocus()
        if (forecast.isEmpty()) {
            forecastStripContainer.isVisible = false
            return
        }
        forecastStripContainer.isVisible = true
        val localizedConfig = DisplayScale.localized(context).resources.configuration
        val displayLocale = if (localizedConfig.locales.size() > 0) localizedConfig.locales[0] else Locale.getDefault()
        val dayFormat = SimpleDateFormat("EEE", displayLocale).apply {
            if (timeZoneId.isNotBlank()) {
                timeZone = TimeZone.getTimeZone(timeZoneId)
            }
        }
        val boldFont = ResourcesCompat.getFont(context, R.font.ui_body_bold)
        val density = resources.displayMetrics.density
        val pad = (6 * density).toInt()
        val gap = (6 * density).toInt()

        val fullDate = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, displayLocale)
        fullDate.timeZone = dayFormat.timeZone
        val days = forecast.take(5)
        val active = days.indexOfFirst { it.dateEpoch == selectedDay }.coerceAtLeast(0)
        while (forecastStripContainer.childCount > days.size) {
            forecastStripContainer.removeViewAt(forecastStripContainer.childCount - 1)
        }
        days.forEachIndexed { index, day ->
            // Reuse attached tiles so a background refresh never detaches the remote cursor.
            val tile = forecastStripContainer.getChildAt(index) as? LinearLayout ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                controls.applyTo(this)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = gap
                }
                forecastStripContainer.addView(this)
            }
            tile.removeAllViews()
            val tvDay = TextView(context).apply {
                text = if (day.dateEpoch > 0L) dayFormat.format(Date(day.dateEpoch)) else ""
                isDuplicateParentStateEnabled = true
                controls.foreground(this)
                textSize = 11f
                if (boldFont != null) typeface = boldFont
                gravity = Gravity.CENTER
            }
            val iv = ImageView(context).apply {
                isDuplicateParentStateEnabled = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(0xff254462.toInt())
                    })
                }
                setImageResource(resolveWeatherIcon(day.conditionCode, isDay = true))
                layoutParams = LinearLayout.LayoutParams((22 * density).toInt(), (22 * density).toInt()).apply {
                    topMargin = (4 * density).toInt()
                    bottomMargin = (4 * density).toInt()
                }
            }
            val tvTemps = TextView(context).apply {
                text = String.format(Locale.ROOT, "%d° / %d°", day.maxTemp, day.minTemp)
                isDuplicateParentStateEnabled = true
                controls.foreground(this)
                textSize = 11f
                gravity = Gravity.CENTER
            }

            tile.addView(tvDay)
            tile.addView(iv)
            tile.addView(tvTemps)
            val date = if (day.dateEpoch > 0) fullDate.format(Date(day.dateEpoch)) else ""
            val range = context.getString(R.string.weather_details_high_low_format, day.maxTemp, day.minTemp)
            val details = listOf(date, day.conditionText, range).filter(String::isNotBlank).joinToString("  •  ")
            tile.contentDescription = details
            fun select() {
                selectedDay = day.dateEpoch
                summary.text = details
                for (i in 0 until forecastStripContainer.childCount) {
                    forecastStripContainer.getChildAt(i).isSelected = i == index
                }
            }
            tile.isSelected = index == active
            if (index == active) select()
            tile.setOnClickListener { select() }
            tile.setOnFocusChangeListener { _, focused -> if (focused) select() }
        }
        if (restoreDay) forecastStripContainer.getChildAt(active).requestFocus()
    }

    private fun resolveWeatherIcon(conditionCode: Int, isDay: Boolean): Int {
        return when (conditionCode) {
            1000 -> if (isDay) R.drawable.ic_weather_sunny else R.drawable.ic_weather_clear_night
            1003 -> R.drawable.ic_weather_partly_cloudy
            1006, 1009 -> R.drawable.ic_weather_cloudy
            1030, 1135, 1147 -> R.drawable.ic_weather_foggy
            1087, 1273, 1276, 1279, 1282 -> R.drawable.ic_weather_thunderstorm
            1066, 1069, 1072, 1114, 1117, 1204, 1207, 1210, 1213, 1216, 1219, 1222, 1225,
            1237, 1255, 1258, 1261, 1264 -> R.drawable.ic_weather_snow
            else -> R.drawable.ic_weather_rainy
        }
    }

    fun hide() {
        if (!isVisible) return
        animate()
            .alpha(0f)
            .setDuration(160)
            .withEndAction {
                visibility = GONE
                onDismiss?.invoke()
            }
            .start()
    }

    private fun formatRelativeUpdateTime(updatedAtEpochMs: Long): CharSequence {
        if (updatedAtEpochMs <= 0L) return ""
        return DateUtils.getRelativeTimeSpanString(
            updatedAtEpochMs,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        )
    }
}
