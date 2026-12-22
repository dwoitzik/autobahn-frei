package de.woitzik.autobahnfrei.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

object Geo {
    const val M_PER_DEG = 111_195.08
    private const val RAD = PI / 180

    fun lonScale(lat: Double) = cos(lat * RAD)

    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        hypot((lon2 - lon1) * lonScale((lat1 + lat2) / 2), lat2 - lat1) * M_PER_DEG

    /** Course in degrees, 0 = north, 90 = east. */
    fun course(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        (atan2((lon2 - lon1) * lonScale(lat1), lat2 - lat1) / RAD + 360) % 360

    fun angle(a: Double, b: Double): Double = abs((a - b + 540) % 360 - 180)
}
