package com.example.csed404_mobcomp_assignment_1_sensor_monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.har.FeatureExtractor
import com.example.har.MinMaxScaler
import com.example.har.SvmClassifier
import java.util.concurrent.Executors

/**
 * Foreground service hosting the real-time classifier so it keeps running with the screen off and
 * the phone in a pocket (partial wake lock). Bound by [DetectorActivity] for UI updates; started and
 * stopped with [ACTION_START] / [ACTION_STOP].
 */
class ClassifierService : Service() {

    enum class State { LOADING_MODEL, READY, RUNNING, ERROR }

    inner class LocalBinder : Binder() {
        fun getService(): ClassifierService = this@ClassifierService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor()
    private lateinit var speech: SpeechAnnouncer
    private var classifier: RealtimeClassifier? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var pendingStart = false
    private var notifiedLabel: String? = null

    var state = State.LOADING_MODEL
        private set
    var statusMessage = "Loading model..."
        private set
    var lastResult: RealtimeClassifier.Result? = null
        private set
    var lastStats: RealtimeClassifier.Stats? = null
        private set

    // UI callbacks (main thread); cleared by the activity when it unbinds.
    var onStateChanged: ((State) -> Unit)? = null
    var onResult: ((RealtimeClassifier.Result) -> Unit)? = null
    var onStats: ((RealtimeClassifier.Stats) -> Unit)? = null

    var simulatedExtraLatencyMs: Long = 0L
        set(value) {
            field = value
            classifier?.simulatedExtraLatencyMs = value
        }

    override fun onCreate() {
        super.onCreate()
        speech = SpeechAnnouncer(this)
        // Parsing the LibSVM model takes a moment; never do it on the main thread.
        loader.execute {
            try {
                val svm = assets.open(MODEL_ASSET).bufferedReader().use { SvmClassifier.load(it) }
                val scaler = assets.open(SCALE_ASSET).bufferedReader().use { MinMaxScaler.read(it, FeatureExtractor.FEATURE_COUNT) }
                check(svm.maxFeatureIndex <= FeatureExtractor.FEATURE_COUNT) {
                    "model expects ${svm.maxFeatureIndex} features, extractor produces ${FeatureExtractor.FEATURE_COUNT}"
                }
                val rc = RealtimeClassifier(this, svm, scaler)
                rc.onResult = ::handleResult
                rc.onStats = { s -> lastStats = s; onStats?.invoke(s) }
                val info = "LibSVM RBF model: ${svm.supportVectorCount} support vectors, ${svm.labels.size} classes" +
                    if (svm.hasProbability) ", probability estimates" else ""
                mainHandler.post {
                    classifier = rc
                    rc.simulatedExtraLatencyMs = simulatedExtraLatencyMs
                    val missing = rc.missingSensors
                    if (missing.isNotEmpty()) {
                        setState(State.ERROR, "Missing sensors: ${missing.joinToString()}")
                    } else {
                        setState(State.READY, info)
                        if (pendingStart) startDetection()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "model load failed", e)
                mainHandler.post { setState(State.ERROR, "Model load failed: ${e.message}") }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundNotification()
                startDetection()
            }
            ACTION_STOP -> {
                stopDetection()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        stopDetection()
        speech.shutdown()
        loader.shutdownNow()
        super.onDestroy()
    }

    private fun startDetection() {
        val rc = classifier
        if (rc == null) {
            pendingStart = true // model still loading; start as soon as it is ready
            return
        }
        pendingStart = false
        if (rc.isRunning) return
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SensorMonitor::ClassifierLock")
            .apply { acquire(2 * 60 * 60 * 1000L /* 2 h safety timeout */) }
        speech.reset()
        notifiedLabel = null
        lastResult = null
        rc.start()
        setState(State.RUNNING, "Classifying...")
    }

    private fun stopDetection() {
        pendingStart = false
        classifier?.let { if (it.isRunning) it.stop() }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (state == State.RUNNING) setState(State.READY, "Stopped")
    }

    private fun handleResult(r: RealtimeClassifier.Result) {
        lastResult = r
        speech.announce(r.smoothed.label)
        if (r.smoothed.label != notifiedLabel) {
            notifiedLabel = r.smoothed.label
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(r.smoothed.label))
        }
        onResult?.invoke(r)
    }

    private fun setState(s: State, message: String) {
        state = s
        statusMessage = message
        onStateChanged?.invoke(s)
    }

    private fun startForegroundNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Activity Classification", NotificationManager.IMPORTANCE_LOW),
        )
        val notification = buildNotification(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // FOREGROUND_SERVICE_TYPE_SPECIAL_USE exists from API 34; older releases take the untyped call.
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(label: String?): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Real-time activity classifier")
            .setContentText(if (label == null) "Starting..." else "Current activity: $label")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    companion object {
        private const val TAG = "HarService"
        const val ACTION_START = "HAR_START"
        const val ACTION_STOP = "HAR_STOP"
        private const val CHANNEL_ID = "ActivityClassifierChannel"
        private const val NOTIFICATION_ID = 2
        const val MODEL_ASSET = "har_model.txt"
        const val SCALE_ASSET = "har_scale.txt"
    }
}
