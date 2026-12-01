package com.example.csed404_mobcomp_assignment_1_sensor_monitor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.har.ActivityClass
import com.example.har.HarConfig
import com.example.har.MajoritySmoother
import com.example.har.MinMaxScaler
import com.example.har.SvmClassifier
import com.example.har.TripleBuffer
import com.example.har.WindowFeaturizer

/**
 * Real-time activity classification pipeline. Three threads, never sharing work:
 *
 *  1. "HarSensorThread" (HandlerThread): onSensorChanged() only appends the sample to the
 *     triple buffer's monitoring chunk - O(1), no allocation, never blocks.
 *  2. "HarInferenceThread": takes completed chunks, forms the W = 2 s window from the previous and the
 *     latest chunk (stride Δ = 1 s), resamples -> 81 features -> min-max scaling (training ranges)
 *     -> LibSVM svm_predict_probability -> majority smoothing (2 of the last 3).
 *  3. Main thread: receives results through [onResult] / [onStats] for UI + speech only.
 *
 * Sampling therefore continues uninterrupted while a classification is running; if inference ever
 * falls behind by more than a chunk, the triple buffer drops the oldest chunk instead of stalling the
 * sensor thread, and the window spanning the drop is skipped.
 */
class RealtimeClassifier(
    context: Context,
    private val classifier: SvmClassifier,
    private val scaler: MinMaxScaler,
) : SensorEventListener {

    class Result(
        /** Majority-smoothed label (what is spoken). */
        val smoothed: ActivityClass,
        /** Raw label of this window. */
        val raw: ActivityClass,
        /** Probability of the raw label (NaN if the model has no probability info). */
        val confidence: Double,
        /** Probability per class id, or null. */
        val probabilities: DoubleArray?,
    )

    class Stats(
        val linearHz: Double,
        val gravityHz: Double,
        val gyroHz: Double,
        val featureMs: Double,
        val predictMs: Double,
        val windowsProcessed: Long,
        val windowsSkipped: Long,
        val windowsRejected: Long,
        val chunksDropped: Long,
        val overflowSamples: Long,
    )

    /** Invoked on the main thread for every classified window. */
    var onResult: ((Result) -> Unit)? = null

    /** Invoked on the main thread after every window (also for rejected ones). */
    var onStats: ((Stats) -> Unit)? = null

    /**
     * Test switch: extra latency added to every inference (ms). With > 1000 ms the processor cannot keep
     * up with Δ = 1 s, which demonstrates frame dropping while the sampling rate stays unaffected.
     */
    @Volatile
    var simulatedExtraLatencyMs: Long = 0L

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensors: List<Sensor?> = listOf(
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION),
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY),
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
    )
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false

    @Volatile
    private var buffer: TripleBuffer? = null
    private var sensorThread: HandlerThread? = null
    private var inferenceThread: Thread? = null

    val isRunning: Boolean get() = running

    /** Names of required sensors this device lacks (empty if all present). */
    val missingSensors: List<String>
        get() = sensors.mapIndexedNotNull { i, s -> if (s == null) HarConfig.SENSOR_NAMES[i] else null }

    fun start() {
        if (running) return
        val tb = TripleBuffer()
        buffer = tb
        running = true

        inferenceThread = Thread({ inferenceLoop(tb) }, "HarInferenceThread").also { it.start() }

        val ht = HandlerThread("HarSensorThread", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        sensorThread = ht
        val handler = Handler(ht.looper)
        // SENSOR_DELAY_FASTEST: same configuration as the Assignment 1 collector that produced the training data.
        for (s in sensors) if (s != null) sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_FASTEST, handler)
        Log.i(TAG, "started; model has ${classifier.supportVectorCount} SVs, probability=${classifier.hasProbability}")
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(this)
        sensorThread?.quitSafely()
        sensorThread = null
        inferenceThread?.join(1_000)
        inferenceThread = null
        buffer = null
        Log.i(TAG, "stopped")
    }

    // ---------------------------------------------------------------- sensor thread

    override fun onSensorChanged(event: SensorEvent) {
        val tb = buffer ?: return
        val sensor = when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> HarConfig.SENSOR_LINEAR
            Sensor.TYPE_GRAVITY -> HarConfig.SENSOR_GRAVITY
            Sensor.TYPE_GYROSCOPE -> HarConfig.SENSOR_GYRO
            else -> return
        }
        // SensorEvent.timestamp is in ns; the dataset (and therefore the model) uses µs.
        tb.write(sensor, event.timestamp / 1_000L, event.values[0], event.values[1], event.values[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------------------------------------------------------- inference thread

    private fun inferenceLoop(tb: TripleBuffer) {
        val featurizer = WindowFeaturizer()
        val smoother = MajoritySmoother()
        var processed = 0L
        var skipped = 0L
        var rejected = 0L
        val chunkSec = HarConfig.STRIDE_US / 1e6

        tb.consume(
            isRunning = { running },
            onWindow = { prev, latest ->
                val t0 = SystemClock.elapsedRealtimeNanos()
                featurizer.begin(prev.startUs)
                featurizer.addChunk(prev)
                featurizer.addChunk(latest)
                val features = featurizer.features()
                val t1 = SystemClock.elapsedRealtimeNanos()

                var result: Result? = null
                var predictMs = 0.0
                if (features == null) {
                    rejected++
                } else {
                    val prediction = classifier.predict(scaler.transform(features))
                    predictMs = (SystemClock.elapsedRealtimeNanos() - t1) / 1e6
                    val extra = simulatedExtraLatencyMs
                    if (extra > 0) Thread.sleep(extra)
                    processed++
                    val raw = ActivityClass.fromId(prediction.label)
                    result = Result(
                        smoothed = ActivityClass.fromId(smoother.push(prediction.label)),
                        raw = raw,
                        confidence = prediction.confidence,
                        probabilities = prediction.probabilityByClass,
                    )
                }
                val stats = Stats(
                    linearHz = latest.count[HarConfig.SENSOR_LINEAR] / chunkSec,
                    gravityHz = latest.count[HarConfig.SENSOR_GRAVITY] / chunkSec,
                    gyroHz = latest.count[HarConfig.SENSOR_GYRO] / chunkSec,
                    featureMs = (t1 - t0) / 1e6,
                    predictMs = predictMs,
                    windowsProcessed = processed,
                    windowsSkipped = skipped,
                    windowsRejected = rejected,
                    chunksDropped = tb.droppedChunks.get(),
                    overflowSamples = tb.overflowSamples.get(),
                )
                mainHandler.post {
                    if (result != null) onResult?.invoke(result)
                    onStats?.invoke(stats)
                }
            },
            onSkip = {
                skipped++
                Log.w(TAG, "window skipped (non-contiguous chunks); dropped so far = ${tb.droppedChunks.get()}")
            },
        )
    }

    companion object {
        private const val TAG = "HarClassifier"
    }
}
