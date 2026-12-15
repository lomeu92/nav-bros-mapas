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

/** Tipo de área do mapa. */
enum class AreaKind(val code: Int, val isLine: Boolean = false, val isCover: Boolean = false) {
    /** Lago, represa, rio largo. */
    AGUA(1),
    /** Parque, reserva, unidade de conservação. */
    PARQUE(2),
    /** Rio ou canal (linha). */
    RIO(3, isLine = true),
    /** Município (só a divisa; serve para "você entrou em..."). */
    MUNICIPIO(4),
    // Desde a geração de 12/2026 (apps antigos pulam códigos que não conhecem).
    /** Praça, jardim, parquinho, parque urbano. */
    PRACA(5),
    /** Campo de futebol, quadra, estádio, pista. */
    ESPORTE(6),
    /** Terreno de escola, faculdade, creche ou hospital. */
    INSTITUICAO(7),
    /** Cemitério. */
    CEMITERIO(8),
    /** Bairro residencial, comércio ou indústria (o miolo das cidades). */
    URBANO(9),
    /** Mata, floresta, eucalipto. */
    MATA(10),
    /** Prédio importante: igreja, prefeitura, escola, hospital, estação, mercado com nome. */
    EDIFICIO(11),
    // Cobertura do solo (Overture Maps, de imagens de satélite de 10 m): o fundo do mapa
    // fora das cidades. Sem nome, vem em arquivos à parte (c_*.bin.gz); apps antigos pulam.
    /** Floresta, mata fechada. */
    FLORESTA(12, isCover = true),
    /** Arbustos, cerrado, capoeira. */
    ARBUSTOS(13, isCover = true),
    /** Campo, pasto. */
    CAMPO(14, isCover = true),
    /** Lavoura, plantação. */
    LAVOURA(15, isCover = true),
    /** Solo exposto, areia, rocha, mineração. */
    SOLO(16, isCover = true),
    /** Área construída (cidade, vila). */
    CONSTRUIDO(17, isCover = true),
    /** Brejo, várzea, banhado. */
    BREJO(18, isCover = true),
    /** Mangue. */
    MANGUE(19, isCover = true),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: Int) = byCode[code]
    }
}

/**
 * Uma área (ou linha) do mapa. Cada anel guarda lat/lon intercalados em
 * milionésimos de grau; numa área, os anéis seguintes ao primeiro podem ser
 * buracos (a regra par-ímpar resolve os dois).
 */
class MapShape(val kind: AreaKind, val id: Long, val name: String, val rings: List<IntArray>) {
    val minLat: Double; val minLon: Double; val maxLat: Double; val maxLon: Double

    init {
        var a = Int.MAX_VALUE; var b = Int.MAX_VALUE; var c = Int.MIN_VALUE; var d = Int.MIN_VALUE
        for (r in rings) for (i in 0 until r.size / 2) {
            a = minOf(a, r[i * 2]); c = maxOf(c, r[i * 2]); b = minOf(b, r[i * 2 + 1]); d = maxOf(d, r[i * 2 + 1])
        }
        minLat = a / 1e6; minLon = b / 1e6; maxLat = c / 1e6; maxLon = d / 1e6
    }

    /** O ponto fica dentro da área (regra par-ímpar sobre todos os anéis). */
    fun contains(lat: Double, lon: Double): Boolean {
        if (kind.isLine || lat < minLat || lat > maxLat || lon < minLon || lon > maxLon) return false
        val y = lat * 1e6; val x = lon * 1e6
        var inside = false
        for (r in rings) {
            val n = r.size / 2
            var j = n - 1
            for (i in 0 until n) {
                val yi = r[i * 2].toDouble(); val xi = r[i * 2 + 1].toDouble()
                val yj = r[j * 2].toDouble(); val xj = r[j * 2 + 1].toDouble()
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
        }
        return inside
    }
}

/** Arquivo de áreas de um quadrado (binário com gzip). */
object Areas {
    private const val MAGIC = 0x4E424152 // "NBAR"
    private const val VERSION = 1

    fun write(shapes: List<MapShape>, out: OutputStream) {
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(out), 1 shl 16)).use { d ->
            d.writeInt(MAGIC); d.writeInt(VERSION); d.writeInt(shapes.size)
            for (s in shapes.sortedWith(compareBy({ it.kind.code }, { it.id }))) {
                d.writeByte(s.kind.code); d.writeLong(s.id); d.writeUTF(s.name.take(200))
                varint(d, s.rings.size)
                for (r in s.rings) {
                    val n = r.size / 2
                    varint(d, n)
                    var pl = 0; var po = 0
                    for (i in 0 until n) {
                        varint(d, zig(r[i * 2] - pl)); varint(d, zig(r[i * 2 + 1] - po))
                        pl = r[i * 2]; po = r[i * 2 + 1]
                    }
                }
            }
        }
    }

    fun read(input: InputStream): List<MapShape> {
        DataInputStream(BufferedInputStream(GZIPInputStream(input), 1 shl 16)).use { d ->
            if (d.readInt() != MAGIC) throw IOException("Arquivo de áreas inválido")
            if (d.readInt() != VERSION) throw IOException("Versão de áreas não suportada")
            val count = d.readInt()
            val out = ArrayList<MapShape>(count)
            repeat(count) {
                val kind = AreaKind.of(d.readByte().toInt())
                val id = d.readLong(); val name = d.readUTF()
                val rings = ArrayList<IntArray>()
                repeat(readVarint(d)) {
                    val n = readVarint(d)
                    val r = IntArray(n * 2)
                    var pl = 0; var po = 0
                    for (i in 0 until n) {
                        pl += unzig(readVarint(d)); po += unzig(readVarint(d))
                        r[i * 2] = pl; r[i * 2 + 1] = po
                    }
                    rings += r
                }
                if (kind != null) out += MapShape(kind, id, name, rings)
            }
            return out
        }
    }

    /** Município que contém o ponto (o menor, se houver sobreposição). */
    fun municipalityAt(shapes: List<MapShape>, lat: Double, lon: Double): MapShape? =
        shapes.filter { it.kind == AreaKind.MUNICIPIO && it.contains(lat, lon) }
            .minByOrNull { (it.maxLat - it.minLat) * (it.maxLon - it.minLon) }

    /**
     * Simplifica um anel (lat/lon em graus, intercalados) com Douglas-Peucker,
     * tolerância em metros, e converte para milionésimos de grau.
     */
    fun simplify(points: DoubleArray, toleranceM: Double): IntArray {
        val n = points.size / 2
        if (n <= 2) return IntArray(points.size) { Math.round(points[it] * 1e6).toInt() }
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val k = 111_320.0
        val cosLat = Math.cos(Math.toRadians(points[0]))
        val stack = ArrayDeque<IntArray>()
        stack.add(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast().let { it[0] to it[1] }
            if (b <= a + 1) continue
            val ax = points[a * 2 + 1] * k * cosLat; val ay = points[a * 2] * k
            val bx = points[b * 2 + 1] * k * cosLat; val by = points[b * 2] * k
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var worst = -1.0; var wi = -1
            for (i in a + 1 until b) {
                val px = points[i * 2 + 1] * k * cosLat; val py = points[i * 2] * k
                val d = if (len2 == 0.0) Math.hypot(px - ax, py - ay) else {
                    val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
                    Math.hypot(px - (ax + t * dx), py - (ay + t * dy))
                }
                if (d > worst) { worst = d; wi = i }
            }
            if (worst > toleranceM) { keep[wi] = true; stack.add(intArrayOf(a, wi)); stack.add(intArrayOf(wi, b)) }
        }
        val out = ArrayList<Int>()
        for (i in 0 until n) if (keep[i]) { out += Math.round(points[i * 2] * 1e6).toInt(); out += Math.round(points[i * 2 + 1] * 1e6).toInt() }
        return out.toIntArray()
    }

    /** Área aproximada de um anel em m² (fórmula do laço). */
    fun areaM2(ring: IntArray): Double {
        val n = ring.size / 2
        if (n < 3) return 0.0
        val cosLat = Math.cos(Math.toRadians(ring[0] / 1e6))
        var s = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            val xi = ring[i * 2 + 1] / 1e6 * 111_320.0 * cosLat; val yi = ring[i * 2] / 1e6 * 111_320.0
            val xj = ring[j * 2 + 1] / 1e6 * 111_320.0 * cosLat; val yj = ring[j * 2] / 1e6 * 111_320.0
            s += xi * yj - xj * yi
        }
        return Math.abs(s) / 2
    }

    private fun zig(v: Int) = (v shl 1) xor (v shr 31)
    private fun unzig(v: Int) = (v ushr 1) xor -(v and 1)

    private fun varint(d: DataOutputStream, value: Int) {
        var v = value
        while (v and 0x7F.inv() != 0) { d.writeByte((v and 0x7F) or 0x80); v = v ushr 7 }
        d.writeByte(v)
    }

    private fun readVarint(d: DataInputStream): Int {
        var shift = 0; var r = 0
        while (true) {
            val b = d.readUnsignedByte()
            r = r or ((b and 0x7F) shl shift)
            if (b and 0x80 == 0) return r
            shift += 7
            if (shift > 35) throw IOException("Número inválido no arquivo de áreas")
        }
    }
}
