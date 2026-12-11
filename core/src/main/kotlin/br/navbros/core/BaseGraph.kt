package br.navbros.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Mapa base, gerado a partir do OpenStreetMap. É imutável: as estradas
 * aprendidas pelo app ficam numa camada separada (ver [RoutingNetwork]).
 *
 * As arestas são dirigidas e guardadas em formato CSR: as arestas que saem do
 * nó n vão de edgeStart[n] até edgeStart[n + 1] - 1. Toda via tem as duas
 * direções; a direção contrária de uma mão única vem marcada em
 * [edgeAgainstOneway], para que só pedestres a usem.
 */
class BaseGraph(
    val nodeLat: DoubleArray,
    val nodeLon: DoubleArray,
    val edgeStart: IntArray,
    val edgeTo: IntArray,
    val edgeLength: FloatArray,
    val edgeWay: IntArray,
    val edgeAgainstOneway: BooleanArray,
    val wayClass: ByteArray,
    val waySurface: ByteArray,
    val wayFlags: ByteArray,
    val wayName: IntArray,
    val names: Array<String>,
    /** A aresta vai no sentido contrário ao da via no OSM (para as faixas de cada sentido). */
    val edgeBackward: BooleanArray = BooleanArray(edgeTo.size),
    val wayMaxspeed: ByteArray = ByteArray(wayClass.size),
    val wayRef: IntArray = IntArray(wayClass.size) { -1 },
    val wayDest: IntArray = IntArray(wayClass.size) { -1 },
    val wayLanesFwd: IntArray = IntArray(wayClass.size) { -1 },
    val wayLanesBwd: IntArray = IntArray(wayClass.size) { -1 },
    val wayMaxHeight: ByteArray = ByteArray(wayClass.size),
    val wayMaxWeight: ByteArray = ByteArray(wayClass.size),
    val wayTrail: IntArray = IntArray(wayClass.size) { -1 },
    /** Pontos na via (radar, lombada...), ordenados pelo nó. */
    val featNode: IntArray = IntArray(0),
    val featKind: ByteArray = ByteArray(0),
    /** Limite (km/h) do radar; 0 = desconhecido. */
    val featSpeed: ByteArray = ByteArray(0),
    /** Sentido em que o radar fiscaliza (graus); -1 = os dois. */
    val featDir: ShortArray = ShortArray(0),
) {
    val nodeCount get() = nodeLat.size
    val edgeCount get() = edgeTo.size
    val featureCount get() = featNode.size

    fun roadClass(edge: Int) = RoadClass.entries[wayClass[edgeWay[edge]].toInt()]
    fun surface(edge: Int) = Surface.entries[waySurface[edgeWay[edge]].toInt()]
    fun flags(edge: Int) = wayFlags[edgeWay[edge]].toInt() and 0xFF
    fun name(edge: Int): String? = str(wayName[edgeWay[edge]])
    fun maxspeed(edge: Int) = wayMaxspeed[edgeWay[edge]].toInt() and 0xFF
    fun ref(edge: Int) = str(wayRef[edgeWay[edge]])
    fun destination(edge: Int) = if (edgeBackward[edge]) null else str(wayDest[edgeWay[edge]])
    fun lanes(edge: Int) = str(if (edgeBackward[edge]) wayLanesBwd[edgeWay[edge]] else wayLanesFwd[edgeWay[edge]])
    fun trail(edge: Int) = str(wayTrail[edgeWay[edge]])
    fun extra(w: Int) = WayExtra(
        wayMaxspeed[w].toInt() and 0xFF, str(wayRef[w]), str(wayDest[w]), str(wayLanesFwd[w]), str(wayLanesBwd[w]),
        wayMaxHeight[w].toInt() and 0xFF, wayMaxWeight[w].toInt() and 0xFF, str(wayTrail[w]),
    )

    private fun str(i: Int) = if (i < 0) null else names[i]

    fun featureKind(i: Int) = RoadFeature.of(featKind[i].toInt())!!
    fun featureSpeed(i: Int) = featSpeed[i].toInt() and 0xFF

    /** Primeiro índice de ponto no nó [n] (ou -1). Os seguintes do mesmo nó vêm em sequência. */
    fun firstFeatureAt(n: Int): Int {
        var lo = 0; var hi = featNode.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                featNode[mid] < n -> lo = mid + 1
                featNode[mid] > n -> hi = mid - 1
                else -> { found = mid; hi = mid - 1 }
            }
        }
        return found
    }

    /** Aresta de a para b, ou -1. */
    fun findEdge(a: Int, b: Int): Int {
        for (e in edgeStart[a] until edgeStart[a + 1]) if (edgeTo[e] == b) return e
        return -1
    }

    fun write(out: OutputStream) {
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(out), 1 shl 16)).use { d ->
            d.writeInt(MAGIC)
            d.writeInt(VERSION)
            d.writeInt(nodeCount)
            d.writeInt(edgeCount)
            d.writeInt(wayClass.size)
            d.writeInt(names.size)
            d.writeInt(featureCount)
            for (i in 0 until nodeCount) { d.writeDouble(nodeLat[i]); d.writeDouble(nodeLon[i]) }
            for (v in edgeStart) d.writeInt(v)
            for (e in 0 until edgeCount) {
                d.writeInt(edgeTo[e])
                d.writeFloat(edgeLength[e])
                d.writeInt(edgeWay[e])
                d.writeByte((if (edgeAgainstOneway[e]) 1 else 0) or (if (edgeBackward[e]) 2 else 0))
            }
            for (w in wayClass.indices) {
                d.writeByte(wayClass[w].toInt())
                d.writeByte(waySurface[w].toInt())
                d.writeByte(wayFlags[w].toInt())
                d.writeInt(wayName[w])
                d.writeByte(wayMaxspeed[w].toInt())
                d.writeInt(wayRef[w]); d.writeInt(wayDest[w]); d.writeInt(wayLanesFwd[w]); d.writeInt(wayLanesBwd[w])
                d.writeByte(wayMaxHeight[w].toInt()); d.writeByte(wayMaxWeight[w].toInt())
                d.writeInt(wayTrail[w])
            }
            for (n in names) d.writeUTF(n)
            for (i in 0 until featureCount) {
                d.writeInt(featNode[i]); d.writeByte(featKind[i].toInt()); d.writeByte(featSpeed[i].toInt()); d.writeShort(featDir[i].toInt())
            }
        }
    }

    companion object {
        private const val MAGIC = 0x4E415647 // "NAVG"
        private const val VERSION = 2

        fun read(input: InputStream): BaseGraph {
            DataInputStream(BufferedInputStream(GZIPInputStream(input), 1 shl 16)).use { d ->
                if (d.readInt() != MAGIC) throw IOException("Arquivo de mapa inválido")
                val version = d.readInt()
                if (version != 1 && version != 2) throw IOException("Versão de mapa não suportada: $version")
                val v2 = version == 2
                val n = d.readInt()
                val m = d.readInt()
                val w = d.readInt()
                val nn = d.readInt()
                val nf = if (v2) d.readInt() else 0
                val lat = DoubleArray(n)
                val lon = DoubleArray(n)
                for (i in 0 until n) { lat[i] = d.readDouble(); lon[i] = d.readDouble() }
                val start = IntArray(n + 1) { d.readInt() }
                val to = IntArray(m)
                val len = FloatArray(m)
                val way = IntArray(m)
                val against = BooleanArray(m)
                val backward = BooleanArray(m)
                for (e in 0 until m) {
                    to[e] = d.readInt(); len[e] = d.readFloat(); way[e] = d.readInt()
                    val bits = d.readByte().toInt()
                    against[e] = bits and 1 != 0; backward[e] = bits and 2 != 0
                }
                val cls = ByteArray(w)
                val surf = ByteArray(w)
                val flags = ByteArray(w)
                val name = IntArray(w)
                val speed = ByteArray(w)
                val ref = IntArray(w) { -1 }; val dest = IntArray(w) { -1 }
                val lf = IntArray(w) { -1 }; val lb = IntArray(w) { -1 }
                val mh = ByteArray(w); val mw = ByteArray(w)
                val trail = IntArray(w) { -1 }
                for (i in 0 until w) {
                    cls[i] = d.readByte(); surf[i] = d.readByte(); flags[i] = d.readByte(); name[i] = d.readInt()
                    if (v2) {
                        speed[i] = d.readByte()
                        ref[i] = d.readInt(); dest[i] = d.readInt(); lf[i] = d.readInt(); lb[i] = d.readInt()
                        mh[i] = d.readByte(); mw[i] = d.readByte()
                        trail[i] = d.readInt()
                    }
                }
                val names = Array(nn) { d.readUTF() }
                val fNode = IntArray(nf); val fKind = ByteArray(nf); val fSpeed = ByteArray(nf); val fDir = ShortArray(nf)
                for (i in 0 until nf) { fNode[i] = d.readInt(); fKind[i] = d.readByte(); fSpeed[i] = d.readByte(); fDir[i] = d.readShort() }
                return BaseGraph(
                    lat, lon, start, to, len, way, against, cls, surf, flags, name, names,
                    backward, speed, ref, dest, lf, lb, mh, mw, trail, fNode, fKind, fSpeed, fDir,
                )
            }
        }
    }
}

/** Monta um [BaseGraph] a partir de nós e vias. */
class GraphBuilder {
    private val lat = DoubleList()
    private val lon = DoubleList()
    private val from = IntList()
    private val to = IntList()
    private val len = DoubleList()
    private val way = IntList()
    private val against = IntList()
    private val wayClass = IntList()
    private val waySurface = IntList()
    private val wayFlags = IntList()
    private val wayName = IntList()
    private val wayExtras = ArrayList<WayExtra>()
    private val names = ArrayList<String>()
    private val nameIndex = HashMap<String, Int>()
    private val features = HashMap<Long, IntArray>()

    val nodeCount get() = lat.size
    val wayCount get() = wayClass.size

    fun addNode(latitude: Double, longitude: Double): Int {
        lat.add(latitude); lon.add(longitude)
        return lat.size - 1
    }

    fun nodeLat(n: Int) = lat[n]
    fun nodeLon(n: Int) = lon[n]

    /**
     * Adiciona uma via passando pelos nós informados.
     * oneway: 0 = mão dupla, 1 = só no sentido dos nós, -1 = só no sentido contrário.
     */
    fun addWay(
        nodes: IntArray,
        roadClass: RoadClass,
        surface: Surface,
        name: String? = null,
        oneway: Int = 0,
        flags: Int = 0,
        extra: WayExtra = WayExtra.NONE,
    ) {
        if (nodes.size < 2) return
        val w = addWayInfo(roadClass, surface, name, flags, extra)
        for (i in 1 until nodes.size) addSegment(nodes[i - 1], nodes[i], w, oneway)
    }

    /** Registra os atributos de uma via e devolve seu índice (para [addSegment]). */
    fun addWayInfo(roadClass: RoadClass, surface: Surface, name: String?, flags: Int, extra: WayExtra = WayExtra.NONE): Int {
        val w = wayClass.size
        wayClass.add(roadClass.ordinal)
        waySurface.add(surface.ordinal)
        wayFlags.add(flags)
        wayName.add(str(name))
        wayExtras.add(extra)
        return w
    }

    /** Mesma via com indicadores a mais (ex.: o trecho que passa pela praça de pedágio). */
    fun variantOf(w: Int, extraFlags: Int): Int {
        val key = (w.toLong() shl 8) or extraFlags.toLong()
        variants[key]?.let { return it }
        val v = wayClass.size
        wayClass.add(wayClass[w]); waySurface.add(waySurface[w]); wayFlags.add(wayFlags[w] or extraFlags)
        wayName.add(wayName[w]); wayExtras.add(wayExtras[w])
        variants[key] = v
        return v
    }
    private val variants = HashMap<Long, Int>()

    private fun str(s: String?): Int = if (s.isNullOrBlank()) -1 else nameIndex.getOrPut(s) { names.add(s); names.size - 1 }

    /** Trecho de a até b da via [way], nos dois sentidos (ver oneway em [addWay]). */
    fun addSegment(a: Int, b: Int, way: Int, oneway: Int) {
        if (a == b) return
        val d = Geo.distance(lat[a], lon[a], lat[b], lon[b])
        addEdge(a, b, d, way, if (oneway == -1) 1 else 0)
        addEdge(b, a, d, way, (if (oneway == 1) 1 else 0) or 2)
    }

    /** Quantos trechos (pares ida e volta) já há; o par p liga from(2p) → to(2p). */
    val segmentCount get() = from.size / 2
    fun segmentFrom(p: Int) = from[2 * p]
    fun segmentTo(p: Int) = to[2 * p]

    /** Divide o trecho [p] num ponto novo (lat, lon) e devolve o nó criado. */
    fun splitSegment(p: Int, latitude: Double, longitude: Double): Int {
        val i = 2 * p
        val a = from[i]; val b = to[i]
        val x = addNode(latitude, longitude)
        val d1 = Geo.distance(lat[a], lon[a], latitude, longitude)
        val d2 = Geo.distance(latitude, longitude, lat[b], lon[b])
        to[i] = x; len[i] = d1
        from[i + 1] = x; len[i + 1] = d1
        addEdge(x, b, d2, way[i], against[i])
        addEdge(b, x, d2, way[i + 1], against[i + 1])
        return x
    }

        /** Ponto na via no nó [node] (um por tipo e nó). */
    fun addFeature(node: Int, kind: RoadFeature, speed: Int = 0, dir: Int = -1) {
        val key = (node.toLong() shl 8) or kind.code.toLong()
        val old = features[key]
        if (old == null || (old[0] == 0 && speed > 0)) features[key] = intArrayOf(speed, dir)
    }

    private fun addEdge(a: Int, b: Int, d: Double, w: Int, bits: Int) {
        from.add(a); to.add(b); len.add(d); way.add(w); against.add(bits)
    }

    fun build(): BaseGraph {
        val n = lat.size
        val m = from.size
        val start = IntArray(n + 1)
        for (i in 0 until m) start[from[i] + 1]++
        for (i in 0 until n) start[i + 1] += start[i]
        val pos = start.copyOf()
        val eTo = IntArray(m)
        val eLen = FloatArray(m)
        val eWay = IntArray(m)
        val eAgainst = BooleanArray(m)
        val eBack = BooleanArray(m)
        for (i in 0 until m) {
            val p = pos[from[i]]++
            eTo[p] = to[i]; eLen[p] = len[i].toFloat(); eWay[p] = way[i]
            eAgainst[p] = against[i] and 1 != 0; eBack[p] = against[i] and 2 != 0
        }
        val wc = wayClass.size
        val ex = wayExtras
        val wayRef = IntArray(wc) { str(ex[it].ref) }
        val wayDest = IntArray(wc) { str(ex[it].destination) }
        val wayLf = IntArray(wc) { str(ex[it].lanesForward) }
        val wayLb = IntArray(wc) { str(ex[it].lanesBackward) }
        val wayTrail = IntArray(wc) { str(ex[it].trail) }
        val keys = features.keys.sorted()
        val fNode = IntArray(keys.size) { (keys[it] ushr 8).toInt() }
        val fKind = ByteArray(keys.size) { (keys[it] and 0xFF).toByte() }
        val fSpeed = ByteArray(keys.size) { features[keys[it]]!![0].coerceIn(0, 255).toByte() }
        val fDir = ShortArray(keys.size) { features[keys[it]]!![1].toShort() }
        return BaseGraph(
            lat.toArray(), lon.toArray(), start, eTo, eLen, eWay, eAgainst,
            ByteArray(wc) { wayClass[it].toByte() },
            ByteArray(wc) { waySurface[it].toByte() },
            ByteArray(wc) { wayFlags[it].toByte() },
            wayName.toArray(),
            names.toTypedArray(),
            eBack,
            ByteArray(wc) { ex[it].maxspeed.coerceIn(0, 255).toByte() },
            wayRef, wayDest, wayLf, wayLb,
            ByteArray(wc) { ex[it].maxHeightDm.coerceIn(0, 255).toByte() },
            ByteArray(wc) { ex[it].maxWeightDt.coerceIn(0, 255).toByte() },
            wayTrail, fNode, fKind, fSpeed, fDir,
        )
    }
}
