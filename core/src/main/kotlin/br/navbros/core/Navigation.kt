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

    fun reset() { spoken.clear(); lastOffRoute = false }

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
