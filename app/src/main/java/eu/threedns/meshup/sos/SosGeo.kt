package eu.threedns.meshup.sos

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Richtung zu einer Person in Not – für „350 m nordöstlich von dir“. Reine Rechnung, ohne Android. */
object SosGeo {
    /** Anfangskurs von (lat1, lon1) nach (lat2, lon2) in Grad, 0 = Nord, im Uhrzeigersinn. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Himmelsrichtung in Achteln: 0 = N, 1 = NO, 2 = O … 7 = NW. */
    fun compass(bearing: Double): Int = (((bearing % 360.0 + 360.0) % 360.0 + 22.5) / 45.0).toInt() % 8
}
