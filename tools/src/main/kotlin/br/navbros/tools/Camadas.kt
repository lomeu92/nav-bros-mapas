package br.navbros.tools

import br.navbros.core.AreaKind
import br.navbros.core.Areas
import br.navbros.core.MapShape
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader

/**
 * Trilhas e rotas turísticas (Estrada Real, caminhos de peregrinação, trilhas
 * de caminhada): lê do stdin as relações route=* em OPL (osmium -f opl) e
 * grava "id da via<TAB>nome" para o fatiar marcar as vias.
 */
fun trails(output: File) {
    val wanted = setOf("hiking", "foot", "mtb", "horse", "historic", "pilgrimage")
    var routes = 0
    val byWay = HashMap<Long, String>()
    BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8), 1 shl 16).forEachLine { line ->
        if (!line.startsWith("r")) return@forEachLine
        val fields = line.split(' ')
        val tags = fields.firstOrNull { it.startsWith("T") }?.drop(1)?.let { oplTags(it) } ?: return@forEachLine
        val name = tags["name"] ?: return@forEachLine
        val route = tags["route"] ?: return@forEachLine
        val special = name.contains("Estrada Real", true) || name.contains("Caminho", true) || name.contains("Trilha", true)
        if (route !in wanted && !(special && route in setOf("bicycle", "road"))) return@forEachLine
        routes++
        val members = fields.firstOrNull { it.startsWith("M") }?.drop(1) ?: return@forEachLine
        for (m in members.split(',')) {
            if (!m.startsWith("w")) continue
            val id = m.drop(1).substringBefore('@').toLongOrNull() ?: continue
            // Via em duas rotas: fica a de nome mais conhecido (Estrada Real primeiro).
            val old = byWay[id]
            if (old == null || (!old.contains("Estrada Real", true) && name.contains("Estrada Real", true))) byWay[id] = name
        }
    }
    output.bufferedWriter().use { w -> for ((id, n) in byWay) w.append(id.toString()).append('\t').append(n).append('\n') }
    println("== $routes trilhas e rotas, ${byWay.size} vias marcadas")
}

/** Etiquetas no formato OPL: k=v,k=v com %xx% para caracteres especiais. */
private fun oplTags(s: String): Map<String, String> {
    val out = HashMap<String, String>()
    if (s.isEmpty()) return out
    for (kv in s.split(',')) {
        val i = kv.indexOf('=')
        if (i <= 0) continue
        out[opl(kv.substring(0, i))] = opl(kv.substring(i + 1))
    }
    return out
}

private fun opl(s: String): String {
    if (!s.contains('%')) return s
    val sb = StringBuilder()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '%') {
            val j = s.indexOf('%', i + 1)
            if (j > i) { s.substring(i + 1, j).toIntOrNull(16)?.let { sb.appendCodePoint(it) }; i = j + 1; continue }
        }
        sb.append(c); i++
    }
    return sb.toString()
}

/**
 * Áreas do mapa (água, parques, rios e municípios): lê do stdin o GeoJSON por
 * linha do `osmium export -f geojsonseq -a type,id`, simplifica e grava
 * a_<quadrado>.bin.gz com o índice areas.txt. Uma área que cobre vários
 * quadrados vai inteira para cada um (o app junta pelo id).
 */
fun splitAreas(output: File, step: Double) {
    output.mkdirs()
    val tiles = HashMap<String, ArrayList<MapShape>>()
    val count = IntArray(AreaKind.entries.size + 1)
    var points = 0L
    BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8), 1 shl 16).forEachLine { raw ->
        val line = raw.trim().trimStart('\u001e')
        if (line.isEmpty()) return@forEachLine
        val f = try { Json(line).value() as? Map<*, *> } catch (e: Exception) { null } ?: return@forEachLine
        val props = f["properties"] as? Map<*, *> ?: return@forEachLine
        val geom = f["geometry"] as? Map<*, *> ?: return@forEachLine
        val tags = props.entries.associate { it.key.toString() to it.value.toString() }
        val type = geom["type"]?.toString()
        val kind = areaKind(tags, type) ?: return@forEachLine
        val name = tags["name"] ?: ""
        val osmType = tags["@type"] ?: "way"
        val id = (tags["@id"]?.toDoubleOrNull()?.toLong() ?: 0L) * 2 + if (osmType == "relation") 1 else 0
        val tol = when (kind) {
            AreaKind.AGUA -> 8.0; AreaKind.RIO -> 10.0; AreaKind.PARQUE -> 25.0; AreaKind.MUNICIPIO -> 30.0
            AreaKind.PRACA, AreaKind.ESPORTE, AreaKind.INSTITUICAO, AreaKind.CEMITERIO -> 2.0
            AreaKind.URBANO -> 8.0; AreaKind.MATA -> 15.0; AreaKind.EDIFICIO -> 1.0
            else -> 15.0 // cobertura do solo: não vem do OSM (ver cobertura)
        }
        val rings = ArrayList<IntArray>()
        @Suppress("UNCHECKED_CAST")
        val coords = geom["coordinates"] as? List<Any?> ?: return@forEachLine
        fun ring(list: List<Any?>) {
            val pts = DoubleArray(list.size * 2)
            for ((i, p) in list.withIndex()) {
                val xy = p as List<*>
                pts[i * 2] = (xy[1] as Double); pts[i * 2 + 1] = (xy[0] as Double)
            }
            val s = Areas.simplify(pts, tol)
            if (s.size >= 4) rings += s
        }
        @Suppress("UNCHECKED_CAST")
        when (type) {
            "LineString" -> ring(coords)
            "MultiLineString" -> coords.forEach { ring(it as List<Any?>) }
            "Polygon" -> coords.forEach { ring(it as List<Any?>) }
            "MultiPolygon" -> coords.forEach { poly -> (poly as List<Any?>).forEach { ring(it as List<Any?>) } }
        }
        if (rings.isEmpty()) return@forEachLine
        val shape = MapShape(kind, id, name, rings)
        if (!kind.isLine) {
            val area = Areas.areaM2(rings[0])
            val min = when (kind) {
                AreaKind.AGUA -> if (name.isNotEmpty()) 2_000.0 else 8_000.0
                AreaKind.PARQUE -> 200_000.0
                AreaKind.PRACA, AreaKind.ESPORTE, AreaKind.INSTITUICAO, AreaKind.CEMITERIO -> 150.0
                AreaKind.URBANO -> 3_000.0
                // Mata pequena só pesaria o arquivo (o Sudeste tem muita).
                AreaKind.MATA -> 30_000.0
                AreaKind.EDIFICIO -> 40.0
                else -> 0.0
            }
            if (area < min) return@forEachLine
        }
        count[kind.ordinal]++
        points += rings.sumOf { it.size / 2 }
        val s0 = Math.floor(shape.minLat / step).toInt(); val s1 = Math.floor(shape.maxLat / step).toInt()
        val w0 = Math.floor(shape.minLon / step).toInt(); val w1 = Math.floor(shape.maxLon / step).toInt()
        for (a in s0..s1) for (b in w0..w1) {
            val key = "${round6(a * step)}_${round6(b * step)}"
            tiles.getOrPut(key) { ArrayList() }.add(shape)
        }
    }
    // Só os quadrados que têm estradas: o app baixa a área junto com o quadrado do mapa,
    // e cada arquivo a mais conta no limite de 1000 arquivos por release do GitHub.
    val roads = output.listFiles { f -> f.name.endsWith(".navg") }?.map { it.name.removeSuffix(".navg") }?.toSet().orEmpty()
    val keys = tiles.keys.filter { roads.isEmpty() || it in roads }.sorted()
    if (keys.size < tiles.size) println("== áreas: ${tiles.size - keys.size} quadrados sem estrada ficam de fora")
    val index = StringBuilder()
    for (key in keys) {
        val (south, west) = key.split("_").map { it.toDouble() }
        val f = File(output, "a_$key.bin.gz")
        FileOutputStream(f).use { Areas.write(tiles[key]!!, it) }
        index.append(String.format(java.util.Locale.ROOT, "%.5f,%.5f,%.5f,%.5f;%s;%d\n", south, west, south + step, west + step, f.name, f.length()))
    }
    File(output, "areas.txt").writeText(index.toString())
    println("== áreas em ${keys.size} quadrados ($points pontos): " + AreaKind.entries.joinToString { "${it.name.lowercase()} ${count[it.ordinal]}" })
}

private fun round6(v: Double) = Math.round(v * 1e6) / 1e6

private fun areaKind(t: Map<String, String>, type: String?): AreaKind? {
    val polygon = type == "Polygon" || type == "MultiPolygon"
    val line = type == "LineString" || type == "MultiLineString"
    return when {
        polygon && t["boundary"] == "administrative" && t["admin_level"] == "8" && t["@type"] == "relation" -> AreaKind.MUNICIPIO
        polygon && (t["natural"] == "water" || t["waterway"] == "riverbank" || t["landuse"] == "reservoir" || t["water"] != null) -> AreaKind.AGUA
        polygon && (t["boundary"] == "protected_area" || t["boundary"] == "national_park" || t["leisure"] == "nature_reserve") -> AreaKind.PARQUE
        line && t["waterway"] in setOf("river", "canal") -> AreaKind.RIO
        !polygon -> null
        // Prédios: só os que se reconhecem na rua (casas comuns pesariam demais o arquivo).
        t["building"] != null && t["building"] != "no" -> if (notableBuilding(t)) AreaKind.EDIFICIO else null
        t["leisure"] in PRACA_TAGS || t["landuse"] in setOf("village_green", "recreation_ground") || t["place"] == "square" -> AreaKind.PRACA
        t["leisure"] in setOf("pitch", "stadium", "sports_centre", "track") -> AreaKind.ESPORTE
        t["amenity"] in setOf("school", "university", "college", "kindergarten", "hospital") -> AreaKind.INSTITUICAO
        t["landuse"] == "cemetery" || t["amenity"] == "grave_yard" -> AreaKind.CEMITERIO
        t["landuse"] in setOf("residential", "commercial", "retail", "industrial") -> AreaKind.URBANO
        t["natural"] == "wood" || t["landuse"] == "forest" -> AreaKind.MATA
        else -> null
    }
}

private val PRACA_TAGS = setOf("park", "garden", "playground", "common", "village_green", "dog_park")

private val NOTABLE_BUILDINGS = setOf(
    "church", "cathedral", "chapel", "mosque", "temple", "synagogue", "religious", "school", "university", "college",
    "kindergarten", "hospital", "public", "civic", "government", "townhall", "train_station", "transportation",
    "stadium", "sports_hall", "fire_station", "supermarket",
)

/** Prédio que vale aparecer: tipo público ou com nome/uso (igreja, prefeitura, mercado...). */
internal fun notableBuilding(t: Map<String, String>): Boolean =
    t["building"] in NOTABLE_BUILDINGS || t["name"] != null || t["amenity"] != null || t["shop"] != null ||
        t["office"] == "government" || t["tourism"] != null || t["historic"] != null

/** Leitor de JSON mínimo (objetos, listas, textos, números, true/false/null). */
private class Json(private val s: String) {
    private var i = 0

    fun value(): Any? {
        space()
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> list()
            '"' -> str()
            't' -> { i += 4; true }
            'f' -> { i += 5; false }
            'n' -> { i += 4; null }
            else -> if (c == '-' || c.isDigit()) num() else error("JSON inválido em $i")
        }
    }

    private fun space() { while (i < s.length && s[i] <= ' ') i++ }

    private fun obj(): Map<String, Any?> {
        val m = HashMap<String, Any?>()
        i++; space()
        if (s[i] == '}') { i++; return m }
        while (true) {
            space(); val k = str(); space()
            i++ // :
            m[k] = value(); space()
            if (s[i] == ',') { i++; continue }
            i++; return m
        }
    }

    private fun list(): List<Any?> {
        val l = ArrayList<Any?>()
        i++; space()
        if (s[i] == ']') { i++; return l }
        while (true) {
            l += value(); space()
            if (s[i] == ',') { i++; continue }
            i++; return l
        }
    }

    private fun str(): String {
        i++
        val start = i
        var simple = true
        while (s[i] != '"') { if (s[i] == '\\') { simple = false; i++ }; i++ }
        if (simple) return s.substring(start, i++)
        val sb = StringBuilder()
        var j = start
        while (j < i) {
            val c = s[j]
            if (c == '\\') {
                j++
                when (s[j]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                    'u' -> { sb.append(s.substring(j + 1, j + 5).toInt(16).toChar()); j += 4 }
                    else -> sb.append(s[j])
                }
            } else sb.append(c)
            j++
        }
        i++
        return sb.toString()
    }

    private fun num(): Double {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i).toDouble()
    }
}

/** Lê o arquivo do comando [trails] (id da via → nome da trilha). */
fun readTrails(f: File): Map<Long, String> {
    val out = HashMap<Long, String>()
    f.forEachLine { l ->
        val t = l.indexOf('\t')
        if (t > 0) l.substring(0, t).toLongOrNull()?.let { out[it] = l.substring(t + 1) }
    }
    return out
}
