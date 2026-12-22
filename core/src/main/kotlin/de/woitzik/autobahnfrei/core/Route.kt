package de.woitzik.autobahnfrei.core

/** Reads the next instruction of Google Maps, for example "20 km · Bei Ausfahrt 44-Soltau-Ost auf B71 in Richtung Soltau fahren". */
object Route {
    private val DISTANCE = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*(km|m)\s*·\s*(.+)""")
    private val ROAD = Regex("""\bA\s?(\d+)\b""")
    private val STAY = Regex("""\b(bleiben|weiter|weiterfahren)\b""", RegexOption.IGNORE_CASE)

    /** Metres until the route leaves the Autobahn [ref], or null if this instruction does not say so. */
    fun leavesIn(title: String, ref: String): Int? {
        val (number, unit, what) = DISTANCE.find(title.replace('\u00a0', ' '))?.destructured ?: return null
        val same = ROAD.findAll(what).any { "A " + it.groupValues[1] == ref }
        if (same && (STAY.containsMatchIn(what) || "Ausfahrt" !in what)) return null
        val value = number.replace(',', '.').toDouble()
        return (if (unit == "km") value * 1000 else value).toInt()
    }
}
