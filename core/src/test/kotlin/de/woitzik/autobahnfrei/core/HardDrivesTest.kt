package de.woitzik.autobahnfrei.core

import java.util.Random
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Random drives over the whole network with everything that goes wrong on a real one: traffic jams, standstill, lost,
 * inaccurate and jumping positions, construction sites that appear on the way, routes that are set, changed and
 * ignored. Checked against the true position, which the engine never sees.
 */
class HardDrivesTest {
    private val data = Sim.network

    private class Result(val said: List<Said>, val errors: List<String>, val blind: Int)

    private fun trip(seed: Long, jams: Boolean, gps: Boolean, sites: Boolean, routes: Boolean): Result {
        val rnd = Random(seed)
        val c = generateSequence { data.chains[rnd.nextInt(data.chains.size)] }
            .first { x -> x.length > 15_000 && x.sections.none { it.kind == Kind.TIMED && it.from >= 0 } }
        val from = rnd.nextDouble() * (c.length - 12_000)
        val to = min(from + 45_000, c.length - 100.0)
        var truth = c.sections
        val said = ArrayList<Said>()
        val errors = ArrayList<String>()
        var at = from
        var t = Sim.START
        val name = "seed $seed ${c.ref} ${c.direction}"
        lateinit var e: Engine
        var exit: Double? = null
        fun clock() = "km ${"%.1f".format(at / 1000)} after ${(t - Sim.START) / 1000}s"
        e = Engine(data) { a ->
            said += Said(a, at, t)
            if (a is Announcement.Free) {
                val end = truth.firstOrNull { it.kind == Kind.FREE && at >= it.start - 150 && at < it.end }?.end
                if (end == null) errors += "$name: \"${a.text}\" on limited road at ${clock()}"
                else if (end - at < a.km * 1000 - 900) errors += "$name: \"${a.text}\" but only ${(end - at).toInt()} m at ${clock()}"
            }
        }
        var v = 30.0
        var target = 36.0
        var hold = 0
        var lost = 0
        var vague = 0
        var ex = 0.0
        var ey = 0.0
        var wrong = 0
        var sinceGood = 0
        var blind = 0
        while (at < to && t - Sim.START < 4 * 3_600_000L) {
            if (hold-- <= 0) {
                hold = 20 + rnd.nextInt(120)
                target = if (jams && rnd.nextInt(5) == 0) listOf(0.0, 1.5, 4.0)[rnd.nextInt(3)] else 22 + rnd.nextDouble() * 42
            }
            v += (target - v).coerceIn(-5.0, 2.5)
            at += v
            t += 1000
            if (at >= to) break
            if (gps && lost <= 0 && rnd.nextInt(400) == 0) lost = 5 + rnd.nextInt(if (rnd.nextInt(6) == 0) 420 else 90)
            if (gps && vague <= 0 && rnd.nextInt(500) == 0) vague = 5 + rnd.nextInt(30)
            if (sites && rnd.nextInt(600) == 0) {
                val a = (at + rnd.nextInt(9000) - 1000).toInt().coerceAtLeast(0)
                val s = Section(a, a + 500 + rnd.nextInt(4000), Kind.LIMIT, 80)
                truth = Engine.cut(c.sections, s)
                e.setOverlays(listOf(Overlay(c, s)))
            }
            if (routes) {
                if (rnd.nextInt(300) == 0) exit = if (rnd.nextInt(3) == 0) null else at + 500 + rnd.nextInt(20_000)
                // The navigation shows whole kilometres when far, hundreds of metres when near, and is silent past the exit.
                val left = exit?.minus(at)
                if (e.chain != null) e.setExit(left?.let { if (it < 0) null else if (it > 10_000) (it / 1000).toInt() * 1000 else (it / 100).toInt() * 100 })
                if (left != null && left < -300) exit = null
            }
            ex = ex * 0.95 + rnd.nextGaussian() * 1.5
            ey = ey * 0.95 + rnd.nextGaussian() * 1.5
            lost--
            vague--
            if (lost > 0) { blind++; sinceGood = 0 } else {
                val p = c.position(at)
                val q = c.position(min(at + 30, c.length - 1.0))
                val jump = if (gps && rnd.nextInt(300) == 0) 200 + rnd.nextInt(3000) else 0
                val off = if (vague > 0) 60.0 else 0.0
                val course = (Geo.course(p[0], p[1], q[0], q[1]) + rnd.nextGaussian() * 3 + 360) % 360
                val lat = p[0] + (ey + jump + off) / Geo.M_PER_DEG
                val lon = p[1] + (ex + off) / (Geo.M_PER_DEG * Geo.lonScale(p[0]))
                e.update(Fix(t, lat, lon, if (v < 0.3) 0.0 else v, if (v < 1) null else course, if (vague > 0) 90.0 else 6.0))
                sinceGood = if (vague > 0) 0 else sinceGood + 1
            }
            e.tick(t)
            // On limited road nothing may promise free road for long, once there is a position again.
            val here = truth.firstOrNull { at < it.end }
            wrong = if (e.tile()?.free == true && here?.kind != Kind.FREE && at - (here?.start ?: 0) > 150 && (here?.end ?: 0) - at > 150 && sinceGood > 0) wrong + 1 else 0
            if (wrong == 12) errors += "$name: still \"${e.tile()?.text}\" on ${here?.kind} ${here?.limit} at ${clock()}"
        }
        // The same announcement again within a short time is noise for the driver.
        for ((a, b) in said.zipWithNext())
            if (a.what == b.what && b.time - a.time < 60_000 && !routes) errors += "$name: \"${a.what.text}\" twice within ${(b.time - a.time) / 1000}s at km ${(b.metre / 1000).toInt()}"
        // Every promise is taken back or warned about before the next one, unless a route changed it.
        if (!routes) for ((a, b) in said.zipWithNext())
            if (a.what is Announcement.Ending && b.what is Announcement.Ending) errors += "$name: two end warnings in a row"
        return Result(said, errors, blind)
    }

    private fun check(what: String, first: Long, jams: Boolean = false, gps: Boolean = false, sites: Boolean = false, routes: Boolean = false) {
        val all = (first until first + TRIPS).toList().parallelStream().map { trip(it, jams, gps, sites, routes) }.toList()
        val errors = all.flatMap { it.errors }
        println("$what: ${all.size} drives, ${all.sumOf { it.said.size }} announcements, ${all.sumOf { it.blind }} s without GPS, ${errors.size} errors")
        errors.take(12).forEach { println("  $it") }
        assertTrue(all.sumOf { it.said.size } > TRIPS, "hardly anything was said")
        assertEquals(0, errors.size, errors.take(8).joinToString("\n"))
    }

    @Test fun trafficJams() = check("jams", 1000, jams = true)
    @Test fun badGps() = check("bad gps", 2000, gps = true)
    @Test fun newConstructionSites() = check("sites", 3000, sites = true)
    @Test fun changingRoutes() = check("routes", 4000, routes = true)
    @Test fun everythingAtOnce() = check("everything", 5000, jams = true, gps = true, sites = true, routes = true)

    private companion object { const val TRIPS = 3000 }
}
