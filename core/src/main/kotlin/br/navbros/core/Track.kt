package br.navbros.core

import java.util.UUID

/** Uma posição do GPS. */
data class TrackPoint(
    val lat: Double,
    val lon: Double,
    /** Horário em milissegundos. */
    val time: Long,
    /** Precisão informada pelo GPS, em metros. */
    val accuracy: Float = 5f,
    /** Velocidade medida pelo GPS (m/s); negativa se o aparelho não informa. */
    val speed: Float = -1f,
) {
    val latLon get() = LatLon(lat, lon)
}

/** Resultado da análise de um trajeto gravado. */
sealed class Detection {
    /** Caminho que o mapa não conhece. */
    class NewRoad(val points: List<LatLon>, val length: Double) : Detection()

    /** Passagem por um caminho já gravado: reforça e corrige o traçado. */
    class Reinforce(val roadId: String, val points: List<LatLon>) : Detection()
}

/**
 * Transforma posições do GPS em caminhos novos: limpa o ruído, encontra os
 * trechos fora das vias conhecidas e decide se é um caminho novo ou uma nova
 * passagem por um caminho já gravado.
 */
class TrackProcessor(private val net: RoutingNetwork) {

    /** Remove pontos imprecisos, saltos impossíveis e o "tremor" do GPS parado; suaviza a linha. */
    fun clean(points: List<TrackPoint>): List<TrackPoint> {
        val kept = ArrayList<TrackPoint>()
        for (p in points) {
            if (p.accuracy > MAX_ACCURACY) continue
            val last = kept.lastOrNull()
            if (last != null) {
                val d = Geo.distance(last.lat, last.lon, p.lat, p.lon)
                val dt = (p.time - last.time) / 1000.0
                if (dt > 0 && d / dt > MAX_SPEED) continue
                if (d < MIN_STEP) continue
            }
            kept += p
        }
        if (kept.size < 3) return kept
        // Média móvel de 3 pontos, mantendo as pontas.
        return kept.mapIndexed { i, p ->
            if (i == 0 || i == kept.size - 1) p
            else TrackPoint(
                (kept[i - 1].lat + p.lat + kept[i + 1].lat) / 3,
                (kept[i - 1].lon + p.lon + kept[i + 1].lon) / 3,
                p.time, p.accuracy,
            )
        }
    }

    /** Encontra caminhos novos (ou repetidos) num trajeto. */
    fun detect(raw: List<TrackPoint>): List<Detection> {
        val pts = clean(raw)
        if (pts.size < 2) return emptyList()
        val off = BooleanArray(pts.size) { i ->
            val d = net.distanceToBaseRoad(pts[i].lat, pts[i].lon, OFF_ROAD_DISTANCE)
            d == null
        }
        val out = ArrayList<Detection>()
        var i = 0
        while (i < pts.size) {
            if (!off[i]) { i++; continue }
            var j = i
            while (j + 1 < pts.size && off[j + 1]) j++
            // Inclui o último ponto na via antes e o primeiro depois, para ligar o caminho ao mapa.
            val s = (i - 1).coerceAtLeast(0)
            val e = (j + 1).coerceAtMost(pts.size - 1)
            val run = pts.subList(s, e + 1)
            val length = Geo.length(run.map { it.latLon })
            val seconds = (run.last().time - run.first().time) / 1000.0
            if (length >= MIN_ROAD_LENGTH && (seconds >= MIN_ROAD_SECONDS || seconds <= 0)) {
                out += classify(run.map { it.latLon })
            }
            i = j + 1
        }
        return out
    }

    /**
     * Decide se o trecho é um caminho novo ou uma nova passagem por um caminho
     * já gravado (ignorando o caminho [excludeId], que pode ser o próprio trecho
     * sendo gravado).
     */
    fun classify(points: List<LatLon>, excludeId: String? = null): Detection {
        // Se a maior parte do trecho passa sobre um caminho já gravado, é uma nova passagem.
        val votes = HashMap<String, Int>()
        for (p in points) net.nearestUserRoad(p.lat, p.lon, SAME_ROAD_DISTANCE, excludeId)?.let { votes.merge(it, 1, Int::plus) }
        val best = votes.maxByOrNull { it.value }
        if (best != null && best.value >= points.size * SAME_ROAD_FRACTION) {
            return Detection.Reinforce(best.key, points)
        }
        val simplified = Geo.simplify(points, SIMPLIFY_TOLERANCE)
        return Detection.NewRoad(simplified, Geo.length(simplified))
    }

    companion object {
        const val MAX_ACCURACY = 30f
        const val MAX_SPEED = 70.0
        const val MIN_STEP = 3.0
        const val OFF_ROAD_DISTANCE = 25.0
        const val MIN_ROAD_LENGTH = 60.0
        const val MIN_ROAD_SECONDS = 8.0
        const val SAME_ROAD_DISTANCE = 20.0
        const val SAME_ROAD_FRACTION = 0.7
        const val SIMPLIFY_TOLERANCE = 4.0
    }
}

object UserRoads {
    fun create(
        points: List<LatLon>,
        recordedWith: Vehicle,
        name: String = "",
        notes: String = "",
        vehicles: Set<Vehicle> = recordedWith.defaultAllowed(),
        now: Long = System.currentTimeMillis(),
    ) = UserRoad(
        id = UUID.randomUUID().toString(), name = name, points = points, vehicles = vehicles,
        recordedWith = recordedWith, notes = notes, createdAt = now, updatedAt = now,
    )

    /**
     * Nova passagem por um caminho: cada ponto do traçado é puxado em direção à
     * nova passagem, com peso 1 / (passagens + 1). Quanto mais passagens, mais
     * estável e preciso fica o traçado.
     */
    fun reinforce(road: UserRoad, track: List<LatLon>, now: Long = System.currentTimeMillis()): UserRoad {
        val w = 1.0 / (road.passes + 1)
        val moved = road.points.map { p ->
            val near = Geo.nearestOnLine(p, track)
            if (near.distance > TrackProcessor.SAME_ROAD_DISTANCE) p
            else LatLon(p.lat + (near.lat - p.lat) * w, p.lon + (near.lon - p.lon) * w)
        }
        return road.copy(points = moved, passes = road.passes + 1, updatedAt = now)
    }
}

/**
 * Salva e lê os caminhos gravados num texto simples, linha por linha.
 * Cada caminho tem identificador, autor e data de alteração, para a futura
 * sincronização com servidor.
 */
object UserRoadStore {
    private const val HEADER = "NAVBROS-CAMINHOS 1"

    fun write(roads: List<UserRoad>): String = buildString {
        appendLine(HEADER)
        for (r in roads) {
            append("CAMINHO|").append(r.id).append('|').append(enc(r.name)).append('|')
            append(r.recordedWith.name).append('|').append(r.vehicles.joinToString(",") { it.name }).append('|')
            append(r.surface.name).append('|').append(enc(r.notes)).append('|').append(enc(r.author)).append('|')
            append(r.createdAt).append('|').append(r.updatedAt).append('|').append(r.passes).append('|')
            append(enc(r.alert)).append('|').append(r.reviewed).append('\n')
            for (p in r.points) append("P|").append(p.lat).append('|').append(p.lon).append('\n')
            appendLine("FIM")
        }
    }

    /**
     * Lê o arquivo de caminhos. Um caminho com defeito (arquivo cortado, número
     * inválido, coordenada fora do mundo) é pulado: os outros continuam valendo.
     */
    fun read(text: String): List<UserRoad> {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != HEADER) return emptyList()
        val out = ArrayList<UserRoad>()
        var head: List<String>? = null
        var broken = false
        val pts = ArrayList<LatLon>()
        for (line in lines.drop(1)) {
            when {
                line.startsWith("CAMINHO|") -> { head = line.split('|'); pts.clear(); broken = false }
                line.startsWith("P|") -> {
                    val f = line.split('|')
                    val lat = f.getOrNull(1)?.toDoubleOrNull()
                    val lon = f.getOrNull(2)?.toDoubleOrNull()
                    if (lat != null && lon != null && validPoint(lat, lon)) pts += LatLon(lat, lon) else broken = true
                }
                line == "FIM" -> {
                    val h = head ?: continue
                    head = null
                    if (broken || pts.size < 2) continue
                    try {
                        out += UserRoad(
                            id = h[1], name = dec(h[2]), recordedWith = Vehicle.valueOf(h[3]),
                            vehicles = h[4].split(',').filter { it.isNotBlank() }.map { Vehicle.valueOf(it) }.toSet(),
                            surface = Surface.valueOf(h[5]), notes = dec(h[6]), author = dec(h[7]),
                            createdAt = h[8].toLong(), updatedAt = h[9].toLong(), passes = h[10].toInt(),
                            alert = h.getOrNull(11)?.let { dec(it) } ?: "",
                            reviewed = h.getOrNull(12)?.toBoolean() ?: true,
                            points = pts.toList(),
                        )
                    } catch (e: RuntimeException) { /* cabeçalho com defeito: pula este caminho */ }
                }
            }
        }
        return out
    }

    /** Coordenada que dá para usar (sem NaN, dentro do mundo). */
    fun validPoint(lat: Double, lon: Double) =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun valid(r: UserRoad) = r.id.isNotBlank() && r.points.size >= 2 && r.points.all { validPoint(it.lat, it.lon) }

    /** Resultado de receber caminhos de outra pessoa. */
    class Merge(val roads: List<UserRoad>, val added: Int, val updated: Int, val kept: Int)

    /**
     * Junta caminhos recebidos ([incoming]) aos do celular: os novos entram; um
     * caminho que já existe (mesmo id) só é trocado se o recebido for mais recente.
     */
    fun merge(local: List<UserRoad>, incoming: List<UserRoad>): Merge {
        val byId = LinkedHashMap<String, UserRoad>()
        for (r in local) byId[r.id] = r
        var added = 0; var updated = 0; var kept = 0
        for (r in incoming) {
            if (!valid(r)) continue
            val old = byId[r.id]
            when {
                old == null -> { byId[r.id] = r; added++ }
                r.updatedAt > old.updatedAt -> { byId[r.id] = r; updated++ }
                else -> kept++
            }
        }
        return Merge(byId.values.toList(), added, updated, kept)
    }

    /** O texto parece um arquivo de caminhos do nav-bros. */
    fun looksLike(start: String) = start.trimStart().startsWith(HEADER)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = java.net.URLDecoder.decode(s, "UTF-8")
}

/** Mudanças nos caminhos gravados produzidas pelo [AutoRecorder]. */
class RoadChanges(val upserts: List<UserRoad> = emptyList(), val removals: Set<String> = emptySet()) {
    val isEmpty get() = upserts.isEmpty() && removals.isEmpty()

    /** Aplica as mudanças a uma lista de caminhos. */
    fun applyTo(roads: List<UserRoad>): List<UserRoad> {
        val byId = LinkedHashMap<String, UserRoad>()
        for (r in roads) if (r.id !in removals) byId[r.id] = r
        for (r in upserts) byId[r.id] = r
        return byId.values.toList()
    }
}

/**
 * Aprendizado silencioso de caminhos: recebe as posições do GPS e, enquanto o
 * veículo está fora das vias conhecidas, vai criando e esticando o caminho no
 * mapa a cada [GROW_STEP] metros, sem perguntar nada ao motorista. Quando ele
 * volta para uma via conhecida, o caminho é finalizado e ligado ao mapa.
 * Passar de novo por um caminho já gravado reforça o traçado, sem duplicar.
 * Os caminhos novos ficam com reviewed = false, para o usuário revisar depois.
 */
class AutoRecorder(private val net: RoutingNetwork, private val processor: TrackProcessor) {
    var vehicle: Vehicle = Vehicle.CARRO
    /** Observação dos caminhos criados a partir de agora (ex.: "Gravado na simulação"). */
    var notes: String = ""

    private val run = ArrayList<TrackPoint>()
    private var lastOnRoad: TrackPoint? = null
    private var lastFix: TrackPoint? = null
    private var growingId: String? = null
    private var committedLength = 0.0

    // Parado: as posições que tremem em volta de um ponto não entram no caminho.
    private var anchorLat = 0.0
    private var anchorLon = 0.0
    private var anchorCount = 0
    /** Primeira posição fora do raio de parado; só vale se a seguinte também sair (movimento de verdade). */
    private var pending: TrackPoint? = null

    /** Há um caminho novo sendo gravado agora. */
    val isRecording get() = growingId != null

    /** Trecho fora das vias conhecidas sendo acompanhado agora. */
    fun livePoints(): List<LatLon> = run.map { it.latLon }

    fun liveLength(): Double = Geo.length(livePoints())

    fun feed(p: TrackPoint, roads: List<UserRoad>, now: Long = System.currentTimeMillis()): RoadChanges {
        if (p.accuracy > TrackProcessor.MAX_ACCURACY) return RoadChanges()
        val previous = lastFix
        lastFix = p
        // O GPS sumiu por um tempo e voltou longe: fecha o trecho onde ele estava,
        // sem traçar uma reta por cima do mato até aqui.
        val tail = run.lastOrNull()
        if (tail != null && previous != null && p.time - previous.time > GAP_MS &&
            Geo.distance(tail.lat, tail.lon, p.lat, p.lon) > GAP_DISTANCE
        ) {
            val closed = finish(roads, now)
            lastOnRoad = null
            val next = feed(p, closed.applyTo(roads), now)
            return RoadChanges(closed.upserts + next.upserts, closed.removals + next.removals)
        }
        val off = net.distanceToBaseRoad(p.lat, p.lon, TrackProcessor.OFF_ROAD_DISTANCE) == null
        if (!off) {
            lastOnRoad = p
            if (run.isEmpty()) return RoadChanges()
            pending?.let { run.add(it) }
            run.add(p)
            return finish(roads, now)
        }
        if (run.isEmpty()) {
            // Liga ao último ponto na estrada só se ele for de agora há pouco e ali perto.
            lastOnRoad?.takeIf { p.time - it.time <= JOIN_MS && Geo.distance(it.lat, it.lon, p.lat, p.lon) <= JOIN_DISTANCE }
                ?.let { run.add(it); anchorAt(it) }
            run.add(p)
            anchorAt(p)
        } else if (!moved(p)) {
            return RoadChanges()
        }
        val pts = processor.clean(run).map { it.latLon }
        val length = Geo.length(pts)
        if (length - committedLength < GROW_STEP || pts.size < 2) return RoadChanges()
        // Se estiver passando por um caminho já gravado, só reforça no final.
        if (processor.classify(pts, growingId) is Detection.Reinforce) return RoadChanges()
        committedLength = length
        return RoadChanges(upserts = listOf(growing(roads, pts, now)))
    }

    /** Encerra o trecho atual (ex.: o app vai ser fechado). */
    fun flush(roads: List<UserRoad>, now: Long = System.currentTimeMillis()): RoadChanges =
        if (run.isEmpty()) RoadChanges() else finish(roads, now)

    private fun finish(roads: List<UserRoad>, now: Long): RoadChanges {
        val cleaned = processor.clean(run)
        val pts = cleaned.map { it.latLon }
        val length = Geo.length(pts)
        val seconds = if (cleaned.size >= 2) (cleaned.last().time - cleaned.first().time) / 1000.0 else 0.0
        val id = growingId
        reset()
        if (pts.size < 2 || length < TrackProcessor.MIN_ROAD_LENGTH ||
            (seconds in 0.001..TrackProcessor.MIN_ROAD_SECONDS)
        ) {
            return if (id != null) RoadChanges(removals = setOf(id)) else RoadChanges()
        }
        return when (val d = processor.classify(pts, id)) {
            is Detection.Reinforce -> {
                val old = roads.firstOrNull { it.id == d.roadId }
                    ?: return RoadChanges(removals = setOfNotNull(id))
                RoadChanges(upserts = listOf(UserRoads.reinforce(old, d.points, now)), removals = setOfNotNull(id))
            }
            is Detection.NewRoad -> {
                val existing = id?.let { i -> roads.firstOrNull { it.id == i } }
                val road = existing?.copy(points = d.points, updatedAt = now)
                    ?: UserRoads.create(d.points, vehicle, notes = notes, now = now)
                RoadChanges(upserts = listOf(road))
            }
        }
    }

    private fun growing(roads: List<UserRoad>, pts: List<LatLon>, now: Long): UserRoad {
        val simplified = Geo.simplify(pts, TrackProcessor.SIMPLIFY_TOLERANCE)
        val existing = growingId?.let { id -> roads.firstOrNull { it.id == id } }
        if (existing != null) return existing.copy(points = simplified, updatedAt = now)
        return UserRoads.create(simplified, vehicle, notes = notes, now = now).also { growingId = it.id }
    }

    /**
     * Decide se a posição é movimento de verdade (e a acrescenta ao trecho) ou só
     * o tremor do GPS com o veículo parado.
     */
    private fun moved(p: TrackPoint): Boolean {
        if (p.speed >= 0f && p.speed < STOPPED_SPEED) { pending = null; absorb(p); return false }
        val radius = (2.0 * p.accuracy).coerceIn(MIN_MOVE, MAX_STOP_RADIUS)
        val d = Geo.distance(anchorLat, anchorLon, p.lat, p.lon)
        if (d < radius) { pending = null; absorb(p); return false }
        val first = pending
        if (p.speed < MOVING_SPEED && first == null) { pending = p; return false }
        first?.let { run.add(it) }
        pending = null
        run.add(p)
        anchorAt(p)
        return true
    }

    private fun anchorAt(p: TrackPoint) { anchorLat = p.lat; anchorLon = p.lon; anchorCount = 1 }

    /** Parado: o centro passa a ser a média das posições (o tremor se anula). */
    private fun absorb(p: TrackPoint) {
        anchorCount = (anchorCount + 1).coerceAtMost(60)
        anchorLat += (p.lat - anchorLat) / anchorCount
        anchorLon += (p.lon - anchorLon) / anchorCount
    }

    private fun reset() {
        run.clear()
        growingId = null
        committedLength = 0.0
        pending = null
        anchorCount = 0
    }

    companion object {
        /** De quantos em quantos metros o caminho em gravação é atualizado no mapa. */
        const val GROW_STEP = 150.0
        /** GPS sem posição por mais que isto, e de volta a mais que [GAP_DISTANCE]: trechos separados. */
        const val GAP_MS = 60_000L
        const val GAP_DISTANCE = 300.0
        /** O último ponto na estrada só liga o caminho se for deste tempo e desta distância. */
        const val JOIN_MS = 30_000L
        const val JOIN_DISTANCE = 200.0
        /** Abaixo disto (m/s, medido pelo GPS) o veículo está parado. */
        const val STOPPED_SPEED = 0.6f
        /** Acima disto (m/s) uma posição só já confirma o movimento. */
        const val MOVING_SPEED = 2.0f
        /** Raio (m) em volta do ponto de parada em que as posições são tremor: o dobro da precisão, entre estes limites. */
        const val MIN_MOVE = 8.0
        const val MAX_STOP_RADIUS = 30.0
    }
}
