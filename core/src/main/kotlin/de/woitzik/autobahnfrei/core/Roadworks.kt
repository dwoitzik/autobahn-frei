package de.woitzik.autobahnfrei.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Construction sites from the traffic API of Autobahn GmbH (verkehr.autobahn.de). Times are German local time. */
class Roadwork(
    val title: String, val limit: Int, val points: List<Point>, val future: Boolean, val text: List<String>,
    /** All lanes and the hard shoulder are open and no limit is stated: work beside the road, which changes nothing. */
    val beside: Boolean = false,
) {
    class Point(val lat: Double, val lon: Double)

    /** In doubt a site counts as active, because then nothing is announced as free there. */
    fun active(now: LocalDateTime): Boolean {
        val windows = text.mapNotNull(::window) + listOfNotNull(phase())
        if (windows.isEmpty()) return !future
        return windows.any { it(now) }
    }

    private fun phase(): ((LocalDateTime) -> Boolean)? {
        fun at(key: String) = text.firstNotNullOfOrNull { l -> Regex("^$key: $DATE um $TIME").find(l)?.groupValues?.let { stamp(it[1], it[2]) } }
        val from = at("Beginn") ?: return null
        val to = at("Ende") ?: return { it >= from - PAD }
        return { it >= from - PAD && it <= to + PAD }
    }

    companion object {
        private const val DATE = """(\d\d\.\d\d\.\d\d)"""
        private const val TIME = """(\d\d:\d\d)"""
        private val PAD = Duration.ofMinutes(30)
        private val SPAN = Regex("""^$DATE(?: von)? $TIME(?: Uhr)? bis (?:zum )?$DATE $TIME""")
        private val DAY = Regex("""^$DATE von $TIME bis $TIME""")
        private val WEEKLY = Regex("""zwischen dem $DATE und dem $DATE von $TIME bis $TIME""")
        private val LIMIT = Regex("""Max\. (\d+) km/h""")

        private fun date(s: String) = LocalDate.of(2000 + s.substring(6).toInt(), s.substring(3, 5).toInt(), s.substring(0, 2).toInt())
        private fun time(s: String): LocalTime = if (s == "24:00") LocalTime.MAX else LocalTime.parse(s)
        private fun stamp(d: String, t: String): LocalDateTime? = try { date(d).atTime(time(t)) } catch (e: DateTimeException) { null }

        /** Weekdays and excluded days are ignored: the site then counts as active a bit too often. */
        internal fun window(line: String): ((LocalDateTime) -> Boolean)? = try {
            SPAN.find(line)?.destructured?.let { (d1, t1, d2, t2) -> between(date(d1).atTime(time(t1)), date(d2).atTime(time(t2))) }
                ?: DAY.find(line)?.destructured?.let { (d, t1, t2) -> daily(date(d), date(d), time(t1), time(t2)) }
                ?: WEEKLY.find(line)?.destructured?.let { (d1, d2, t1, t2) -> daily(date(d1), date(d2), time(t1), time(t2)) }
        } catch (e: DateTimeException) { null }

        private fun between(a: LocalDateTime, b: LocalDateTime) = { now: LocalDateTime -> now >= a - PAD && now <= b + PAD }

        private fun daily(first: LocalDate, last: LocalDate, from: LocalTime, to: LocalTime) = { now: LocalDateTime ->
            // yesterday's window may reach past midnight
            listOf(now.toLocalDate().minusDays(1), now.toLocalDate(), now.toLocalDate().plusDays(1)).any { d ->
                d in first..last && between(d.atTime(from), d.atTime(to).let { if (to <= from) it.plusDays(1) else it })(now)
            }
        }

        /** Throws [JSONException] when the answer is not the expected document. */
        fun parse(json: String): List<Roadwork> {
            val list = JSONObject(json).getJSONArray("roadworks")
            return (0 until list.length()).mapNotNull { i ->
                val o = list.getJSONObject(i)
                val text = o.optJSONArray("description")?.let { d -> (0 until d.length()).map { d.optString(it) } }.orEmpty()
                val points = ArrayList<Point>()
                o.optJSONObject("geometry")?.optJSONArray("coordinates")?.let { collect(it, points) }
                val limit = text.firstNotNullOfOrNull { LIMIT.find(it) }?.groupValues?.get(1)?.toInt() ?: 0
                if (points.size < 2) null
                else Roadwork(o.optString("title"), limit, points, o.optString("future") == "true", text, limit == 0 && open(o))
            }
        }

        private fun open(o: JSONObject): Boolean {
            val lanes = o.optJSONObject("impact")?.optJSONArray("symbols") ?: return false
            val all = (0 until lanes.length()).map { lanes.optString(it) }
            return "CLOSED" !in all && all.lastOrNull() == "BREAKDOWN_LANE"
        }

        private fun collect(a: JSONArray, into: MutableList<Point>) {
            if (a.length() >= 2 && a.opt(0) is Number) into += Point(a.getDouble(1), a.getDouble(0))
            else for (i in 0 until a.length()) a.optJSONArray(i)?.let { collect(it, into) }
        }

        /** Places active sites on the carriageways of [ref]. Without a stated limit the stretch is unknown, never free. */
        fun overlays(data: RoadData, ref: String, sites: List<Roadwork>, now: LocalDateTime): List<Overlay> = sites.filter { it.active(now) && !it.beside }.flatMap { site ->
            val spans = HashMap<Chain, IntArray>()
            for ((a, b) in site.points.zipWithNext()) {
                val length = Geo.distance(a.lat, a.lon, b.lat, b.lon)
                if (length < 0.5) continue
                val course = Geo.course(a.lat, a.lon, b.lat, b.lon)
                val steps = (length / 200).toInt() + 1
                for (k in 0..steps) {
                    val f = k.toDouble() / steps
                    for (h in data.near(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f, course, 40.0, 45.0)) {
                        val c = h.line as? Chain ?: continue
                        if (c.ref != ref) continue
                        val m = h.metre.toInt()
                        spans.getOrPut(c) { intArrayOf(m, m) }.let { it[0] = minOf(it[0], m); it[1] = maxOf(it[1], m) }
                    }
                }
            }
            spans.map { (c, s) -> Overlay(c, Section(s[0] - MARGIN, s[1] + MARGIN, if (site.limit > 0) Kind.LIMIT else Kind.UNKNOWN, site.limit)) }
        }

        private const val MARGIN = 200
    }
}
