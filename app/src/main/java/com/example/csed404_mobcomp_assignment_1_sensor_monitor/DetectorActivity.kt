package com.example.csed404_mobcomp_assignment_1_sensor_monitor

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.csed404_mobcomp_assignment_1_sensor_monitor.databinding.ActivityDetectorBinding
import com.example.har.ActivityClass
import java.util.Locale

/** UI for the real-time classifier; all work happens in [ClassifierService]. */
class DetectorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetectorBinding
    private var service: ClassifierService? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as ClassifierService.LocalBinder).getService()
            service = s
            s.onStateChanged = { renderState() }
            s.onResult = ::renderResult
            s.onStats = ::renderStats
            s.simulatedExtraLatencyMs = if (binding.cbSlowInference.isChecked) SLOW_INFERENCE_MS else 0L
            renderState()
            s.lastResult?.let(::renderResult)
            s.lastStats?.let(::renderStats)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityDetectorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }

        binding.btnStartStop.setOnClickListener {
            val s = service ?: return@setOnClickListener
            if (s.state == ClassifierService.State.RUNNING) {
                startService(Intent(this, ClassifierService::class.java).setAction(ClassifierService.ACTION_STOP))
            } else {
                ContextCompat.startForegroundService(
                    this, Intent(this, ClassifierService::class.java).setAction(ClassifierService.ACTION_START),
                )
            }
        }

        binding.cbSlowInference.setOnCheckedChangeListener { _, checked ->
            service?.simulatedExtraLatencyMs = if (checked) SLOW_INFERENCE_MS else 0L
        }
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, ClassifierService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        service?.apply {
            onStateChanged = null
            onResult = null
            onStats = null
        }
        if (service != null) unbindService(connection)
        service = null
    }

    private fun renderState() {
        val s = service ?: return
        binding.tvStatus.text = s.statusMessage
        when (s.state) {
            ClassifierService.State.LOADING_MODEL, ClassifierService.State.ERROR -> {
                binding.btnStartStop.isEnabled = false
                binding.btnStartStop.text = "Start"
            }
            ClassifierService.State.READY -> {
                binding.btnStartStop.isEnabled = true
                binding.btnStartStop.text = "Start"
            }
            ClassifierService.State.RUNNING -> {
                binding.btnStartStop.isEnabled = true
                binding.btnStartStop.text = "Stop"
            }
        }
    }

    private fun renderResult(r: RealtimeClassifier.Result) {
        binding.tvActivity.text = r.smoothed.label
        binding.tvConfidence.text =
            if (r.confidence.isNaN()) "Confidence: n/a" else String.format(Locale.US, "Confidence: %.0f %%", r.confidence * 100)
        binding.tvRaw.text = "Raw (unsmoothed): ${r.raw.label}"
        val probs = r.probabilities
        binding.tvProbabilities.text = if (probs == null) "n/a" else ActivityClass.entries.joinToString("\n") { c ->
            val p = probs.getOrElse(c.id) { 0.0 }
            String.format(Locale.US, "%-10s %5.1f%% %s", c.label, p * 100, "█".repeat((p * 20).toInt()))
        }
    }

    private fun renderStats(st: RealtimeClassifier.Stats) {
        binding.tvStats.text = String.format(
            Locale.US,
            "Sampling   lin %.0f Hz | grav %.0f Hz | gyro %.0f Hz\n" +
                "Inference  features %.1f ms | SVM %.2f ms\n" +
                "Windows    processed %d | skipped %d | rejected %d\n" +
                "Chunks dropped %d | sample overflow %d",
            st.linearHz, st.gravityHz, st.gyroHz, st.featureMs, st.predictMs,
            st.windowsProcessed, st.windowsSkipped, st.windowsRejected, st.chunksDropped, st.overflowSamples,
        )
    }

    companion object {
        private const val SLOW_INFERENCE_MS = 1_500L
    }
}
