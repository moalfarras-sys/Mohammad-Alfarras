package com.mo.moplayer.ui.activation

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.mo.moplayer.BuildConfig
import com.mo.moplayer.R
import com.mo.moplayer.databinding.ActivityDeviceActivationBinding
import com.mo.moplayer.ui.common.BaseThemedActivity
import com.mo.moplayer.ui.common.focus.LiquidFocusDelegate
import com.mo.moplayer.ui.login.LoginActivity
import com.mo.moplayer.ui.widgets.AnimatedBackground
import com.mo.moplayer.util.DevicePerformance
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.EnumMap
import java.util.Locale

@AndroidEntryPoint
class DeviceActivationActivity : BaseThemedActivity() {
    private lateinit var binding: ActivityDeviceActivationBinding
    private lateinit var deviceCode: String
    private val activationBaseUrl = BuildConfig.WEB_API_BASE_URL.trimEnd('/')
    private val activationPrefs by lazy { getSharedPreferences("activation", MODE_PRIVATE) }
    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            checkActivationStatus(scheduleNext = true)
        }
    }
    private val createRetryRunnable = Runnable { createActivationCode() }
    private var createAttempts = 0
    private var createInFlight = false
    private var isActivated = false
    private val codePattern = Regex("^MO-[A-HJ-NP-RT-Z2-46789]{4}$")

    /** True only for a code the website actually registered (never a locally invented one). */
    private fun hasServerCode(): Boolean = ::deviceCode.isInitialized && deviceCode.matches(codePattern)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceActivationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val allowAnimation = DevicePerformance.allowAnimatedBackground(this)
        binding.activationBackground.setParticleColor(0xFF8CE9FD.toInt())
        binding.activationBackground.setTvOptimizationMode(true)
        binding.activationBackground.setCinematicMode(allowAnimation)
        binding.activationBackground.setAnimationEnabled(allowAnimation)

        binding.tvActivationStatus.setText(R.string.activation_creating)
        binding.tvActivationBody.setText(R.string.activation_creating_body)
        setAddSourceEnabled(false)
        createActivationCode()

        binding.btnCheckStatus.setOnClickListener {
            if (hasServerCode()) checkActivationStatus(scheduleNext = false) else createActivationCode()
        }
        binding.btnAddSource.setOnClickListener {
            if (activationPrefs.getString("activation_status", null) == "activated") {
                openAddSource(finishOnly = false)
            } else {
                Toast.makeText(this, R.string.activation_pending, Toast.LENGTH_SHORT).show()
                binding.btnCheckStatus.requestFocus()
            }
        }
        // The QR screen can also open from a touch-mode login or return from a browser.
        binding.btnCheckStatus.isFocusableInTouchMode = true
        addRemoteFeedback(binding.btnCheckStatus)
        addRemoteFeedback(binding.btnAddSource)
        binding.btnCheckStatus.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::binding.isInitialized) restoreMissingFocus()
    }

    private fun restoreMissingFocus() {
        binding.btnCheckStatus.post {
            if (!isFinishing && !isDestroyed && hasWindowFocus() && currentFocus == null &&
                binding.btnCheckStatus.isShown
            ) {
                binding.btnCheckStatus.requestFocus()
            }
        }
    }

    override fun getAnimatedBackground(): AnimatedBackground = binding.activationBackground

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        if (color != 0) {
            binding.activationBackground.setParticleColor(color)
        }
        val statusColor = if (ColorUtils.calculateLuminance(color) < 0.25) {
            0xFF8CE9FD.toInt()
        } else {
            color
        }
        binding.tvActivationStatus.setTextColor(statusColor)
    }

    private fun addRemoteFeedback(view: View) {
        view.setOnFocusChangeListener { focusedView, hasFocus ->
            LiquidFocusDelegate.animateButtonFocus(focusedView, hasFocus)
        }
    }

    private fun setAddSourceEnabled(enabled: Boolean) {
        if (!enabled && binding.btnAddSource.hasFocus()) binding.btnCheckStatus.requestFocus()
        binding.btnAddSource.isEnabled = enabled
        binding.btnAddSource.isFocusable = enabled
        binding.btnAddSource.alpha = if (enabled) 1f else 0.45f
        if (hasWindowFocus() && currentFocus == null) restoreMissingFocus()
    }

    private fun createActivationCode() {
        if (createInFlight) return
        createInFlight = true
        isActivated = false
        deviceCode = ""
        binding.ivQrCode.setImageDrawable(null)
        binding.ivQrCode.visibility = View.INVISIBLE
        binding.qrLoading.visibility = View.VISIBLE
        binding.tvDeviceCode.setText(R.string.activation_code_placeholder)
        pollHandler.removeCallbacks(createRetryRunnable)
        pollHandler.removeCallbacks(pollRunnable)
        binding.tvActivationStatus.setText(R.string.activation_creating)
        binding.tvActivationBody.setText(R.string.activation_creating_body)
        lifecycleScope.launch {
            // A fresh pull token per QR session: a token that leaked with an old code can never
            // pull the source delivered for a new one.
            rotateSourcePullToken()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().apply {
                        put("publicDeviceId", getOrCreatePublicDeviceId())
                        put("deviceName", "MoPlayer Android TV")
                        put(
                            "deviceType",
                            if (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION) {
                                "android-tv"
                            } else {
                                "android"
                            }
                        )
                        put("platform", "android")
                        put("productSlug", "moplayer")
                        put("appVersion", BuildConfig.VERSION_NAME)
                        put("sourcePullToken", getOrCreateSourcePullToken())
                    }.toString()
                    postActivationJson("/api/app/activation/create", body).let { (code, responseText) ->
                        val json = JSONObject(responseText)
                        ActivationCreateResult(code, json.optString("code"), json.optString("expiresAt"))
                    }
                }.getOrElse { ActivationCreateResult(-1, "", "") }
            }

            createInFlight = false
            if (isFinishing || isDestroyed) return@launch
            if (result.code == 200 && result.deviceCode.matches(codePattern)) {
                createAttempts = 0
                deviceCode = result.deviceCode
                binding.tvDeviceCode.text = deviceCode
                val appLang = com.mo.moplayer.util.DisplayScale.language(this@DeviceActivationActivity)
                val language = when (appLang) {
                    com.mo.moplayer.util.DisplayScale.LANGUAGE_ARABIC -> "ar"
                    com.mo.moplayer.util.DisplayScale.LANGUAGE_ENGLISH -> "en"
                    else -> if (resources.configuration.locales[0].language == "ar") "ar" else "en"
                }
                val qrUrl = "$activationBaseUrl/$language/activate?product=moplayer&code=$deviceCode"
                val qr = withContext(Dispatchers.Default) { createQrBitmap(qrUrl, 640) }
                binding.ivQrCode.setImageBitmap(qr)
                binding.qrLoading.visibility = View.GONE
                binding.ivQrCode.visibility = View.VISIBLE
                binding.ivQrCode.alpha = 0f
                binding.ivQrCode.animate().alpha(1f).setDuration(160).start()
                activationPrefs.edit()
                    .putString("public_device_code", deviceCode)
                    .putLong("public_device_code_created_at", System.currentTimeMillis())
                    .putString("activation_status", "waiting")
                    .remove("source_delivery_done_at")
                    .apply()
                binding.tvActivationStatus.setText(R.string.activation_waiting)
                binding.tvActivationBody.text = getString(R.string.activation_waiting_body_runtime, deviceCode)
                setAddSourceEnabled(false)
                schedulePolling()
            } else {
                // Never show a code the website does not know: it could not be activated.
                binding.tvDeviceCode.text = getString(R.string.activation_code_placeholder)
                binding.qrLoading.visibility = View.GONE
                binding.ivQrCode.setImageResource(R.drawable.ic_live_tv)
                binding.ivQrCode.visibility = View.VISIBLE
                binding.ivQrCode.alpha = 0.48f
                binding.tvActivationStatus.setText(R.string.activation_service_unavailable)
                binding.tvActivationBody.setText(R.string.activation_service_unavailable_body)
                setAddSourceEnabled(false)
                scheduleCreateRetry()
            }
        }
    }

    /** Retries code creation with a growing delay (5 s, 10 s, 20 s, then every 30 s). */
    private fun scheduleCreateRetry() {
        createAttempts += 1
        val delayMs = when (createAttempts) {
            1 -> 5_000L
            2 -> 10_000L
            3 -> 20_000L
            else -> 30_000L
        }
        pollHandler.removeCallbacks(createRetryRunnable)
        pollHandler.postDelayed(createRetryRunnable, delayMs)
    }

    private data class ActivationCreateResult(val code: Int, val deviceCode: String, val expiresAt: String)

    private fun schedulePolling() {
        pollHandler.removeCallbacks(pollRunnable)
        pollHandler.postDelayed(pollRunnable, 4_000)
    }

    private fun checkActivationStatus(scheduleNext: Boolean) {
        if (!hasServerCode()) {
            createActivationCode()
            return
        }
        val requestedCode = deviceCode
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    getActivationJson("/api/app/activation/status?product=moplayer&code=$requestedCode").let { (code, response) ->
                        ActivationStatusResult(code, JSONObject(response).optString("status"))
                    }
                }.getOrDefault(ActivationStatusResult(-1, "error"))
            }

            if (requestedCode != deviceCode || isFinishing || isDestroyed) return@launch
            when (result.status) {
                "activated" -> {
                    handleActivated()
                }
                "pending", "waiting" -> {
                    activationPrefs.edit().putString("activation_status", "waiting").apply()
                    binding.tvActivationStatus.setText(R.string.activation_pending)
                    binding.tvActivationBody.text = getString(R.string.activation_waiting_body_runtime, deviceCode)
                    setAddSourceEnabled(false)
                    if (scheduleNext) schedulePolling()
                }
                "expired", "invalid" -> {
                    pollHandler.removeCallbacks(pollRunnable)
                    activationPrefs.edit().putString("activation_status", "expired").apply()
                    setAddSourceEnabled(false)
                    Toast.makeText(
                        this@DeviceActivationActivity,
                        R.string.activation_expired_renewing,
                        Toast.LENGTH_SHORT
                    ).show()
                    createActivationCode()
                }
                else -> {
                    binding.tvActivationStatus.setText(R.string.activation_backend_waiting)
                    binding.tvActivationBody.setText(R.string.activation_backend_waiting_body)
                    if (scheduleNext) schedulePolling()
                }
            }
        }
    }

    private data class ActivationStatusResult(val code: Int, val status: String)

    private fun postActivationJson(path: String, body: String): Pair<Int, String> {
        var lastError: Throwable? = null
        com.mo.moplayer.util.WebApiEndpoint.candidateUrls(path).forEach { urlString ->
            try {
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("content-type", "application/json")
                    setRequestProperty("accept", "application/json")
                }
                connection.outputStream.use { it.write(body.toByteArray()) }
                return readActivationResponse(connection)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Activation service unavailable")
    }

    private fun getActivationJson(path: String): Pair<Int, String> {
        var lastError: Throwable? = null
        com.mo.moplayer.util.WebApiEndpoint.candidateUrls(path).forEach { urlString ->
            try {
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    setRequestProperty("accept", "application/json")
                }
                return readActivationResponse(connection)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Activation service unavailable")
    }

    private fun readActivationResponse(connection: HttpURLConnection): Pair<Int, String> {
        return try {
            val code = connection.responseCode
            val response = if (code < 400) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            }
            if (code >= 500 || (code == 404 && !response.trimStart().startsWith("{"))) {
                throw java.io.IOException("HTTP $code")
            }
            code to response
        } finally {
            connection.disconnect()
        }
    }

    private fun handleActivated() {
        isActivated = true
        pollHandler.removeCallbacks(pollRunnable)
        activationPrefs.edit()
            .putString("activation_status", "activated")
            .putString("activated_device_code", deviceCode)
            .putLong("activated_at", System.currentTimeMillis())
            .remove("source_delivery_done_at")
            .apply()

        binding.tvActivationStatus.setText(R.string.activation_activated)
        binding.tvActivationBody.setText(R.string.activation_activated_body)
        setAddSourceEnabled(true)
        binding.btnAddSource.requestFocus()

        pollHandler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                openAddSource(finishOnly = false)
            }
        }, 1200)
    }

    private fun openAddSource(finishOnly: Boolean) {
        if (finishOnly) {
            finish()
            return
        }
        val intent = Intent(this, LoginActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(LoginActivity.EXTRA_ACTIVATION_COMPLETED, true)
        }
        startActivity(intent)
        finish()
    }

    private fun getOrCreatePublicDeviceId(): String {
        activationPrefs.getString("public_device_id", null)?.let { return it }

        val androidId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        val seed = "${packageName}:${androidId}:${System.currentTimeMillis()}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(seed.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .uppercase(Locale.US)
        val id = "MO-D-${digest.substring(0, 6)}-${digest.substring(6, 12)}-${digest.substring(12, 18)}"
        activationPrefs.edit().putString("public_device_id", id).apply()
        return id
    }

    private suspend fun rotateSourcePullToken() = withContext(Dispatchers.IO) {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        activationPrefs.edit().putString("source_pull_token", token).commit()
    }

    private fun getOrCreateSourcePullToken(): String {
        activationPrefs.getString("source_pull_token", null)?.let { existing ->
            if (existing.length >= 32) return existing
        }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        activationPrefs.edit().putString("source_pull_token", token).apply()
        return token
    }

    private fun createQrBitmap(value: String, size: Int): Bitmap {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.MARGIN, 4)
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
        }
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val row = y * size
            for (x in 0 until size) {
                pixels[row + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    override fun onStart() {
        super.onStart()
        if (!isActivated && !createInFlight) {
            if (hasServerCode()) {
                schedulePolling()
            } else if (::binding.isInitialized) {
                createActivationCode()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        pollHandler.removeCallbacks(pollRunnable)
        pollHandler.removeCallbacks(createRetryRunnable)
    }

    override fun onDestroy() {
        pollHandler.removeCallbacks(pollRunnable)
        pollHandler.removeCallbacks(createRetryRunnable)
        super.onDestroy()
    }
}
