package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.transport.VehicleStatusProvider
import com.shilapi.xcertplay.transport.VehicleStatusSnapshot
import kotlin.math.roundToInt

/**
 * The Geely's range, low-fuel warning and outside temperature for the iPhone (CarPlay's vehicle status,
 * declared as a petrol car). What the iPhone does with them is not known: Apple Maps may offer fuel
 * stations on a low range; the outside temperature changed nothing visible on a BYD (upstream's notes).
 *
 * Off by default. `am broadcast -a com.shilapi.xcertplay.GEELY_VEHICLE_STATUS -p com.shihab.diplay --ez on true`
 * declares it from the next connection; optional extras: `--ei fuel_low 20` (percent of the tank),
 * `--ei range_low 100` (km), `--ei tank 60` (the tank in litres; 0 = the Monjaro's 60 l) and
 * `--es warn on|off|auto` (forces the warning for a test; not saved, back to auto when DiPlay restarts). Only `adb shell` (or root) may send it ([GeelyClusterMap.SHELL_ONLY]).
 */
internal object GeelyVehicleStatus : VehicleStatusProvider {
    private const val TAG = "DiPlay-GeelyVehicleStatus"
    const val ACTION = "com.shilapi.xcertplay.GEELY_VEHICLE_STATUS"
    private const val PREFS = "geely_vehicle_status"
    private const val KEY_ON = "on"
    private const val KEY_FUEL_LOW = "fuel_low"
    private const val KEY_RANGE_LOW = "range_low"
    private const val KEY_TANK = "tank"
    private const val DEFAULT_FUEL_LOW_PERCENT = 20
    private const val DEFAULT_RANGE_LOW_KM = 100
    /** Millilitres: 41800 with the tank about 3/4 full, while the car's own fill level read 70 %. */
    private const val SENSOR_FUEL = 1050112
    private const val SENSOR_TEMPERATURE_AMBIENT = 1051392 // °C
    /** SENSOR_TYPE_ENDURANCE_MILEAGE_FUEL, km. */
    private const val SENSOR_RANGE = 1054720
    /** The iPhone is updated every 30 s; reading twice as often keeps the value it gets fresh. */
    private const val READ_MILLIS = 15_000L
    /**
     * Low readings in a row before the warning goes on: just after the car starts the ECU may not have
     * set its values yet and a sensor may read 0 (as for the HUD's low range).
     */
    private const val LOW_READS = 2

    private val worker by lazy { Handler(HandlerThread("diplay-geely-vehicle-status").apply { start() }.looper) }
    @Volatile private var context: Context? = null
    @Volatile private var latest: VehicleStatusSnapshot? = null
    /** A forced warning for a test, null = from the readings. Not saved. */
    @Volatile private var forcedWarning: Boolean? = null
    private var warning = false // worker thread, with a hysteresis
    private var lowReads = 0 // worker thread: low readings in a row
    private var lastLogged: String? = null // worker thread

    @Synchronized
    fun attach(appContext: Context): GeelyVehicleStatus {
        if (context != null) return this
        val app = appContext.applicationContext
        context = app
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == ACTION) configure(intent)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION), GeelyClusterMap.SHELL_ONLY, null,
            ContextCompat.RECEIVER_EXPORTED)
        worker.post(tick)
        return this
    }

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether the vehicle status is declared at the next connection. */
    fun offered(appContext: Context): Boolean {
        attach(appContext)
        return prefs(appContext.applicationContext).getBoolean(KEY_ON, false)
    }

    /** The cached reading; never blocks. Null until the range has been read once. */
    override fun snapshot(): VehicleStatusSnapshot? = latest

    private fun configure(intent: Intent) {
        val app = context ?: return
        val prefs = prefs(app)
        val on = if (intent.hasExtra("on")) intent.getBooleanExtra("on", false) else prefs.getBoolean(KEY_ON, false)
        val fuelLow = intent.getIntExtra("fuel_low", prefs.getInt(KEY_FUEL_LOW, DEFAULT_FUEL_LOW_PERCENT)).coerceIn(0, 100)
        val rangeLow = intent.getIntExtra("range_low", prefs.getInt(KEY_RANGE_LOW, DEFAULT_RANGE_LOW_KM)).coerceIn(0, 1000)
        val tank = intent.getIntExtra("tank", prefs.getInt(KEY_TANK, 0)).coerceIn(0, 200)
        when (intent.getStringExtra("warn")) {
            "on" -> forcedWarning = true
            "off" -> forcedWarning = false
            "auto" -> forcedWarning = null
        }
        prefs.edit().putBoolean(KEY_ON, on).putInt(KEY_FUEL_LOW, fuelLow).putInt(KEY_RANGE_LOW, rangeLow)
            .putInt(KEY_TANK, tank).apply()
        Log.i(TAG, "vehicle status to the iPhone ${if (on) "on" else "off"} (from the next connection), " +
            "low below $fuelLow % or $rangeLow km, tank ${geelyTankLitres(tank)} l, " +
            "warning ${forcedWarning?.let { if (it) "forced on" else "forced off" } ?: "auto"}")
        worker.post { read() }
    }

    /** One chain on the worker: the reads are binder calls. */
    private val tick = object : Runnable {
        override fun run() {
            read()
            worker.postDelayed(this, READ_MILLIS)
        }
    }

    private fun read() {
        val app = context ?: return
        runCatching {
            val prefs = prefs(app)
            // Nothing is read while it is off; switching it on reads at once (configure).
            if (!prefs.getBoolean(KEY_ON, false)) return
            val rawFuel = EcarxWheelSpeed.latest(app, SENSOR_FUEL)
            val rawRange = EcarxWheelSpeed.latest(app, SENSOR_RANGE)
            val rawTemperature = EcarxWheelSpeed.latest(app, SENSOR_TEMPERATURE_AMBIENT)
            val fuelPercent = geelyFuelPercent(rawFuel, prefs.getInt(KEY_TANK, 0))
            val km = hudInfoRangeKm(rawRange)
            val low = geelyLowFuel(fuelPercent, km, warning, prefs.getInt(KEY_FUEL_LOW, DEFAULT_FUEL_LOW_PERCENT),
                prefs.getInt(KEY_RANGE_LOW, DEFAULT_RANGE_LOW_KM))
            lowReads = if (low) lowReads + 1 else 0
            warning = low && (warning || lowReads >= LOW_READS)
            val temperature = hudInfoTemperature(rawTemperature)?.roundToInt()
            latest = km?.let { VehicleStatusSnapshot.gasoline(it, forcedWarning ?: warning, temperature) }
            val line = "fuel raw $rawFuel (${fuelPercent?.let { "%.1f %%".format(it) }}), range raw $rawRange, " +
                "outside raw $rawTemperature -> ${latest ?: "nothing to send"}"
            if (line != lastLogged) {
                lastLogged = line
                Log.i(TAG, line)
            }
        }.onFailure { Log.w(TAG, "vehicle status read failed", it) }
    }
}

/**
 * The fuel left in percent of the tank: the sensor reads millilitres (checked on a Monjaro against the
 * car's own fill level, 2026-12-09). Nothing for a value that cannot be a fill level.
 */
internal fun geelyFuelPercent(raw: Float?, tankLitres: Int): Double? {
    if (raw == null || !raw.isFinite()) return null
    val percent = raw / 1000.0 * 100.0 / geelyTankLitres(tankLitres)
    return percent.takeIf { it in 0.0..110.0 }
}

/** The tank in litres: as set, or the Monjaro's 60 l when it is not (0). */
internal fun geelyTankLitres(set: Int): Int = if (set > 0) set else MONJARO_TANK_LITRES

/** From the car on 2026-12-09: 41.8 l in the tank while the car's own fill level read 70 %. */
private const val MONJARO_TANK_LITRES = 60

/**
 * The low-fuel warning: on below [lowPercent] of the tank or below [lowKm] of range; once on, off only
 * when both are clearly above (fuel sloshing near the threshold must not make it flicker).
 */
internal fun geelyLowFuel(fuelPercent: Double?, rangeKm: Int?, wasOn: Boolean, lowPercent: Int, lowKm: Int): Boolean {
    val low = (fuelPercent != null && fuelPercent < lowPercent) || (rangeKm != null && rangeKm < lowKm)
    if (low || !wasOn) return low
    val fuelClear = fuelPercent == null || fuelPercent >= lowPercent + FUEL_HYSTERESIS_PERCENT
    val rangeClear = rangeKm == null || rangeKm >= lowKm + RANGE_HYSTERESIS_KM
    return !(fuelClear && rangeClear)
}

private const val FUEL_HYSTERESIS_PERCENT = 3
private const val RANGE_HYSTERESIS_KM = 10
