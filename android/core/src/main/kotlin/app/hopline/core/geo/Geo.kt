package app.hopline.core.geo

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A position fix in 1e-7 degrees (about 1 cm), as sent on the wire, with its accuracy in metres. */
data class GeoFix(val latE7: Int, val lonE7: Int, val accuracyM: Int) {
    val latDeg: Double get() = latE7 / E7
    val lonDeg: Double get() = lonE7 / E7

    companion object {
        private const val E7 = 1e7

        fun of(latDeg: Double, lonDeg: Double, accuracyM: Float): GeoFix =
            GeoFix((latDeg * E7).roundToInt(), (lonDeg * E7).roundToInt(), accuracyM.roundToInt().coerceIn(0, 0xFFFF))
    }
}

/** A rider's fix as shared in a heartbeat: [ageS] is how old it was when sent. */
data class SharedLocation(val fix: GeoFix, val ageS: Int)

/** Great-circle distance and initial bearing; accurate to well under a metre at riding distances. */
object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceM(a: GeoFix, b: GeoFix): Double {
        val dLat = Math.toRadians(b.latDeg - a.latDeg)
        val dLon = Math.toRadians(b.lonDeg - a.lonDeg)
        val h = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(a.latDeg)) * cos(Math.toRadians(b.latDeg)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }

    private val CARDINALS = listOf(
        "north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west",
    )

    /** The nearest of eight compass directions for [bearingDeg], e.g. "south-west". */
    fun cardinal(bearingDeg: Int): String = CARDINALS[Math.floorMod(bearingDeg + 22, 360) / 45]

    /** Speakable distance: metres up to 1 km, then kilometres with one decimal. */
    fun spokenDistance(metres: Int): String =
        if (metres < 1000) "$metres metres" else "%.1f kilometres".format(java.util.Locale.US, metres / 1000.0)

    /** Degrees clockwise from true north, 0 until 360, for the direction from [a] towards [b]. */
    fun bearingDeg(a: GeoFix, b: GeoFix): Double {
        val lat1 = Math.toRadians(a.latDeg)
        val lat2 = Math.toRadians(b.latDeg)
        val dLon = Math.toRadians(b.lonDeg - a.lonDeg)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }
}
