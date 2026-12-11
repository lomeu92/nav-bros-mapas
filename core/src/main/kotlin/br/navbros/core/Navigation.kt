package br.navbros.core

/** Situação da navegação depois de uma nova posição do GPS. */
class NavState(
    /** Posição projetada sobre a rota. */
    val onRoute: LatLon,
    /** Distância da posição real até a rota. */
    val distanceFromRoute: Double,
    /** Metros percorridos desde o início da rota. */
    val along: Double,
    val next: Instruction?,
    val distanceToNext: Double,
    /** Manobra seguinte, quando vem logo depois da próxima. */
    val following: Instruction?,
    val remainingDistance: Double,
    val remainingSeconds: Double,
    val nextStopNumber: Int,
    val distanceToNextStop: Double,
    val currentEdge: RouteEdge?,
    val offRoute: Boolean,
    /** Fim da estrada alcançado, mas o destino ainda está longe: modo bússola. */
    val compassMode: Boolean,
    val compassBearing: Double,
    val compassDistance: Double,
    val arrived: Boolean,
    /** Parada alcançada nesta atualização (0 = nenhuma). */
    val reachedStop: Int,
    /** Limite de velocidade do trecho atual (km/h; 0 = desconhecido). */
    val speedLimit: Int = 0,
    /** Próximo ponto de aviso à frente (radar, lombada...) e a distância até ele. */
    val nextFeature: RouteFeature? = null,
    val distanceToFeature: Double = 0.0,
)

/** Acompanha o avanço do usuário ao longo de uma rota. */
class NavigationSession(val route: Route) {
    private var segment = 0
    private var offCount = 0
    private var lastReachedStop = 0

    fun update(lat: Double, lon: Double): NavState {
        val pts = route.points
        // Procura a rota perto do último trecho conhecido (evita pular para outro trecho paralelo).
        val from = (segment - 5).coerceAtLeast(0)
        val to = (segment + 400).coerceAtMost(pts.size - 2)
        var best: SegmentProjection? = null
        var bestSeg = segment
        var bestScore = Double.MAX_VALUE
        for (s in from..to) {
            val p = Geo.projectOnSegment(lat, lon, pts[s].lat, pts[s].lon, pts[s + 1].lat, pts[s + 1].lon)
            // Pequena preferência por seguir em frente.
            val score = p.distance + if (s < segment) 5.0 else 0.0
            if (score < bestScore) { bestScore = score; best = p; bestSeg = s }
        }
        val proj = best!!
        segment = bestSeg
        val along = route.cumulative[bestSeg] + proj.t * route.edges[bestSeg].length

        offCount = if (proj.distance > OFF_ROUTE_DISTANCE) offCount + 1 else 0
        val offRoute = offCount >= OFF_ROUTE_FIXES

        val upcoming = route.instructions.filter { it.distance > along + 1 && it.maneuver != Maneuver.PARTIDA }
        val next = upcoming.firstOrNull()
        val following = upcoming.getOrNull(1)?.takeIf { next != null && it.distance - next.distance < 300 && !it.isWarning }

        // Paradas
        var reached = 0
        var nextStop = 0
        var distStop = 0.0
        for ((k, idx) in route.stopPointIndex.withIndex()) {
            val stopAlong = route.cumulative[idx]
            if (stopAlong - along <= ARRIVAL_DISTANCE) {
                if (k + 1 > lastReachedStop && !offRoute) { lastReachedStop = k + 1; reached = k + 1 }
            } else if (nextStop == 0) {
                nextStop = k + 1; distStop = stopAlong - along
            }
        }

        val feature = route.features.firstOrNull { it.along > along - 5 }

        val endReached = route.distance - along <= ARRIVAL_DISTANCE
        val target = route.waypoints.last()
        val gap = Geo.distance(lat, lon, target.lat, target.lon)
        val compass = endReached && route.endGap > 30 && gap > ARRIVAL_DISTANCE
        val arrived = endReached && !compass

        return NavState(
            onRoute = LatLon(proj.lat, proj.lon),
            distanceFromRoute = proj.distance,
            along = along,
            next = next,
            distanceToNext = (next?.distance ?: route.distance) - along,
            following = following,
            remainingDistance = (route.distance - along).coerceAtLeast(0.0) + if (compass) gap else 0.0,
            remainingSeconds = route.secondsRemaining(along),
            nextStopNumber = nextStop,
            distanceToNextStop = distStop,
            currentEdge = route.edges.getOrNull(bestSeg),
            offRoute = offRoute,
            compassMode = compass,
            compassBearing = Geo.bearing(lat, lon, target.lat, target.lon),
            compassDistance = gap,
            arrived = arrived,
            reachedStop = reached,
            speedLimit = route.edges.getOrNull(bestSeg)?.maxspeed ?: 0,
            nextFeature = feature,
            distanceToFeature = feature?.let { (it.along - along).coerceAtLeast(0.0) } ?: 0.0,
        )
    }

    companion object {
        const val OFF_ROUTE_DISTANCE = 40.0
        const val OFF_ROUTE_FIXES = 3
        const val ARRIVAL_DISTANCE = 25.0
    }
}

enum class VoiceMode(val label: String) {
    COMPLETA("Voz: completa"),
    CRITICOS("Voz: só críticos"),
    DESLIGADA("Voz: desligada"),
}

/** Decide o que falar e quando, a partir do estado da navegação. */
class VoiceGuide(var mode: VoiceMode = VoiceMode.COMPLETA) {
    private val spoken = HashSet<String>()
    private var lastOffRoute = false
    private var lastBump = -1e9
    private var overCount = 0
    private var lastSpeedWarn = Long.MIN_VALUE / 2

    fun reset() { spoken.clear(); lastOffRoute = false; lastBump = -1e9; overCount = 0 }

    /**
     * Aviso de excesso de velocidade: só depois de 3 leituras seguidas acima do
     * limite (com a tolerância do radar) e no máximo uma vez por minuto.
     */
    fun speedAlert(limit: Int, speedMps: Double, nowMs: Long): String? {
        if (mode == VoiceMode.DESLIGADA || limit <= 0) { overCount = 0; return null }
        val kmh = speedMps * 3.6
        overCount = if (kmh > speedTolerance(limit)) overCount + 1 else 0
        if (overCount < 3 || nowMs - lastSpeedWarn < 60_000) return null
        lastSpeedWarn = nowMs
        return "Atenção à velocidade. O limite é $limit."
    }

    /** Frases para os pontos à frente na rota (radar, pedágio, porteira...). */
    fun featurePhrases(route: Route, along: Double, speedMps: Double): List<String> {
        if (mode == VoiceMode.DESLIGADA) return emptyList()
        val out = ArrayList<String>()
        val speed = speedMps.coerceAtLeast(8.0)
        for (f in route.features) {
            val d = f.along - along
            if (d < 0) continue
            if (d > 1500) break
            val k = f.kind
            if (k.warnAt <= 0) continue
            val at = when (k) {
                RoadFeature.RADAR -> maxOf(k.warnAt, speed * 20)
                RoadFeature.PEDAGIO -> k.warnAt
                else -> maxOf(k.warnAt, speed * 10)
            }
            if (d > at) continue
            if (!once("f-${f.pointIndex}-${k.code}")) continue
            // Lombadas em sequência (quebra-molas a cada quarteirão): avisa só a primeira.
            if (k == RoadFeature.LOMBADA) {
                val near = f.along - lastBump < 400
                lastBump = f.along
                if (near) continue
            }
            out += featurePhrase(f, d)
        }
        return out
    }

    companion object {
        /** Acima disto (km/h) a velocidade conta como excesso: limite + 7%, como a tolerância dos radares. */
        fun speedTolerance(limit: Int) = limit * 1.07 + 1

        fun featurePhrase(f: RouteFeature, d: Double): String {
            val em = if (d < 60) "agora" else "em ${Format.spokenDistance(d)}"
            return when (f.kind) {
                RoadFeature.RADAR -> "Radar $em" + if (f.speed > 0) ", limite ${f.speed}." else "."
                RoadFeature.LOMBADA -> "Lombada $em."
                RoadFeature.PEDAGIO -> "Pedágio $em."
                RoadFeature.PORTEIRA -> "Porteira $em."
                RoadFeature.MATA_BURRO -> "Mata-burro $em."
                RoadFeature.VAU -> "Travessia de rio sem ponte $em. Confira a profundidade antes de passar."
                RoadFeature.PASSAGEM_NIVEL -> "Passagem de trem $em. Pare, olhe e escute."
                RoadFeature.SEMAFORO -> "Semáforo $em."
            }
        }
    }

    /** Frases a falar agora (normalmente nenhuma ou uma). */
    fun phrases(state: NavState, speedMps: Double, instructions: List<Instruction>): List<String> {
        if (mode == VoiceMode.DESLIGADA) return emptyList()
        val out = ArrayList<String>()
        val speed = speedMps.coerceAtLeast(8.0)

        if (state.offRoute && !lastOffRoute) out += "Você saiu da rota. Recalculando."
        lastOffRoute = state.offRoute

        if (state.reachedStop > 0 && once("parada-${state.reachedStop}")) {
            out += if (state.arrived) "Você chegou ao destino." else "Você chegou ao ponto ${state.reachedStop}."
        }
        if (state.compassMode && once("bussola")) {
            out += "Fim da estrada. O destino fica a ${Format.spokenDistance(state.compassDistance)} em linha reta."
        }

        val next = state.next ?: return out
        if (mode == VoiceMode.CRITICOS && !next.critical) return out
        if (next.maneuver == Maneuver.PARADA || next.maneuver == Maneuver.CHEGADA) return out
        val d = state.distanceToNext
        val key = "${next.pointIndex}-${next.maneuver}"
        if (next.isWarning) {
            val warnAt = if (next.maneuver == Maneuver.AVISO_TERRA) 1000.0 else maxOf(200.0, speed * 15)
            if (d <= warnAt && once("$key-aviso")) out += "${next.text} em ${Format.spokenDistance(d)}."
            return out
        }
        val farAt = maxOf(400.0, speed * 25)
        val nearAt = maxOf(60.0, speed * 6)
        if (d <= nearAt) {
            if (once("$key-agora")) { spoken += "$key-longe"; out += "${next.text}." }
        } else if (d <= farAt && d > nearAt * 1.5) {
            if (once("$key-longe")) out += "Em ${Format.spokenDistance(d)}, ${next.text.replaceFirstChar { it.lowercase() }}."
        }
        return out
    }

    private fun once(key: String) = spoken.add(key)
}

/**
 * Dirigindo sem rota: descobre o limite da via em que o carro está e avisa os
 * radares à frente, no mesmo sentido.
 */
class FreeDrive(private val net: RoutingNetwork) {
    class State(val speedLimit: Int, val radarDistance: Double, val radarSpeed: Int)

    private val radars = HashMap<Long, IntList>()
    private val announced = HashMap<Int, Long>()
    private var lastLimit = 0
    private var lastLimitAt = 0L

    init {
        val g = net.base
        for (i in 0 until g.featureCount) if (g.featureKind(i) == RoadFeature.RADAR) {
            val n = g.featNode[i]
            radars.getOrPut(cell(g.nodeLat[n], g.nodeLon[n])) { IntList(4) }.add(i)
        }
    }

    private fun cell(lat: Double, lon: Double) = (Math.floor(lat / 0.01).toLong() shl 32) xor (Math.floor(lon / 0.01).toLong() and 0xFFFFFFFFL)

    /** Estado e frases a falar ([bearing] = rumo do GPS; null se parado). */
    fun update(lat: Double, lon: Double, bearing: Double?, speedMps: Double, nowMs: Long): Pair<State, List<String>> {
        val phrases = ArrayList<String>()
        if (bearing == null || speedMps < 3) return State(lastLimit.takeIf { nowMs - lastLimitAt < 30_000 } ?: 0, 0.0, 0) to phrases
        val road = net.baseRoadAt(lat, lon, bearing)
        if (road != null) { lastLimit = road.maxspeed; lastLimitAt = nowMs }
        else if (nowMs - lastLimitAt > 15_000) lastLimit = 0
        var bestD = Double.MAX_VALUE; var best = -1
        val g = net.base
        val cy = Math.floor(lat / 0.01).toLong(); val cx = Math.floor(lon / 0.01).toLong()
        for (dy in -1..1) for (dx in -1..1) {
            val list = radars[((cy + dy) shl 32) xor ((cx + dx) and 0xFFFFFFFFL)] ?: continue
            for (k in 0 until list.size) {
                val i = list[k]
                val n = g.featNode[i]
                val d = Geo.distance(lat, lon, g.nodeLat[n], g.nodeLon[n])
                if (d > 800 || d >= bestD) continue
                // À frente (no rumo do carro) e fiscalizando este sentido.
                val toRadar = Geo.bearing(lat, lon, g.nodeLat[n], g.nodeLon[n])
                if (d > 30 && kotlin.math.abs(Geo.turnAngle(bearing, toRadar)) > 25) continue
                val dir = g.featDir[i].toInt()
                if (dir >= 0 && kotlin.math.abs(Geo.turnAngle(bearing, dir.toDouble())) > 70) continue
                bestD = d; best = i
            }
        }
        var radarSpeed = 0
        if (best >= 0) {
            radarSpeed = g.featureSpeed(best).takeIf { it > 0 } ?: lastLimit
            val warnAt = maxOf(RoadFeature.RADAR.warnAt, speedMps * 20)
            val last = announced[best]
            if (bestD <= warnAt && (last == null || nowMs - last > 600_000)) {
                announced[best] = nowMs
                phrases += VoiceGuide.featurePhrase(RouteFeature(RoadFeature.RADAR, 0.0, 0, radarSpeed), bestD)
            }
        }
        return State(lastLimit, if (best >= 0) bestD else 0.0, radarSpeed) to phrases
    }
}
