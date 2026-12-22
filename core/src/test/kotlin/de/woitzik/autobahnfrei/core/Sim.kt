package de.woitzik.autobahnfrei.core

import java.io.File
import java.util.Random

/** [at] is the metre on the chain if known: the car moves along it, so its true position is exact. */
class Point(val lat: Double, val lon: Double, val at: Double? = null)

/** What was said, at which metre of [chain] the car really was. */
class Said(val what: Announcement, val metre: Double, val time: Long)

object Sim {
    /** Tuesday 2026-06-16 in Germany: 10:30, and 22:15 for drives at night. */
    const val START = 1_781_598_600_000L
    const val NIGHT = START + 705 * 60_000L

    /** Sections as they are at one hour of the day, for drives that do not cross a change. */
    fun Chain.sectionsAt(hour: Int): List<Section> = Engine.merge(sections.map { s ->
        val on = s.from < 0 || (if (s.from < s.to) hour * 60 in s.from until s.to else hour * 60 >= s.from || hour * 60 < s.to)
        if (s.kind == Kind.TIMED && !on) Section(s.start, s.end, Kind.FREE, 0) else s
    })

    fun data(name: String): RoadData = RoadData.read(File(name).inputStream())
    val a7: RoadData by lazy { data("src/test/resources/a7.bin.gz") }
    val network: RoadData by lazy { data("../app/src/main/assets/roads.bin") }

    fun RoadData.chain(ref: String, direction: String) =
        chains.filter { it.ref == ref && it.direction == direction }.maxBy { it.length }

    fun Chain.path(from: Double, to: Double): List<Point> {
        val res = ArrayList<Point>()
        position(from).let { res += Point(it[0], it[1], from) }
        for (i in 0 until size) if (at[i] > from && at[i] < to) res += Point(lat[i], lon[i], at[i].toDouble())
        position(to).let { res += Point(it[0], it[1], to) }
        return res
    }

    fun Line.path() = (0 until size).map { Point(lat[it], lon[it]) }

    /** One fix per second along [path]. Noise is slowly drifting like real GPS, not white. */
    fun drive(
        path: List<Point>, kmh: Double, noise: Double = 0.0, seed: Long = 1, bearing: Boolean = true, start: Long = START,
    ): List<Fix> {
        val rnd = Random(seed)
        val v = kmh / 3.6
        val res = ArrayList<Fix>()
        var t = start
        var carry = 0.0
        var ex = 0.0
        var ey = 0.0
        for ((a, b) in path.zipWithNext()) {
            val len = if (a.at != null && b.at != null) b.at - a.at else Geo.distance(a.lat, a.lon, b.lat, b.lon)
            if (len < 0.01) continue
            val course = Geo.course(a.lat, a.lon, b.lat, b.lon)
            var d = carry
            while (d < len) {
                val k = 0.95
                val w = noise * Math.sqrt(1 - k * k)
                ex = ex * k + rnd.nextGaussian() * w
                ey = ey * k + rnd.nextGaussian() * w
                val f = d / len
                res += Fix(
                    t, a.lat + (b.lat - a.lat) * f + ey / Geo.M_PER_DEG,
                    a.lon + (b.lon - a.lon) * f + ex / (Geo.M_PER_DEG * Geo.lonScale(a.lat)),
                    v, if (bearing) (course + (if (noise > 0) rnd.nextGaussian() * 4 else 0.0) + 360) % 360 else null, 5 + noise,
                )
                t += 1000
                d += v
            }
            carry = d - len
        }
        return res
    }

    class Run(val said: List<Said>, val engine: Engine)

    /** Feeds fixes and one tick per second. [from] and [kmh] give the true position on the chain. */
    fun run(data: RoadData, fixes: List<Fix>, from: Double = 0.0, kmh: Double = 0.0, until: Long = fixes.last().time, engine: ((Announcement) -> Unit) -> Engine = { Engine(data, it) }): Run {
        val said = ArrayList<Said>()
        val t0 = fixes.first().time
        var now = t0
        val e = engine { said += Said(it, from + (now - t0) / 1000.0 * kmh / 3.6, now) }
        var i = 0
        while (now <= until) {
            if (i < fixes.size && fixes[i].time <= now) e.update(fixes[i++])
            e.tick(now)
            now += 1000
        }
        return Run(said, e)
    }

    class Expected(val metre: Double, val what: Announcement)

    /** What must be said on a full drive over [c], derived only from the section list. */
    fun expected(c: Chain, hour: Int = 12): List<Expected> = c.sectionsAt(hour).let { all -> all.flatMapIndexed { i, s ->
        if (s.kind != Kind.FREE || s.end - s.start < 3000) emptyList()
        else listOf(
            Expected(s.start.toDouble(), Announcement.Free((s.end - s.start) / 1000)),
            Expected(s.end - 2000.0, Announcement.Ending(all.getOrNull(i + 1))),
        )
    } }

    /** Returns the differences; an empty list means every announcement came once, in order, at the right place. */
    fun compare(want: List<Expected>, got: List<Said>, tolerance: Double): List<String> {
        val errors = ArrayList<String>()
        if (want.size != got.size) errors += "expected ${want.size} announcements, got ${got.size}"
        for ((w, g) in want.zip(got)) {
            val same = when (val x = w.what) {
                is Announcement.Free -> g.what is Announcement.Free && g.what.km in (-1..1).map { Announcement.step(x.km + it) }
                else -> g.what::class == x::class && g.what.text == x.text
            }
            if (!same || g.metre < w.metre - tolerance || g.metre > w.metre + tolerance)
                errors += "expected ${w.what.text} at ${w.metre.toInt()}, got ${g.what.text} at ${g.metre.toInt()}"
        }
        return errors.take(8)
    }
}
