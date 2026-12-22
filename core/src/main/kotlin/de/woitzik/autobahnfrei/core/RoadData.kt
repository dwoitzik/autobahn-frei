package de.woitzik.autobahnfrei.core

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.floor

enum class Kind { FREE, LIMIT, DYNAMIC, UNKNOWN, TIMED }

/**
 * Stretch of a carriageway in metres from its start. [limit] is 0 when there is no number.
 * A [Kind.TIMED] limit applies from minute [from] to minute [to] of the day (German time), always when [from] is -1.
 */
data class Section(val start: Int, val end: Int, val kind: Kind, val limit: Int, val from: Int = -1, val to: Int = -1) {
    /** May the limit apply at any moment between the two times (minutes since midnight, [b] may exceed a day)? */
    fun appliesWithin(a: Double, b: Double): Boolean {
        if (kind != Kind.TIMED) return true
        if (from < 0 || to < 0 || b - a >= DAY) return true
        val end = if (to <= from) to + DAY else to
        return (-1..2).any { d -> a < end + d * DAY && b >= from + d * DAY }
    }

    private companion object { const val DAY = 1440 }
}

/** A line with cumulated metres per point. */
open class Line(val lat: DoubleArray, val lon: DoubleArray, val at: IntArray) {
    val size get() = lat.size
}

/** One carriageway of one Autobahn, in driving direction. */
class Chain(
    val ref: String, val direction: String,
    lat: DoubleArray, lon: DoubleArray, at: IntArray,
    val sections: List<Section>,
) : Line(lat, lon, at) {
    val length get() = at.last()

    fun position(metre: Double): DoubleArray {
        var i = at.binarySearch(metre.toInt())
        if (i < 0) i = -i - 2
        i = i.coerceIn(0, size - 2)
        val f = ((metre - at[i]) / (at[i + 1] - at[i]).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return doubleArrayOf(lat[i] + (lat[i + 1] - lat[i]) * f, lon[i] + (lon[i + 1] - lon[i]) * f)
    }
}

/** [metre] is the position along [line], [distance] the offset from it. */
class Hit(val line: Line, val metre: Double, val distance: Double)

class RoadData(val version: Int, val chains: List<Chain>, val others: List<Line>) {
    private val lines: List<Line> = chains + others
    private val cells = HashMap<Long, IntArray>()

    init {
        val build = HashMap<Long, ArrayList<Int>>()
        for ((l, line) in lines.withIndex()) for (i in 0 until line.size - 1) {
            val y0 = cell(minOf(line.lat[i], line.lat[i + 1]) - PAD)
            val y1 = cell(maxOf(line.lat[i], line.lat[i + 1]) + PAD)
            val x0 = cell(minOf(line.lon[i], line.lon[i + 1]) - 2 * PAD)
            val x1 = cell(maxOf(line.lon[i], line.lon[i + 1]) + 2 * PAD)
            for (y in y0..y1) for (x in x0..x1) build.getOrPut(key(y, x)) { ArrayList(8) }.apply { add(l); add(i) }
        }
        for ((k, v) in build) cells[k] = v.toIntArray()
    }

    /** Nearest point per line within [radius] metres whose driving direction fits [course]. */
    fun near(lat: Double, lon: Double, course: Double, radius: Double, maxAngle: Double): List<Hit> {
        val found = cells[key(cell(lat), cell(lon))] ?: return emptyList()
        val kx = Geo.M_PER_DEG * Geo.lonScale(lat)
        val best = LinkedHashMap<Line, Hit>()
        for (n in found.indices step 2) {
            val line = lines[found[n]]
            val i = found[n + 1]
            val ax = (line.lon[i] - lon) * kx
            val ay = (line.lat[i] - lat) * Geo.M_PER_DEG
            val dx = (line.lon[i + 1] - line.lon[i]) * kx
            val dy = (line.lat[i + 1] - line.lat[i]) * Geo.M_PER_DEG
            val sq = dx * dx + dy * dy
            if (sq == 0.0) continue
            val f = (-(ax * dx + ay * dy) / sq).coerceIn(0.0, 1.0)
            val d = Math.hypot(ax + f * dx, ay + f * dy)
            if (d > radius || d >= (best[line]?.distance ?: Double.MAX_VALUE)) continue
            if (Geo.angle(course, Geo.course(line.lat[i], line.lon[i], line.lat[i + 1], line.lon[i + 1])) > maxAngle) continue
            best[line] = Hit(line, line.at[i] + f * (line.at[i + 1] - line.at[i]), d)
        }
        return best.values.toList()
    }

    /** No road of the file is nearer than this many metres. Counts only up to [FAR]. */
    fun away(lat: Double, lon: Double): Double {
        val y = cell(lat)
        val x = cell(lon)
        val width = CELL * Geo.M_PER_DEG * Geo.lonScale(lat)
        var r = 0
        while ((r - 1) * width < FAR) {
            for (dy in -r..r) for (dx in if (dy == -r || dy == r) -r..r step 1 else -r..r step 2 * r)
                if (key(y + dy, x + dx) in cells) return ((r - 1) * width).coerceAtLeast(0.0)
            r++
        }
        return FAR
    }

    companion object {
        const val FAR = 7000.0
        private const val CELL = 0.01
        private const val PAD = 0.0008 // about 90 m, must exceed the search radius
        private fun cell(v: Double) = floor(v / CELL).toInt()
        private fun key(y: Int, x: Int) = y.toLong().shl(32) or (x.toLong() and 0xffffffffL)

        /** Reads the file written by tools/build.py. Throws [IOException] when it is damaged. */
        fun read(input: InputStream): RoadData = DataInputStream(GZIPInputStream(input, 1 shl 16).buffered(1 shl 16)).use { d ->
            val version = d.version()
            val chains = List(d.count(100_000)) {
                val ref = d.readUTF()
                val direction = d.readUTF()
                val n = d.count(1_000_000)
                val lat = DoubleArray(n); val lon = DoubleArray(n); val at = IntArray(n)
                for (i in 0 until n) { lat[i] = d.readInt() / 1e6; lon[i] = d.readInt() / 1e6; at[i] = d.readInt() }
                var start = 0
                val sections = List(d.count(100_000)) {
                    val end = d.readInt()
                    val kind = Kind.entries.getOrNull(d.readByte().toInt()) ?: throw IOException("unknown kind")
                    Section(start, end, kind, d.readShort().toInt(), d.readShort().toInt(), d.readShort().toInt()).also { start = end }
                }
                if (n < 2 || sections.isEmpty()) throw IOException("empty chain")
                Chain(ref, direction, lat, lon, at, sections)
            }
            val others = List(d.count(1_000_000)) {
                val n = d.count(1_000_000)
                val lat = DoubleArray(n); val lon = DoubleArray(n)
                for (i in 0 until n) { lat[i] = d.readInt() / 1e6; lon[i] = d.readInt() / 1e6 }
                Line(lat, lon, IntArray(n))
            }
            RoadData(version, chains, others)
        }

        /** Reads only the first bytes. */
        fun version(input: InputStream): Int = DataInputStream(GZIPInputStream(input)).use { it.version() }

        private fun DataInputStream.version(): Int {
            val magic = ByteArray(4).also(::readFully)
            if (String(magic, Charsets.US_ASCII) != "ABF2") throw IOException("not a road file")
            return readInt()
        }

        private fun DataInputStream.count(max: Int): Int =
            readInt().also { if (it < 0 || it > max) throw IOException("bad count $it") }
    }
}
