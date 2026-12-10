package br.navbros.core

class RoutingException(message: String) : Exception(message)

/** Trecho de uma rota calculada (liga points[i] a points[i + 1]). */
class RouteEdge(
    val roadClass: RoadClass,
    /** Piso efetivo (o desconhecido já resolvido pela classe da via). */
    val surface: Surface,
    val flags: Int,
    val name: String?,
    val userRoadId: String?,
    val length: Double,
    val seconds: Double,
    val alert: String? = null,
) {
    val isRough get() = flags and WayFlags.ROUGH != 0
    val isDirt get() = surface == Surface.UNPAVED || isRough
}

class Route(
    val points: List<LatLon>,
    val edges: List<RouteEdge>,
    /** Distância desde o início até points[i]. */
    val cumulative: DoubleArray,
    /** Tempo desde o início até points[i], em segundos. */
    val cumulativeSeconds: DoubleArray,
    /** Índice em points de cada parada (a última é o destino). */
    val stopPointIndex: IntArray,
    val waypoints: List<LatLon>,
    /** Distância em linha reta entre o fim da estrada e o destino de fato. */
    val endGap: Double,
    val profile: Profile,
    val nodeDegree: IntArray,
) {
    val distance get() = cumulative.last()
    val duration get() = cumulativeSeconds.last()
    val instructions: List<Instruction> = InstructionBuilder.build(this)

    /** Segundos restantes a partir de [along] metros. */
    fun secondsRemaining(along: Double): Double {
        val i = indexAt(along)
        if (i >= points.size - 1) return 0.0
        val frac = if (edges[i].length > 0) (along - cumulative[i]) / edges[i].length else 0.0
        val at = cumulativeSeconds[i] + frac * edges[i].seconds
        return (duration - at).coerceAtLeast(0.0)
    }

    /** Índice do trecho onde fica a distância [along]. */
    fun indexAt(along: Double): Int {
        var lo = 0
        var hi = points.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (cumulative[mid] <= along) lo = mid else hi = mid - 1
        }
        return lo.coerceAtMost(points.size - 2).coerceAtLeast(0)
    }
}

/** Cálculo de rotas offline com A* sobre o mapa base + caminhos gravados. */
class Router(private val net: RoutingNetwork) {
    private var g = DoubleArray(0)
    private var pred = IntArray(0)
    private var predCode = IntArray(0)
    private var closed = BooleanArray(0)
    private val touched = IntList(1024)
    private val heap = MinHeap(1024)

    /** Quantos nós a última busca visitou (para medir desempenho). */
    var lastVisited = 0
        private set

    /**
     * Rota passando por [waypoints] na ordem dada (partida, paradas…, destino).
     * @throws RoutingException se um ponto estiver longe de qualquer via ou não houver caminho.
     */
    fun route(waypoints: List<LatLon>, profile: Profile, snapRadius: Double = 1000.0): Route = synchronized(net) {
        require(waypoints.size >= 2) { "A rota precisa de pelo menos dois pontos" }
        val mark = net.mark()
        try {
            val nodes = waypoints.mapIndexed { i, p ->
                val s = net.snap(p.lat, p.lon, snapRadius, profile)
                    ?: throw RoutingException(
                        if (i == 0) "A partida está longe de qualquer via para ${profile.vehicle.label.lowercase()}"
                        else "O ponto $i está longe de qualquer via para ${profile.vehicle.label.lowercase()}",
                    )
                net.splitAt(s)
            }
            val pathNodes = IntList()
            val pathCodes = IntList()
            val stops = IntArray(nodes.size - 1)
            pathNodes.add(nodes[0])
            for (leg in 0 until nodes.size - 1) {
                if (nodes[leg] != nodes[leg + 1]) {
                    if (!search(nodes[leg], nodes[leg + 1], profile, pathNodes, pathCodes)) {
                        throw RoutingException("Não há caminho conhecido até o ponto ${leg + 1} para ${profile.vehicle.label.lowercase()}")
                    }
                }
                stops[leg] = pathNodes.size - 1
            }
            if (pathCodes.size == 0) throw RoutingException("Você já está no destino")
            buildRoute(waypoints, pathNodes, pathCodes, stops, profile)
        } finally {
            net.rollback(mark)
        }
    }

    /** A*: acrescenta o caminho de s até t (sem repetir s) em [outNodes]/[outCodes]. */
    private fun search(s: Int, t: Int, profile: Profile, outNodes: IntList, outCodes: IntList): Boolean {
        val n = net.nodeCount
        if (g.size < n) {
            g = DoubleArray(n) { Double.POSITIVE_INFINITY }
            pred = IntArray(n)
            predCode = IntArray(n)
            closed = BooleanArray(n)
            touched.clear()
        } else {
            for (k in 0 until touched.size) {
                val v = touched[k]
                g[v] = Double.POSITIVE_INFINITY; closed[v] = false
            }
            touched.clear()
        }
        heap.clear()
        val tLat = net.lat(t)
        val tLon = net.lon(t)
        g[s] = 0.0
        pred[s] = -1
        touched.add(s)
        heap.push(profile.heuristic(Geo.distance(net.lat(s), net.lon(s), tLat, tLon)), s)
        var visited = 0
        var found = false
        while (!heap.isEmpty()) {
            val u = heap.pop()
            if (closed[u]) continue
            closed[u] = true
            visited++
            if (u == t) { found = true; break }
            val gu = g[u]
            net.forEachEdge(u) { v, code, length ->
                if (!closed[v]) {
                    val c = net.cost(code, length, profile)
                    if (c.isFinite()) {
                        val ng = gu + c
                        if (ng < g[v]) {
                            if (g[v] == Double.POSITIVE_INFINITY) touched.add(v)
                            g[v] = ng
                            pred[v] = u
                            predCode[v] = code
                            heap.push(ng + profile.heuristic(Geo.distance(net.lat(v), net.lon(v), tLat, tLon)), v)
                        }
                    }
                }
            }
        }
        lastVisited = visited
        if (!found) return false
        val revNodes = IntList()
        val revCodes = IntList()
        var v = t
        while (v != s) {
            revNodes.add(v)
            revCodes.add(predCode[v])
            v = pred[v]
        }
        for (k in revNodes.size - 1 downTo 0) {
            outNodes.add(revNodes[k])
            outCodes.add(revCodes[k])
        }
        return true
    }

    private fun buildRoute(waypoints: List<LatLon>, nodes: IntList, codes: IntList, stops: IntArray, profile: Profile): Route {
        val points = ArrayList<LatLon>(nodes.size)
        val degree = IntArray(nodes.size)
        for (k in 0 until nodes.size) {
            points.add(net.point(nodes[k]))
            degree[k] = net.degree(nodes[k])
        }
        val edges = ArrayList<RouteEdge>(codes.size)
        val cum = DoubleArray(nodes.size)
        val cumSec = DoubleArray(nodes.size)
        for (k in 0 until codes.size) {
            val code = codes[k]
            val info = net.edgeInfo(code)
            val len = net.edgeLength(code)
            val sec = profile.seconds(len, info.roadClass, info.surface, info.flags, info.vehicleMask)
            edges.add(
                RouteEdge(
                    info.roadClass, profile.effectiveSurface(info.roadClass, info.surface), info.flags,
                    info.name, info.userRoadId, len, sec, info.alert,
                ),
            )
            cum[k + 1] = cum[k] + len
            cumSec[k + 1] = cumSec[k] + sec
        }
        val endGap = Geo.distance(points.last(), waypoints.last())
        return Route(points, edges, cum, cumSec, stops, waypoints, endGap, profile, degree)
    }
}
