package de.woitzik.autobahnfrei.core

import de.woitzik.autobahnfrei.core.Sim.compare
import de.woitzik.autobahnfrei.core.Sim.expected
import de.woitzik.autobahnfrei.core.Sim.path
import de.woitzik.autobahnfrei.core.Sim.sectionsAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Stage 2: the data that ships with the app, all Autobahnen. Sharded so the parts run in parallel. */
abstract class NetworkDrives(private val shard: Int) {
    private val data = Sim.network
    private fun mine() = data.chains.filterIndexed { i, _ -> i % SHARDS == shard }

    private fun name(c: Chain) = "${c.ref} ${c.direction} ${c.length / 1000} km"

    /** Every carriageway from start to end, with drifting GPS noise. */
    @Test fun everyCarriageway() = drive(Sim.START, 12)

    /** The same at night, when other time-dependent limits apply. */
    @Test fun everyCarriagewayAtNight() = drive(Sim.NIGHT, 2)

    private fun drive(start: Long, hour: Int) {
        val errors = ArrayList<String>()
        for (c in mine()) {
            val fixes = Sim.drive(c.path(0.0, c.length - 1.0), 130.0, 4.0, seed = c.length.toLong(), start = start)
            compare(expected(c, hour), Sim.run(data, fixes, 0.0, 130.0).said, 700.0).mapTo(errors) { "${name(c)}: $it" }
        }
        assertEquals(emptyList(), errors.take(15), "${errors.size} errors")
    }

    /**
     * Every interchange ramp from one Autobahn to another: on the new road within 1.5 km, never "free" where the
     * new road is not, and nothing about the old road.
     */
    @Test fun everyInterchange() {
        val exits = Exits(data)
        val errors = ArrayList<String>()
        var n = 0
        for (c in mine()) for (e in exits.of(c)) {
            if (e.metre < 3000) continue
            val a = e.ramp[e.ramp.size - 2]
            val b = e.ramp.last()
            val hit = data.near(b.lat, b.lon, Geo.course(a.lat, a.lon, b.lat, b.lon), 5.0, 40.0)
                .filter { it.line is Chain && it.line.length - it.metre > 4000 }.minByOrNull { it.distance } ?: continue
            val target = hit.line as Chain
            if (target.ref == c.ref) continue
            n++
            val old = Sim.drive(c.path(e.metre - 3000, e.metre), 110.0, 3.0)
            val ramp = Sim.drive(e.ramp, 70.0, 3.0, start = old.last().time + 1000)
            val new = Sim.drive(target.path(hit.metre, hit.metre + 3900), 110.0, 3.0, start = ramp.last().time + 1000)
            val r = Sim.run(data, old + ramp + new, hit.metre, 110.0)
            val what = "${name(c)} at ${e.metre.toInt()} to ${name(target)} at ${hit.metre.toInt()}"
            val now = r.engine.chain
            if (now == null || now !== target && Geo.distance(new.last().lat, new.last().lon, now.position(r.engine.metre)[0], now.position(r.engine.metre)[1]) > 30)
                errors += "$what: ends on ${now?.let(::name)}"
            for (s in r.said) if (s.time > new.first().time && s.what is Announcement.Free) {
                val at = hit.metre + (s.time - new.first().time) / 1000.0 * 110 / 3.6
                if (target.sectionsAt(12).none { it.kind == Kind.FREE && at > it.start - 50 && it.end - at > 2500 }) errors += "$what: wrong free at ${at.toInt()}"
            }
        }
        println("shard $shard: $n interchange ramps, ${errors.size} errors")
        assertEquals(emptyList(), errors.take(15), "${errors.size} errors")
    }

    companion object { const val SHARDS = 4 }
}

class Network0Test : NetworkDrives(0)
class Network1Test : NetworkDrives(1)
class Network2Test : NetworkDrives(2)
class Network3Test : NetworkDrives(3)
