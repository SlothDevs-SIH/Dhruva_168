package com.dhruvaapp.kt.auto

import com.dhruvaapp.kt.fusion.NavigationMode
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.navigation.RouteStep
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Pure-Kotlin mirror of Android Auto maneuver types (zero Android imports for JVM tests). */
enum class CarManeuverKind {
    DEPART,
    ARRIVE,
    STRAIGHT,
    SLIGHT_LEFT,
    TURN_LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    TURN_RIGHT,
    SHARP_RIGHT,
    UTURN,
    ROUNDABOUT,
    MERGE,
    FORK_LEFT,
    FORK_RIGHT,
}

/** Distance display helper (value, unitIsKilometers). */
data class CarFormattedDistance(val value: Double, val isKilometers: Boolean)

/**
 * Pure mapping helpers connecting Dhruva's navigation/fusion models to
 * Android Auto's `NavigationTemplate` (`RoutingInfo`, `MessageInfo`, `TravelEstimate`).
 */
object CarNavigationMapper {

    const val MIN_TEMPLATE_INVALIDATE_INTERVAL_MS = 1_000L

    fun mapManeuver(step: RouteStep): CarManeuverKind {
        val type = step.type.lowercase()
        val mod = step.modifier?.lowercase().orEmpty()
        return when (type) {
            "depart" -> CarManeuverKind.DEPART
            "arrive" -> CarManeuverKind.ARRIVE
            "roundabout", "rotary" -> CarManeuverKind.ROUNDABOUT
            "merge" -> CarManeuverKind.MERGE
            "fork" -> if (mod.contains("left")) CarManeuverKind.FORK_LEFT else if (mod.contains("right")) CarManeuverKind.FORK_RIGHT else CarManeuverKind.STRAIGHT
            else -> when {
                mod.contains("uturn") || mod.contains("u-turn") -> CarManeuverKind.UTURN
                mod.contains("sharp left") -> CarManeuverKind.SHARP_LEFT
                mod.contains("slight left") -> CarManeuverKind.SLIGHT_LEFT
                mod.contains("left") -> CarManeuverKind.TURN_LEFT
                mod.contains("sharp right") -> CarManeuverKind.SHARP_RIGHT
                mod.contains("slight right") -> CarManeuverKind.SLIGHT_RIGHT
                mod.contains("right") -> CarManeuverKind.TURN_RIGHT
                else -> CarManeuverKind.STRAIGHT
            }
        }
    }

    fun formatDistance(distanceM: Double): CarFormattedDistance {
        val safe = if (distanceM.isFinite()) max(0.0, distanceM) else 0.0
        return if (safe < 1000.0) {
            val roundedM = (safe / 10.0).roundToInt() * 10
            CarFormattedDistance(value = roundedM.toDouble(), isKilometers = false)
        } else {
            val km = (safe / 100.0).roundToInt() / 10.0
            CarFormattedDistance(value = km, isKilometers = true)
        }
    }

    /** Remaining duration proportional to the fetched route's distance and duration. */
    fun estimateRemainingDurationSec(route: RouteData, remainingDistanceM: Double): Long {
        val totalM = max(1.0, route.distanceKm * 1000.0)
        val totalSec = max(0.0, route.durationMin * 60.0)
        val fraction = (max(0.0, remainingDistanceM) / totalM).coerceIn(0.0, 1.5)
        return (totalSec * fraction).roundToLong()
    }

    /** Compact status header shown in idle/free-roam mode on the car screen. */
    fun formatFreeRoamTitle(
        mode: NavigationMode,
        speedKmh: Double?,
        hasOrigin: Boolean,
        hasCarSpeed: Boolean,
    ): String {
        if (!hasOrigin) {
            return if (hasCarSpeed && speedKmh != null) {
                "Waiting for GPS · ${speedKmh.roundToInt()} km/h"
            } else {
                "DHRUVA · Waiting for GPS"
            }
        }
        val roundedSpeed = speedKmh?.let { if (it < 2.5) 0 else it.roundToInt() } ?: 0
        return when (mode) {
            NavigationMode.GNSS_PRIMARY ->
                if (hasCarSpeed) "$roundedSpeed km/h · GNSS + Car speed" else "$roundedSpeed km/h · GNSS live"
            NavigationMode.VEHICLE_SPEED_ASSISTED ->
                "GNSS LOST · $roundedSpeed km/h (Car speed)"
            NavigationMode.PHONE_INERTIAL_FALLBACK ->
                "GNSS LOST · $roundedSpeed km/h (Phone)"
        }
    }

    /**
     * Rate-limits `Screen.invalidate()` so Android Auto hosts never throttle updates:
     * invalidates immediately when the content key changes after the minimum interval.
     */
    fun shouldInvalidateTemplate(
        nowMs: Long,
        lastInvalidateMs: Long,
        lastContentKey: String?,
        newContentKey: String,
        minIntervalMs: Long = MIN_TEMPLATE_INVALIDATE_INTERVAL_MS,
    ): Boolean {
        if (lastContentKey == newContentKey) return false
        return lastInvalidateMs == 0L || (nowMs - lastInvalidateMs) >= minIntervalMs
    }
}
