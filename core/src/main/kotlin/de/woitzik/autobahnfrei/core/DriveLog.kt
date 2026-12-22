package de.woitzik.autobahnfrei.core

import java.util.Locale

/**
 * Text log of a drive, one event per line, so a real drive can be replayed as a test:
 * `F,time,lat,lon,speed,bearing,accuracy` for a position and `A,time,text` for an announcement.
 */
object DriveLog {
    class Drive(val fixes: List<Fix>, val said: List<Pair<Long, String>>)

    fun line(f: Fix): String = String.format(
        Locale.ROOT, "F,%d,%.6f,%.6f,%.2f,%s,%.1f", f.time, f.lat, f.lon, f.speed,
        f.bearing?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "", f.accuracy,
    )

    fun line(time: Long, a: Announcement) = "A,$time,${a.text}"

    /** Skips lines it cannot read: the last one may be cut off when the phone died. */
    fun read(lines: Sequence<String>): Drive {
        val fixes = ArrayList<Fix>()
        val said = ArrayList<Pair<Long, String>>()
        for (l in lines) runCatching {
            if (l.startsWith("F,")) {
                val c = l.split(',')
                fixes += Fix(c[1].toLong(), c[2].toDouble(), c[3].toDouble(), c[4].toDouble(), c[5].ifEmpty { null }?.toDouble(), c[6].toDouble())
            } else if (l.startsWith("A,")) l.split(',', limit = 3).let { said += it[1].toLong() to it[2] }
        }
        return Drive(fixes, said)
    }
}
