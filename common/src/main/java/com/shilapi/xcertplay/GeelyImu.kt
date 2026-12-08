package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.transport.VehicleMotionNmea
import com.shilapi.xcertplay.transport.VehicleMotionSample
import com.shilapi.xcertplay.transport.VehicleMotionSource
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The head unit's own gyroscope and accelerometer (a Bosch SMI130 in the Geely Monjaro's ECARX KX11,
 * reached through Android's sensor service) for the iPhone's dead reckoning, next to the wheel speed.
 *
 * Which way the unit is mounted, and which way Apple's axes point, is not known. So by default nothing
 * is offered to the iPhone: while CarPlay takes location the sensors are only recorded, once a second,
 * with the wheel speed, to `files/logs/imu-<date>.csv` (raw Android axes: rad/s and m/s²). From one
 * drive with turns and braking the axes can be read; then
 *
 * `am broadcast -a com.shilapi.xcertplay.GEELY_IMU -p com.shihab.diplay --ez on true --es axes x,y,z`
 *
 * offers both sensors from the next connection. `axes` says how the X (forward), Y (left) and Z (up) sent
 * to the iPhone are made from the Android axes ([AxisMapping]): axis names such as `-y,x,z`, or for a
 * unit mounted at an angle three rows of numbers, in quotes (`--es axes 'a,b,c;d,e,f;g,h,i'`: the shell
 * would end the command at the first `;`). `--ez on false`
 * turns it off again. Only `adb shell` (or root) may send it ([GeelyClusterMap.SHELL_ONLY]).
 */
internal object GeelyImu : VehicleMotionSource {
    private const val TAG = "DiPlay-GeelyImu"
    const val ACTION = "com.shilapi.xcertplay.GEELY_IMU"
    private const val PREFS = "geely_imu"
    private const val KEY_ON = "on"
    private const val KEY_AXES = "axes"
    private const val DEFAULT_AXES = "x,y,z"
    private const val SENSOR_CAR_SPEED = 1048832
    /** Samples are averaged over this, so the iPhone gets about ten a second of each. */
    private const val BUCKET_MILLIS = 100L
    private const val RECORD_MILLIS = 1_000L
    /** A day's file stops growing here: about 25 hours of driving. */
    private const val MAX_FILE_BYTES = 20L * 1024 * 1024
    private const val KEEP_FILES = 14
    private const val DEGREES_PER_RADIAN = 180.0 / Math.PI

    @Volatile private var context: Context? = null
    @Volatile private var mapping: AxisMapping = AxisMapping.parse(DEFAULT_AXES)!!
    /** Receives the sensor events; nothing else runs on it, so their arrival time is their time. */
    private val worker by lazy { Handler(HandlerThread("diplay-geely-imu").apply { start() }.looper) }
    /** Writes the file and reads the wheel speed (a binder call that can be slow while the car service starts). */
    private val recorder by lazy { Handler(HandlerThread("diplay-geely-imu-record").apply { start() }.looper) }
    private val lock = Any()
    private var running = false // guarded by lock
    private val gyro = Bucketed() // guarded by lock
    private val accelerometer = Bucketed() // guarded by lock
    private val gyroQueue = ArrayDeque<VehicleMotionSample>() // guarded by lock
    private val accelerometerQueue = ArrayDeque<VehicleMotionSample>() // guarded by lock
    private val second = Recorded() // guarded by lock: raw sums for the file
    private var writer: FileWriter? = null // recorder thread
    private var writerDay: String? = null // recorder thread
    private var fileBytes = 0L // recorder thread: the open file's size

    @Synchronized
    fun attach(appContext: Context): GeelyImu {
        if (context != null) return this
        val app = appContext.applicationContext
        context = app
        mapping = AxisMapping.parse(prefs(app).getString(KEY_AXES, DEFAULT_AXES).orEmpty()) ?: mapping
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == ACTION) configure(intent)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION), GeelyClusterMap.SHELL_ONLY, null,
            ContextCompat.RECEIVER_EXPORTED)
        return this
    }

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun configure(intent: Intent) {
        val app = context ?: return
        val axes = intent.getStringExtra("axes")
        val parsed = axes?.let(AxisMapping::parse)
        if (axes != null && parsed == null) {
            Log.w(TAG, "axes '$axes' ignored: three of x, y, z, each once, optionally with a minus, " +
                "or three unit rows at right angles, right-handed, separated by ';'")
        }
        val on = if (intent.hasExtra("on")) intent.getBooleanExtra("on", false) else prefs(app).getBoolean(KEY_ON, false)
        val editor = prefs(app).edit().putBoolean(KEY_ON, on)
        if (parsed != null) {
            editor.putString(KEY_AXES, parsed.toString())
            mapping = parsed
        }
        editor.apply()
        Log.i(TAG, "gyro/accelerometer to the iPhone ${if (on) "on" else "off"} (from the next connection), axes $mapping")
    }

    private fun sensors(app: Context): Pair<Sensor, Sensor>? {
        val manager = app.getSystemService(SensorManager::class.java) ?: return null
        val gyroscope = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return null
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return null
        return gyroscope to accelerometer
    }

    /** Whether this head unit has both sensors. */
    fun available(appContext: Context): Boolean = runCatching { sensors(appContext.applicationContext) != null }.getOrDefault(false)

    /** Whether both are offered to the iPhone at the next connection. */
    fun offered(appContext: Context): Boolean {
        attach(appContext)
        return prefs(appContext.applicationContext).getBoolean(KEY_ON, false) && available(appContext)
    }

    /** One line for DiPlay's log at the start of a session. */
    fun describe(appContext: Context): String {
        val app = appContext.applicationContext
        val found = runCatching { sensors(app) }.getOrNull()
            ?: return "Vehicle motion: no gyroscope/accelerometer on this head unit"
        return "Vehicle motion: gyro '${found.first.name}' accelerometer '${found.second.name}' " +
            "offered=${prefs(app).getBoolean(KEY_ON, false)} axes=$mapping recording to files/logs/imu-<date>.csv"
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val now = SystemClock.elapsedRealtime()
            val x = event.values.getOrNull(0)?.toDouble() ?: return
            val y = event.values.getOrNull(1)?.toDouble() ?: return
            val z = event.values.getOrNull(2)?.toDouble() ?: return
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
            synchronized(lock) {
                if (!running) return
                when (event.sensor.type) {
                    Sensor.TYPE_GYROSCOPE -> {
                        gyro.add(now, x, y, z)?.let { gyroQueue.push(it, DEGREES_PER_RADIAN) }
                        second.gyro(x, y, z)
                    }
                    Sensor.TYPE_ACCELEROMETER -> {
                        accelerometer.add(now, x, y, z)?.let {
                            accelerometerQueue.push(it, 1.0 / VehicleMotionNmea.STANDARD_GRAVITY)
                        }
                        second.accelerometer(x, y, z)
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    /** Adds one averaged reading, turned into the iPhone's axes and units; the oldest goes past Apple's limit. */
    private fun ArrayDeque<VehicleMotionSample>.push(raw: VehicleMotionSample, scale: Double) {
        val axes = mapping.apply(raw.x, raw.y, raw.z)
        if (size == VehicleMotionNmea.MAX_SAMPLES) removeFirst()
        addLast(VehicleMotionSample(raw.elapsedMillis, axes[0] * scale, axes[1] * scale, axes[2] * scale))
    }

    override fun start() {
        val app = context ?: return
        val found = runCatching { sensors(app) }.getOrNull() ?: return
        val manager = app.getSystemService(SensorManager::class.java) ?: return
        synchronized(lock) {
            if (running) return
            running = true
            gyro.clear()
            accelerometer.clear()
            gyroQueue.clear()
            accelerometerQueue.clear()
            second.clear()
        }
        val gyroListening = manager.registerListener(listener, found.first, SensorManager.SENSOR_DELAY_GAME, worker)
        val accelerometerListening = manager.registerListener(listener, found.second, SensorManager.SENSOR_DELAY_GAME, worker)
        recorder.removeCallbacks(record)
        recorder.postDelayed(record, RECORD_MILLIS)
        Log.i(TAG, "gyro/accelerometer started (listening gyro=$gyroListening accelerometer=$accelerometerListening), axes $mapping")
    }

    override fun stop() {
        val app = context ?: return
        synchronized(lock) {
            if (!running) return
            running = false
        }
        app.getSystemService(SensorManager::class.java)?.unregisterListener(listener)
        recorder.removeCallbacks(record)
        recorder.post { closeWriter() }
        Log.i(TAG, "gyro/accelerometer stopped")
    }

    override fun drainGyro(): List<VehicleMotionSample> = synchronized(lock) { gyroQueue.toList().also { gyroQueue.clear() } }

    override fun drainAccelerometer(): List<VehicleMotionSample> =
        synchronized(lock) { accelerometerQueue.toList().also { accelerometerQueue.clear() } }

    /** Once a second on the recorder thread: the second's raw averages and the wheel speed to the file. */
    private val record = object : Runnable {
        override fun run() {
            val line = synchronized(lock) {
                if (!running) return
                second.line().also { second.clear() }
            }
            val app = context
            val speed = app?.let { EcarxWheelSpeed.latest(it, SENSOR_CAR_SPEED) }
            if (app != null && line != null) write(app, "${SystemClock.elapsedRealtime()},${speed ?: ""},$line")
            // A stop and a start while this ran have posted it already: one chain, not two.
            recorder.removeCallbacks(this)
            recorder.postDelayed(this, RECORD_MILLIS)
        }
    }

    private fun write(app: Context, line: String) {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        try {
            if (writer == null || writerDay != day) {
                closeWriter()
                val directory = File(app.filesDir, "logs").apply { mkdirs() }
                val file = File(directory, "imu-$day.csv")
                val fresh = !file.exists()
                fileBytes = file.length()
                writer = FileWriter(file, true).also {
                    if (fresh) it.write("elapsed_ms,wheel_speed_raw,gx,gy,gz,ax,ay,az,gyro_n,acc_n\n")
                    it.write("# session ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} axes $mapping\n")
                }
                writerDay = day
                prune(directory)
            }
            if (fileBytes >= MAX_FILE_BYTES) return
            writer?.apply {
                write(line)
                write("\n")
                flush()
            }
            fileBytes += line.length + 1
        } catch (error: Exception) {
            Log.w(TAG, "IMU record failed", error)
            closeWriter()
        }
    }

    private fun prune(directory: File) {
        val files = directory.listFiles { file -> file.name.startsWith("imu-") && file.name.endsWith(".csv") } ?: return
        files.sortedByDescending { it.name }.drop(KEEP_FILES).forEach { it.delete() }
    }

    private fun closeWriter() {
        runCatching { writer?.close() }
        writer = null
        writerDay = null
    }

    /** Averages raw readings over [BUCKET_MILLIS]; a reading in a new bucket closes the previous one. */
    private class Bucketed {
        private var bucket = -1L
        private var count = 0
        private var sx = 0.0
        private var sy = 0.0
        private var sz = 0.0

        fun clear() {
            bucket = -1L
            count = 0
            sx = 0.0
            sy = 0.0
            sz = 0.0
        }

        fun add(now: Long, x: Double, y: Double, z: Double): VehicleMotionSample? {
            val current = now / BUCKET_MILLIS
            var closed: VehicleMotionSample? = null
            if (bucket >= 0 && current != bucket && count > 0) {
                closed = VehicleMotionSample(bucket * BUCKET_MILLIS + BUCKET_MILLIS / 2, sx / count, sy / count, sz / count)
                count = 0
                sx = 0.0
                sy = 0.0
                sz = 0.0
            }
            bucket = current
            count++
            sx += x
            sy += y
            sz += z
            return closed
        }
    }

    /** One second of raw sums for the file. */
    private class Recorded {
        private val g = DoubleArray(3)
        private val a = DoubleArray(3)
        private var gn = 0
        private var an = 0

        fun clear() {
            g.fill(0.0)
            a.fill(0.0)
            gn = 0
            an = 0
        }

        fun gyro(x: Double, y: Double, z: Double) {
            g[0] += x
            g[1] += y
            g[2] += z
            gn++
        }

        fun accelerometer(x: Double, y: Double, z: Double) {
            a[0] += x
            a[1] += y
            a[2] += z
            an++
        }

        fun line(): String? {
            if (gn == 0 && an == 0) return null
            fun mean(sums: DoubleArray, n: Int) =
                if (n == 0) ",," else sums.joinToString(",") { String.format(Locale.US, "%.4f", it / n) }
            return "${mean(g, gn)},${mean(a, an)},$gn,$an"
        }
    }
}

/**
 * How the X, Y and Z sent to the iPhone are made from the Android axes: each is one row of a rotation,
 * the direction of that axis in Android's coordinates. Written either as three axis names (`x,y,z`,
 * `-z,x,-y`: an axis-aligned unit) or, for a unit mounted at an angle, as three rows of three numbers
 * separated by `;` (`-0.062,-0.447,-0.892;0.998,-0.040,-0.050;-0.013,-0.894,0.448`). The rows are
 * normalised and must be at right angles to each other and right-handed.
 */
internal class AxisMapping private constructor(private val rows: Array<DoubleArray>) {
    fun apply(x: Double, y: Double, z: Double): DoubleArray =
        DoubleArray(3) { rows[it][0] * x + rows[it][1] * y + rows[it][2] * z }

    override fun toString(): String {
        val names = rows.map { row ->
            val axis = row.indexOfFirst { it == 1.0 || it == -1.0 }
            if (axis < 0 || row.count { it != 0.0 } != 1) return@map null
            (if (row[axis] < 0) "-" else "") + "xyz"[axis]
        }
        if (names.all { it != null }) return names.joinToString(",")
        return rows.joinToString(";") { row -> row.joinToString(",") { String.format(Locale.US, "%.4f", it) } }
    }

    companion object {
        /** How far from a right angle (as a cosine) and from a unit length the given rows may be. */
        private const val TOLERANCE = 0.05

        fun parse(text: String): AxisMapping? =
            if (';' in text) parseRows(text) else parseNames(text)

        private fun parseNames(text: String): AxisMapping? {
            val parts = text.split(',').map { it.trim().lowercase(Locale.US) }
            if (parts.size != 3) return null
            val rows = Array(3) { DoubleArray(3) }
            val used = HashSet<Int>()
            for ((index, part) in parts.withIndex()) {
                val negative = part.startsWith("-")
                val axis = "xyz".indexOf(part.removePrefix("-").removePrefix("+").singleOrNull() ?: return null)
                if (axis < 0 || !used.add(axis)) return null
                rows[index][axis] = if (negative) -1.0 else 1.0
            }
            // Axis names may mirror (an odd number of minus signs): only rows of numbers are held to right-handedness.
            return AxisMapping(rows)
        }

        private fun parseRows(text: String): AxisMapping? {
            val parts = text.split(';')
            if (parts.size != 3) return null
            val rows = Array(3) { index ->
                val numbers = parts[index].split(',').map { it.trim().toDoubleOrNull() ?: return null }
                if (numbers.size != 3 || numbers.any { !it.isFinite() }) return null
                val length = Math.sqrt(numbers.sumOf { it * it })
                if (kotlin.math.abs(length - 1.0) > TOLERANCE) return null
                DoubleArray(3) { numbers[it] / length }
            }
            for (i in 0..2) for (j in i + 1..2) if (kotlin.math.abs(dot(rows[i], rows[j])) > TOLERANCE) return null
            if (determinant(rows) <= 0) return null
            return AxisMapping(rows)
        }

        private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        private fun determinant(m: Array<DoubleArray>): Double =
            m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) -
                m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0]) +
                m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0])
    }
}
