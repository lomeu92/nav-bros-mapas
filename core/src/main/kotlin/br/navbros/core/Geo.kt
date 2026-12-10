package br.navbros.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLon(val lat: Double, val lon: Double)

/** Projeção de um ponto sobre um segmento. */
data class SegmentProjection(
    /** Posição ao longo do segmento, de 0 (início) a 1 (fim). */
    val t: Double,
    /** Distância em metros do ponto até o segmento. */
    val distance: Double,
    val lat: Double,
    val lon: Double,
)

object Geo {
    private const val EARTH_RADIUS = 6_371_008.8
    private const val METERS_PER_DEGREE = 111_320.0

    /** Distância em metros (fórmula de haversine). */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS * asin(min(1.0, sqrt(a)))
    }

    fun distance(a: LatLon, b: LatLon) = distance(a.lat, a.lon, b.lat, b.lon)

    /** Rumo de 1 para 2, em graus: 0 = norte, 90 = leste. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun bearing(a: LatLon, b: LatLon) = bearing(a.lat, a.lon, b.lat, b.lon)

    /**
     * Ângulo de curva entre dois rumos, de -180 a 180.
     * Positivo = curva para a direita, negativo = para a esquerda.
     */
    fun turnAngle(bearingIn: Double, bearingOut: Double): Double {
        var d = (bearingOut - bearingIn) % 360.0
        if (d > 180) d -= 360.0
        if (d < -180) d += 360.0
        return d
    }

    /** Projeta o ponto P no segmento AB, usando uma aproximação plana local. */
    fun projectOnSegment(
        lat: Double, lon: Double,
        aLat: Double, aLon: Double,
        bLat: Double, bLon: Double,
    ): SegmentProjection {
        val kx = METERS_PER_DEGREE * cos(Math.toRadians(lat))
        val ky = METERS_PER_DEGREE
        val ax = (aLon - lon) * kx
        val ay = (aLat - lat) * ky
        val bx = (bLon - lon) * kx
        val by = (bLat - lat) * ky
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        var t = if (len2 == 0.0) 0.0 else -(ax * dx + ay * dy) / len2
        if (t < 0) t = 0.0 else if (t > 1) t = 1.0
        val px = ax + t * dx
        val py = ay + t * dy
        return SegmentProjection(
            t = t,
            distance = sqrt(px * px + py * py),
            lat = aLat + t * (bLat - aLat),
            lon = aLon + t * (bLon - aLon),
        )
    }

    /** Comprimento de uma linha, em metros. */
    fun length(points: List<LatLon>): Double {
        var d = 0.0
        for (i in 1 until points.size) d += distance(points[i - 1], points[i])
        return d
    }

    /** Simplificação de Douglas-Peucker, com tolerância em metros. */
    fun simplify(points: List<LatLon>, tolerance: Double): List<LatLon> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.size - 1)
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            var maxD = 0.0
            var idx = -1
            for (i in s + 1 until e) {
                val p = points[i]
                val d = projectOnSegment(p.lat, p.lon, points[s].lat, points[s].lon, points[e].lat, points[e].lon).distance
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > tolerance) {
                keep[idx] = true
                stack.addLast(s to idx)
                stack.addLast(idx to e)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    /** Distância de um ponto até uma linha, em metros. */
    fun distanceToLine(p: LatLon, line: List<LatLon>): Double {
        if (line.size == 1) return distance(p, line[0])
        var best = Double.MAX_VALUE
        for (i in 1 until line.size) {
            val d = projectOnSegment(p.lat, p.lon, line[i - 1].lat, line[i - 1].lon, line[i].lat, line[i].lon).distance
            if (d < best) best = d
        }
        return best
    }

    /** Ponto da linha mais próximo de P. */
    fun nearestOnLine(p: LatLon, line: List<LatLon>): SegmentProjection {
        var best: SegmentProjection? = null
        for (i in 1 until line.size) {
            val pr = projectOnSegment(p.lat, p.lon, line[i - 1].lat, line[i - 1].lon, line[i].lat, line[i].lon)
            if (best == null || pr.distance < best.distance) best = pr
        }
        return best ?: SegmentProjection(0.0, distance(p, line[0]), line[0].lat, line[0].lon)
    }

    fun isClose(a: Double, b: Double, eps: Double = 1e-9) = abs(a - b) < eps
}
