package de.woitzik.autobahnfrei.core

import java.util.TimeZone

sealed interface Announcement {
    val text: String

    /** Name of the recording in assets/voices, see tools/voices.py. */
    val key: String

    /** Start of a free stretch, or joining one with enough distance left. */
    data class Free(val km: Int) : Announcement {
        override val text get() = "Frei für $km Kilometer"
        override val key get() = "free_$km"
    }

    /** The announced stretch ends in two kilometres. [next] is null at the end of the known road. */
    data class Ending(val next: Section?) : Announcement {
        override val text get() = "Gleich " + describe(next)
        override val key get() = "soon_" + short(next)
    }

    /** The end was missed, for example without GPS: say what applies now. */
    data class Ended(val next: Section?) : Announcement {
        override val text get() = "Achtung, jetzt " + describe(next)
        override val key get() = "now_" + short(next)
    }

    /** The route leaves the Autobahn in two kilometres while it is still free. Only shown: the navigation speaks itself. */
    data object Leaving : Announcement {
        override val text get() = "Gleich Abfahrt"
        override val key get() = "soon_exit"
    }

    companion object {
        /** What the car screen shows on an announced stretch with [left] metres to go. */
        internal fun tile(left: Double, warned: Boolean, next: Section?, exit: Boolean = false): Tile {
            val km = ((left + 200) / 1000).toInt()
            if (exit) return Tile(if (km > 0) "$km km frei, dann Abfahrt" else "Gleich Abfahrt", "free_$km")
            if (!warned) return Tile("$km km Autobahn frei", "free_$km")
            val then = if (next == null || next.kind == Kind.UNKNOWN) "" else ", dann " + describe(next)
            return Tile(if (km > 0) "Noch $km km frei$then" else "Gleich " + describe(next), "soon_" + short(next))
        }

        /** What the car screen shows on limited road, [freeIn] metres before the next stretch without a limit. */
        internal fun limited(now: Section, freeIn: Double?): Tile {
            val sure = now.kind != Kind.TIMED || now.from >= 0
            val name = when {
                now.kind == Kind.DYNAMIC -> "Anzeige gilt"
                now.limit > 0 && sure -> "${now.limit}"
                else -> "Limit unbekannt"
            }
            val km = freeIn?.let { ((it + 200) / 1000).toInt() }
            val text = when {
                km == null || km > 99 -> if (now.limit > 0 && sure) "Tempolimit $name" else name
                km == 0 -> "$name, gleich frei"
                else -> "$name, in $km km frei"
            }
            return Tile(text, LIMITED + if (sure) short(now) else "end")
        }

        const val LIMITED = "now_"

        /** Long distances are rounded down to steps of 5 and 10 km. */
        fun step(km: Int) = if (km <= 30) km else if (km <= 100) km - km % 5 else km - km % 10

        private fun short(s: Section?) = when {
            s == null || s.kind == Kind.UNKNOWN -> "end"
            s.kind == Kind.DYNAMIC -> "dynamic"
            s.limit > 0 -> "${s.limit}"
            else -> "limit"
        }

        private fun describe(s: Section?) = when {
            s == null || s.kind == Kind.UNKNOWN -> "nicht mehr frei"
            s.kind == Kind.DYNAMIC -> "dynamisches Tempolimit"
            s.limit > 0 -> "${s.limit}"
            else -> "Tempolimit"
        }
    }
}

/** Text for the car screen and the [Announcement.key] that picks its road sign. */
data class Tile(val text: String, val key: String) {
    /** False when it shows a limit and not a free stretch. */
    val free get() = !key.startsWith(Announcement.LIMITED)
}

/** Temporary restriction on a carriageway, for example a construction site. */
data class Overlay(val chain: Chain, val section: Section)

/** Turns GPS positions into announcements. Not thread safe. */
class Engine(data: RoadData, private val say: (Announcement) -> Unit) {
    private val matcher = Matcher(data)
    private var overlays: Map<Chain, List<Section>> = emptyMap()
    private val effective = HashMap<Chain, List<Section>>()

    /** The free stretch the driver was told about. */
    private var promise: Chain? = null
    private var run = Section(0, 0, Kind.FREE, 0)
    private var warned = false
    private var toldAt = 0L
    private var seen = 0L
    private var left = 0.0
    private var next: Section? = null

    /** Where the route of the navigation leaves [exitChain], if known. */
    private var exitChain: Chain? = null
    private var exitAt = 0.0
    private var exit = false

    /** Shown while nothing is promised: the limit, or a free stretch too short to be announced. */
    private var other: Tile? = null
    private var otherChain: Chain? = null

    /** False while something about a road is still being loaded. Nothing new is said or shown until then. */
    var ready: (Chain) -> Boolean = { true }

    val chain get() = matcher.chain
    val metre get() = matcher.metre

    fun setOverlays(list: List<Overlay>) {
        overlays = list.groupBy({ it.chain }, { it.section })
        effective.clear()
    }

    fun section(): Section? = chain?.let { c -> sections(c, metre, matcher.last?.time ?: 0).firstOrNull { metre < it.end } }

    /** Null away from the Autobahn. */
    fun tile(): Tile? = when {
        chain == null -> null
        promise === chain -> Announcement.tile(left, warned, next, exit)
        otherChain === chain -> other
        else -> null
    }

    /** The navigation leaves this Autobahn in [metres]; null when there is no route or it stays on this road. */
    fun setExit(metres: Int?) {
        exitChain = if (metres == null) null else matcher.chain
        exitAt = matcher.metre + (metres ?: 0)
    }

    /** [route] may call [setExit]: the position is known by then, but nothing was said about it yet. */
    fun update(fix: Fix, route: () -> Unit = {}) {
        if (!matcher.update(fix)) return
        route()
        val chain = matcher.chain ?: return
        if (promise !== chain || fix.time - seen > FORGET_MS) forget()
        seen = fix.time
        if (promise == null && !ready(chain)) {
            other = null
            return
        }
        evaluate(chain, matcher.metre, fix.time, true)
    }

    /** Call about once per second: keeps the end warning working while GPS is lost. */
    fun tick(time: Long) {
        val fix = matcher.last ?: return
        val chain = matcher.chain ?: return
        val age = time - fix.time
        if (age > if (other?.free == true) STALE_MS else 3 * STALE_MS) other = null
        if (promise !== chain || age !in 2_000..MAX_BLIND_MS) return
        evaluate(chain, matcher.metre + fix.speed * age / 1000, time, false)
    }

    private fun evaluate(chain: Chain, at: Double, time: Long, gps: Boolean) {
        val all = sections(chain, at, time)
        val i = all.indexOfFirst { at < it.end }
        val now = all.getOrNull(i)
        // Position noise right after the start of an announced stretch may point back before it.
        if (promise != null && at < run.start && at > run.start - NOISE) return
        if (now?.kind == Kind.FREE) {
            if (promise != null && at >= run.end) forget() // the restriction in between was too short for a fix
            // Past the exit the driver did not take it.
            val off = if (exitChain === chain && at < exitAt + PASSED) exitAt else Double.MAX_VALUE
            val before = exit
            exit = off < now.end - if (before) 0 else EXIT_SLACK // the navigation rounds to kilometres
            left = minOf(now.end.toDouble(), off) - at
            // A route that was set, changed or left during the stretch changes the promise.
            val rerouted = promise != null && before != exit
            if (rerouted) forget()
            next = all.getOrNull(i + 1)
            if (promise == null) {
                // At the start the whole stretch counts, when joining later only what is left.
                val length = if (at - now.start < START_ZONE) minOf(now.end.toDouble(), off) - now.start else left
                if (gps && length >= MIN_FREE) {
                    promise = chain
                    run = now
                    // The navigation often finds the exit just after the car has joined: then only the tile changes.
                    if (!rerouted || time - toldAt > REROUTE_MS)
                        say(Announcement.Free(Announcement.step(((left + 200) / 1000).toInt().coerceAtLeast(MIN_FREE / 1000))))
                    toldAt = time
                }
            } else {
                run = now
                if (!warned && left <= WARN) {
                    warned = true
                    say(if (exit) Announcement.Leaving else Announcement.Ending(next))
                }
            }
        } else if (gps) {
            if (promise != null && !warned) say(Announcement.Ended(now))
            forget()
        }
        if (gps) {
            other = if (promise == null && now != null) describe(all, i, at) else null
            otherChain = chain
        }
    }

    private fun describe(all: List<Section>, first: Int, at: Double): Tile {
        // Scraps of a few metres between two signs would only flicker.
        var i = first
        while (i + 1 < all.size && all[i].end - all[i].start < SCRAP && all[i + 1].kind != Kind.FREE) i++
        val now = all[i]
        if (now.kind == Kind.FREE) return Announcement.tile(left, true, next, exit)
        val free = all.drop(i + 1).firstOrNull { it.kind == Kind.FREE && it.end - it.start >= MIN_SHOWN }
        val leaves = free != null && exitChain === chain && exitAt > at - PASSED && exitAt < free.start
        return Announcement.limited(now, if (leaves) null else free?.let { it.start - at })
    }

    private fun forget() {
        promise = null
        warned = false
    }

    /** The sections as they will be when the car gets there: a limit that is off at that time is free road. */
    private fun sections(chain: Chain, at: Double, time: Long): List<Section> {
        val all = fixed(chain)
        if (all.none { it.kind == Kind.TIMED && it.from >= 0 && it.end > at }) return all
        val now = ((time + BERLIN.getOffset(time)) % 86_400_000L) / 60_000.0
        return merge(all.map { s ->
            if (s.kind != Kind.TIMED) return@map s
            val first = now + (s.start - at).coerceAtLeast(0.0) / FASTEST - CLOCK
            val last = now + (s.end - at).coerceAtLeast(0.0) / SLOWEST + CLOCK
            if (s.appliesWithin(first, last)) s else Section(s.start, s.end, Kind.FREE, 0)
        })
    }

    private fun fixed(chain: Chain) = effective.getOrPut(chain) {
        merge(overlays[chain].orEmpty().fold(chain.sections, ::cut))
    }

    companion object {
        const val MIN_FREE = 3000
        const val WARN = 2000
        private const val SCRAP = 250
        private const val MIN_SHOWN = 1000
        private const val STALE_MS = 10_000L
        private const val REROUTE_MS = 30_000L
        private const val NOISE = 100
        private const val START_ZONE = 250
        private const val PASSED = 500
        private const val EXIT_SLACK = 1000
        private val BERLIN = TimeZone.getTimeZone("Europe/Berlin")
        /** Metres per minute at 250 and 80 km/h, and the tolerance in minutes at both ends of a time window. */
        private const val FASTEST = 4167.0
        private const val SLOWEST = 1333.0
        private const val CLOCK = 2.0
        private const val FORGET_MS = 5 * 60_000L
        private const val MAX_BLIND_MS = 120_000L

        /** An overlay only makes it slower: it can never lift a limit. */
        internal fun cut(base: List<Section>, o: Section): List<Section> = base.flatMap { s ->
            val a = maxOf(s.start, o.start)
            val b = minOf(s.end, o.end)
            val applies = when (s.kind) {
                Kind.FREE, Kind.TIMED -> o.kind != Kind.FREE
                Kind.LIMIT -> o.kind == Kind.LIMIT && o.limit < s.limit
                Kind.UNKNOWN -> o.kind == Kind.LIMIT
                Kind.DYNAMIC -> false
            }
            if (!applies || a >= b) listOf(s)
            else listOf(s.copy(end = a), Section(a, b, o.kind, o.limit), s.copy(start = b)).filter { it.end > it.start }
        }

        internal fun merge(list: List<Section>): List<Section> = list.fold(ArrayList<Section>()) { r, s ->
            val p = r.lastOrNull()
            if (p != null && p.kind == s.kind && p.limit == s.limit && p.from == s.from && p.to == s.to) r[r.size - 1] = p.copy(end = s.end) else r.add(s)
            r
        }
    }
}
