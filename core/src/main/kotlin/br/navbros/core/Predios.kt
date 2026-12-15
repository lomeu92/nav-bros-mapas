package br.navbros.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Contornos de prédios e casas (Overture Maps: Google Open Buildings, Microsoft e
 * OpenStreetMap), um arquivo por quadrado do mapa (p_<sul>_<oeste>.bin).
 *
 * São milhões por quadrado numa cidade grande: o arquivo é dividido numa grade de
 * [GRID] × [GRID] células (~1 km), cada uma comprimida à parte, para o app ler só
 * as células que aparecem na tela.
 *
 * Formato: "NBP1", sul, oeste, lado (em [UNIT] graus), grade (int32 cada), os
 * GRID² + 1 inícios das células (int32, contados do fim do cabeçalho) e as células.
 * Célula (deflate): quantidade; por prédio: vértices, o primeiro em relação ao canto
 * da célula e os outros em relação ao anterior (varints com sinal em zigue-zague).
 * Coordenadas em [UNIT] graus (~1,1 m). O anel não repete o primeiro vértice.
 */
object Predios {
    const val MAGIC = "NBP1"
    /** Unidade das coordenadas: 0,00001 grau (~1,1 m). */
    const val UNIT = 1e-5
    const val GRID = 50

    /** Grava o arquivo de um quadrado; [buildings]: lat, lon, lat, lon... em [UNIT] graus, absolutos. */
    fun write(south: Int, west: Int, side: Int, buildings: List<IntArray>, out: OutputStream) {
        val cellSide = side / GRID
        val cells = Array(GRID * GRID) { ArrayList<IntArray>() }
        for (b in buildings) {
            if (b.size < 6) continue
            val r = ((b[0] - south) / cellSide).coerceIn(0, GRID - 1)
            val c = ((b[1] - west) / cellSide).coerceIn(0, GRID - 1)
            cells[r * GRID + c] += b
        }
        val blocks = ArrayList<ByteArray>(cells.size)
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        for ((i, list) in cells.withIndex()) {
            if (list.isEmpty()) { blocks += ByteArray(0); continue }
            val raw = ByteArrayOutputStream()
            val cs = south + (i / GRID) * cellSide
            val cw = west + (i % GRID) * cellSide
            varint(raw, list.size)
            for (b in list) {
                val n = b.size / 2
                varint(raw, n)
                var pl = cs; var pn = cw
                for (k in 0 until n) {
                    zigzag(raw, b[k * 2] - pl); zigzag(raw, b[k * 2 + 1] - pn)
                    pl = b[k * 2]; pn = b[k * 2 + 1]
                }
            }
            deflater.reset()
            deflater.setInput(raw.toByteArray())
            deflater.finish()
            val packed = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (!deflater.finished()) { val k = deflater.deflate(buf); packed.write(buf, 0, k) }
            blocks += packed.toByteArray()
        }
        deflater.end()
        val d = DataOutputStream(out.buffered())
        d.write(MAGIC.toByteArray(Charsets.US_ASCII))
        d.writeInt(south); d.writeInt(west); d.writeInt(side); d.writeInt(GRID)
        var off = 0
        for (b in blocks) { d.writeInt(off); off += b.size }
        d.writeInt(off)
        for (b in blocks) d.write(b)
        d.flush()
    }

    /** Cabeçalho de um arquivo: posição e tamanho de cada célula. */
    class Header(val south: Int, val west: Int, val side: Int, val grid: Int, private val starts: IntArray) {
        val cellSide get() = side / grid
        val north get() = south + side
        val east get() = west + side
        internal val bodyStart get() = 4L + 16 + starts.size * 4L
        fun start(cell: Int) = starts[cell]
        fun length(cell: Int) = starts[cell + 1] - starts[cell]
        /** Células (linha × grade + coluna) que tocam o retângulo dado, em [UNIT] graus. */
        fun cells(minLat: Int, minLon: Int, maxLat: Int, maxLon: Int): List<Int> {
            if (maxLat < south || minLat > north || maxLon < west || minLon > east) return emptyList()
            val r0 = ((minLat - south) / cellSide).coerceIn(0, grid - 1)
            val r1 = ((maxLat - south) / cellSide).coerceIn(0, grid - 1)
            val c0 = ((minLon - west) / cellSide).coerceIn(0, grid - 1)
            val c1 = ((maxLon - west) / cellSide).coerceIn(0, grid - 1)
            val out = ArrayList<Int>((r1 - r0 + 1) * (c1 - c0 + 1))
            for (r in r0..r1) for (c in c0..c1) if (length(r * grid + c) > 0) out += r * grid + c
            return out
        }
    }

    fun readHeader(f: RandomAccessFile): Header? {
        f.seek(0)
        val m = ByteArray(4)
        f.readFully(m)
        if (String(m, Charsets.US_ASCII) != MAGIC) return null
        val south = f.readInt(); val west = f.readInt(); val side = f.readInt(); val grid = f.readInt()
        if (grid <= 0 || grid > 1000 || side <= 0) return null
        val raw = ByteArray((grid * grid + 1) * 4)
        f.readFully(raw)
        val d = DataInputStream(raw.inputStream())
        return Header(south, west, side, grid, IntArray(grid * grid + 1) { d.readInt() })
    }

    /**
     * Lê uma célula e entrega cada prédio a [each]: coordenadas lat, lon, lat, lon...
     * em [UNIT] graus, absolutas, no [buf] (só os primeiros 2 × n valem).
     */
    fun readCell(f: RandomAccessFile, h: Header, cell: Int, each: (buf: IntArray, n: Int) -> Unit) {
        val len = h.length(cell)
        if (len <= 0) return
        val packed = ByteArray(len)
        f.seek(h.bodyStart + h.start(cell))
        f.readFully(packed)
        val inf = Inflater()
        val raw = ByteArrayOutputStream(len * 3)
        try {
            inf.setInput(packed)
            val buf = ByteArray(64 * 1024)
            while (!inf.finished()) {
                val k = inf.inflate(buf)
                if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
                raw.write(buf, 0, k)
            }
        } finally { inf.end() }
        decode(raw.toByteArray(), h.south + (cell / h.grid) * h.cellSide, h.west + (cell % h.grid) * h.cellSide, each)
    }

    private fun decode(b: ByteArray, cs: Int, cw: Int, each: (IntArray, Int) -> Unit) {
        var pos = 0
        fun next(): Int {
            var v = 0; var shift = 0
            while (true) {
                val x = b[pos++].toInt() and 0xff
                v = v or ((x and 0x7f) shl shift)
                if (x < 0x80) return v
                shift += 7
            }
        }
        fun signed(): Int { val v = next(); return (v ushr 1) xor -(v and 1) }
        var buf = IntArray(64)
        val count = next()
        repeat(count) {
            val n = next()
            if (buf.size < n * 2) buf = IntArray(n * 2)
            var pl = cs; var pn = cw
            for (k in 0 until n) {
                pl += signed(); pn += signed()
                buf[k * 2] = pl; buf[k * 2 + 1] = pn
            }
            each(buf, n)
        }
    }

    private fun varint(o: ByteArrayOutputStream, value: Int) {
        var v = value
        while (v and 0x7f.inv() != 0) { o.write((v and 0x7f) or 0x80); v = v ushr 7 }
        o.write(v)
    }

    private fun zigzag(o: ByteArrayOutputStream, v: Int) = varint(o, (v shl 1) xor (v shr 31))
}
