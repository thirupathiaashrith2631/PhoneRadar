package com.aashrith.phoneradar

import kotlin.math.*

object LocationMath {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2.0 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1.0 - a))
    }

    /** Initial bearing clockwise from true north, in degrees [0, 360). */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun cardinal(degrees: Double): String {
        val labels = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return labels[((degrees + 22.5) / 45.0).toInt() % 8]
    }

    /** Local tangent-plane coordinates for a radar display, metres east/north. */
    fun eastNorthMeters(
        originLat: Double, originLon: Double, targetLat: Double, targetLon: Double
    ): Pair<Double, Double> {
        val meanLat = Math.toRadians((originLat + targetLat) / 2.0)
        val east = Math.toRadians(targetLon - originLon) * EARTH_RADIUS_M * cos(meanLat)
        val north = Math.toRadians(targetLat - originLat) * EARTH_RADIUS_M
        return east to north
    }
}
