package com.example.har.trainer

import com.example.har.HarConfig
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipFile

/** One sensor's samples for one class, sorted by timestamp (µs). */
class SensorStream(val ts: LongArray, val x: FloatArray, val y: FloatArray, val z: FloatArray) {
    val size: Int get() = ts.size

    /** First index with ts >= t (binary search). */
    fun lowerBound(t: Long): Int {
        var lo = 0
        var hi = ts.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (ts[mid] < t) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

class ClassData(val classId: Int, val sensors: Array<SensorStream>)

/**
 * Reads the Assignment 1 dataset layout  <studentId>/<class 0-6>/{linear,gravity,gyro}.csv
 * from a .zip file or an extracted directory. CSV rows: class,timestamp_us,x,y,z.
 */
object DatasetReader {
    private val SENSOR_FILES = mapOf("linear" to HarConfig.SENSOR_LINEAR, "gravity" to HarConfig.SENSOR_GRAVITY, "gyro" to HarConfig.SENSOR_GYRO)
    private val ENTRY = Regex("""(?:^|.*/)([0-6])/(linear|gravity|gyro)\.csv$""")

    fun read(path: File): Map<Int, ClassData> {
        val streams = HashMap<Int, Array<SensorStream?>>()
        fun accept(name: String, open: () -> InputStream) {
            val m = ENTRY.matchEntire(name.replace('\\', '/')) ?: return
            val classId = m.groupValues[1].toInt()
            val sensor = SENSOR_FILES.getValue(m.groupValues[2])
            val arr = streams.getOrPut(classId) { arrayOfNulls(HarConfig.SENSOR_COUNT) }
            require(arr[sensor] == null) { "duplicate file for class $classId / ${m.groupValues[2]}" }
            arr[sensor] = open().use { parse(it, classId, name) }
        }
        if (path.isDirectory) {
            path.walkTopDown().filter { it.isFile }.forEach { f -> accept(f.relativeTo(path).path) { f.inputStream() } }
        } else {
            ZipFile(path).use { zip ->
                for (e in zip.entries()) if (!e.isDirectory) accept(e.name) { zip.getInputStream(e) }
            }
        }
        require(streams.isNotEmpty()) { "no <class>/<sensor>.csv files found in $path" }
        return streams.toSortedMap().mapValues { (c, arr) ->
            ClassData(c, Array(HarConfig.SENSOR_COUNT) { s ->
                arr[s] ?: error("class $c is missing ${HarConfig.SENSOR_NAMES[s]}")
            })
        }
    }

    private fun parse(input: InputStream, classId: Int, name: String): SensorStream {
        var n = 0
        var ts = LongArray(1 shl 16)
        var x = FloatArray(ts.size); var y = FloatArray(ts.size); var z = FloatArray(ts.size)
        var labelMismatch = 0
        BufferedReader(InputStreamReader(input, Charsets.US_ASCII), 1 shl 16).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val c1 = line.indexOf(',')
                val c2 = line.indexOf(',', c1 + 1)
                val c3 = line.indexOf(',', c2 + 1)
                val c4 = line.indexOf(',', c3 + 1)
                if (c4 < 0) continue
                if (line.substring(0, c1).trim().toInt() != classId) labelMismatch++
                if (n == ts.size) {
                    val cap = ts.size * 2
                    ts = ts.copyOf(cap); x = x.copyOf(cap); y = y.copyOf(cap); z = z.copyOf(cap)
                }
                ts[n] = line.substring(c1 + 1, c2).trim().toLong()
                x[n] = line.substring(c2 + 1, c3).trim().toFloat()
                y[n] = line.substring(c3 + 1, c4).trim().toFloat()
                z[n] = line.substring(c4 + 1).trim().toFloat()
                n++
            }
        }
        if (labelMismatch > 0) println("WARNING: $name has $labelMismatch rows whose class column != folder $classId")
        var sorted = true
        for (i in 1 until n) if (ts[i] < ts[i - 1]) { sorted = false; break }
        if (!sorted) {
            println("WARNING: $name timestamps are not monotonic; sorting by timestamp")
            val order = (0 until n).sortedBy { ts[it] }
            return SensorStream(
                LongArray(n) { ts[order[it]] }, FloatArray(n) { x[order[it]] },
                FloatArray(n) { y[order[it]] }, FloatArray(n) { z[order[it]] },
            )
        }
        return SensorStream(ts.copyOf(n), x.copyOf(n), y.copyOf(n), z.copyOf(n))
    }
}
