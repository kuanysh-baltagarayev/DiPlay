package com.shilapi.xcertplay.transport

import java.util.Locale

/**
 * One three-axis reading of the head unit's gyroscope (degrees/second) or accelerometer (g, gravity
 * included), already turned into the axes sent to the iPhone; [elapsedMillis] is on the monotonic clock
 * since boot, the same clock as the wheel speed's `$PASCD`.
 */
data class VehicleMotionSample(val elapsedMillis: Long, val x: Double, val y: Double, val z: Double)

/** Gyroscope and accelerometer readings for the iPhone's dead reckoning; sampled in the background. */
interface VehicleMotionSource {
    fun start()

    fun stop()

    /** Gyroscope readings since the previous call, oldest first; empty when there are none. */
    fun drainGyro(): List<VehicleMotionSample>

    /** Accelerometer readings since the previous call, oldest first; empty when there are none. */
    fun drainAccelerometer(): List<VehicleMotionSample>
}

/**
 * Apple's vehicle gyroscope (`$PAGCD`) and accelerometer (`$PAACD`) sentences. Their parameter ids come
 * from Apple's iAP2 message catalog (Xcode's CarPlay Simulator): VehicleGyroData 21 and
 * VehicleAccelerometerData 22 in the LocationInformation identification component, 5 and 6 in
 * StartLocationInformation. The field layout is not public; it is laid out like `$PASCD`, which matches
 * a production head unit:
 *
 * - `$PAGCD,<first sample, s>,<n>,<offset s>,<x>,<y>,<z>,…` in degrees/second;
 * - `$PAACD,<first sample, s>,<gravity m/s²>,<n>,<offset s>,<x>,<y>,<z>,…` in g.
 *
 * Which way Apple's axes point is not known either: the axes are chosen on the head unit (`GeelyImu`).
 */
object VehicleMotionNmea {
    /** StartLocationInformation selectors. */
    const val VEHICLE_GYRO_DATA = 5
    const val VEHICLE_ACCELEROMETER_DATA = 6

    /** LocationInformation identification component parameters. */
    const val IDENTIFICATION_GYRO = 21
    const val IDENTIFICATION_ACCELEROMETER = 22

    /** Standard gravity, sent as the accelerometer's reference so that g can be turned back into m/s². */
    const val STANDARD_GRAVITY = 9.80665

    /** Apple's limit of samples in one sentence. */
    const val MAX_SAMPLES = 50

    fun gyro(samples: List<VehicleMotionSample>): String? = sentence("PAGCD", null, samples, "%.3f")

    fun accelerometer(samples: List<VehicleMotionSample>): String? =
        sentence("PAACD", format("%.5f", STANDARD_GRAVITY), samples, "%.4f")

    private fun sentence(type: String, reference: String?, samples: List<VehicleMotionSample>, axis: String): String? {
        val sent = samples.takeLast(MAX_SAMPLES).takeIf { it.isNotEmpty() } ?: return null
        val start = sent.first().elapsedMillis
        val body = buildString {
            append(type).append(',').append(format("%.3f", start / 1000.0))
            if (reference != null) append(',').append(reference)
            append(',').append(sent.size)
            for (sample in sent) {
                append(',').append(format("%.2f", (sample.elapsedMillis - start) / 1000.0))
                append(',').append(format(axis, sample.x))
                append(',').append(format(axis, sample.y))
                append(',').append(format(axis, sample.z))
            }
        }
        var checksum = 0
        for (character in body) checksum = checksum xor character.code
        return "$$body*${format("%02X", checksum)}\r\n"
    }

    private fun format(format: String, vararg arguments: Any): String = String.format(Locale.US, format, *arguments)
}

/**
 * Adds `$PAGCD`/`$PAACD` to [inner]'s sentences when the iPhone asked for them. [motion] runs while the
 * iPhone takes location (whether or not it asked for these two), so the head unit can record its sensors
 * to learn their axes ([VehicleMotionSource.start] is also its recorder's start).
 */
class VehicleMotionLocationProvider(
    private val inner: Iap2LocationProvider,
    private val motion: VehicleMotionSource,
    private val log: (String) -> Unit = {},
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : Iap2LocationProvider {
    @Volatile private var gyroRequested = false
    @Volatile private var accelerometerRequested = false
    private var windowStart = -1L
    private var gyroSentences = 0
    private var gyroSamples = 0
    private var accelerometerSentences = 0
    private var accelerometerSamples = 0

    override fun onRequested(components: Set<Int>) {
        gyroRequested = VehicleMotionNmea.VEHICLE_GYRO_DATA in components
        accelerometerRequested = VehicleMotionNmea.VEHICLE_ACCELEROMETER_DATA in components
        log("Vehicle motion: iPhone asked for gyro=$gyroRequested accelerometer=$accelerometerRequested")
        inner.onRequested(components)
    }

    override fun start(): Boolean {
        val started = inner.start()
        motion.start()
        return started || gyroRequested || accelerometerRequested
    }

    override fun stop() {
        motion.stop()
        inner.stop()
    }

    override fun latestNmea(): String? {
        val base = inner.latestNmea()
        // Drained every time, so that what was not asked for does not pile up.
        val gyro = motion.drainGyro()
        val accelerometer = motion.drainAccelerometer()
        val gyroSentence = if (gyroRequested) VehicleMotionNmea.gyro(gyro) else null
        val accelerometerSentence = if (accelerometerRequested) VehicleMotionNmea.accelerometer(accelerometer) else null
        record(gyroSentence?.let { minOf(gyro.size, VehicleMotionNmea.MAX_SAMPLES) },
            accelerometerSentence?.let { minOf(accelerometer.size, VehicleMotionNmea.MAX_SAMPLES) })
        if (gyroSentence == null && accelerometerSentence == null) return base
        return base.orEmpty() + gyroSentence.orEmpty() + accelerometerSentence.orEmpty()
    }

    private fun record(gyro: Int?, accelerometer: Int?) {
        val now = nowMillis()
        if (windowStart < 0) windowStart = now
        if (gyro != null) {
            gyroSentences++
            gyroSamples += gyro
        }
        if (accelerometer != null) {
            accelerometerSentences++
            accelerometerSamples += accelerometer
        }
        if (now - windowStart < SUMMARY_MILLIS) return
        if (gyroRequested || accelerometerRequested) {
            log("Vehicle motion: last ${(now - windowStart) / 1000} s gyroSentences=$gyroSentences " +
                "gyroSamples=$gyroSamples accelerometerSentences=$accelerometerSentences " +
                "accelerometerSamples=$accelerometerSamples")
        }
        windowStart = now
        gyroSentences = 0
        gyroSamples = 0
        accelerometerSentences = 0
        accelerometerSamples = 0
    }

    internal companion object {
        const val SUMMARY_MILLIS = 60_000L
    }
}
