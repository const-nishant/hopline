package app.hopline.core.geo

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeoTest {
    private val pune = GeoFix.of(18.5204, 73.8567, 5f)

    @Test
    fun `one hundredth of a degree north is about 1112 m due north`() {
        val north = GeoFix.of(18.5304, 73.8567, 5f)
        assertTrue(abs(Geo.distanceM(pune, north) - 1112.0) < 2, "${Geo.distanceM(pune, north)}")
        assertEquals(0.0, Geo.bearingDeg(pune, north), 0.01)
    }

    @Test
    fun `bearings cover east, south and west`() {
        assertEquals(90.0, Geo.bearingDeg(pune, GeoFix.of(18.5204, 73.8667, 5f)), 0.1)
        assertEquals(180.0, Geo.bearingDeg(pune, GeoFix.of(18.5104, 73.8567, 5f)), 0.01)
        assertEquals(270.0, Geo.bearingDeg(pune, GeoFix.of(18.5204, 73.8467, 5f)), 0.1)
    }

    @Test
    fun `directions and distances are spoken plainly`() {
        assertEquals(listOf("north", "north-east", "south", "north-west", "north"), listOf(0, 40, 181, 300, 350).map(Geo::cardinal))
        assertEquals("340 metres", Geo.spokenDistance(340))
        assertEquals("1.2 kilometres", Geo.spokenDistance(1234))
    }

    @Test
    fun `fixes keep centimetre precision on the wire`() {
        assertEquals(185_204_000, pune.latE7)
        assertEquals(18.5204, pune.latDeg, 1e-9)
        assertEquals(0, Geo.distanceM(pune, pune).toInt())
    }
}
