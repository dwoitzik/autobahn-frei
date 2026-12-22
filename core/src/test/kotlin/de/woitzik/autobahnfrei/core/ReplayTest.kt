package de.woitzik.autobahnfrei.core

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replays every recorded drive in src/test/resources/drives. The A lines of a log are the expected announcements:
 * edit them when the app was wrong on the road, and the test fails until the engine does it right.
 */
class ReplayTest {
    private fun replay(data: RoadData, drive: DriveLog.Drive): List<Pair<Long, String>> {
        val said = ArrayList<Pair<Long, String>>()
        var now = 0L
        val e = Engine(data) { said += now to it.text }
        for ((i, f) in drive.fixes.withIndex()) {
            now = f.time
            e.update(f)
            val next = drive.fixes.getOrNull(i + 1)?.time ?: break
            while (now + 1000 < next && now - f.time < 300_000) { now += 1000; e.tick(now) }
        }
        return said
    }

    private fun check(name: String, want: List<Pair<Long, String>>, got: List<Pair<Long, String>>) {
        assertEquals(want.map { it.second }, got.map { it.second }, name)
        for ((w, g) in want.zip(got)) assertTrue(abs(w.first - g.first) <= 10_000, "$name: ${w.second} is ${g.first - w.first} ms off")
    }

    @Test fun recordedDrives() {
        val logs = File("src/test/resources/drives").listFiles { f -> f.extension == "csv" }.orEmpty().sorted()
        println("recorded drives: ${logs.size}")
        for (f in logs) f.useLines(block = DriveLog::read).let { check(f.name, it.said, replay(Sim.network, it)) }
    }

    /** A drive written to a log and read back gives the same announcements. */
    @Test fun logRoundTrip() {
        val c = with(Sim) { a7.chain("A 7", "Süd") }
        val fixes = Sim.drive(with(Sim) { c.path(0.0, 60_000.0) }, 130.0, 5.0)
        val said = replay(Sim.a7, DriveLog.Drive(fixes, emptyList()))
        assertTrue(said.size >= 3)
        val text = fixes.map(DriveLog::line) + said.map { "A,${it.first},${it.second}" } + "F,123,5"
        val back = DriveLog.read(text.asSequence())
        assertEquals(fixes.size, back.fixes.size)
        check("round trip", back.said, replay(Sim.a7, back))
    }
}
