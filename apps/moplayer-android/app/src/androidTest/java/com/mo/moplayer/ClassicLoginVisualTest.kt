package com.mo.moplayer

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import org.junit.Assert.assertEquals
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.ui.living.sky.LivingSkyView
import com.mo.moplayer.ui.living.sky.SkyConditions
import com.mo.moplayer.ui.living.sky.SkyLayer
import com.mo.moplayer.ui.living.sky.SkyQuality
import com.mo.moplayer.ui.login.LoginActivity
import com.mo.moplayer.util.DisplayScale
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The cinematic entry keeps a focused source choice and paints the Living Sky behind it. */
@RunWith(AndroidJUnit4::class)
class ClassicLoginVisualTest {
    @Test fun loginShowsLivingSkyAndKeepsRemoteFocus() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val previousLanguage = DisplayScale.language(context)
        instrumentation.setInTouchMode(false)
        try {
            for (language in listOf("en", "ar")) {
                DisplayScale.setLanguage(context, language)
                val intent = Intent(context, LoginActivity::class.java)
                    .putExtra("add_new_server", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ActivityScenario.launch<LoginActivity>(intent).use { scenario ->
                    SystemClock.sleep(3_500)
                    scenario.onActivity { activity ->
                        assertNotNull("Login lost remote focus", activity.currentFocus)
                        val sky = activity.findViewById<LivingSkyView>(R.id.loginSky)
                        assertTrue("Living sky is not painted behind Login", sky.isShown || !activity.findViewById<View>(R.id.weatherWidget).isShown)
                    }
                    capture(context, args, "login-$language-live")
                    val now = System.currentTimeMillis()
                    val hour = 3_600_000L
                    val scenes = listOf(
                        "sunset" to SkyConditions(WeatherService.WeatherCategory.CLEAR, true, now, now - 10 * hour, now + 25 * 60_000L, "UTC", 10.0, 250, cloud = 30),
                        "rain" to SkyConditions(WeatherService.WeatherCategory.RAINY, true, now, now - 5 * hour, now + 5 * hour, "UTC", 18.0, 250, 4.0, 90, 92)
                    )
                    // Forced high-quality sky scenes are visual QA only; CI emulators render in
                    // software and can drop the device under that load.
                    val visualQa = args.getString("screenshots") == "true"
                    if (visualQa && language == "en") for ((name, conditions) in scenes) {
                        scenario.onActivity { activity ->
                            val sky = activity.findViewById<LivingSkyView>(R.id.loginSky)
                            sky.visibility = View.VISIBLE
                            sky.setRendering(SkyLayer.FULL, SkyQuality.HIGH, lightning = false)
                            sky.setConditions(conditions)
                            if (name == "rain") sky.triggerWiper()
                        }
                        SystemClock.sleep(2_600)
                        capture(context, args, "login-$language-$name")
                    }
                }
            }
            // QR activation shares the entry design; capture it in both languages (visual QA).
            if (args.getString("screenshots") == "true") for (language in listOf("en", "ar")) {
                DisplayScale.setLanguage(context, language)
                val activation = Intent(context, com.mo.moplayer.ui.activation.DeviceActivationActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ActivityScenario.launch<com.mo.moplayer.ui.activation.DeviceActivationActivity>(activation).use { scenario ->
                    SystemClock.sleep(6_000)
                    // Activation talks to the website; on offline CI emulators it may close
                    // itself, so only a screen that is still showing must hold remote focus.
                    if (scenario.state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                        scenario.onActivity { if (it.hasWindowFocus()) assertNotNull("Activation lost remote focus", it.currentFocus) }
                        capture(context, args, "activation-$language")
                    }
                }
            }
        } finally {
            DisplayScale.setLanguage(context, previousLanguage)
        }
    }

    @Test fun loginFieldsKeepLabelsCursorAndSmartPasteInBothDirections() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val language = DisplayScale.language(context)
        val size = DisplayScale.interfaceSize(context)
        try {
            instrumentation.setInTouchMode(false)
            DisplayScale.setInterfaceSize(context, DisplayScale.InterfaceSize.LARGE)
            for (locale in listOf("ar", "en")) {
                DisplayScale.setLanguage(context, locale)
                val entry = Intent(context, LoginActivity::class.java).putExtra("add_new_server", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ActivityScenario.launch<LoginActivity>(entry).use { scenario ->
                    val end = SystemClock.elapsedRealtime() + 10_000
                    var ready = false
                    do {
                        scenario.onActivity { ready = it.findViewById<View>(R.id.btnChooseXtream)?.isShown == true }
                        if (!ready) SystemClock.sleep(60)
                    } while (!ready && SystemClock.elapsedRealtime() < end)
                    assertTrue(ready)
                    fun checkForm(name: String) {
                        SystemClock.sleep(350)
                        instrumentation.waitForIdleSync()
                        scenario.onActivity {
                            val card = it.findViewById<ViewGroup>(R.id.loginCardClean)
                            for (label in card.descendants.filterIsInstance<TextView>().filter { v -> v.isShown }) {
                                val layout = requireNotNull(label.layout)
                                assertTrue("Clipped height $locale/$name: ${label.id}",
                                    layout.height <= label.height - label.compoundPaddingTop - label.compoundPaddingBottom + 1)
                                if (label is EditText) {
                                    assertTrue("No permanent label", card.descendants.any { v ->
                                        v.isShown && v.labelFor == label.id && v is TextView && v.text.isNotBlank()
                                    })
                                } else {
                                    assertTrue("Truncated $locale/$name", (0 until layout.lineCount).all { line ->
                                        layout.getEllipsisCount(line) == 0
                                    })
                                }
                            }
                        }
                        capture(context, args, "login-$locale-$name")
                    }
                    checkForm("methods")
                    scenario.onActivity { it.findViewById<View>(R.id.btnChooseXtream).performClick() }
                    checkForm("account")
                    scenario.onActivity {
                        val server = it.findViewById<EditText>(R.id.etServerUrlClean)
                        server.requestFocus()
                        server.setText("https://example.test")
                        server.setSelection(10)
                        server.text.insert(10, "x")
                        assertEquals(11, server.selectionStart)
                        server.setText("https://example.test/get.php?username=demo&password=example&output=ts")
                    }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity {
                        assertEquals("demo", it.findViewById<EditText>(R.id.etUsernameClean).text.toString())
                        val password = it.findViewById<EditText>(R.id.etPasswordClean)
                        assertTrue(password.transformationMethod is PasswordTransformationMethod)
                        assertTrue(it.findViewById<View>(R.id.btnConnectClean).hasFocus())
                        it.findViewById<View>(R.id.btnTogglePasswordClean).performClick()
                        assertTrue(password.transformationMethod == null)
                        it.onBackPressedDispatcher.onBackPressed()
                        assertTrue(password.transformationMethod is PasswordTransformationMethod)
                        assertTrue(it.findViewById<View>(R.id.btnChooseXtream).hasFocus())
                        it.findViewById<View>(R.id.btnChooseM3u).performClick()
                    }
                    checkForm("playlist")
                    scenario.onActivity {
                        it.findViewById<View>(R.id.btnImportM3uClean).performClick()
                        assertTrue(it.findViewById<View>(R.id.tvErrorClean).isShown)
                        assertTrue(it.findViewById<View>(R.id.etM3uUrlClean).hasFocus())
                        it.findViewById<View>(R.id.btnBackToMethodsClean).performClick()
                        assertTrue(it.findViewById<View>(R.id.btnChooseM3u).hasFocus())
                    }
                }
            }
        } finally {
            DisplayScale.setLanguage(context, language)
            DisplayScale.setInterfaceSize(context, size)
        }
    }

    private fun capture(context: android.content.Context, args: android.os.Bundle, name: String) {
        if (args.getString("screenshots") != "true") return
        val frame = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
        frame.recycle()
    }
}
