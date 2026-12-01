package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.glance.CarPlayGlance
import com.shilapi.xcertplay.host.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, qualifiers = "ru")
class GeelyHudBroadcastsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun noTurnWithoutARouteOrAConnection() {
        assertNull(GeelyHudBroadcasts.turn(context, CarPlayGlance.Snapshot(connected = true)))
        assertNull(GeelyHudBroadcasts.turn(context, CarPlayGlance.Snapshot(connected = false, maneuverType = 2)))
    }

    @Test fun aTurnCarriesArrowDistanceRoadAndTripAsTheWidgetShowsThem() {
        val turn = GeelyHudBroadcasts.turn(
            context,
            CarPlayGlance.Snapshot(
                connected = true, maneuverType = 2, distanceMeters = 247, road = "Ахмедьярова",
                remainingSeconds = 14 * 60L + 10, remainingMeters = 5_040,
            ),
        )!!
        assertEquals(R.drawable.ic_maneuver_right, turn.arrow)
        assertEquals("250 м", turn.distance)
        assertEquals("Ахмедьярова", turn.road)
        assertEquals("5,0 км", turn.remainingDistance)
        assertEquals("14 мин", turn.remainingTime)
        assertNull(turn.arrival)
    }

    @Test fun theProgressLineIsJoinedAsMConfigJoinsIt() {
        val turn = GeelyHudTurn(
            arrow = 0, exit = null, distance = "250 м", road = "",
            arrival = "11:49", remainingDistance = "5,0 км", remainingTime = "14 мин",
        )
        assertEquals("5,0 км • 14 мин • 11:49", GeelyHudBroadcasts.progress(turn))
        assertEquals("14 мин", GeelyHudBroadcasts.progress(turn.copy(arrival = null, remainingDistance = "")))
    }

    @Test fun longDistancesAndDurations() {
        val turn = GeelyHudBroadcasts.turn(
            context,
            CarPlayGlance.Snapshot(
                connected = true, maneuverType = 1, distanceMeters = 12_400,
                remainingSeconds = 2 * 3600L + 5 * 60, remainingMeters = 125_600,
            ),
        )!!
        assertEquals("12 км", turn.distance)
        assertEquals("126 км", turn.remainingDistance)
        assertEquals("2 ч 05 мин", turn.remainingTime)
    }

    @Test fun theNextManeuverIsAddedToTheStreet() {
        val withRoad = GeelyHudBroadcasts.turn(
            context,
            CarPlayGlance.Snapshot(connected = true, maneuverType = 2, road = "Ахмедьярова", nextManeuverType = 1),
        )!!
        assertEquals("Ахмедьярова · затем налево", withRoad.road)
        val noRoad = GeelyHudBroadcasts.turn(
            context, CarPlayGlance.Snapshot(connected = true, maneuverType = 2, nextManeuverType = 30),
        )!!
        assertEquals("Затем по кольцу, 3-й съезд", noRoad.road)
    }

    @Test fun theStartStepHasNoArrowAndARoundaboutCarriesItsExit() {
        val start = GeelyHudBroadcasts.turn(
            context, CarPlayGlance.Snapshot(connected = true, maneuverType = 11, road = "ул. Ахмедьярова"),
        )!!
        assertEquals(0, start.arrow)
        assertEquals("0 м", start.distance)
        val roundabout = GeelyHudBroadcasts.turn(
            context, CarPlayGlance.Snapshot(connected = true, maneuverType = 29, distanceMeters = 300),
        )!!
        assertEquals(R.drawable.ic_maneuver_roundabout, roundabout.arrow)
        assertEquals(2, roundabout.exit)
    }

    @Test fun roundingPicksTheUnitAndTheLastMinuteIsOne() {
        fun turn(meters: Int, seconds: Long) = GeelyHudBroadcasts.turn(
            context, CarPlayGlance.Snapshot(connected = true, maneuverType = 2, distanceMeters = meters, remainingSeconds = seconds),
        )!!
        assertEquals("990 м", turn(994, 600).distance)
        assertEquals("1,0 км", turn(997, 600).distance)
        assertEquals("10 км", turn(9_960, 600).distance)
        assertEquals("1 мин", turn(100, 20).remainingTime)
    }

    @Test fun aTurnWithoutAStreetSendsAZeroWidthSpaceToClearThePreviousOne() {
        val turn = GeelyHudTurn(0, null, "500 м", "", null, null, null)
        assertEquals("\u200B", GeelyHudBroadcasts.street(turn))
        assertEquals("ул. Абая", GeelyHudBroadcasts.street(turn.copy(road = "ул. Абая")))
    }

    @Test fun carPlayManeuversPickTheHeadUnitsOwnArrows() {
        val hud = GeelyHudBroadcasts
        assertEquals(102, hud.stockArrow(1, 0))
        assertEquals(103, hud.stockArrow(2, 0))
        assertEquals(109, hud.stockArrow(3, 0))
        assertEquals(106, hud.stockArrow(47, 0))
        assertEquals(105, hud.stockArrow(50, 0))
        assertEquals(108, hud.stockArrow(4, 0))
        assertEquals(119, hud.stockArrow(4, 1))
        assertEquals(115, hud.stockArrow(12, 0))
        assertNull(hud.stockArrow(99, 0))
    }

    @Test fun roundaboutExitsUpToTenUseTheNumberedStockArrowsOfTheTrafficSide() {
        val hud = GeelyHudBroadcasts
        assertEquals(121, hud.stockArrow(28, 0))
        assertEquals(130, hud.stockArrow(37, 0))
        assertEquals(133, hud.stockArrow(30, 1))
        assertEquals(183, hud.stockArrow(38, 0))
        assertEquals(true, hud.stockShowsExit(123))
        assertEquals(false, hud.stockShowsExit(183))
        assertEquals(false, hud.stockShowsExit(null))
    }
}
