package com.example.csed404_mobcomp_assignment_1_sensor_monitor

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/**
 * Speaks the classified activity through the phone speaker (required output modality).
 * Policy: speak immediately when the (smoothed) label changes, otherwise repeat it every
 * [repeatIntervalMs] so the current activity is audible continuously without a 1 Hz chatter.
 */
class SpeechAnnouncer(context: Context) : TextToSpeech.OnInitListener {

    private val tts = TextToSpeech(context.applicationContext, this)

    @Volatile
    var isReady = false
        private set

    var repeatIntervalMs = 2_000L

    private var lastLabel: String? = null
    private var lastSpokenAt = 0L

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TextToSpeech init failed: $status")
            return
        }
        var r = tts.setLanguage(Locale.US)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) r = tts.setLanguage(Locale.getDefault())
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        // Slightly faster speech keeps each label short enough to repeat every ~2 s without overlapping.
        tts.setSpeechRate(SPEECH_RATE)
        isReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        Log.i(TAG, "TextToSpeech ready=$isReady")
    }

    /** Main thread. */
    fun announce(label: String) {
        if (!isReady) return
        val now = SystemClock.elapsedRealtime()
        if (label == lastLabel && now - lastSpokenAt < repeatIntervalMs) return
        tts.speak(label, TextToSpeech.QUEUE_FLUSH, null, "har-$now")
        lastLabel = label
        lastSpokenAt = now
    }

    fun reset() {
        lastLabel = null
        lastSpokenAt = 0L
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    companion object {
        private const val TAG = "HarSpeech"
        private const val SPEECH_RATE = 1.2f
    }
}
