package de.woitzik.autobahnfrei.core

import de.woitzik.autobahnfrei.core.Sim.chain
import de.woitzik.autobahnfrei.core.Sim.path
import java.io.File
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Uses a real answer of the API for the A 7 from 2026-12-22, 13:35. */
class RoadworksTest {
    private val sites = Roadwork.parse(File("src/test/resources/roadworks_a7.json").readText())
    private val now = LocalDateTime.of(2026, 12, 22, 14, 0)
    private fun on(line: String, t: String) = Roadwork.window(line)!!(LocalDateTime.parse(t))

    @Test fun windows() {
        val day = "22.12.26 von 10:00 bis 16:00 Uhr"
        assertTrue(on(day, "2026-12-22T12:00")); assertTrue(!on(day, "2026-12-22T17:00")); assertTrue(!on(day, "2026-12-23T12:00"))
        val span = "02.01.27 20:00 bis zum 03.01.27 05:00 Uhr."
        assertTrue(on(span, "2027-01-03T02:00")); assertTrue(!on(span, "2027-01-02T12:00"))
        val week = "Jeden Montag und Dienstag zwischen dem 01.12.26 und dem 31.12.26 von 21:00 bis 05:00 Uhr"
        assertTrue(on(week, "2026-12-10T03:00")); assertTrue(on(week, "2026-12-10T22:00")); assertTrue(!on(week, "2026-12-10T12:00"))
    }

    @Test fun realSitesArePlacedWithTheirLength() {
        val errors = ArrayList<String>()
        var placed = 0
        for (s in sites) {
            val single = Roadwork(s.title, s.limit, s.points, false, emptyList())
            val o = Roadwork.overlays(Sim.a7, "A 7", listOf(single), now)
            if (o.isEmpty()) { errors += "${s.title}: not on the road"; continue }
            placed++
            val stated = s.text.firstNotNullOfOrNull { Regex("""Länge: ([\d.]+) km""").find(it) }?.groupValues?.get(1)?.toDouble() ?: continue
            val best = o.minOf { abs((it.section.end - it.section.start - 400) / 1000.0 - stated) }
            if (best > 0.5 + stated * 0.1) errors += "${s.title}: stated $stated km, placed ${o.map { (it.section.end - it.section.start - 400) / 1000.0 }}"
        }
        println("roadworks: ${sites.size} sites, ${sites.count { it.active(now) }} active, $placed placed, ${errors.size} odd: ${errors.take(8)}")
        assertTrue(errors.size <= sites.size / 20, errors.joinToString("\n"))
    }

    @Test fun neverFreeInsideActiveSite() {
        val overlays = Roadwork.overlays(Sim.a7, "A 7", sites, now)
        assertTrue(overlays.isNotEmpty())
        for (dir in listOf("Süd", "Nord")) {
            val c = Sim.a7.chain("A 7", dir)
            val mine = overlays.filter { it.chain === c }
            assertTrue(mine.isNotEmpty(), dir)
            val said = Sim.run(Sim.a7, Sim.drive(c.path(0.0, c.length - 1.0), 130.0), 0.0, 130.0) { say -> Engine(Sim.a7, say).apply { setOverlays(overlays) } }.said
            for (s in said) if (s.what is Announcement.Free) {
                val end = s.metre + (s.what.km - 1) * 1000
                assertTrue(mine.none { it.section.start < end && it.section.end > s.metre + 100 }, "$dir: ${s.what.text} at ${s.metre.toInt()} crosses a site")
            }
        }
    }

    @Test fun workBesideTheRoadChangesNothing() {
        fun beside(lanes: String, text: String = "") = Roadwork.parse(
            """{"roadworks":[{"title":"x","impact":{"symbols":[$lanes]},"description":["$text"],"geometry":{"coordinates":[[9.0,50.0],[9.1,50.0]]}}]}""",
        ).single().beside
        assertTrue(beside(""""SEPARATE","ARROW_UP","ARROW_UP","BORDER_RIGHT","BREAKDOWN_LANE""""))
        assertTrue(!beside(""""SEPARATE","ARROW_UP","ARROW_UP","BORDER_RIGHT","BREAKDOWN_LANE"""", "Max. 80 km/h"))
        assertTrue(!beside(""""SEPARATE","ARROW_UP","CLOSED","BORDER_RIGHT","BREAKDOWN_LANE""""))
        assertTrue(!beside(""""SEPARATE","ARROW_UP","ARROW_UP","BORDER_RIGHT","CLOSED""""))
        assertTrue(!beside(""""SEPARATE","ARROW_UP","ARROW_UP""""))
        assertTrue(!beside(""))
    }

    @Test fun brokenAnswerIsRejected() { assertFailsWith<org.json.JSONException> { Roadwork.parse("<html>") } }
}
