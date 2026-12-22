package de.woitzik.autobahnfrei.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CamerasTest {
    private fun at(m: Int?, limit: Int? = 120) = Camera("Fester Blitzer", limit, m)

    @Test fun readsBlitzerDe() {
        assertEquals(at(1000), Camera.parse("Fester Blitzer", "120 km/h • 1000m • A3"))
        assertEquals(Camera("Mobiler Blitzer", null, 1200), Camera.parse("Mobiler Blitzer", "1,2 km • A3"))
        assertEquals(Camera("Abstandskontrolle", null, null), Camera.parse("Abstandskontrolle", ""))
        assertNull(Camera.parse("Schlechte Sicht", "500m • A3"))
        assertNull(Camera.parse("Stauende", "500m • A3"))
    }

    @Test fun text() = assertEquals(
        listOf("Fester Blitzer in 1 km", "Fester Blitzer in 1,2 km", "Fester Blitzer in 400 m", "Fester Blitzer gleich", "Fester Blitzer"),
        listOf(1000, 1250, 450, 50, null).map { at(it).text },
    )

    @Test fun showsTheNearestUntilItIsPassed() {
        val c = Cameras()
        assertNull(c.nearest)
        c.report("a", at(1000))
        c.report("b", at(400, 80))
        assertEquals(at(400, 80), c.nearest)
        c.report("b", null)
        assertEquals(at(1000), c.nearest)
        c.report("a", at(900))
        assertEquals(at(900), c.nearest)
        c.report("a", null)
        assertNull(c.nearest)
    }

    @Test fun closedStaysClosedButTheNextOneIsShown() {
        val c = Cameras()
        c.report("a", at(1000))
        c.dismiss()
        c.report("a", at(900))
        assertNull(c.nearest)
        c.report("b", at(1000, 80))
        assertEquals(80, c.nearest?.limit)
        c.report("a", null)
        c.report("b", null)
        c.report("a", at(1000)) // the way back
        assertEquals(120, c.nearest?.limit)
    }
}
