package de.woitzik.autobahnfrei.core

/** One GPS position. [time] in ms, [speed] in m/s, [bearing] in degrees or null, [accuracy] in metres. */
data class Fix(
    val time: Long, val lat: Double, val lon: Double,
    val speed: Double, val bearing: Double?, val accuracy: Double,
)

/**
 * Decides on which carriageway the car is. A new carriageway needs several matching fixes; a known one is kept
 * until the car is clearly on a ramp, on another Autobahn, or away from the road.
 */
class Matcher(private val data: RoadData) {
    var chain: Chain? = null; private set
    var metre = 0.0; private set
    var last: Fix? = null; private set

    /** Distances of the last fixes per line. */
    private val history = ArrayDeque<Map<Line, Hit>>()
    private var misses = 0
    private var outliers = 0
    private var anchor: Fix? = null

    /** Returns true when the fix was used. */
    fun update(fix: Fix): Boolean {
        val prev = last
        if (fix.accuracy > MAX_ACCURACY) return false
        if (prev != null) {
            if (fix.time <= prev.time) return false
            val dt = (fix.time - prev.time) / 1000.0
            val moved = Geo.distance(prev.lat, prev.lon, fix.lat, fix.lon)
            if (moved > MAX_SPEED * dt + 60 && outliers < 3) { outliers++; return false }
            if (dt > MAX_GAP_S) reset()
        }
        outliers = 0
        last = fix
        val course = courseOf(fix)
        if (course == null) {
            creep(fix)
            return true
        }
        val hits = data.near(fix.lat, fix.lon, course, RADIUS, MAX_ANGLE).associateBy { it.line }
        history.addLast(hits)
        if (history.size > LOCK_WINDOW) history.removeFirst()

        val current = chain
        if (current != null) {
            val hit = hits[current]
            // With a vague position and no other road around, an offset of 50 m means nothing.
            val off = if (fix.accuracy > VAGUE && hits.size == 1) RADIUS else OFF_DISTANCE
            misses = if (hit == null || hit.distance > off) misses + 1 else 0
            if (hit != null) metre = hit.metre
            val rival = history.last().keys.filter { it !== current }.minByOrNull(::mean)
            val onRival = rival != null && history.size >= WINDOW && mean(rival) < mean(current) - MARGIN &&
                // The lane for joining and leaving is a road of its own in the data, but the same limit applies there.
                (rival is Chain || mean(current) > BESIDE)
            if (misses >= MAX_MISSES || onRival || current.length - metre < 5) {
                chain = null
                misses = 0
            }
        }
        if (chain == null) lock(fix, hits)
        return true
    }

    /** Standing or crawling there is no course, but the position may be new, for example after a gap in a traffic jam. */
    private fun creep(fix: Fix) {
        val current = chain ?: return
        val hit = data.near(fix.lat, fix.lon, 0.0, RADIUS, 181.0).filter { it.line === current }.minByOrNull { it.distance }
        if (hit != null) metre = hit.metre
        misses = if (hit == null) misses + 1 else 0
        if (misses >= MAX_MISSES) {
            chain = null
            misses = 0
        }
    }

    private fun lock(fix: Fix, hits: Map<Line, Hit>) {
        if (history.size < LOCK_WINDOW || fix.speed < MIN_LOCK_SPEED) return
        val best = hits.values.filter { h -> h.line is Chain && h.line.length - h.metre > 50 && history.all { (it[h.line]?.distance ?: RADIUS) <= LOCK_DISTANCE } }
            .minByOrNull { mean(it.line) } ?: return
        val ramp = hits.keys.filter { it !is Chain }.minOfOrNull(::mean)
        if (ramp != null && ramp < mean(best.line) + RAMP_MARGIN) return
        chain = best.line as Chain
        metre = best.metre
        misses = 0
    }

    /** Mean distance over the last few fixes. */
    private fun mean(line: Line): Double {
        val recent = history.subList(maxOf(0, history.size - WINDOW), history.size)
        return recent.sumOf { it[line]?.distance ?: RADIUS } / recent.size
    }

    private fun courseOf(fix: Fix): Double? {
        if (fix.bearing != null && fix.speed > 3) { anchor = fix; return fix.bearing }
        val from = anchor
        if (from == null || fix.time - from.time > 30_000) { anchor = fix; return null }
        if (Geo.distance(from.lat, from.lon, fix.lat, fix.lon) < 40) return null
        return Geo.course(from.lat, from.lon, fix.lat, fix.lon).also { anchor = fix }
    }

    private fun reset() {
        chain = null
        history.clear()
        misses = 0
        anchor = null
    }

    companion object {
        const val MAX_GAP_S = 300.0
        const val MAX_ACCURACY = 50.0
        private const val MAX_SPEED = 100.0
        private const val RADIUS = 60.0
        private const val MAX_ANGLE = 35.0
        private const val WINDOW = 6
        private const val OFF_DISTANCE = 45.0
        private const val MAX_MISSES = 4
        private const val MARGIN = 8.0
        private const val BESIDE = 16.0
        private const val VAGUE = 12.0
        /** Ten seconds within 20 m: a road that is only crossed at a flat angle is left earlier. */
        private const val LOCK_WINDOW = 10
        private const val LOCK_DISTANCE = 20.0
        private const val RAMP_MARGIN = 4.0
        private const val MIN_LOCK_SPEED = 8.0
    }
}
