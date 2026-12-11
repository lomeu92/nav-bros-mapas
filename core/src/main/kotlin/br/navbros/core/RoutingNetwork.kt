package br.navbros.core

/** Atributos de uma aresta (do mapa base ou da camada de caminhos gravados). */
class EdgeInfo(
    val roadClass: RoadClass,
    val surface: Surface,
    val flags: Int,
    val vehicleMask: Int,
    val name: String?,
    /** Preenchido quando a aresta pertence a um caminho gravado. */
    val userRoadId: String?,
    /** Sentido contrário de uma mão única: só pedestres podem usar. */
    val againstOneway: Boolean,
    /** Aviso definido pelo usuário para o caminho gravado. */
    val alert: String? = null,
    /** Limite de velocidade (km/h; 0 = desconhecido). */
    val maxspeed: Int = 0,
    val ref: String? = null,
    /** Placa de direção, "ref|destino" (só no sentido da via). */
    val destination: String? = null,
    /** Faixas no sentido em que a aresta é percorrida (turn:lanes). */
    val lanes: String? = null,
    val maxHeightDm: Int = 0,
    val maxWeightDt: Int = 0,
    val trail: String? = null,
)

/** Ponto de uma via mais próximo de uma coordenada. */
class Snap(
    val nodeA: Int,
    val nodeB: Int,
    /** Aresta a→b. */
    val codeAB: Int,
    /** Aresta b→a, ou [RoutingNetwork.NO_EDGE]. */
    val codeBA: Int,
    val projection: SegmentProjection,
)

/**
 * Rede usada no cálculo de rotas: o mapa base (imutável) mais uma **camada
 * sobreposta** com os caminhos gravados pelo usuário.
 *
 * Este é o ponto-chave do protótipo: adicionar, alterar ou apagar um caminho
 * gravado só reconstrói a camada sobreposta, que é pequena, e nunca reprocessa
 * o mapa base. Os caminhos passam a valer nas rotas imediatamente.
 *
 * Códigos de aresta: um valor >= 0 é uma aresta do mapa base; um valor
 * negativo -(i + 1) é a aresta i da camada sobreposta.
 */
class RoutingNetwork(val base: BaseGraph) {
    private val baseIndex = SegmentIndex()

    // Camada sobreposta: nós extras, arestas extras e lista de adjacência.
    private val extraLat = DoubleList()
    private val extraLon = DoubleList()
    private val overlayFrom = IntList()
    private val overlayTo = IntList()
    private val overlayLength = DoubleList()
    private val overlayInfo = ArrayList<EdgeInfo>()
    private val overlayAdjacency = HashMap<Int, IntList>()
    private var userIndex = SegmentIndex()

    /**
     * Cópia só de leitura do índice dos caminhos gravados, trocada de uma vez no
     * fim de [setUserRoads]: o GPS consulta pela tela principal enquanto a camada
     * é refeita (ou uma rota é calculada) em outra linha de execução.
     */
    private class UserLookup(val index: SegmentIndex, val ids: Array<String?>)
    @Volatile private var userLookup = UserLookup(SegmentIndex(), emptyArray())

    /**
     * Arestas que já foram divididas por [splitAt]. O índice não sabe disso, então
     * a localização passa a usar os pedaços (em [pieceCodes]) no lugar delas.
     */
    private val supersededEdges = HashSet<Int>()
    private val supersededLog = IntList()
    private val pieceCodes = IntList()
    private val wayCostCache = HashMap<String, DoubleArray>()
    private val wayPenaltyCache = HashMap<String, DoubleArray>()

    /** Ponto que mais atrasa em cada nó do mapa base (código de [RoadFeature]; 0 = nenhum). */
    private val nodeFeature: ByteArray? = if (base.featureCount == 0) null else ByteArray(base.nodeCount).also { a ->
        for (i in 0 until base.featureCount) {
            val n = base.featNode[i]
            val k = base.featureKind(i)
            val old = RoadFeature.of(a[n].toInt())
            if (old == null || k.delay > old.delay) a[n] = k.code.toByte()
        }
    }

    /** Tempo perdido ao chegar ao nó [n] (semáforo, porteira, lombada...). */
    fun nodeDelay(n: Int, profile: Profile): Double {
        val nf = nodeFeature ?: return 0.0
        if (n >= base.nodeCount) return 0.0
        val k = nf[n].toInt()
        return if (k == 0) 0.0 else profile.delay(RoadFeature.of(k)!!)
    }

    var userRoads: List<UserRoad> = emptyList()
        private set

    /** Quanto tempo levou a última reconstrução da camada sobreposta, em ms. */
    var lastOverlayBuildMs = 0.0
        private set

    init {
        for (n in 0 until base.nodeCount) {
            for (e in base.edgeStart[n] until base.edgeStart[n + 1]) {
                val m = base.edgeTo[e]
                if (n < m) baseIndex.add(base.nodeLat[n], base.nodeLon[n], base.nodeLat[m], base.nodeLon[m], n, m, e)
            }
        }
    }

    val nodeCount get() = base.nodeCount + extraLat.size

    fun lat(n: Int) = if (n < base.nodeCount) base.nodeLat[n] else extraLat[n - base.nodeCount]
    fun lon(n: Int) = if (n < base.nodeCount) base.nodeLon[n] else extraLon[n - base.nodeCount]
    fun point(n: Int) = LatLon(lat(n), lon(n))

    // ---------------------------------------------------------------- arestas

    inline fun forEachEdge(n: Int, block: (to: Int, code: Int, length: Double) -> Unit) {
        val b = base
        if (n < b.nodeCount) {
            for (e in b.edgeStart[n] until b.edgeStart[n + 1]) block(b.edgeTo[e], e, b.edgeLength[e].toDouble())
        }
        val extra = overlayEdgesOf(n) ?: return
        for (k in 0 until extra.size) {
            val i = extra[k]
            block(overlayTarget(i), -(i + 1), overlayLen(i))
        }
    }

    fun overlayEdgesOf(n: Int): IntList? = overlayAdjacency[n]
    fun overlayTarget(i: Int) = overlayTo[i]
    fun overlayLen(i: Int) = overlayLength[i]

    fun edgeLength(code: Int): Double =
        if (code >= 0) base.edgeLength[code].toDouble() else overlayLength[-code - 1]

    fun edgeInfo(code: Int): EdgeInfo {
        if (code < 0) return overlayInfo[-code - 1]
        val w = base.edgeWay[code]
        return EdgeInfo(
            base.roadClass(code), base.surface(code), base.flags(code), Vehicle.ALL_MASK,
            base.name(code), null, base.edgeAgainstOneway[code], null,
            base.maxspeed(code), base.ref(code), base.destination(code), base.lanes(code),
            base.wayMaxHeight[w].toInt() and 0xFF, base.wayMaxWeight[w].toInt() and 0xFF, base.trail(code),
        )
    }

    /** Custo de uma aresta para o perfil (infinito = sem acesso). */
    fun cost(code: Int, length: Double, profile: Profile): Double {
        if (code >= 0) {
            if (base.edgeAgainstOneway[code] && profile.vehicle != Vehicle.A_PE) return Double.POSITIVE_INFINITY
            val w = base.edgeWay[code]
            val factor = wayCosts(profile)[w]
            val c = if (profile.preference == SurfacePreference.MAIS_CURTO && factor.isFinite()) length else length * factor
            return c + wayPenalties(profile)[w]
        }
        val info = overlayInfo[-code - 1]
        if (info.againstOneway && profile.vehicle != Vehicle.A_PE) return Double.POSITIVE_INFINITY
        return profile.cost(length, info.roadClass, info.surface, info.flags, info.vehicleMask, info.maxspeed) + profile.penalty(info.flags)
    }

    private fun wayPenalties(profile: Profile): DoubleArray =
        wayPenaltyCache.getOrPut(profile.key) { DoubleArray(base.wayClass.size) { w -> profile.penalty(base.wayFlags[w].toInt() and 0xFF) } }

    /** Custo por metro de cada via do mapa base, calculado uma vez por perfil. */
    private fun wayCosts(profile: Profile): DoubleArray =
        wayCostCache.getOrPut(profile.key) {
            DoubleArray(base.wayClass.size) { w ->
                profile.cost(
                    1.0,
                    RoadClass.entries[base.wayClass[w].toInt()],
                    Surface.entries[base.waySurface[w].toInt()],
                    base.wayFlags[w].toInt() and 0xFF,
                    Vehicle.ALL_MASK,
                    base.wayMaxspeed[w].toInt() and 0xFF,
                )
            }
        }

    /** Quantos vizinhos diferentes o nó tem (mais de 2 = cruzamento). */
    fun degree(n: Int): Int {
        val set = HashSet<Int>()
        forEachEdge(n) { to, _, _ -> set.add(to) }
        return set.size
    }

    // ------------------------------------------------------------ localização

    /** Trecho de via mais próximo, considerando só vias que o perfil pode usar. */
    fun snap(lat: Double, lon: Double, maxDistance: Double, profile: Profile? = null, excludeRoadId: String? = null): Snap? {
        val accept: (Int) -> Boolean = { code ->
            val info = if (code < 0) overlayInfo[-code - 1] else null
            when {
                code in supersededEdges -> false
                excludeRoadId != null && info?.userRoadId == excludeRoadId -> false
                else -> profile == null || cost(code, 1.0, profile).isFinite() || reverseCost(code, profile).isFinite()
            }
        }
        val hitBase = baseIndex.nearest(lat, lon, maxDistance, accept)
        val hitUser = userIndex.nearest(lat, lon, hitBase?.projection?.distance ?: maxDistance, accept)
        var nodeA: Int
        var nodeB: Int
        var code: Int
        var proj: SegmentProjection
        val hit = hitUser ?: hitBase
        if (hit != null) {
            nodeA = hit.nodeA; nodeB = hit.nodeB; code = hit.edgeCode; proj = hit.projection
        } else {
            nodeA = -1; nodeB = -1; code = NO_EDGE; proj = SegmentProjection(0.0, maxDistance, lat, lon)
        }
        // Pedaços de vias já divididas (poucos: dois por ponta de caminho gravado e por ponto de rota).
        for (k in 0 until pieceCodes.size) {
            val c = pieceCodes[k]
            if (!accept(c)) continue
            val i = -c - 1
            val a = overlayFrom[i]
            val b = overlayTo[i]
            val p = Geo.projectOnSegment(lat, lon, lat(a), lon(a), lat(b), lon(b))
            if (p.distance < proj.distance || (code == NO_EDGE && p.distance <= maxDistance)) {
                nodeA = a; nodeB = b; code = c; proj = p
            }
        }
        if (code == NO_EDGE) return null
        return Snap(nodeA, nodeB, code, reverseOf(code, nodeA, nodeB), proj)
    }

    private fun reverseCost(code: Int, profile: Profile): Double {
        val (a, b) = endpoints(code) ?: return Double.POSITIVE_INFINITY
        val r = reverseOf(code, a, b)
        return if (r == NO_EDGE) Double.POSITIVE_INFINITY else cost(r, 1.0, profile)
    }

    private fun endpoints(code: Int): Pair<Int, Int>? {
        if (code < 0) return overlayFrom[-code - 1] to overlayTo[-code - 1]
        // Busca binária do nó de origem na tabela CSR.
        var lo = 0
        var hi = base.nodeCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (base.edgeStart[mid] <= code) lo = mid else hi = mid - 1
        }
        return lo to base.edgeTo[code]
    }

    private fun reverseOf(code: Int, a: Int, b: Int): Int {
        if (code >= 0) {
            val r = base.findEdge(b, a)
            return if (r >= 0) r else NO_EDGE
        }
        val list = overlayAdjacency[b] ?: return NO_EDGE
        val info = overlayInfo[-code - 1]
        for (k in 0 until list.size) {
            val i = list[k]
            if (overlayTo[i] == a && overlayInfo[i].userRoadId == info.userRoadId) return -(i + 1)
        }
        return NO_EDGE
    }

    /** Via do mapa base em que um veículo no rumo [bearing] provavelmente está (ou null). */
    fun baseRoadAt(lat: Double, lon: Double, bearing: Double, maxDistance: Double = 25.0): EdgeInfo? {
        val hit = baseIndex.nearestAligned(lat, lon, maxDistance, bearing) ?: return null
        return edgeInfo(hit.edgeCode)
    }

        /** Distância até a via mais próxima do mapa base (ou null se passar de [maxDistance]). */
    fun distanceToBaseRoad(lat: Double, lon: Double, maxDistance: Double): Double? =
        baseIndex.nearest(lat, lon, maxDistance)?.projection?.distance

    /** Caminho gravado mais próximo, dentro de [maxDistance] metros (ignorando [excludeId]). */
    fun nearestUserRoad(lat: Double, lon: Double, maxDistance: Double, excludeId: String? = null): String? {
        val look = userLookup
        val hit = look.index.nearest(lat, lon, maxDistance) { code ->
            excludeId == null || look.ids.getOrNull(-code - 1) != excludeId
        } ?: return null
        return look.ids.getOrNull(-hit.edgeCode - 1)
    }

    // ------------------------------------------------------- camada sobreposta

    private fun addNode(lat: Double, lon: Double): Int {
        extraLat.add(lat); extraLon.add(lon)
        return base.nodeCount + extraLat.size - 1
    }

    private fun addOverlayEdge(a: Int, b: Int, length: Double, info: EdgeInfo): Int {
        val i = overlayTo.size
        overlayFrom.add(a); overlayTo.add(b); overlayLength.add(length); overlayInfo.add(info)
        overlayAdjacency.getOrPut(a) { IntList(4) }.add(i)
        return i
    }

    /**
     * Cria um nó no ponto [snap], dividindo o trecho em dois (o trecho original
     * continua existindo). Devolve o nó criado ou uma das pontas, se o ponto
     * coincidir com ela.
     */
    fun splitAt(snap: Snap): Int {
        val total = edgeLength(snap.codeAB)
        val la = total * snap.projection.t
        val lb = total - la
        if (la < 0.5) return snap.nodeA
        if (lb < 0.5) return snap.nodeB
        val x = addNode(snap.projection.lat, snap.projection.lon)
        val infoAB = edgeInfo(snap.codeAB)
        pieceCodes.add(-(addOverlayEdge(snap.nodeA, x, la, infoAB) + 1))
        pieceCodes.add(-(addOverlayEdge(x, snap.nodeB, lb, infoAB) + 1))
        supersede(snap.codeAB)
        if (snap.codeBA != NO_EDGE) {
            val infoBA = edgeInfo(snap.codeBA)
            addOverlayEdge(snap.nodeB, x, lb, infoBA)
            addOverlayEdge(x, snap.nodeA, la, infoBA)
            supersede(snap.codeBA)
        }
        return x
    }

    private fun supersede(code: Int) {
        if (supersededEdges.add(code)) supersededLog.add(code)
    }

    /**
     * Troca os caminhos gravados. Só a camada sobreposta é refeita; o mapa base
     * não é tocado.
     */
    @Synchronized
    fun setUserRoads(roads: List<UserRoad>) {
        val t0 = System.nanoTime()
        extraLat.truncate(0); extraLon.truncate(0)
        overlayFrom.truncate(0); overlayTo.truncate(0); overlayLength.truncate(0)
        overlayInfo.clear(); overlayAdjacency.clear()
        supersededEdges.clear(); supersededLog.truncate(0); pieceCodes.truncate(0)
        userIndex = SegmentIndex()
        for (r in roads) addUserRoad(r)
        userRoads = roads.toList()
        userLookup = UserLookup(userIndex, Array(overlayInfo.size) { overlayInfo[it].userRoadId })
        lastOverlayBuildMs = (System.nanoTime() - t0) / 1e6
    }

    private fun addUserRoad(road: UserRoad) {
        if (road.points.size < 2) return
        val info = EdgeInfo(
            RoadClass.USER, road.surface, 0, Vehicle.mask(road.vehicles),
            road.name.ifBlank { null }, road.id, false, road.alert.ifBlank { null },
        )
        val nodes = road.points.map { addNode(it.lat, it.lon) }
        for (i in 1 until nodes.size) {
            val d = Geo.distance(road.points[i - 1], road.points[i])
            val fwd = addOverlayEdge(nodes[i - 1], nodes[i], d, info)
            addOverlayEdge(nodes[i], nodes[i - 1], d, info)
            val a = road.points[i - 1]
            val b = road.points[i]
            userIndex.add(a.lat, a.lon, b.lat, b.lon, nodes[i - 1], nodes[i], -(fwd + 1))
        }
        connect(nodes.first(), road.points.first(), info, road.id)
        connect(nodes.last(), road.points.last(), info, road.id)
    }

    /** Liga a ponta de um caminho gravado à via mais próxima (base ou outro caminho gravado). */
    private fun connect(node: Int, p: LatLon, info: EdgeInfo, roadId: String) {
        val s = snap(p.lat, p.lon, CONNECT_RADIUS, excludeRoadId = roadId) ?: return
        val x = splitAt(s)
        val d = Geo.distance(p.lat, p.lon, lat(x), lon(x))
        addOverlayEdge(node, x, d, info)
        addOverlayEdge(x, node, d, info)
    }

    // ------------------------------------------------- pontos de uma consulta

    /** Marca o estado atual, para desfazer os nós temporários de uma consulta. */
    class Mark internal constructor(val nodes: Int, val edges: Int, val superseded: Int, val pieces: Int)

    fun mark() = Mark(extraLat.size, overlayTo.size, supersededLog.size, pieceCodes.size)

    /** Desfaz tudo o que foi criado depois de [mark]. */
    fun rollback(mark: Mark) {
        for (i in overlayTo.size - 1 downTo mark.edges) {
            val from = overlayFrom[i]
            val list = overlayAdjacency[from] ?: continue
            if (list.size > 0 && list[list.size - 1] == i) list.truncate(list.size - 1)
            if (list.size == 0) overlayAdjacency.remove(from)
        }
        overlayFrom.truncate(mark.edges); overlayTo.truncate(mark.edges); overlayLength.truncate(mark.edges)
        while (overlayInfo.size > mark.edges) overlayInfo.removeAt(overlayInfo.size - 1)
        extraLat.truncate(mark.nodes); extraLon.truncate(mark.nodes)
        for (k in mark.superseded until supersededLog.size) supersededEdges.remove(supersededLog[k])
        supersededLog.truncate(mark.superseded)
        pieceCodes.truncate(mark.pieces)
    }

    companion object {
        const val NO_EDGE = Int.MIN_VALUE

        /** Distância máxima para ligar a ponta de um caminho gravado a uma via. */
        const val CONNECT_RADIUS = 60.0
    }
}
