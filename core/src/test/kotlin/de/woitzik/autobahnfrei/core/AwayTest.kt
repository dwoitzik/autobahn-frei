package de.woitzik.autobahnfrei.core

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The distance that decides how seldom the phone may look for its position. */
class AwayTest {
    private val data = Sim.network

    @Test fun neverPromisesMoreDistanceThanThereIs() {
        val rnd = Random(7)
        // Points along the lines at most 200 m apart: some straight stretches have none for kilometres.
        val points = ArrayList<Pair<Double, Double>>()
        for (l in data.chains + data.others) for (i in 0 until l.size - 1) {
            val n = (Geo.distance(l.lat[i], l.lon[i], l.lat[i + 1], l.lon[i + 1]) / 200).toInt() + 1
            for (k in 0..n) points += l.lat[i] + (l.lat[i + 1] - l.lat[i]) * k / n to l.lon[i] + (l.lon[i + 1] - l.lon[i]) * k / n
        }
        var seldom = 0
        repeat(150) {
            val lat = 47.5 + rnd.nextDouble() * 7
            val lon = 6.2 + rnd.nextDouble() * 8.5
            val real = points.minOf { (a, b) -> Geo.distance(lat, lon, a, b) }
            val said = data.away(lat, lon)
            assertTrue(said <= real, "$lat $lon: said $said, real $real")
            if (said >= 2700) seldom++
        }
        println("$seldom of 150 random places save power")
        assertTrue(seldom > 75)
    }

    @Test fun zeroOnEveryAutobahn() {
        for (c in data.chains) for (i in 0 until c.size step 20) assertEquals(0.0, data.away(c.lat[i], c.lon[i]))
    }

    @Test fun prague() = assertEquals(RoadData.FAR, data.away(50.0755, 14.4378))

    @Test fun versionAloneMatches() =
        assertEquals(data.version, java.io.File("../app/src/main/assets/roads.bin").inputStream().use(RoadData::version))
}
