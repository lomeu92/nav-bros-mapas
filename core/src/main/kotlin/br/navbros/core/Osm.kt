package br.navbros.core

import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Importação de dados do OpenStreetMap para o mapa do app.
 *
 * Funciona igual no celular e no computador: lê OSM XML em fluxo (sem carregar
 * o arquivo na memória), aceita tanto o formato com nós separados (exportação
 * do openstreetmap.org) quanto o formato `out geom` do Overpass, e junta áreas
 * vizinhas sem duplicar estradas: os nós são identificados pela coordenada, que
 * é a mesma para o mesmo nó do OSM em qualquer download.
 */
/** Quem recebe os nós e vias lidos por [OsmXmlReader]. */
interface OsmSink {
    fun looseNode(id: Long, lat: Double, lon: Double)
    fun way(refs: LongArray, lat: DoubleArray?, lon: DoubleArray?, tags: Map<String, String>)

    /** Nó com etiquetas (radar, lombada, porteira...); chega depois de [looseNode]. */
    fun taggedNode(id: Long, lat: Double, lon: Double, tags: Map<String, String>) {}

    /** Via com o id do OSM (quem não precisa do id fica só com [way]). */
    fun wayWithId(id: Long, refs: LongArray, lat: DoubleArray?, lon: DoubleArray?, tags: Map<String, String>) = way(refs, lat, lon, tags)
}

class OsmImporter : OsmSink {
    private val builder = GraphBuilder()
    private val nodeByCoord = LongIntMap()
    private val edges = LongIntMap()

    /** Pontos na via (radar, lombada...) por coordenada, lidos antes das vias. */
    private val featureAt = HashMap<Long, IntArray>()
    private class Loose(val lat: Double, val lon: Double, val kind: RoadFeature, val speed: Int, var dir: Int) {
        /** Porteira só vale numa estrada rural (ver [ruralGate]); o resto já vale. */
        var keep = kind != RoadFeature.PORTEIRA
    }
    private val looseFeatures = ArrayList<Loose>()

    // Nós avulsos (formato com <node> separado), por id do OSM.
    private val looseIndex = LongIntMap()
    private val looseLat = DoubleList()
    private val looseLon = DoubleList()

    var ways = 0
        private set
    var skipped = 0
        private set
    val nodeCount get() = builder.nodeCount

    /** Junta um mapa já existente (para acrescentar áreas a ele). */
    fun addGraph(g: BaseGraph) {
        val map = IntArray(g.nodeCount) { node(g.nodeLat[it], g.nodeLon[it]) }
        for (i in 0 until g.featureCount) {
            builder.addFeature(map[g.featNode[i]], g.featureKind(i), g.featureSpeed(i), g.featDir[i].toInt())
        }
        val wayMap = IntArray(g.wayClass.size) { -1 }
        for (a in 0 until g.nodeCount) {
            for (e in g.edgeStart[a] until g.edgeStart[a + 1]) {
                val b = g.edgeTo[e]
                if (a >= b && g.findEdge(b, a) >= 0) continue // cada via aparece nos dois sentidos
                val w = g.edgeWay[e]
                if (wayMap[w] < 0) {
                    wayMap[w] = builder.addWayInfo(
                        RoadClass.entries[g.wayClass[w].toInt()], Surface.entries[g.waySurface[w].toInt()],
                        g.wayName[w].let { if (it < 0) null else g.names[it] }, g.wayFlags[w].toInt() and 0xFF, g.extra(w),
                    )
                }
                val oneway = when {
                    !g.edgeAgainstOneway[e] && g.findEdge(b, a).let { it >= 0 && g.edgeAgainstOneway[it] } -> 1
                    g.edgeAgainstOneway[e] -> -1
                    else -> 0
                }
                // O sentido da via no OSM é preservado (faixas e placas de cada lado).
                if (g.edgeBackward[e]) segment(map[b], map[a], wayMap[w], -oneway)
                else segment(map[a], map[b], wayMap[w], oneway)
            }
        }
    }

    /** Nó solto, do formato com `<node>` separado. */
    override fun looseNode(id: Long, lat: Double, lon: Double) {
        looseIndex.put(id, looseLat.size)
        looseLat.add(lat); looseLon.add(lon)
    }

    override fun taggedNode(id: Long, lat: Double, lon: Double, tags: Map<String, String>) {
        val kind = OsmTags.feature(tags) ?: return
        val speed = if (kind == RoadFeature.RADAR) OsmTags.maxspeed(tags) else 0
        val dir = if (kind == RoadFeature.RADAR) OsmTags.direction(tags) else -1
        val loose = Loose(lat, lon, kind, speed, dir)
        featureAt[coordKey(lat, lon)] = intArrayOf(kind.code, speed, dir)
        looseFeatures += loose
        if (dir <= OsmTags.DIR_FORWARD) { pendingDir++; byCoord[coordKey(lat, lon)] = loose }
        if (kind == RoadFeature.PORTEIRA) gates[coordKey(lat, lon)] = loose
    }

    /** Portões ainda sem estrada rural que passe por eles, por coordenada. */
    private val gates = HashMap<Long, Loose>()

    /**
     * Porteira de verdade fica em estrada de fazenda, vicinal, de terra ou rodovia;
     * portão de condomínio, garagem ou estacionamento (rua, acesso, calçadão) não é anunciado.
     */
    private fun ruralGate(cls: RoadClass, surface: Surface) =
        surface == Surface.UNPAVED || cls == RoadClass.TRACK || cls.ordinal <= RoadClass.UNCLASSIFIED.ordinal

    /** Radares com sentido "forward"/"backward" ainda sem graus, por coordenada. */
    private var pendingDir = 0
    private val byCoord = HashMap<Long, Loose>()

    /** Dá graus ao sentido dos radares sobre esta via: o rumo dela naquele ponto (ou o contrário). */
    private fun resolveDirections(ids: IntList) {
        for (i in 0 until ids.size) {
            val k = coordKey(builder.nodeLat(ids[i]), builder.nodeLon(ids[i]))
            val f = byCoord[k] ?: continue
            if (f.dir > OsmTags.DIR_FORWARD) continue
            val a = ids[(i - 1).coerceAtLeast(0)]; val b = ids[(i + 1).coerceAtMost(ids.size - 1)]
            if (a == b) continue
            var deg = Geo.bearing(builder.nodeLat(a), builder.nodeLon(a), builder.nodeLat(b), builder.nodeLon(b))
            if (f.dir == OsmTags.DIR_BACKWARD) deg += 180.0
            f.dir = (((deg % 360) + 360) % 360).toInt()
            pendingDir--
        }
    }

    /**
     * Uma via do OSM. [lat]/[lon] trazem a geometria (formato `out geom`); se
     * vierem nulos, as coordenadas saem dos nós soltos lidos antes.
     */
    override fun way(refs: LongArray, lat: DoubleArray?, lon: DoubleArray?, tags: Map<String, String>) {
        val cls = OsmTags.roadClass(tags) ?: return
        val ids = IntList(refs.size)
        for (k in refs.indices) {
            val la: Double
            val lo: Double
            if (lat != null && lon != null && !lat[k].isNaN()) {
                la = lat[k]; lo = lon[k]
            } else {
                val i = looseIndex.get(refs[k])
                if (i < 0) continue
                la = looseLat[i]; lo = looseLon[i]
            }
            val n = node(la, lo)
            if (ids.size == 0 || ids[ids.size - 1] != n) ids.add(n)
        }
        if (ids.size < 2) { skipped++; return }
        ways++
        val w = builder.addWayInfo(cls, OsmTags.surface(tags), tags["name"] ?: tags["ref"], OsmTags.flags(tags), OsmTags.extra(tags))
        val oneway = OsmTags.oneway(tags, cls)
        if (pendingDir > 0) resolveDirections(ids)
        if (gates.isNotEmpty() && ruralGate(cls, OsmTags.surface(tags))) {
            for (i in 0 until ids.size) gates.remove(coordKey(builder.nodeLat(ids[i]), builder.nodeLon(ids[i])))?.keep = true
        }
        for (i in 1 until ids.size) {
            // Trecho que encosta numa praça de pedágio ou num vau leva a marca (para evitar na rota).
            val f = pointFlags(ids[i - 1]) or pointFlags(ids[i])
            segment(ids[i - 1], ids[i], if (f != 0) builder.variantOf(w, f) else w, oneway)
        }
    }

    private fun pointFlags(n: Int): Int {
        if (featureAt.isEmpty()) return 0
        return when (featureAt[coordKey(builder.nodeLat(n), builder.nodeLon(n))]?.get(0)) {
            RoadFeature.PEDAGIO.code -> WayFlags.TOLL
            RoadFeature.VAU.code -> WayFlags.FORD
            else -> 0
        }
    }

    fun build(): BaseGraph {
        attachFeatures()
        return builder.build()
    }

    /**
     * Liga cada ponto ao nó da via: o que está sobre a via vai direto; o que fica
     * ao lado (radar no poste) vai para o nó mais próximo, até [FEATURE_SNAP_M].
     */
    private fun attachFeatures() {
        if (looseFeatures.isEmpty()) return
        // Grade dos trechos, montada só se algum ponto ficou fora da via.
        var grid: HashMap<Long, IntList>? = null
        val cell = 0.002
        fun key(cy: Long, cx: Long) = (cy shl 32) xor (cx and 0xFFFFFFFFL)
        fun index(g: HashMap<Long, IntList>, p: Int) {
            val a = builder.segmentFrom(p); val b = builder.segmentTo(p)
            val y0 = Math.floor(minOf(builder.nodeLat(a), builder.nodeLat(b)) / cell).toLong()
            val y1 = Math.floor(maxOf(builder.nodeLat(a), builder.nodeLat(b)) / cell).toLong()
            val x0 = Math.floor(minOf(builder.nodeLon(a), builder.nodeLon(b)) / cell).toLong()
            val x1 = Math.floor(maxOf(builder.nodeLon(a), builder.nodeLon(b)) / cell).toLong()
            if ((y1 - y0 + 1) * (x1 - x0 + 1) > 2500) return
            for (y in y0..y1) for (x in x0..x1) g.getOrPut(key(y, x)) { IntList(4) }.add(p)
        }
        for (f in looseFeatures) {
            if (!f.keep) continue
            var n = nodeByCoord.get(coordKey(f.lat, f.lon))
            if (n < 0) {
                // Ponto ao lado da pista (radar no poste): vai para o ponto da via em frente a ele.
                val g = grid ?: HashMap<Long, IntList>().also { g -> for (p in 0 until builder.segmentCount) index(g, p); grid = g }
                val cy = Math.floor(f.lat / cell).toLong(); val cx = Math.floor(f.lon / cell).toLong()
                var best = FEATURE_SNAP_M; var bp = -1; var bt = 0.0; var blat = 0.0; var blon = 0.0
                for (dy in -1L..1L) for (dx in -1L..1L) {
                    val list = g[key(cy + dy, cx + dx)] ?: continue
                    for (k in 0 until list.size) {
                        val p = list[k]
                        val a = builder.segmentFrom(p); val b = builder.segmentTo(p)
                        val pr = Geo.projectOnSegment(f.lat, f.lon, builder.nodeLat(a), builder.nodeLon(a), builder.nodeLat(b), builder.nodeLon(b))
                        if (pr.distance < best) { best = pr.distance; bp = p; bt = pr.t; blat = pr.lat; blon = pr.lon }
                    }
                }
                if (bp >= 0) {
                    val a = builder.segmentFrom(bp); val b = builder.segmentTo(bp)
                    n = when {
                        Geo.distance(blat, blon, builder.nodeLat(a), builder.nodeLon(a)) < 3 -> a
                        Geo.distance(blat, blon, builder.nodeLat(b), builder.nodeLon(b)) < 3 -> b
                        else -> builder.splitSegment(bp, blat, blon).also { index(g, builder.segmentCount - 1) }
                    }
                }
            }
            // Sentido que não foi resolvido (radar fora de uma via): vale para os dois.
            if (n >= 0) builder.addFeature(n, f.kind, f.speed, if (f.dir < 0) -1 else f.dir)
        }
        looseFeatures.clear()
    }

    private fun node(lat: Double, lon: Double): Int {
        val key = coordKey(lat, lon)
        val existing = nodeByCoord.get(key)
        if (existing >= 0) return existing
        val n = builder.addNode(lat, lon)
        nodeByCoord.put(key, n)
        return n
    }

    /** Trecho entre dois nós; ignorado se a mesma ligação já existe (áreas sobrepostas). */
    private fun segment(a: Int, b: Int, way: Int, oneway: Int) {
        if (a == b) return
        val key = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()
        if (edges.get(key) >= 0) return
        edges.put(key, 1)
        builder.addSegment(a, b, way, oneway)
    }

    companion object {
        const val FEATURE_SNAP_M = 30.0

        fun coordKey(lat: Double, lon: Double): Long =
            ((lat * 1e7).roundToLong() shl 32) xor ((lon * 1e7).roundToLong() and 0xFFFFFFFFL)
    }
}

/** Como as etiquetas do OSM viram classe, piso e restrições no app. */
object OsmTags {
    private val CLASS_BY_HIGHWAY = mapOf(
        "motorway" to RoadClass.MOTORWAY, "motorway_link" to RoadClass.MOTORWAY,
        "trunk" to RoadClass.TRUNK, "trunk_link" to RoadClass.TRUNK,
        "primary" to RoadClass.PRIMARY, "primary_link" to RoadClass.PRIMARY,
        "secondary" to RoadClass.SECONDARY, "secondary_link" to RoadClass.SECONDARY,
        "tertiary" to RoadClass.TERTIARY, "tertiary_link" to RoadClass.TERTIARY,
        "unclassified" to RoadClass.UNCLASSIFIED, "road" to RoadClass.UNCLASSIFIED,
        "residential" to RoadClass.RESIDENTIAL,
        "living_street" to RoadClass.LIVING_STREET,
        "service" to RoadClass.SERVICE,
        "track" to RoadClass.TRACK,
        "path" to RoadClass.PATH, "bridleway" to RoadClass.PATH, "cycleway" to RoadClass.PATH,
        "footway" to RoadClass.FOOTWAY, "pedestrian" to RoadClass.FOOTWAY,
        "steps" to RoadClass.STEPS,
    )

    /** Valores de `highway` que interessam, para filtrar já no servidor. */
    val HIGHWAYS: Set<String> get() = CLASS_BY_HIGHWAY.keys

    private val PAVED = setOf(
        "paved", "asphalt", "concrete", "concrete:plates", "concrete:lanes", "paving_stones", "sett",
        "cobblestone", "unhewn_cobblestone", "metal", "wood", "chipseal",
    )
    private val UNPAVED = setOf(
        "unpaved", "dirt", "earth", "ground", "gravel", "fine_gravel", "compacted", "sand", "grass",
        "mud", "pebblestone", "rock", "woodchips", "grass_paver",
    )

    fun roadClass(tags: Map<String, String>): RoadClass? {
        if (tags["area"] == "yes") return null
        return CLASS_BY_HIGHWAY[tags["highway"]]
    }

    fun surface(tags: Map<String, String>): Surface {
        val s = tags["surface"]?.substringBefore(';') ?: return when (tags["tracktype"]) {
            "grade1" -> Surface.PAVED
            null -> Surface.UNKNOWN
            else -> Surface.UNPAVED
        }
        return when (s) {
            in PAVED -> Surface.PAVED
            in UNPAVED -> Surface.UNPAVED
            else -> Surface.UNKNOWN
        }
    }

    private val CLOSED = setOf("no", "private", "agricultural", "forestry", "agricultural;forestry", "forestry;agricultural")
    private val ONLY_LOCAL = setOf("destination", "customers", "delivery")

    fun flags(tags: Map<String, String>): Int {
        var f = 0
        val access = tags["access"]
        val motor = tags["motor_vehicle"] ?: tags["vehicle"] ?: tags["motorcar"]
        if (motor in CLOSED || (motor == null && access in CLOSED)) f = f or WayFlags.NO_MOTOR
        else if (motor in ONLY_LOCAL || (motor == null && access in ONLY_LOCAL)) f = f or WayFlags.LOCAL
        val foot = tags["foot"]
        if (foot == "no" || (foot == null && access == "no")) f = f or WayFlags.NO_FOOT
        val smooth = tags["smoothness"]
        if (tags["tracktype"] in setOf("grade4", "grade5") ||
            smooth in setOf("bad", "very_bad", "horrible", "very_horrible", "impassable")
        ) f = f or WayFlags.ROUGH
        if (smooth in setOf("very_horrible", "impassable") || tags["4wd_only"] in setOf("yes", "recommended")) f = f or WayFlags.VERY_ROUGH
        if (f and WayFlags.ROUGH == 0 &&
            (tags["tracktype"] in setOf("grade1", "grade2") || smooth in setOf("excellent", "good", "intermediate"))
        ) f = f or WayFlags.FIRM
        if (tags["toll"] == "yes") f = f or WayFlags.TOLL
        if (tags["ford"] in setOf("yes", "stepping_stones")) f = f or WayFlags.FORD
        return f
    }

    /** Número em km/h de "60", "60 km/h", "BR:urban"... (0 = desconhecido). */
    fun speedValue(v: String?): Int {
        if (v == null) return 0
        val n = Regex("^\\s*(\\d{1,3})").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: return 0
        val kmh = if (v.contains("mph")) (n * 1.609).toInt() else n
        return if (kmh in 5..150) kmh else 0
    }

    /** Limite da via: o geral, ou o menor dos dois sentidos. */
    fun maxspeed(tags: Map<String, String>): Int {
        speedValue(tags["maxspeed"]).let { if (it > 0) return it }
        val f = speedValue(tags["maxspeed:forward"]); val b = speedValue(tags["maxspeed:backward"])
        return when {
            f > 0 && b > 0 -> minOf(f, b)
            else -> maxOf(f, b)
        }
    }

    /** Medida em décimos (3.5 → 35; "3,5 m"; "10 t"); 0 = sem limite ou não entendido. */
    private fun tenths(v: String?, max: Double): Int {
        if (v == null) return 0
        val n = Regex("(\\d+(?:[.,]\\d+)?)").find(v)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull() ?: return 0
        if (n <= 0 || n > max) return 0
        return Math.round(n * 10).toInt().coerceIn(1, 255)
    }

    fun extra(tags: Map<String, String>): WayExtra {
        val dest = listOfNotNull(tags["destination:ref"], tags["destination"]?.replace(";", ", "))
        val ref = tags["ref"]?.replace(";", " / ")
        val e = WayExtra(
            maxspeed = maxspeed(tags),
            ref = ref.takeIf { tags["name"] != null },
            destination = if (dest.isEmpty()) null else (tags["destination:ref"] ?: "") + "|" + (tags["destination"]?.replace(";", ", ") ?: ""),
            lanesForward = tags["turn:lanes:forward"] ?: tags["turn:lanes"],
            lanesBackward = tags["turn:lanes:backward"],
            maxHeightDm = tenths(tags["maxheight"], 25.0),
            maxWeightDt = tenths(tags["maxweight"], 25.0),
            trail = tags[TRAIL_TAG],
        )
        return if (e == WayExtra.NONE) WayExtra.NONE else e
    }

    /** Etiqueta que o gerador do mapa acrescenta às vias de trilhas e rotas turísticas. */
    const val TRAIL_TAG = "navbros:trilha"

    /** Ponto na via descrito pelas etiquetas de um nó. */
    fun feature(tags: Map<String, String>): RoadFeature? {
        val hw = tags["highway"]
        return when {
            hw == "speed_camera" || tags["enforcement"] == "maxspeed" -> RoadFeature.RADAR
            tags["barrier"] == "toll_booth" -> RoadFeature.PEDAGIO
            tags["railway"] == "level_crossing" -> RoadFeature.PASSAGEM_NIVEL
            tags["ford"] in setOf("yes", "stepping_stones") -> RoadFeature.VAU
            tags["barrier"] == "cattle_grid" -> RoadFeature.MATA_BURRO
            tags["barrier"] in setOf("gate", "lift_gate", "swing_gate") -> RoadFeature.PORTEIRA
            tags["traffic_calming"] in setOf("bump", "hump", "table", "cushion", "yes", "dip") -> RoadFeature.LOMBADA
            hw == "traffic_signals" -> RoadFeature.SEMAFORO
            else -> null
        }
    }

    /** Radar que fiscaliza o sentido da via ([DIR_FORWARD]) ou o contrário ([DIR_BACKWARD]). */
    const val DIR_FORWARD = -2
    const val DIR_BACKWARD = -3

    /**
     * Sentido do radar em graus (direction=90 ou N/NE...); -1 = qualquer.
     * "forward"/"backward" (comum nos radares sobre a via) viram [DIR_FORWARD]/[DIR_BACKWARD],
     * resolvidos em graus quando a via é lida.
     */
    fun direction(tags: Map<String, String>): Int {
        val v = (tags["direction"] ?: tags["camera:direction"] ?: tags["traffic_signals:direction"])?.trim() ?: return -1
        when (v.lowercase()) {
            "forward" -> return DIR_FORWARD
            "backward" -> return DIR_BACKWARD
        }
        v.toDoubleOrNull()?.let { return (((it % 360) + 360) % 360).toInt() }
        val card = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        val i = card.indexOf(v.uppercase())
        return if (i >= 0) (i * 22.5).toInt() else -1
    }

    fun oneway(tags: Map<String, String>, cls: RoadClass): Int = when (tags["oneway"]) {
        "yes", "1", "true" -> 1
        "-1", "reverse" -> -1
        "no", "false", "0" -> 0
        else -> if (tags["junction"] == "roundabout" || cls == RoadClass.MOTORWAY) 1 else 0
    }
}

/** Erro devolvido pelo servidor dentro do próprio XML (ex.: tempo esgotado no Overpass). */
class OsmServerException(message: String) : IOException(message)

/**
 * Lê OSM XML em fluxo e entrega nós e vias ao [importer]. Implementação
 * própria e enxuta (o XML do OSM é simples), para rodar igual no Android e na JVM.
 */
object OsmXmlReader {
    /** O que foi lido: se era mesmo um documento OSM, se chegou até o fim e quantas vias tinha. */
    class Summary(val isOsm: Boolean, val complete: Boolean, val ways: Int)

    fun read(input: InputStream, importer: OsmSink) = read(InputStreamReader(input, Charsets.UTF_8), importer)

    fun read(reader: Reader, importer: OsmSink): Summary {
        var isOsm = false
        var complete = false
        var ways = 0
        val x = XmlScanner(reader)
        var inWay = false
        var wayId = 0L
        var nodeId = 0L; var nodeLat = Double.NaN; var nodeLon = Double.NaN; var inNode = false
        val refs = ArrayList<Long>()
        val lats = DoubleList()
        val lons = DoubleList()
        var hasGeom = false
        val tags = HashMap<String, String>()
        var remark: StringBuilder? = null
        while (true) {
            when (x.next()) {
                XmlScanner.END_DOCUMENT -> break
                XmlScanner.START -> when (x.name) {
                    "osm" -> isOsm = true
                    "node" -> if (!inWay) {
                        val id = x.attr("id")?.toLongOrNull()
                        val la = x.attr("lat")?.toDoubleOrNull()
                        val lo = x.attr("lon")?.toDoubleOrNull()
                        if (id != null && la != null && lo != null) {
                            importer.looseNode(id, la, lo)
                            inNode = true; nodeId = id; nodeLat = la; nodeLon = lo; tags.clear()
                        }
                    }
                    "way" -> {
                        inWay = true; refs.clear(); lats.truncate(0); lons.truncate(0); tags.clear(); hasGeom = false
                        wayId = x.attr("id")?.toLongOrNull() ?: 0L
                    }
                    "nd" -> if (inWay) {
                        refs.add(x.attr("ref")?.toLongOrNull() ?: 0L)
                        val la = x.attr("lat")?.toDoubleOrNull()
                        val lo = x.attr("lon")?.toDoubleOrNull()
                        if (la != null && lo != null) hasGeom = true
                        lats.add(la ?: Double.NaN); lons.add(lo ?: Double.NaN)
                    }
                    "tag" -> if (inWay || inNode) {
                        val k = x.attr("k"); val v = x.attr("v")
                        if (k != null && v != null) tags[k] = v
                    }
                    "remark" -> remark = StringBuilder()
                }
                XmlScanner.TEXT -> remark?.append(x.text)
                XmlScanner.END -> when (x.name) {
                    "osm" -> complete = true
                    "node" -> if (inNode) {
                        inNode = false
                        if (tags.isNotEmpty()) importer.taggedNode(nodeId, nodeLat, nodeLon, tags)
                    }
                    "way" -> if (inWay) {
                        inWay = false
                        ways++
                        importer.wayWithId(
                            wayId,
                            refs.toLongArray(),
                            if (hasGeom) lats.toArray() else null,
                            if (hasGeom) lons.toArray() else null,
                            tags,
                        )
                    }
                    "remark" -> {
                        val text = remark.toString().trim()
                        remark = null
                        if (text.contains("error", ignoreCase = true)) throw OsmServerException(text)
                    }
                }
            }
        }
        return Summary(isOsm, complete, ways)
    }
}

/**
 * Lê de um OSM XML (com as coordenadas já anexadas às vias) os pontos e as
 * áreas que têm etiquetas: cada um chega como (lat, lon, etiquetas); a área
 * chega pelo centro dos seus pontos.
 */
object OsmFeatureReader {
    fun read(input: InputStream, onFeature: (Double, Double, Map<String, String>) -> Unit) {
        val x = XmlScanner(InputStreamReader(input, Charsets.UTF_8))
        var inNode = false; var inWay = false
        var lat = 0.0; var lon = 0.0
        var sumLat = 0.0; var sumLon = 0.0; var count = 0
        var firstRef = 0L; var lastRef = 0L; var lastLat = 0.0; var lastLon = 0.0
        val tags = HashMap<String, String>()
        while (true) {
            when (x.next()) {
                XmlScanner.END_DOCUMENT -> return
                XmlScanner.START -> when (x.name) {
                    "node" -> if (!inWay) {
                        val la = x.attr("lat")?.toDoubleOrNull(); val lo = x.attr("lon")?.toDoubleOrNull()
                        inNode = la != null && lo != null
                        if (inNode) { lat = la!!; lon = lo!!; tags.clear() }
                    }
                    "way" -> { inWay = true; tags.clear(); sumLat = 0.0; sumLon = 0.0; count = 0 }
                    "nd" -> if (inWay) {
                        val la = x.attr("lat")?.toDoubleOrNull(); val lo = x.attr("lon")?.toDoubleOrNull()
                        val ref = x.attr("ref")?.toLongOrNull() ?: 0L
                        if (la != null && lo != null) {
                            if (count == 0) firstRef = ref
                            lastRef = ref; lastLat = la; lastLon = lo
                            sumLat += la; sumLon += lo; count++
                        }
                    }
                    "tag" -> if (inNode || inWay) {
                        val k = x.attr("k"); val v = x.attr("v")
                        if (k != null && v != null) tags[k] = v
                    }
                }
                XmlScanner.END -> when (x.name) {
                    "node" -> if (inNode) { inNode = false; if (tags.isNotEmpty()) onFeature(lat, lon, tags) }
                    "way" -> if (inWay) {
                        inWay = false
                        // Área fechada: o último ponto repete o primeiro e não conta duas vezes.
                        if (count > 2 && lastRef == firstRef && firstRef != 0L) { sumLat -= lastLat; sumLon -= lastLon; count-- }
                        if (count > 0 && tags.isNotEmpty()) onFeature(sumLat / count, sumLon / count, tags)
                    }
                }
            }
        }
    }
}

/** Analisador XML mínimo: elementos, atributos, texto e entidades básicas. */
internal class XmlScanner(private val r: Reader) {
    companion object {
        const val START = 1
        const val END = 2
        const val TEXT = 3
        const val END_DOCUMENT = 4
    }

    private val buf = CharArray(1 shl 16)
    private var pos = 0
    private var len = 0
    private var pendingEnd: String? = null

    var name = ""
        private set
    var text = ""
        private set
    private val attrNames = ArrayList<String>()
    private val attrValues = ArrayList<String>()
    private val sb = StringBuilder()

    fun attr(n: String): String? {
        for (i in attrNames.indices) if (attrNames[i] == n) return attrValues[i]
        return null
    }

    private fun peek(): Int {
        if (pos == len) {
            len = r.read(buf, 0, buf.size)
            pos = 0
            if (len <= 0) { len = 0; return -1 }
        }
        return buf[pos].code
    }

    private fun read(): Int = peek().also { if (it >= 0) pos++ }

    fun next(): Int {
        pendingEnd?.let { name = it; pendingEnd = null; return END }
        while (true) {
            val c = peek()
            if (c < 0) return END_DOCUMENT
            if (c != '<'.code) {
                sb.setLength(0)
                while (true) {
                    val d = peek()
                    if (d < 0 || d == '<'.code) break
                    pos++
                    if (d == '&'.code) sb.append(entity()) else sb.append(d.toChar())
                }
                if (sb.isBlank()) continue
                text = sb.toString()
                return TEXT
            }
            pos++
            when (peek()) {
                '?'.code -> { skipUntil("?>"); continue }
                '!'.code -> {
                    pos++
                    if (peek() == '-'.code) skipUntil("-->") else skipUntil(">")
                    continue
                }
                '/'.code -> {
                    pos++
                    name = readName()
                    skipUntil(">")
                    return END
                }
            }
            name = readName()
            attrNames.clear(); attrValues.clear()
            while (true) {
                skipSpace()
                val d = read()
                if (d < 0) throw IOException("XML incompleto")
                if (d == '>'.code) return START
                if (d == '/'.code) { skipUntil(">"); pendingEnd = name; return START }
                pos--
                val an = readName()
                skipSpace()
                if (read() != '='.code) throw IOException("XML inválido perto de \"$an\"")
                skipSpace()
                val q = read()
                sb.setLength(0)
                while (true) {
                    val e = read()
                    if (e < 0) throw IOException("XML incompleto")
                    if (e == q) break
                    if (e == '&'.code) sb.append(entity()) else sb.append(e.toChar())
                }
                attrNames.add(an); attrValues.add(sb.toString())
            }
        }
    }

    private fun readName(): String {
        val s = StringBuilder()
        while (true) {
            val c = peek()
            if (c < 0 || c == '>'.code || c == '/'.code || c == '='.code || c <= ' '.code) break
            s.append(c.toChar()); pos++
        }
        return s.toString()
    }

    private fun skipSpace() { while (peek().let { it >= 0 && it <= ' '.code }) pos++ }

    private fun skipUntil(end: String) {
        var matched = 0
        while (true) {
            val c = read()
            if (c < 0) return
            matched = if (c == end[matched].code) matched + 1 else if (c == end[0].code) 1 else 0
            if (matched == end.length) return
        }
    }

    private fun entity(): String {
        val e = StringBuilder()
        while (true) {
            val c = read()
            if (c < 0 || c == ';'.code || e.length > 10) break
            e.append(c.toChar())
        }
        val s = e.toString()
        return when {
            s == "amp" -> "&"
            s == "lt" -> "<"
            s == "gt" -> ">"
            s == "quot" -> "\""
            s == "apos" -> "'"
            s.startsWith("#x") -> s.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: ""
            s.startsWith("#") -> s.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: ""
            else -> ""
        }
    }
}

/** Retângulo geográfico (graus). */
data class MapArea(val south: Double, val west: Double, val north: Double, val east: Double) {
    val center get() = LatLon((south + north) / 2, (west + east) / 2)

    fun contains(p: LatLon) = p.lat in south..north && p.lon in west..east

    fun intersects(o: MapArea) = o.south < north && o.north > south && o.west < east && o.east > west

    /** Divide em pedaços de no máximo [step] graus, para não estourar o tempo do servidor. */
    fun tiles(step: Double = 0.2): List<MapArea> {
        val ny = maxOf(1, Math.ceil((north - south) / step - 1e-9).toInt())
        val nx = maxOf(1, Math.ceil((east - west) / step - 1e-9).toInt())
        val dy = (north - south) / ny
        val dx = (east - west) / nx
        val out = ArrayList<MapArea>()
        for (i in 0 until ny) for (j in 0 until nx) {
            out += MapArea(south + i * dy, west + j * dx, south + (i + 1) * dy, west + (j + 1) * dx)
        }
        return out
    }

    /** Os quatro quartos deste retângulo. */
    fun quarters(): List<MapArea> {
        val mLat = (south + north) / 2
        val mLon = (west + east) / 2
        return listOf(
            MapArea(south, west, mLat, mLon), MapArea(south, mLon, mLat, east),
            MapArea(mLat, west, north, mLon), MapArea(mLat, mLon, north, east),
        )
    }

    fun encode() = "%.5f,%.5f,%.5f,%.5f".format(java.util.Locale.ROOT, south, west, north, east)

    companion object {
        /** Quadrado com [radiusKm] de raio em volta de [c]. */
        fun around(c: LatLon, radiusKm: Double): MapArea {
            val dLat = radiusKm / 111.32
            val dLon = radiusKm / (111.32 * cos(Math.toRadians(c.lat)))
            return MapArea(c.lat - dLat, c.lon - dLon, c.lat + dLat, c.lon + dLon)
        }

        fun decode(s: String): MapArea? {
            val p = s.split(',').mapNotNull { it.trim().toDoubleOrNull() }
            return if (p.size == 4) MapArea(p[0], p[1], p[2], p[3]) else null
        }

        /** Arredonda para fora, em passos de 0,01°, para downloads repetidos baterem. */
        fun snapped(a: MapArea) = MapArea(
            floor(a.south * 100) / 100, floor(a.west * 100) / 100,
            Math.ceil(a.north * 100) / 100, Math.ceil(a.east * 100) / 100,
        )
    }
}

/** Consulta ao Overpass (servidor público de dados do OSM). */
object Overpass {
    const val URL = "https://overpass-api.de/api/interpreter"

    /** Servidores públicos com os mesmos dados; quando um está sobrecarregado, tenta o próximo. */
    val MIRRORS = listOf(
        URL,
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )

    fun query(a: MapArea): String {
        val hw = OsmTags.HIGHWAYS.sorted().joinToString("|")
        return "[out:xml][timeout:180];" +
            "way[\"highway\"~\"^($hw)$\"](${"%.5f,%.5f,%.5f,%.5f".format(java.util.Locale.ROOT, a.south, a.west, a.north, a.east)});" +
            "out geom;"
    }
}

/** Tabela long → int com endereçamento aberto, sem objetos por elemento. Ausente = -1. */
class LongIntMap(capacity: Int = 1024) {
    private var keys = LongArray(tableSize(capacity))
    private var vals = IntArray(keys.size)
    private var used = BooleanArray(keys.size)
    var size = 0
        private set

    private fun slot(k: Long, mask: Int): Int {
        var h = k * -0x61c8864680b583ebL
        h = h xor (h ushr 29)
        return h.toInt() and mask
    }

    fun get(k: Long): Int {
        val mask = keys.size - 1
        var i = slot(k, mask)
        while (used[i]) {
            if (keys[i] == k) return vals[i]
            i = (i + 1) and mask
        }
        return -1
    }

    fun put(k: Long, v: Int) {
        if ((size + 1) * 2 > keys.size) grow()
        val mask = keys.size - 1
        var i = slot(k, mask)
        while (used[i]) {
            if (keys[i] == k) { vals[i] = v; return }
            i = (i + 1) and mask
        }
        used[i] = true; keys[i] = k; vals[i] = v; size++
    }

    private fun grow() {
        val ok = keys; val ov = vals; val ou = used
        keys = LongArray(ok.size * 2); vals = IntArray(keys.size); used = BooleanArray(keys.size)
        size = 0
        for (i in ok.indices) if (ou[i]) put(ok[i], ov[i])
    }

    private companion object {
        fun tableSize(c: Int): Int {
            var n = 16
            while (n < c * 2) n = n shl 1
            return n
        }
    }
}
