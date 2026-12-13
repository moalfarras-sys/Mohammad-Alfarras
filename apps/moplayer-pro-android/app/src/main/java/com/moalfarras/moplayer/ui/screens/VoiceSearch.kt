package com.moalfarras.moplayer.ui.screens

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognizerIntent

private const val MAX_SPOKEN_QUERY_LENGTH = 80

/**
 * The platform speech recognizer, tuned for short title searches. Arabic interfaces ask for Arabic
 * first; the recognizer still returns Latin names it hears (beIN, MBC) and search folds both forms.
 */
internal fun voiceSearchIntent(prompt: String, arabic: Boolean): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        if (arabic) {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar")
        }
    }

/** True when some app can answer [voiceSearchIntent]; many Android TV boxes have none. */
internal fun isVoiceSearchAvailable(context: Context): Boolean = runCatching {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    val manager = context.packageManager
    val matches = if (Build.VERSION.SDK_INT >= 33) {
        manager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        manager.queryIntentActivities(intent, 0)
    }
    matches.isNotEmpty()
}.getOrDefault(false)

/**
 * The search text from a recognizer's ranked results: the first non-blank one, without the
 * sentence punctuation dictation adds ("MBC 1." / "؟"), whitespace collapsed and length capped.
 */
internal fun voiceSearchQuery(results: List<String?>?): String? =
    results.orEmpty()
        .asSequence()
        .mapNotNull { it?.trim() }
        .map { it.trimEnd('.', '!', '?', '؟', '،', ',', '…').replace(Regex("\\s+"), " ").trim() }
        .firstOrNull { it.isNotEmpty() }
        ?.take(MAX_SPOKEN_QUERY_LENGTH)
