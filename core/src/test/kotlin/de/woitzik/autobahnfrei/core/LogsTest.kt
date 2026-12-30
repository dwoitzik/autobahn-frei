package de.woitzik.autobahnfrei.core

import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test

/**
 * Replays own diagnosis logs, which stay out of the repository because they hold real routes. Runs only with
 * `LOGS=folder`; `SITES=folder` may hold answers of the traffic API as A3.json. Writes one line per position to `OUT`.
 */
class LogsTest {
    @Test fun replay() {
        val logs = File(System.getenv("LOGS") ?: return)
        val sites = System.getenv("SITES")
        val data = File(System.getenv("ROADS") ?: "../app/src/main/assets/roads.bin").inputStream().use(RoadData::read)
        File(System.getenv("OUT") ?: "build/replay.tsv").printWriter().use { out ->
            for (f in logs.listFiles()!!.sorted()) {
                val fixes = DriveLog.read(f.readLines().asSequence()).fixes
                val said = ArrayList<String>()
                val e = Engine(data) { said += it.text }
                var ref = ""
                for (x in fixes) {
                    e.update(x)
                    e.tick(x.time)
                    val c = e.chain
                    if (c != null && c.ref != ref) {
                        ref = c.ref
                        val answer = File(sites ?: "", ref.replace(" ", "") + ".json")
                        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(x.time), ZoneId.of("Europe/Berlin"))
                        e.setOverlays(if (sites != null && answer.exists()) Roadwork.overlays(data, ref, Roadwork.parse(answer.readText()), at) else emptyList())
                    }
                    val s = e.section()
                    out.println(listOf(f.name.take(15), x.time, x.speed, x.lat, x.lon, c?.let { it.ref + " " + it.direction } ?: "-", "${s?.kind}${s?.limit}", e.tile()?.text ?: "-", said.joinToString("|")).joinToString("\t"))
                    said.clear()
                }
            }
        }
    }
}
