package com.example.har

/**
 * Single source of truth for every windowing parameter. Both the offline trainer and the
 * on-device classifier read these, so training and runtime windows are identical by construction.
 */
object HarConfig {
    /** Window length W = 2.0 s (slide-recommended). */
    const val WINDOW_US: Long = 2_000_000L

    /** Stride Δ = 1.0 s. Also the length of one triple-buffer chunk (window = 2 consecutive chunks). */
    const val STRIDE_US: Long = 1_000_000L

    /** Resampling bin width: 10 ms -> uniform 100 Hz grid regardless of each sensor's native rate. */
    const val BIN_US: Long = 10_000L

    /** Number of resampled points per window (200). */
    const val BINS: Int = (WINDOW_US / BIN_US).toInt()

    /** Rate of the resampled grid in Hz (100.0). */
    const val GRID_HZ: Double = 1_000_000.0 / BIN_US

    /** A window is rejected if any sensor fills fewer than this fraction of its bins (sensor stall / gap). */
    const val MIN_BIN_COVERAGE: Double = 0.5

    /** Number of recent predictions in the majority-vote smoother (runtime only). */
    const val SMOOTHING_WINDOW: Int = 3

    /** Sensors, in the fixed order used everywhere (chunk arrays, resampler, feature layout). */
    const val SENSOR_LINEAR = 0
    const val SENSOR_GRAVITY = 1
    const val SENSOR_GYRO = 2
    const val SENSOR_COUNT = 3
    val SENSOR_NAMES = listOf("lin", "grav", "gyro")
}

/**
 * The 7 activity classes of Assignment 1 (ids are the CSV class column). Class 0 is the assignment's
 * "Other" slot; the activity actually recorded for it in this dataset is squatting.
 */
enum class ActivityClass(val id: Int, val label: String) {
    SQUATTING(0, "Squatting"),
    WALKING(1, "Walking"),
    RUNNING(2, "Running"),
    STANDING(3, "Standing"),
    SITTING(4, "Sitting"),
    UPSTAIRS(5, "Upstairs"),
    DOWNSTAIRS(6, "Downstairs");

    companion object {
        fun fromId(id: Int): ActivityClass =
            entries.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown class id $id")
    }
}
