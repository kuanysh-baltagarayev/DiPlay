package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.glance.CarPlayGlance
import com.shilapi.xcertplay.host.R
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One turn as MConfig+ draws it on the HUD; null fields are not sent. */
internal data class GeelyHudTurn(
    /** Arrow drawable, or 0 for none (CarPlay shows no icon for "proceed to the route"). */
    val arrow: Int,
    /** Roundabout exit drawn on the arrow, 1..19. */
    val exit: Int?,
    val distance: String,
    val road: String,
    val arrival: String?,
    val remainingDistance: String?,
    val remainingTime: String?,
    /** The head unit's own ECARX arrow (`ic_turn_<id>` of `com.ecarx.hud`), or null to draw [arrow]. */
    val stockArrow: Int? = null,
)

/**
 * Sends CarPlay's next turn to MConfig+ (`plus.monjaro`), which draws it on the Geely/ECARX
 * windshield HUD. MConfig+ takes navigation from the broadcasts of the patched Yandex Navigator
 * (`com.yandex.*`); from 48.1 it also takes `hud.NAVI_ALIVE` as a watchdog and `hud.NAVI_END` to
 * clear the HUD. Runs only where MConfig+ or the cluster dashboard mSpeed is installed; the turn
 * comes from [CarPlayGlance].
 *
 * mSpeed (`ru.stellar.mspeed`, a cluster dashboard) gets the turn as MConfig+ passes it on,
 * `plus.monjaro.NAVIGATION_UPDATE`, at the same 1-3 s pace: it hides its route card after 12 s
 * without an update, and MConfig+ passes a turn on only when it changes. Not as `com.yandex.*`:
 * mSpeed reads `DISTANCE` as the distance to the turn, MConfig+ as what is left of the route.
 */
internal object GeelyHudBroadcasts {
    private const val TAG = "DiPlay-GeelyHud"
    const val MCONFIG_PACKAGE = "plus.monjaro"
    private const val MSPEED_PACKAGE = "ru.stellar.mspeed"
    const val ACTION_MANEUVER = "com.yandex.MANEUVER"
    const val ACTION_DISTANCE_TO_TURN = "com.yandex.NIXT"
    const val ACTION_STREET = "com.yandex.NEXTSTREET"
    const val ACTION_ARRIVAL = "com.yandex.ARRIVAL"
    const val ACTION_REMAINING_DISTANCE = "com.yandex.DISTANCE"
    const val ACTION_REMAINING_TIME = "com.yandex.TIME"
    const val ACTION_ALIVE = "hud.NAVI_ALIVE"
    const val ACTION_END = "hud.NAVI_END"
    const val ACTION_NAVIGATION_UPDATE = "plus.monjaro.NAVIGATION_UPDATE"
    const val ACTION_NAVIGATION_ENDED = "plus.monjaro.NAVIGATION_ENDED"
    private const val TICK_MILLIS = 1_000L
    /** MConfig+ 48.1 clears the HUD after 10 s without `hud.NAVI_ALIVE`. */
    private const val RESEND_MILLIS = 3_000L
    /** Side of the arrow bitmap in pixels, as the patched Yandex Navigator sends it; MConfig+ scales it. */
    private const val ARROW_BITMAP_SIZE = 128
    /** CarPlay shows this step ("towards ...") without an icon. */
    private const val PROCEED_TO_ROUTE = 11
    /** The head unit's HUD app, whose `ic_turn_101..192` are ECARX's own turn arrows. */
    private const val STOCK_HUD_PACKAGE = "com.ecarx.hud"
    private const val NO_STREET = "\u200B"

    private val worker by lazy { Handler(HandlerThread("diplay-geely-hud").apply { start() }.looper) }
    @Volatile private var context: Context? = null
    private var sent: GeelyHudTurn? = null // worker thread
    private var sentAt = 0L // worker thread
    private var arrowKey: Triple<Int, Int?, Int?>? = null // worker thread
    private var stockContext: Context? = null // worker thread
    private var stockFailureLogged = false // worker thread
    private val stockMissing = HashSet<Int>() // worker thread: ids already logged as missing
    private var arrowBitmap: Bitmap? = null // worker thread
    private var arrowPng: ByteArray? = null // worker thread

    private val tick = object : Runnable {
        override fun run() {
            runCatching { update() }.onFailure { Log.w(TAG, "HUD update failed", it) }
            worker.postDelayed(this, TICK_MILLIS)
        }
    }

    fun attach(appContext: Context) {
        if (context != null) return
        val app = appContext.applicationContext
        if (!installed(app) && !installed(app, MSPEED_PACKAGE)) return
        context = app
        worker.post(tick)
        Log.i(TAG, "sending CarPlay guidance to MConfig+ and mSpeed")
    }

    /** Whether MConfig+ is installed. */
    internal fun installed(context: Context): Boolean = installed(context, MCONFIG_PACKAGE)

    private fun installed(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun update() {
        val app = context ?: return
        val turn = turn(app, CarPlayGlance.hudSnapshot())
        val now = SystemClock.elapsedRealtime()
        if (turn == null) {
            if (sent != null) {
                send(app, Intent(ACTION_END))
                app.sendBroadcast(Intent(ACTION_NAVIGATION_ENDED).setPackage(MSPEED_PACKAGE))
                sent = null
                Log.i(TAG, "route ended")
            }
            return
        }
        if (turn == sent && now - sentAt < RESEND_MILLIS) return
        if (turn != sent) Log.i(TAG, "turn ${turn.distance} '${turn.road}'")
        sendTurn(app, turn)
        sent = turn
        sentAt = now
    }

    private fun sendTurn(context: Context, turn: GeelyHudTurn) {
        val arrow = arrow(context, turn.arrow, turn.exit, turn.stockArrow)
        arrow?.let { send(context, Intent(ACTION_MANEUVER).putExtra("maneuver_bitmap", it)) }
        send(context, Intent(ACTION_DISTANCE_TO_TURN).putExtra("next_text", turn.distance))
        send(context, Intent(ACTION_STREET).putExtra("next_street", street(turn)))
        turn.arrival?.let { send(context, Intent(ACTION_ARRIVAL).putExtra("Arrival_text", it)) }
        turn.remainingDistance?.let { send(context, Intent(ACTION_REMAINING_DISTANCE).putExtra("Distance_text", it)) }
        turn.remainingTime?.let { send(context, Intent(ACTION_REMAINING_TIME).putExtra("Time_text", it)) }
        send(context, Intent(ACTION_ALIVE))
        // The same fields MConfig+ 48.2 puts in its NAVIGATION_UPDATE, so mSpeed shows one card from both.
        val update = Intent(ACTION_NAVIGATION_UPDATE)
            .putExtra("title", turn.distance)
            .putExtra("text", turn.road)
            .putExtra("subtext", progress(turn))
            .putExtra("source", "diplay")
            .putExtra("timestamp", System.currentTimeMillis())
        val png = arrowPng.takeIf { arrow != null }
        if (png != null) {
            update.putExtra("has_image", true).putExtra("image_bytes", png)
                .putExtra("image_width", ARROW_BITMAP_SIZE).putExtra("image_height", ARROW_BITMAP_SIZE)
        } else {
            update.putExtra("has_image", false)
        }
        context.sendBroadcast(update.setPackage(MSPEED_PACKAGE))
    }

    /**
     * The street line for MConfig+. It keeps the previous turn's street for a few seconds when none follows, and
     * ignores an empty one or a space, so a turn without a street sends a zero-width space (tried on the car).
     */
    internal fun street(turn: GeelyHudTurn): String = turn.road.ifEmpty { NO_STREET }

    /** What is left of the route, as MConfig+ joins it for `subtext`: "5,0 км • 14 мин • 11:49". */
    internal fun progress(turn: GeelyHudTurn): String =
        listOfNotNull(turn.remainingDistance, turn.remainingTime, turn.arrival).filter { it.isNotBlank() }.joinToString(" • ")

    private fun send(context: Context, intent: Intent) {
        context.sendBroadcast(intent.setPackage(MCONFIG_PACKAGE))
    }

    fun turn(context: Context, glance: CarPlayGlance.Snapshot): GeelyHudTurn? {
        val type = glance.maneuverType ?: return null
        if (!glance.connected) return null
        val proceed = type == PROCEED_TO_ROUTE
        return GeelyHudTurn(
            arrow = if (proceed) 0 else NavigationWidgetUpdater.arrow(type, glance.drivingSide),
            exit = (type - 27).takeIf { type in 28..46 },
            stockArrow = if (proceed) null else stockArrow(type, glance.drivingSide),
            // Always a distance: MConfig+ shows no navigation until it has one, and ignores an empty one.
            distance = distance(context, glance.distanceMeters.toLong()),
            road = withThen(glance.road, glance.nextManeuverType?.let(::word).orEmpty()),
            arrival = glance.arrivalEpochSeconds?.takeIf { it > 0 }?.let {
                SimpleDateFormat("HH:mm", Locale.US).format(Date(it * 1000))
            },
            remainingDistance = glance.remainingMeters?.let { distance(context, it) },
            remainingTime = glance.remainingSeconds?.let { duration(context, it) },
        )
    }

    // A blank bitmap for no arrow, so MConfig+ does not keep showing the previous one.
    private fun arrow(context: Context, res: Int, exit: Int?, stock: Int?): Bitmap? {
        val key = Triple(res, exit, stock)
        if (arrowKey == key) return arrowBitmap
        val bitmap = Bitmap.createBitmap(ARROW_BITMAP_SIZE, ARROW_BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val own = stock?.let { stockDrawable(context, it) }
        val drawable = own ?: if (res != 0) ContextCompat.getDrawable(context, res)?.mutate() ?: return null else null
        drawable?.let {
            it.setBounds(0, 0, ARROW_BITMAP_SIZE, ARROW_BITMAP_SIZE)
            it.draw(canvas)
        }
        // The stock roundabout arrows 121-140 carry the exit number themselves.
        if (exit != null && !(own != null && stockShowsExit(stock))) {
            val badge = ARROW_BITMAP_SIZE * 0.42f
            val cx = ARROW_BITMAP_SIZE - badge / 2f
            val cy = ARROW_BITMAP_SIZE - badge / 2f
            canvas.drawCircle(cx, cy, badge / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = badge * 0.62f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
            canvas.drawText(exit.toString(), cx, cy - (text.descent() + text.ascent()) / 2f, text)
        }
        // A stock arrow that could not be loaded is asked for again at the next tick.
        arrowKey = key.takeUnless { stock != null && own == null }
        arrowBitmap = bitmap
        arrowPng = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return bitmap
    }

    /**
     * The arrow the head unit's own HUD app draws, loaded from the installed `com.ecarx.hud` so its pictures are
     * not copied here; null where that app or that arrow is missing (then DiPlay's own arrow is drawn).
     */
    private fun stockDrawable(context: Context, id: Int): Drawable? = runCatching {
        val hud = stockContext ?: context.createPackageContext(STOCK_HUD_PACKAGE, 0).also { stockContext = it }
        val res = hud.resources.getIdentifier("ic_turn_$id", "drawable", STOCK_HUD_PACKAGE)
        if (res == 0) {
            if (stockMissing.add(id)) Log.w(TAG, "no stock HUD arrow ic_turn_$id, drawing DiPlay's own")
            null
        } else {
            hud.resources.getDrawable(res, null)?.mutate()
        }
    }.onFailure {
        // The HUD app may have been updated: build its context again next time.
        stockContext = null
        if (!stockFailureLogged) Log.w(TAG, "stock HUD arrows unavailable, drawing DiPlay's own", it)
        stockFailureLogged = true
    }.getOrNull()

    private fun withThen(road: String, then: String): String = when {
        then.isEmpty() -> road
        road.isEmpty() -> (if (russian()) "Затем " else "Then ") + then
        else -> road + (if (russian()) " · затем " else " · then ") + then
    }

    // MConfig+ is Russian-speaking; other languages get English.
    private fun russian(): Boolean = Locale.getDefault().language in setOf("ru", "uk", "kk", "be")

    /**
     * ECARX's own arrow (`ic_turn_<id>` of `com.ecarx.hud`) for Apple's RouteGuidanceManeuverType; null where it
     * has none. [drivingSide] 1 = left-hand traffic: U-turns to the right, roundabouts clockwise.
     */
    internal fun stockArrow(type: Int, drivingSide: Int): Int? {
        val leftHand = drivingSide == 1
        return when (type) {
            0, 3, 5, 9, 51 -> 109
            1, 20 -> 102
            2, 21 -> 103
            49, 52 -> 104
            50, 53 -> 105
            47 -> 106
            48 -> 107
            13 -> 147
            14 -> 148
            22 -> 151
            23 -> 152
            8 -> if (leftHand) 151 else 152
            4, 18, 19, 26 -> if (leftHand) 119 else 108
            6, 7 -> 183
            in 28..37 -> (if (leftHand) 130 else 120) + (type - 27)
            in 38..46 -> 183
            10, 12, 24, 25, 27 -> 115
            15, 16, 17 -> 184
            else -> null
        }
    }

    /** The stock roundabout arrows 121-140 show the exit number, so no badge is drawn on them. */
    internal fun stockShowsExit(stock: Int?): Boolean = stock != null && stock in 121..140

    /** Short name of Apple's RouteGuidanceManeuverType for the "then" hint; empty when it adds nothing. */
    fun word(type: Int): String = when (type) {
        1, 20 -> if (russian()) "налево" else "left"
        2, 21 -> if (russian()) "направо" else "right"
        47 -> if (russian()) "резко налево" else "sharp left"
        48 -> if (russian()) "резко направо" else "sharp right"
        13, 22, 49, 52 -> if (russian()) "левее" else "keep left"
        14, 23, 50, 53 -> if (russian()) "правее" else "keep right"
        4, 18, 19, 26 -> if (russian()) "разворот" else "U-turn"
        in 28..46 -> if (russian()) "по кольцу, ${type - 27}-й съезд" else "roundabout, exit ${type - 27}"
        6 -> if (russian()) "на кольцо" else "roundabout"
        10, 12, 24, 25, 27 -> if (russian()) "прибытие" else "arrive"
        else -> ""
    }

    // As the navigation widget shows them, with the unit chosen after rounding (995 m is "1,0 км").
    private fun distance(context: Context, meters: Long): String = when {
        meters < 995 -> context.getString(R.string.widget_distance_meters, ((meters + 5) / 10 * 10).toInt())
        meters < 9_950 -> context.getString(R.string.widget_distance_km_decimal, meters / 1000.0)
        else -> context.getString(R.string.widget_distance_km, ((meters + 500) / 1000).toInt())
    }

    private fun duration(context: Context, seconds: Long): String {
        val minutes = ((seconds + 30) / 60).toInt().coerceAtLeast(1)
        return if (minutes < 60) context.getString(R.string.widget_minutes, minutes)
        else context.getString(R.string.widget_hours_minutes, minutes / 60, minutes % 60)
    }
}
