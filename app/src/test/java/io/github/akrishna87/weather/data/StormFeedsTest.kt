package io.github.akrishna87.weather.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StormFeedsTest {
    private fun polygon(vararg p: Pair<Double, Double>) =
        """{"geometry":{"type":"Polygon","coordinates":[[${p.joinToString { "[${it.first},${it.second}]" }}]]},"properties":{}}"""

    @Test
    fun windAreaAcrossTheDateLineIsCentredOnIt() {
        val t = StormFeeds.parseTrack("""{"features":[${polygon(179.0 to -18.0, -179.0 to -18.0, -179.0 to -16.0, 179.0 to -16.0)}]}""")
        assertEquals(180.0, kotlin.math.abs(t.points.single().lon), 1e-9)
        assertEquals(-17.0, t.points.single().lat, 1e-9)
    }

    @Test
    fun anEmptyWindAreaDoesNotLoseTheTrack() {
        val t = StormFeeds.parseTrack("""{"features":[${polygon()},${polygon(80.0 to 10.0, 82.0 to 10.0, 81.0 to 13.0)}]}""")
        assertEquals(81.0, t.points.single().lon, 1e-9)
    }

    @Test
    fun longitudesWrapHoweverFarTheMapIsDragged() {
        assertEquals(20.0, normLon(-700.0), 1e-9)
        assertEquals(-170.0, normLon(190.0), 1e-9)
        assertEquals(80.0, normLon(80.0), 1e-9)
    }

    @Test
    fun usTerritoriesUseTheNationalWeatherService() {
        fun place(cc: String) = Place("x", "", "", cc, 18.4, -66.1)
        assertTrue(place("PR").inUsa)
        assertTrue(place("us").inUsa)
        assertFalse(place("IN").inUsa)
    }
}
