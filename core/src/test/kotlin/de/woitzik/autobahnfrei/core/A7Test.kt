package de.woitzik.autobahnfrei.core

import de.woitzik.autobahnfrei.core.Sim.chain
import de.woitzik.autobahnfrei.core.Sim.compare
import de.woitzik.autobahnfrei.core.Sim.expected
import de.woitzik.autobahnfrei.core.Sim.path
import de.woitzik.autobahnfrei.core.Sim.sectionsAt
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Stage 1: complete simulated drives on the real A 7 (frozen data, so results do not move with OSM). */
abstract class A7Drives(direction: String) {
    private val data = Sim.a7
    private val c = data.chain("A 7", direction)

    private fun full(kmh: Double, noise: Double, tolerance: Double, bearing: Boolean = true, seed: Long = 1, start: Long = Sim.START, hour: Int = 12) {
        val fixes = Sim.drive(c.path(0.0, c.length - 1.0), kmh, noise, seed, bearing, start)
        val said = Sim.run(data, fixes, 0.0, kmh).said
        assertEquals(emptyList(), compare(expected(c, hour), said, tolerance))
    }

    @Test fun exactGps() = full(130.0, 0.0, 450.0)
    @Test fun fast() = full(230.0, 0.0, 750.0)
    @Test fun slowTruck() = full(80.0, 0.0, 400.0, start = Sim.START - 210 * 60_000L) // from 07:00, twelve hours
    @Test fun night() = full(130.0, 4.0, 700.0, start = Sim.NIGHT, hour = 2)
    @Test fun noisyGps() { for (seed in 1L..3L) full(130.0, 8.0, 700.0, seed = seed) }
    @Test fun noBearingFromGps() = full(130.0, 3.0, 900.0, bearing = false) // longer until the first match

    /** Random outages of 10 to 90 seconds: no wrong "free", and every announced end is still warned about. */
    @Test fun signalLoss() {
        for (seed in 1L..5L) {
            val rnd = Random(seed)
            val fixes = Sim.drive(c.path(0.0, c.length - 1.0), 130.0, 4.0, seed)
            val kept = ArrayList<Fix>()
            var i = 0
            while (i < fixes.size) {
                val on = 60 + rnd.nextInt(600)
                kept += fixes.subList(i, minOf(i + on, fixes.size))
                i += on + 10 + rnd.nextInt(80)
            }
            val said = Sim.run(data, kept, 0.0, 130.0).said
            var open: Section? = null
            for (s in said) when (s.what) {
                is Announcement.Free -> {
                    val at = c.sectionsAt(12).first { s.metre + 30 < it.end } // position noise
                    assertEquals(Kind.FREE, at.kind, "wrong free at ${s.metre}")
                    assertTrue(at.end - s.metre >= 2900)
                    open = at
                }
                else -> {
                    assertEquals(open!!.end - 2000.0, s.metre, 400.0, s.what.text)
                    open = null
                }
            }
            assertEquals(null, open)
            assertTrue(said.size >= expected(c).size * 0.8, "too quiet: ${said.size}")
        }
    }

    /** Leaves at every ramp: the car must be off the A 7, and nothing may be said on the ramp or behind it. */
    @Test fun everyExit() {
        val errors = ArrayList<String>()
        val exits = Exits(data)
        val all = exits.of(c).filter { it.metre > 3000 }
        assertTrue(all.size > 100, "only ${all.size} ramps")
        var checked = 0
        for (e in all) {
            if (exits.rejoins(e.ramp, c)) continue // service areas lead back
            checked++
            val ramp = e.ramp + exits.roadBehind(e.ramp, c)
            val before = Sim.drive(c.path(e.metre - 3000, e.metre), 110.0, 3.0)
            val fixes = before + Sim.drive(ramp, 60.0, 3.0, start = before.last().time + 1000)
            val r = Sim.run(data, fixes, e.metre - 3000, 110.0)
            val late = r.said.filter { it.time > before.last().time + 25_000 }
            if (r.engine.chain === c || late.isNotEmpty())
                errors += "ramp at ${e.metre.toInt()}: on=${r.engine.chain?.ref} said=${late.map { it.what.text }}"
        }
        println("${c.direction}: $checked of ${all.size} ramps, ${errors.size} errors")
        assertTrue(checked > 80, "only $checked ramps leave the road")
        assertEquals(emptyList(), errors.take(10))
    }
}

class A7SouthTest : A7Drives("Süd")
class A7NorthTest : A7Drives("Nord")
