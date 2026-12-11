package br.navbros.core

import kotlin.math.cos
import kotlin.math.floor

/**
 * Índice espacial em grade para achar rapidamente o trecho de via mais próximo
 * de um ponto. Cada segmento liga dois nós (a, b) e carrega o código da aresta
 * a→b (ver [RoutingNetwork]).
 */
class SegmentIndex(private val cellDegrees: Double = 0.002) {
    private val cells = HashMap<Long, IntList>()
    private val aLat = DoubleList()
    private val aLon = DoubleList()
    private val bLat = DoubleList()
    private val bLon = DoubleList()
    private val nodeA = IntList()
    private val nodeB = IntList()
    private val edgeCode = IntList()

    val size get() = nodeA.size

    class Hit(
        val segment: Int,
        val nodeA: Int,
        val nodeB: Int,
        val edgeCode: Int,
        val projection: SegmentProjection,
    )

    private fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) xor (cy.toLong() and 0xffffffffL)
    private fun cellX(lon: Double) = floor(lon / cellDegrees).toInt()
    private fun cellY(lat: Double) = floor(lat / cellDegrees).toInt()

    fun add(latA: Double, lonA: Double, latB: Double, lonB: Double, a: Int, b: Int, code: Int) {
        val id = nodeA.size
        aLat.add(latA); aLon.add(lonA); bLat.add(latB); bLon.add(lonB)
        nodeA.add(a); nodeB.add(b); edgeCode.add(code)
        val x0 = cellX(minOf(lonA, lonB)); val x1 = cellX(maxOf(lonA, lonB))
        val y0 = cellY(minOf(latA, latB)); val y1 = cellY(maxOf(latA, latB))
        for (x in x0..x1) for (y in y0..y1) cells.getOrPut(key(x, y)) { IntList(4) }.add(id)
    }

    /** Trecho mais próximo dentro de [maxDistance] metros, ou null. */
    fun nearest(lat: Double, lon: Double, maxDistance: Double, accept: (edgeCode: Int) -> Boolean = { true }): Hit? {
        val metersPerCellY = cellDegrees * 111_320.0
        val metersPerCellX = metersPerCellY * cos(Math.toRadians(lat))
        val rx = (maxDistance / metersPerCellX).toInt() + 1
        val ry = (maxDistance / metersPerCellY).toInt() + 1
        val cx = cellX(lon)
        val cy = cellY(lat)
        var best: Hit? = null
        var bestD = maxDistance
        val seen = HashSet<Int>()
        for (x in cx - rx..cx + rx) for (y in cy - ry..cy + ry) {
            val list = cells[key(x, y)] ?: continue
            for (k in 0 until list.size) {
                val s = list[k]
                if (!seen.add(s)) continue
                if (!accept(edgeCode[s])) continue
                val p = Geo.projectOnSegment(lat, lon, aLat[s], aLon[s], bLat[s], bLon[s])
                if (p.distance <= bestD) {
                    bestD = p.distance
                    best = Hit(s, nodeA[s], nodeB[s], edgeCode[s], p)
                }
            }
        }
        return best
    }

    /**
     * Trecho mais próximo que vai no rumo [bearing] (em qualquer dos dois
     * sentidos, com folga de [tolerance] graus): a via em que o carro está.
     */
    fun nearestAligned(lat: Double, lon: Double, maxDistance: Double, bearing: Double, tolerance: Double = 35.0): Hit? {
        val metersPerCellY = cellDegrees * 111_320.0
        val metersPerCellX = metersPerCellY * cos(Math.toRadians(lat))
        val rx = (maxDistance / metersPerCellX).toInt() + 1
        val ry = (maxDistance / metersPerCellY).toInt() + 1
        val cx = cellX(lon)
        val cy = cellY(lat)
        var best: Hit? = null
        var bestD = maxDistance
        for (x in cx - rx..cx + rx) for (y in cy - ry..cy + ry) {
            val list = cells[key(x, y)] ?: continue
            for (k in 0 until list.size) {
                val s = list[k]
                val p = Geo.projectOnSegment(lat, lon, aLat[s], aLon[s], bLat[s], bLon[s])
                if (p.distance > bestD) continue
                val b = Geo.bearing(aLat[s], aLon[s], bLat[s], bLon[s])
                val diff = kotlin.math.abs(Geo.turnAngle(bearing, b))
                if (diff > tolerance && 180 - diff > tolerance) continue
                bestD = p.distance
                best = Hit(s, nodeA[s], nodeB[s], edgeCode[s], p)
            }
        }
        return best
    }
}
