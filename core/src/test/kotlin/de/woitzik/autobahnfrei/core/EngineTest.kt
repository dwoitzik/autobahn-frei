package de.woitzik.autobahnfrei.core

import de.woitzik.autobahnfrei.core.Sim.path
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Small artificial roads where every number can be checked by hand. */
class EngineTest {
    private fun chain(vararg s: Triple<Int, Kind, Int>, ref: String = "A 7", east: Double = 0.0, course: Double = 0.0): Chain {
        var a = 0
        val sections = s.map { (len, kind, limit) -> Section(a, a + len, kind, limit).also { a += len } }
        val n = a / 100 + 1
        val rad = Math.toRadians(course)
        val lat = DoubleArray(n) { 50 + it * 100 * cos(rad) / Geo.M_PER_DEG }
        val lon = DoubleArray(n) { 10 + (it * 100 * sin(rad) + east) / (Geo.M_PER_DEG * Geo.lonScale(50.0)) }
        return Chain(ref, "Nord", lat, lon, IntArray(n) { it * 100 }, sections)
    }

    private fun drive(c: Chain, data: RoadData = RoadData(1, listOf(c), emptyList()), kmh: Double = 144.0) =
        Sim.run(data, Sim.drive(c.path(0.0, c.length - 1.0), kmh), 0.0, kmh).said

    private fun free(m: Int) = Triple(m, Kind.FREE, 0)
    private fun limit(m: Int, v: Int) = Triple(m, Kind.LIMIT, v)

    @Test fun announcesStartAndEnd() {
        val said = drive(chain(limit(2000, 100), free(14000), limit(3000, 120)))
        assertEquals(listOf("Frei für 14 Kilometer", "Gleich 120"), said.map { it.what.text })
        assertEquals(2000.0, said[0].metre, 45.0)
        assertEquals(14000.0, said[1].metre, 45.0)
    }

    @Test fun shortFreeStretchStaysSilent() = assertEquals(0, drive(chain(limit(2000, 100), free(2900), limit(3000, 120))).size)

    @Test fun threeKilometresAreAnnounced() =
        assertEquals(listOf("Frei für 3 Kilometer", "Gleich 80"), drive(chain(limit(2000, 100), free(3100), limit(3000, 80))).map { it.what.text })

    @Test fun barelyThreeKilometresAtTheStart() =
        assertEquals(listOf("Frei für 3 Kilometer", "Gleich 80"), drive(chain(limit(2010, 100), free(3000), limit(3000, 80)), kmh = 230.0).map { it.what.text })

    @Test fun neverFreeOnDynamicUnknownOrTimed() {
        for (k in listOf(Kind.DYNAMIC, Kind.UNKNOWN, Kind.TIMED))
            assertEquals(0, drive(chain(limit(2000, 100), Triple(20000, k, 0), limit(3000, 120))).size, k.name)
    }

    @Test fun textForWhatFollows() {
        fun last(k: Kind, l: Int = 0) = drive(chain(limit(1000, 100), free(5000), Triple(3000, k, l))).last().what.text
        assertEquals("Gleich dynamisches Tempolimit", last(Kind.DYNAMIC))
        assertEquals("Gleich nicht mehr frei", last(Kind.UNKNOWN))
        assertEquals("Gleich 130", last(Kind.TIMED, 130))
    }

    @Test fun veryShortLimitDoesNotSwallowNextStretch() =
        assertEquals(
            listOf("Frei für 8 Kilometer", "Gleich 100", "Frei für 9 Kilometer", "Gleich 120"),
            drive(chain(limit(1000, 100), free(8000), limit(10, 100), free(9000), limit(2000, 120)), kmh = 200.0).map { it.what.text },
        )

    private fun timed(from: Int, to: Int, start: Long): List<String> {
        val c = chain(limit(1000, 100), free(4000), free(6000), limit(2000, 80))
        val s = c.sections.map { if (it.start == 5000) it.copy(kind = Kind.TIMED, limit = 130, from = from * 60, to = to * 60) else it }
        val t = Chain("A 7", "Nord", c.lat, c.lon, c.at, s)
        return Sim.run(RoadData(1, listOf(t), emptyList()), Sim.drive(t.path(0.0, t.length - 1.0), 144.0, start = start)).said.map { it.what.text }
    }

    private fun clock(h: Int, m: Int) = Sim.START + ((h * 60 + m) - 630) * 60_000L

    @Test fun timedLimitFollowsTheClock() {
        val on = listOf("Frei für 4 Kilometer", "Gleich 130")
        val off = listOf("Frei für 10 Kilometer", "Gleich 80")
        assertEquals(on, timed(6, 20, clock(12, 0)))
        assertEquals(off, timed(6, 20, clock(23, 0)))
        assertEquals(off, timed(22, 6, clock(12, 0)))
        assertEquals(on, timed(22, 6, clock(23, 50)))
        assertEquals(on, timed(22, 6, clock(3, 0)))
    }

    /** At the start the limit is still off, on arrival it is not: that must count. */
    @Test fun timedLimitStartingBeforeArrival() {
        assertEquals(listOf("Frei für 4 Kilometer", "Gleich 130"), timed(6, 20, clock(5, 57)))
        assertEquals(listOf("Frei für 10 Kilometer", "Gleich 80"), timed(6, 20, clock(5, 30)))
    }

    @Test fun oppositeCarriagewayIsNotMatched() {
        val north = chain(limit(1000, 100), free(10000), limit(1000, 120))
        val south = Chain("A 7", "Süd", north.lat.reversedArray(), north.lon.reversedArray(), north.at, listOf(Section(0, 12000, Kind.LIMIT, 100)))
        assertEquals(0, Sim.run(RoadData(1, listOf(north, south), emptyList()), Sim.drive(south.path(0.0, 11999.0), 120.0)).said.size)
    }

    @Test fun crossingRoadIsNotMatched() {
        val road = chain(free(10000))
        val r = Sim.run(RoadData(1, listOf(road), emptyList()), Sim.drive(listOf(Point(50.04, 9.95), Point(50.04, 10.05)), 100.0))
        assertEquals(0, r.said.size)
        assertNull(r.engine.chain)
    }

    @Test fun endWarningComesWithoutGps() {
        val c = chain(limit(1000, 100), free(10000), limit(4000, 120))
        val fixes = Sim.drive(c.path(0.0, 14999.0), 144.0).filter { (it.time - Sim.START) * 0.04 !in 8300.0..10500.0 }
        val said = Sim.run(RoadData(1, listOf(c), emptyList()), fixes, 0.0, 144.0).said
        assertEquals(listOf("Frei für 10 Kilometer", "Gleich 120"), said.map { it.what.text })
        assertEquals(9000.0, said[1].metre, 90.0)
    }

    @Test fun missedEndIsReported() {
        val c = chain(limit(1000, 100), free(10000), limit(9000, 120))
        val fixes = Sim.drive(c.path(0.0, 19999.0), 144.0).filter { (it.time - Sim.START) * 0.04 !in 3000.0..12000.0 }
        val said = Sim.run(RoadData(1, listOf(c), emptyList()), fixes, 0.0, 144.0).said
        assertEquals(listOf("Frei für 10 Kilometer", "Achtung, jetzt 120"), said.map { it.what.text })
    }

    @Test fun overlayShortensAndNeverFrees() {
        val c = chain(limit(1000, 100), free(20000), limit(5000, 120))
        val data = RoadData(1, listOf(c), emptyList())
        val said = Sim.run(data, Sim.drive(c.path(0.0, 25999.0), 144.0)) { say ->
            Engine(data, say).apply { setOverlays(listOf(Overlay(c, Section(8000, 10000, Kind.LIMIT, 80)), Overlay(c, Section(22000, 24000, Kind.FREE, 0)))) }
        }.said
        assertEquals(listOf("Frei für 7 Kilometer", "Gleich 80", "Frei für 11 Kilometer", "Gleich 120"), said.map { it.what.text })
    }

    @Test fun damagedFileIsRejected() {
        for (bytes in listOf(ByteArray(0), "hello".toByteArray(), java.io.File("src/test/resources/a7.bin.gz").readBytes().copyOf(5000)))
            assertTrue(runCatching { RoadData.read(bytes.inputStream()) }.exceptionOrNull() is java.io.IOException)
    }
}
