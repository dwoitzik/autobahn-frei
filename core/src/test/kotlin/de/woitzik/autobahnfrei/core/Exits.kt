package de.woitzik.autobahnfrei.core

import de.woitzik.autobahnfrei.core.Sim.path

/** Finds the ramps leaving a chain and builds the route of a car that takes them. */
class Exits(private val data: RoadData) {
    private fun key(lat: Double, lon: Double) = Math.round(lat * 1e5) to Math.round(lon * 1e5)
    private val starts = data.others.groupBy { key(it.lat[0], it.lon[0]) }

    class Exit(val metre: Double, val ramp: List<Point>)

    fun of(c: Chain): List<Exit> {
        val res = ArrayList<Exit>()
        for (first in data.others) {
            val at = data.near(first.lat[0], first.lon[0], course(first, 0), 4.0, 60.0).firstOrNull { it.line === c }?.metre ?: continue
            val path = ArrayList(first.path())
            var line = first
            val seen = hashSetOf(first)
            while (length(path) < 4000) {
                val end = line
                line = starts[key(end.lat.last(), end.lon.last())].orEmpty().filter { it !in seen }.minByOrNull {
                    Geo.angle(course(it, 0), course(end, end.size - 2))
                } ?: break
                seen += line
                path += line.path().drop(1)
            }
            res += Exit(at, path)
        }
        return res.sortedBy { it.metre }
    }

    fun rejoins(ramp: List<Point>, c: Chain): Boolean {
        val a = ramp[ramp.size - 2]
        val b = ramp.last()
        return data.near(b.lat, b.lon, Geo.course(a.lat, a.lon, b.lat, b.lon), 15.0, 60.0).any { it.line === c }
    }

    /** The unknown road after the ramp: 1.5 km straight on, turned so that it stays clear of [c]. */
    fun roadBehind(ramp: List<Point>, c: Chain): List<Point> {
        val a = ramp[ramp.size - 2]
        val b = ramp.last()
        val ahead = Geo.course(a.lat, a.lon, b.lat, b.lon)
        return listOf(0, 30, -30, 60, -60, 90, -90, 120, -120, 150, -150).map { turn ->
            val r = Math.toRadians(ahead + turn)
            (1..15).map { Point(b.lat + Math.cos(r) * it * 100 / Geo.M_PER_DEG, b.lon + Math.sin(r) * it * 100 / (Geo.M_PER_DEG * Geo.lonScale(b.lat))) }
        }.maxBy { road -> road.minOf { p -> data.near(p.lat, p.lon, 0.0, 80.0, 180.0).firstOrNull { it.line === c }?.distance ?: 80.0 } }
    }

    private fun course(l: Line, i: Int) = Geo.course(l.lat[i], l.lon[i], l.lat[i + 1], l.lon[i + 1])

    companion object {
        fun length(p: List<Point>) = p.zipWithNext().sumOf { (a, b) -> Geo.distance(a.lat, a.lon, b.lat, b.lon) }
    }
}
