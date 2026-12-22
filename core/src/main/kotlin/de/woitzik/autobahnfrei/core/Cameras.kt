package de.woitzik.autobahnfrei.core

/** A camera as Blitzer.de reports it. [metres] is null when it gives no distance. */
data class Camera(val what: String, val limit: Int?, val metres: Int?) {
    val text get() = when {
        metres == null -> what
        metres >= 1000 && metres % 1000 == 0 -> "$what in ${metres / 1000} km"
        metres > 1000 -> "$what in ${metres / 1000},${metres % 1000 / 100} km"
        metres < 100 -> "$what gleich"
        else -> "$what in ${metres / 100 * 100} m" // calmer than every 50 m
    }

    companion object {
        private val CAMERA = Regex("blitzer|kontrolle|radar", RegexOption.IGNORE_CASE)
        private val DISTANCE = Regex("""^(\d+(?:[.,]\d+)?)\s?(k?m)$""")

        /** For example "Fester Blitzer" and "120 km/h • 1000m • A3". Null for fog, traffic jams and so on. */
        fun parse(title: String, text: String): Camera? {
            if (!CAMERA.containsMatchIn(title)) return null
            val parts = text.replace('\u00a0', ' ').split('•').map { it.trim() }
            val limit = parts.firstOrNull { it.endsWith("km/h") }?.substringBefore("km/h")?.trim()?.toIntOrNull()
            val metres = parts.firstNotNullOfOrNull { DISTANCE.find(it) }?.destructured?.let { (v, unit) ->
                (v.replace(',', '.').toDouble() * if (unit == "km") 1000 else 1).toInt()
            }
            return Camera(title.trim(), limit, metres)
        }
    }
}

/** The cameras Blitzer.de is warning of right now. */
class Cameras {
    private val active = LinkedHashMap<String, Camera>()
    private val dismissed = HashSet<String>()

    /** The one to show, or null. */
    val nearest get() = active.filterKeys { it !in dismissed }.values.minByOrNull { it.metres ?: 0 }

    /** Null when the warning is over. */
    fun report(id: String, camera: Camera?) {
        if (camera != null) active[id] = camera else { active.remove(id); dismissed.remove(id) }
    }

    /** The driver does not want to see the current ones any more. */
    fun dismiss() { dismissed += active.keys }

    fun clear() {
        active.clear()
        dismissed.clear()
    }
}
