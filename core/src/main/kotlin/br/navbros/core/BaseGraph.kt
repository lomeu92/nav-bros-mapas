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
) {
    val nodeCount get() = nodeLat.size
    val edgeCount get() = edgeTo.size

    fun roadClass(edge: Int) = RoadClass.entries[wayClass[edgeWay[edge]].toInt()]
    fun surface(edge: Int) = Surface.entries[waySurface[edgeWay[edge]].toInt()]
    fun flags(edge: Int) = wayFlags[edgeWay[edge]].toInt()
    fun name(edge: Int): String? = wayName[edgeWay[edge]].let { if (it < 0) null else names[it] }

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
            for (i in 0 until nodeCount) { d.writeDouble(nodeLat[i]); d.writeDouble(nodeLon[i]) }
            for (v in edgeStart) d.writeInt(v)
            for (e in 0 until edgeCount) {
                d.writeInt(edgeTo[e])
                d.writeFloat(edgeLength[e])
                d.writeInt(edgeWay[e])
                d.writeBoolean(edgeAgainstOneway[e])
            }
            for (w in wayClass.indices) {
                d.writeByte(wayClass[w].toInt())
                d.writeByte(waySurface[w].toInt())
                d.writeByte(wayFlags[w].toInt())
                d.writeInt(wayName[w])
            }
            for (n in names) d.writeUTF(n)
        }
    }

    companion object {
        private const val MAGIC = 0x4E415647 // "NAVG"
        private const val VERSION = 1

        fun read(input: InputStream): BaseGraph {
            DataInputStream(BufferedInputStream(GZIPInputStream(input), 1 shl 16)).use { d ->
                if (d.readInt() != MAGIC) throw IOException("Arquivo de mapa inválido")
                val version = d.readInt()
                if (version != VERSION) throw IOException("Versão de mapa não suportada: $version")
                val n = d.readInt()
                val m = d.readInt()
                val w = d.readInt()
                val nn = d.readInt()
                val lat = DoubleArray(n)
                val lon = DoubleArray(n)
                for (i in 0 until n) { lat[i] = d.readDouble(); lon[i] = d.readDouble() }
                val start = IntArray(n + 1) { d.readInt() }
                val to = IntArray(m)
                val len = FloatArray(m)
                val way = IntArray(m)
                val against = BooleanArray(m)
                for (e in 0 until m) {
                    to[e] = d.readInt(); len[e] = d.readFloat(); way[e] = d.readInt(); against[e] = d.readBoolean()
                }
                val cls = ByteArray(w)
                val surf = ByteArray(w)
                val flags = ByteArray(w)
                val name = IntArray(w)
                for (i in 0 until w) {
                    cls[i] = d.readByte(); surf[i] = d.readByte(); flags[i] = d.readByte(); name[i] = d.readInt()
                }
                val names = Array(nn) { d.readUTF() }
                return BaseGraph(lat, lon, start, to, len, way, against, cls, surf, flags, name, names)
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
    private val names = ArrayList<String>()
    private val nameIndex = HashMap<String, Int>()

    val nodeCount get() = lat.size

    fun addNode(latitude: Double, longitude: Double): Int {
        lat.add(latitude); lon.add(longitude)
        return lat.size - 1
    }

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
    ) {
        if (nodes.size < 2) return
        val w = addWayInfo(roadClass, surface, name, flags)
        for (i in 1 until nodes.size) addSegment(nodes[i - 1], nodes[i], w, oneway)
    }

    /** Registra os atributos de uma via e devolve seu índice (para [addSegment]). */
    fun addWayInfo(roadClass: RoadClass, surface: Surface, name: String?, flags: Int): Int {
        val w = wayClass.size
        wayClass.add(roadClass.ordinal)
        waySurface.add(surface.ordinal)
        wayFlags.add(flags)
        wayName.add(if (name.isNullOrBlank()) -1 else nameIndex.getOrPut(name) { names.add(name); names.size - 1 })
        return w
    }

    /** Trecho de a até b da via [way], nos dois sentidos (ver oneway em [addWay]). */
    fun addSegment(a: Int, b: Int, way: Int, oneway: Int) {
        if (a == b) return
        val d = Geo.distance(lat[a], lon[a], lat[b], lon[b])
        addEdge(a, b, d, way, oneway == -1)
        addEdge(b, a, d, way, oneway == 1)
    }

    private fun addEdge(a: Int, b: Int, d: Double, w: Int, isAgainst: Boolean) {
        from.add(a); to.add(b); len.add(d); way.add(w); against.add(if (isAgainst) 1 else 0)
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
        for (i in 0 until m) {
            val p = pos[from[i]]++
            eTo[p] = to[i]; eLen[p] = len[i].toFloat(); eWay[p] = way[i]; eAgainst[p] = against[i] == 1
        }
        return BaseGraph(
            lat.toArray(), lon.toArray(), start, eTo, eLen, eWay, eAgainst,
            ByteArray(wayClass.size) { wayClass[it].toByte() },
            ByteArray(waySurface.size) { waySurface[it].toByte() },
            ByteArray(wayFlags.size) { wayFlags[it].toByte() },
            wayName.toArray(),
            names.toTypedArray(),
        )
    }
}
