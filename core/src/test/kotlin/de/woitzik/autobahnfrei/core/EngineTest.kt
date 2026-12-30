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

    @Test fun tileCountsDown() {
        val c = chain(limit(2000, 100), free(5000), limit(3000, 120))
        val data = RoadData(1, listOf(c), emptyList())
        val seen = ArrayList<Tile?>()
        val e = Engine(data) {}
        Sim.drive(c.path(0.0, c.length - 1.0), 144.0).forEach { e.update(it); if (seen.isEmpty() || seen.last() != e.tile()) seen += e.tile() }
        assertEquals(
            listOf(
                null, "100, in 1 km frei", "100, gleich frei", "5 km Autobahn frei", "4 km Autobahn frei", "3 km Autobahn frei", "2 km Autobahn frei",
                "Noch 2 km frei, dann 120", "Noch 1 km frei, dann 120", "Gleich 120", "Tempolimit 120",
            ),
            seen.map { it?.text },
        )
        assertEquals(listOf("now_100", "free_5", "soon_120", "now_120"), listOf(seen[1]!!.key, seen[3]!!.key, seen[7]!!.key, seen[10]!!.key))
        assertEquals(listOf(false, true, true, false), listOf(seen[1]!!.free, seen[3]!!.free, seen[7]!!.free, seen[10]!!.free))
    }

    @Test fun tileOnRoadThatIsNeverPromised() {
        val c = chain(Triple(3500, Kind.DYNAMIC, 0), free(2000), Triple(3000, Kind.UNKNOWN, 0), free(500), limit(3000, 80))
        val seen = LinkedHashSet<String?>()
        val said = ArrayList<String>()
        val e = Engine(RoadData(1, listOf(c), emptyList())) { said += it.text }
        Sim.drive(c.path(0.0, c.length - 1.0), 108.0).forEach { e.update(it); seen += e.tile()?.text }
        assertEquals(emptyList(), said)
        assertEquals(
            listOf(
                null, "Anzeige gilt, in 3 km frei", "Anzeige gilt, in 2 km frei", "Anzeige gilt, in 1 km frei", "Anzeige gilt, gleich frei",
                "Noch 2 km frei", "Noch 1 km frei", "Gleich nicht mehr frei", "Limit unbekannt", "Gleich 80", "Tempolimit 80",
            ),
            seen.toList(),
        )
    }

    @Test fun constructionSiteLowersALimit() {
        val base = listOf(Section(0, 1000, Kind.LIMIT, 130), Section(1000, 2000, Kind.LIMIT, 60), Section(2000, 3000, Kind.DYNAMIC, 0), Section(3000, 4000, Kind.UNKNOWN, 0))
        val cut = Engine.cut(base, Section(500, 3500, Kind.LIMIT, 80))
        assertEquals(
            listOf("0 LIMIT 130", "500 LIMIT 80", "1000 LIMIT 60", "2000 DYNAMIC 0", "3000 LIMIT 80", "3500 UNKNOWN 0"),
            cut.map { "${it.start} ${it.kind} ${it.limit}" },
        )
        assertEquals(base, Engine.cut(base, Section(500, 2500, Kind.UNKNOWN, 0)))
    }

    /** The long lane between two junctions is mapped as a ramp, 11 m beside the carriageway. */
    @Test fun laneForJoiningIsStillTheAutobahn() {
        val c = chain(free(20_000))
        val beside = { m: Double -> c.position(m).let { doubleArrayOf(it[0], it[1] + 11 / (Geo.M_PER_DEG * Geo.lonScale(it[0]))) } }
        val a = (5000..8000 step 100).map { beside(it.toDouble()) }
        val lane = Line(DoubleArray(a.size) { a[it][0] }, DoubleArray(a.size) { a[it][1] }, IntArray(a.size))
        val e = Engine(RoadData(1, listOf(c), listOf(lane))) {}
        var lost = 0
        for (i in 0..300) {
            val m = 1000.0 + i * 33
            val p = if (m in 5000.0..8000.0) beside(m) else c.position(m)
            e.update(Fix(Sim.START + i * 1000L, p[0], p[1], 33.0, Geo.course(c.lat.first(), c.lon.first(), c.lat.last(), c.lon.last()), 5.0))
            if (i > 15 && e.chain == null) lost++
        }
        assertEquals(0, lost)
    }

    /** Without this the A 6 was "free for 70 km" for three seconds, until its construction site was known. */
    @Test fun waitsForConstructionSites() {
        val c = chain(free(20_000))
        val said = ArrayList<String>()
        val e = Engine(RoadData(1, listOf(c), emptyList())) { said += it.text }
        var known = false
        e.ready = { known }
        for ((i, f) in Sim.drive(c.path(0.0, 9000.0), 144.0).withIndex()) {
            if (i == 50) {
                assertEquals(null, e.tile())
                assertEquals(emptyList(), said)
                e.setOverlays(listOf(Overlay(c, Section(8000, 9000, Kind.LIMIT, 80))))
                known = true
            }
            e.update(f)
            if (i == 50) assertEquals(listOf("Frei für 6 Kilometer"), said)
        }
    }

    /** Like the app: a new distance counts when the navigation shows another text. [route] gives it for a position. */
    private fun withRoute(c: Chain, route: (Double) -> String?): List<String> {
        val said = ArrayList<String>()
        lateinit var e: Engine
        e = Engine(RoadData(1, listOf(c), emptyList())) { said += "${it.text} | ${e.tile()?.text}" }
        var shown: String? = null
        Sim.drive(c.path(0.0, c.length - 1.0), 144.0).forEach {
            e.update(it)
            val title = route(e.metre)
            if (e.chain != null && title != shown) { shown = title; e.setExit(title?.let { t -> Route.leavesIn(t, "A 7") }) }
        }
        return said
    }

    /** Rounded like the navigation, so the exit is placed up to half a kilometre too early, never too late. */
    private fun exitAt(metre: Int) = { at: Double ->
        val d = metre - at
        if (d < 0) null else if (d >= 950) "${Math.round(d / 1000)} km · Bei Ausfahrt 44-Soltau-Ost auf B71 fahren" else "${(d / 50).toInt() * 50} m · Bei Ausfahrt 44-Soltau-Ost auf B71 fahren"
    }

    /** Joining with a running navigation must not first announce the whole stretch. */
    @Test fun routeIsKnownBeforeTheFirstWord() {
        val c = chain(limit(2000, 100), free(14000), limit(3000, 120))
        val said = ArrayList<String>()
        val e = Engine(RoadData(1, listOf(c), emptyList())) { said += it.text }
        Sim.drive(c.path(4000.0, 10_000.0), 144.0).forEach { f -> e.update(f) { if (e.chain != null) e.setExit((11_000 - e.metre).toInt()) } }
        assertEquals(listOf("Frei für 6 Kilometer", "Gleich Abfahrt"), said)
    }

    @Test fun routeFoundJustAfterJoiningOnlyChangesTheTile() {
        val c = chain(limit(2000, 100), free(14000), limit(3000, 120))
        val said = ArrayList<String>()
        val e = Engine(RoadData(1, listOf(c), emptyList())) { said += it.text }
        val tiles = ArrayList<String?>()
        Sim.drive(c.path(4000.0, 10_000.0), 144.0).forEach { f ->
            e.update(f) { if (e.metre > 4600) e.setExit((11_000 - e.metre).toInt()) }
            if (tiles.lastOrNull() != e.tile()?.text) tiles += e.tile()?.text
        }
        assertEquals(listOf("Frei für 11 Kilometer", "Gleich Abfahrt"), said)
        assertTrue("6 km frei, dann Abfahrt" in tiles, tiles.toString())
    }

    @Test fun routeEndsThePromiseAtTheExit() = assertEquals(
        listOf("Frei für 7 Kilometer | 7 km frei, dann Abfahrt", "Gleich Abfahrt | 2 km frei, dann Abfahrt"),
        withRoute(chain(limit(2000, 100), free(18000), limit(3000, 120))) { if (it < 10_000) exitAt(10_000)(it) else "5 km · Bei Ausfahrt 50 auf B3 fahren" }.take(2),
    )

    @Test fun missedExitAnnouncesTheRest() = assertEquals(
        listOf("Frei für 7 Kilometer", "Gleich Abfahrt", "Frei für 10 Kilometer", "Gleich 120"),
        withRoute(chain(limit(2000, 100), free(18000), limit(3000, 120)), exitAt(10_000)).map { it.substringBefore(" |") },
    )

    @Test fun exitBehindTheFreeStretchChangesNothing() = assertEquals(
        listOf("Frei für 8 Kilometer", "Gleich 120"),
        withRoute(chain(limit(2000, 100), free(8000), limit(9000, 120)), exitAt(15_000)).map { it.substringBefore(" |") },
    )

    @Test fun exitCloseToTheEndDoesNotFlicker() {
        for (x in 9_000..11_000 step 100)
            assertTrue(withRoute(chain(limit(2000, 100), free(8000), limit(9000, 120)), exitAt(x)).size <= 3, "exit at $x")
    }

    @Test fun shortFreeRoadBeforeTheExitStaysSilent() = assertEquals(
        listOf("Frei für 15 Kilometer", "Gleich 120"),
        withRoute(chain(limit(2000, 100), free(18000), limit(3000, 120)), exitAt(4_500)).map { it.substringBefore(" |") },
    )

    @Test fun readsTheNavigation() {
        fun m(t: String) = Route.leavesIn(t, "A 7")
        assertEquals(20_000, m("20 km · Bei Ausfahrt 44-Soltau-Ost auf B71 in Richtung Soltau fahren"))
        assertEquals(1_200, m("1,2\u00a0km · Rechts halten, um auf A27 zu fahren"))
        assertEquals(80, m("80 m · Links abbiegen auf Severinusstraße"))
        assertNull(m("3 km · Links halten, um auf A7 zu bleiben"))
        assertNull(m("Auf A7 nach Südwesten starten"))
        assertEquals(3_000, m("3 km · Links halten, um auf A71 zu fahren"))
    }

    @Test fun tileWithoutKnownNextLimit() =
        assertEquals(listOf("Noch 2 km frei", "Gleich nicht mehr frei"), listOf(1900.0, 300.0).map { Announcement.tile(it, true, null).text })

    @Test fun shortFreeStretchStaysSilent() = assertEquals(0, drive(chain(limit(2000, 100), free(2900), limit(3000, 120))).size)

    @Test fun threeKilometresAreAnnounced() =
        assertEquals(listOf("Frei für 3 Kilometer", "Gleich 80"), drive(chain(limit(2000, 100), free(3100), limit(3000, 80))).map { it.what.text })

    @Test fun barelyThreeKilometresAtTheStart() =
        assertEquals(listOf("Frei für 3 Kilometer", "Gleich 80"), drive(chain(limit(2010, 100), free(3000), limit(3000, 80)), kmh = 230.0).map { it.what.text })

    @Test fun longDistancesAreRoundedDown() =
        assertEquals(listOf(3, 30, 30, 35, 95, 100, 100, 190), listOf(3, 30, 34, 39, 99, 104, 109, 192).map(Announcement::step))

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
