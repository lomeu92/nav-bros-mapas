package br.navbros.tools

import br.navbros.core.AreaKind
import br.navbros.core.Areas
import br.navbros.core.BaseGraph
import br.navbros.core.Format
import br.navbros.core.GraphBuilder
import br.navbros.core.LatLon
import br.navbros.core.MapShape
import br.navbros.core.OsmImporter
import br.navbros.core.OsmXmlReader
import br.navbros.core.Profile
import br.navbros.core.RoadClass
import br.navbros.core.Router
import br.navbros.core.RoutingException
import br.navbros.core.RoutingNetwork
import br.navbros.core.Surface
import br.navbros.core.SurfacePreference
import br.navbros.core.UserRoads
import br.navbros.core.Vehicle
import br.navbros.core.WayFlags
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.random.Random
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "importar" -> if (args.size == 3) importOsm(File(args[1]), File(args[2])) else usage()
        "fatiar" -> if (args.size in 3..4) splitTiles(File(args[1]), args[2].toDouble(), args.getOrNull(3)?.let { readTrails(File(it)) } ?: emptyMap()) else usage()
        "trilhas" -> if (args.size == 2) trails(File(args[1])) else usage()
        "areas" -> if (args.size == 3) splitAreas(File(args[1]), args[2].toDouble()) else usage()
        "lugares" -> if (args.size == 3) splitPlaces(File(args[1]), args[2].toDouble()) else usage()
        "overture" -> if (args.size == 3) mergeOverture(File(args[1]), File(args[2])) else usage()
        "predios" -> if (args.size == 4) buildings(File(args[1]), File(args[2]), File(args[3])) else usage()
        "cobertura" -> if (args.size == 4) landCover(File(args[1]), File(args[2]), File(args[3])) else usage()
        "quadrado" -> if (args.size == 6) importTile(args[1], File(args[2]), args[3].toDouble(), args[4].toDouble(), args[5].toDouble()) else usage()
        "pasta" -> if (args.size == 4) importFolder(File(args[1]), File(args[2]), args[3].toDouble()) else usage()
        "medir" -> if (args.size >= 2) benchmark(File(args[1]), args.getOrNull(2)?.toInt() ?: 200) else usage()
        "sintetico" -> if (args.size == 3) synthetic(File(args[1]), args[2].toInt()) else usage()
        else -> usage()
    }
}

private fun usage() {
    println(
        """
        Uso:
          importar <entrada.osm> <saida.navg>   Converte um arquivo OSM XML no mapa do app
          fatiar <saida> <passo> [trilhas.txt]   Lê do stdin estradas com coordenadas (osmium add-locations-to-ways),
                                                 separa em quadrados e converte cada um (pouca memória)
          trilhas <saida.txt>                    Lê do stdin relações route=* em OPL e grava as vias de cada trilha
          areas <saida> <passo>                  Lê do stdin o GeoJSON (osmium export -f geojsonseq) e grava a água,
                                                 parques, rios e municípios de cada quadrado em a_<quadrado>.bin.gz
          lugares <saida> <passo>                Lê do stdin pontos e áreas com coordenadas e grava os lugares
                                                 (cidades, bairros, comércio) de cada quadrado em l_<quadrado>.txt.gz
          overture <saida> <overture.tsv.gz>    Junta aos l_<quadrado>.txt.gz já gerados os lugares da Overture
                                                 (mapas/overture.py): ela vira a fonte principal do comércio
          predios <brutos> <saida> <indice.txt>  Converte os p_<quadrado>.raw (mapas/predios.py) dos quadrados do
                                                 mapa em p_<quadrado>.bin e grava o predios.txt
          cobertura <brutos> <saida> <indice.txt>  Converte os c_<quadrado>.raw (mapas/cobertura.py) em áreas
                                                 c_<quadrado>.bin.gz e grava o cobertura.txt
          quadrado <entrada.osm|-> <saida> <sul> <oeste> <passo>   Converte um quadrado (- = ler do stdin) e acrescenta ao indice.txt
          pasta <entrada> <saida> <passo>        Converte cada quadrado <sul>_<oeste>.osm da pasta e acrescenta ao indice.txt
          medir <mapa.navg> [rotas]             Mede o tempo das rotas e da camada de caminhos gravados
          sintetico <saida.navg> <lado>         Gera uma malha artificial lado × lado, só para testes de desempenho
        """.trimIndent(),
    )
    exitProcess(1)
}

// ------------------------------------------------------------------ importação

fun importOsm(input: File, output: File) {
    val t0 = System.currentTimeMillis()
    val importer = OsmImporter()
    FileInputStream(input).use { OsmXmlReader.read(it, importer) }
    val graph = importer.build()
    FileOutputStream(output).use { graph.write(it) }
    println("Vias: ${importer.ways} (ignoradas: ${importer.skipped}) · nós: ${graph.nodeCount} · arestas: ${graph.edgeCount}")
    println("Arquivo: ${output.name} · ${"%.1f".format(output.length() / 1e6)} MB · ${System.currentTimeMillis() - t0} ms")
}

/**
 * Converte os quadrados de uma pasta (gerados pelo osmium extract, nomeados
 * <sul>_<oeste>.osm) e acrescenta uma linha por quadrado ao indice.txt:
 * "sul,oeste,norte,leste;arquivo;bytes;vias". Quadrados sem estradas são pulados.
 */
fun importFolder(input: File, output: File, step: Double) {
    val files = input.listFiles { f -> f.name.endsWith(".osm") }?.sortedBy { it.name } ?: emptyList()
    for (f in files) {
        val (south, west) = f.name.removeSuffix(".osm").split("_").map { it.toDouble() }
        importTile(f.path, output, south, west, step)
    }
}

/**
 * Recebe do stdin o XML de estradas com as coordenadas dentro das vias
 * (`osmium add-locations-to-ways -n -f osm`), grava cada via inteira no
 * arquivo de cada quadrado que ela toca e depois converte os quadrados um a
 * um. A memória fica pequena mesmo para o Sudeste inteiro.
 */
fun splitTiles(output: File, step: Double, trails: Map<Long, String> = emptyMap()) {
    val tmp = File(output, "fatias").apply { mkdirs() }
    val writers = HashMap<String, java.io.Writer>()
    fun key(lat: Double, lon: Double): String {
        val s = Math.floor(lat / step) * step
        val w = Math.floor(lon / step) * step
        return "${round6(s)}_${round6(w)}"
    }
    fun esc(v: String) = v.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
    var ways = 0L
    var points = 0L
    fun writer(k: String) = writers.getOrPut(k) {
        java.io.BufferedWriter(java.io.OutputStreamWriter(FileOutputStream(File(tmp, "$k.osm")), Charsets.UTF_8), 1 shl 15)
            .also { it.write("<osm>\n") }
    }
    val sink = object : br.navbros.core.OsmSink {
        override fun looseNode(id: Long, lat: Double, lon: Double) {}

        // Radar, lombada, pedágio, porteira...: vão para o quadrado antes das vias (o importador precisa deles primeiro).
        override fun taggedNode(id: Long, lat: Double, lon: Double, tags: Map<String, String>) {
            br.navbros.core.OsmTags.feature(tags) ?: return
            val sb = StringBuilder(" <node id=\"").append(id).append("\" lat=\"").append(lat).append("\" lon=\"").append(lon).append("\">")
            for ((k, v) in tags) sb.append("<tag k=\"").append(esc(k)).append("\" v=\"").append(esc(v)).append("\"/>")
            sb.append("</node>\n")
            writer(key(lat, lon)).write(sb.toString())
            points++
        }

        override fun way(refs: LongArray, lat: DoubleArray?, lon: DoubleArray?, tags: Map<String, String>) = wayWithId(0, refs, lat, lon, tags)

        override fun wayWithId(id: Long, refs: LongArray, lat: DoubleArray?, lon: DoubleArray?, tags: Map<String, String>) {
            if (lat == null || lon == null || br.navbros.core.OsmTags.roadClass(tags) == null) return
            val keys = HashSet<String>()
            for (i in lat.indices) if (!lat[i].isNaN()) keys += key(lat[i], lon[i])
            if (keys.isEmpty()) return
            val sb = StringBuilder(" <way>\n")
            for (i in refs.indices) {
                if (lat[i].isNaN()) continue
                sb.append("  <nd ref=\"").append(refs[i]).append("\" lat=\"").append(lat[i]).append("\" lon=\"").append(lon[i]).append("\"/>\n")
            }
            for ((k, v) in tags) sb.append("  <tag k=\"").append(esc(k)).append("\" v=\"").append(esc(v)).append("\"/>\n")
            trails[id]?.let { sb.append("  <tag k=\"").append(br.navbros.core.OsmTags.TRAIL_TAG).append("\" v=\"").append(esc(it)).append("\"/>\n") }
            sb.append(" </way>\n")
            val text = sb.toString()
            for (k in keys) writer(k).write(text)
            if (++ways % 500_000 == 0L) println("  $ways vias lidas, ${writers.size} quadrados")
        }
    }
    OsmXmlReader.read(System.`in`.buffered(1 shl 16), sink)
    for (w in writers.values) { w.write("</osm>\n"); w.close() }
    println("== $ways vias e $points pontos (radares, lombadas...) em ${writers.size} quadrados; convertendo")
    for (f in tmp.listFiles()!!.sortedBy { it.name }) {
        val (south, west) = f.name.removeSuffix(".osm").split("_").map { it.toDouble() }
        importTile(f.path, output, south, west, step)
        f.delete()
    }
    tmp.delete()
}

private fun round6(v: Double) = Math.round(v * 1e6) / 1e6

/** Separa os lugares por quadrado; grava l_<sul>_<oeste>.txt.gz e o índice lugares.txt. */
fun splitPlaces(output: File, step: Double) {
    output.mkdirs()
    val tiles = HashMap<String, ArrayList<br.navbros.core.Place>>()
    val count = IntArray(br.navbros.core.PlaceKind.entries.size)
    br.navbros.core.OsmFeatureReader.read(System.`in`.buffered(1 shl 16)) { lat, lon, tags ->
        val p = br.navbros.core.Places.fromTags(lat, lon, tags) ?: return@read
        val s = Math.floor(lat / step) * step
        val w = Math.floor(lon / step) * step
        tiles.getOrPut("${round6(s)}_${round6(w)}") { ArrayList() }.add(p)
        count[p.kind.ordinal]++
    }
    val index = StringBuilder()
    for (key in tiles.keys.sorted()) {
        val (south, west) = key.split("_").map { it.toDouble() }
        val f = File(output, "l_$key.txt.gz")
        FileOutputStream(f).use { br.navbros.core.Places.write(tiles[key]!!, it) }
        index.append(String.format(java.util.Locale.ROOT, "%.5f,%.5f,%.5f,%.5f;%s;%d\n", south, west, south + step, west + step, f.name, f.length()))
    }
    File(output, "lugares.txt").writeText(index.toString())
    println("== ${count.sum()} lugares em ${tiles.size} quadrados: " +
        br.navbros.core.PlaceKind.entries.filter { count[it.ordinal] > 0 }.joinToString { "${it.label} ${count[it.ordinal]}" })
}

/**
 * Lugares da Overture como fonte principal do comércio e dos serviços: junta a cada
 * l_<quadrado>.txt.gz (já gerado do OpenStreetMap) os lugares da Overture daquele
 * quadrado e refaz o lugares.txt. Quadrados sem arquivo (fora do mapa) ficam de fora.
 */
fun mergeOverture(output: File, tsv: File) {
    val index = File(output, "lugares.txt").readLines().filter { it.isNotBlank() }
    val step = index.first().split(';')[0].split(',').map { it.toDouble() }.let { it[2] - it[0] }
    val byTile = HashMap<String, ArrayList<br.navbros.core.Place>>()
    val known = index.map { it.split(';')[1] }.toSet()
    var read = 0; var outside = 0
    java.util.zip.GZIPInputStream(FileInputStream(tsv)).bufferedReader().useLines { lines ->
        for (line in lines) {
            val p = br.navbros.core.LugaresOverture.parse(line) ?: continue
            read++
            val s = Math.floor(p.lat / step) * step
            val w = Math.floor(p.lon / step) * step
            val name = "l_${round6(s)}_${round6(w)}.txt.gz"
            if (name !in known) { outside++; continue }
            byTile.getOrPut(name) { ArrayList() }.add(p)
        }
    }
    var total = 0; var kept = 0; var same = 0; var dropped = 0
    val count = IntArray(br.navbros.core.PlaceKind.entries.size)
    val out = StringBuilder()
    for (line in index) {
        val p = line.split(';')
        val f = File(output, p[1])
        val osm = FileInputStream(f).use { br.navbros.core.Places.read(it) }
        val m = br.navbros.core.LugaresOverture.merge(osm, byTile[p[1]].orEmpty())
        FileOutputStream(f).use { br.navbros.core.Places.write(m.places, it) }
        total += m.fromOverture; kept += m.keptOsm; same += m.sameAsOsm; dropped += m.droppedOsm
        m.places.forEach { count[it.kind.ordinal]++ }
        out.append(p[0]).append(';').append(p[1]).append(';').append(f.length()).append('\n')
    }
    File(output, "lugares.txt").writeText(out.toString())
    println("== Overture: $read lugares úteis, $total nos quadrados do mapa ($outside fora). OpenStreetMap: " +
        "$same iguais a um da Overture, $kept só nele (mantidos), $dropped só nele em área bem coberta (fora)")
    println("== agora: " + br.navbros.core.PlaceKind.entries.filter { count[it.ordinal] > 0 }.joinToString { "${it.label} ${count[it.ordinal]}" })
}

/**
 * Prédios da Overture no formato do app: um p_<quadrado>.bin por quadrado do mapa
 * (os do [index], o indice.txt das estradas), com o índice predios.txt
 * ("sul,oeste,norte,leste;arquivo;bytes;prédios").
 */
fun buildings(raw: File, output: File, index: File) {
    output.mkdirs()
    val tiles = index.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
        val p = line.split(';')
        val a = br.navbros.core.MapArea.decode(p[0]) ?: return@mapNotNull null
        p[1].removeSuffix(".navg") to a
    }
    val out = StringBuilder()
    var total = 0L
    for ((key, a) in tiles.sortedBy { it.first }) {
        val f = File(raw, "p_$key.raw")
        if (!f.exists()) continue
        val list = ArrayList<IntArray>()
        java.io.DataInputStream(f.inputStream().buffered(1 shl 20)).use { d ->
            val left = f.length()
            var read = 0L
            fun int(): Int { read += 4; return Integer.reverseBytes(d.readInt()) }
            while (read < left) {
                val n = int()
                list += IntArray(n * 2) { int() }
            }
        }
        val south = Math.round(a.south * 1e5).toInt(); val west = Math.round(a.west * 1e5).toInt()
        val side = Math.round((a.north - a.south) * 1e5).toInt()
        val target = File(output, "p_$key.bin")
        FileOutputStream(target).use { br.navbros.core.Predios.write(south, west, side, list, it) }
        out.append(String.format(java.util.Locale.ROOT, "%.5f,%.5f,%.5f,%.5f;%s;%d;%d\n", a.south, a.west, a.north, a.east, target.name, target.length(), list.size))
        total += list.size
        println("${target.name}: ${list.size} prédios, ${target.length() / 1000} kB")
    }
    File(output, "predios.txt").writeText(out.toString())
    println("== $total prédios em ${out.lines().count { it.isNotBlank() }} quadrados")
}

/**
 * Cobertura do solo: os brutos de mapas/cobertura.py (c_<quadrado>.raw) dos quadrados do mapa
 * viram arquivos de áreas (c_<quadrado>.bin.gz, o formato de [Areas]) e o índice cobertura.txt.
 */
fun landCover(raw: File, output: File, index: File) {
    output.mkdirs()
    val tiles = index.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
        val p = line.split(';')
        val a = br.navbros.core.MapArea.decode(p[0]) ?: return@mapNotNull null
        p[1].removeSuffix(".navg") to a
    }
    val out = StringBuilder()
    var total = 0L
    for ((t, pair) in tiles.sortedBy { it.first }.withIndex()) {
        val (key, a) = pair
        val f = File(raw, "c_$key.raw")
        if (!f.exists()) continue
        val list = ArrayList<MapShape>()
        java.io.DataInputStream(f.inputStream().buffered(1 shl 20)).use { d ->
            val left = f.length()
            var read = 0L
            fun int(): Int { read += 4; return Integer.reverseBytes(d.readInt()) }
            while (read < left) {
                val kind = AreaKind.of(int())
                val rings = List(int()) { val n = int(); IntArray(n * 2) { int() } }
                // Id único entre quadrados (o app junta os arquivos e tira repetidos pelo id).
                if (kind != null) list += MapShape(kind, (t + 1L) * 10_000_000L + list.size, "", rings)
            }
        }
        val target = File(output, "c_$key.bin.gz")
        FileOutputStream(target).use { Areas.write(list, it) }
        out.append("${a.encode()};${target.name};${target.length()};${list.size}\n")
        total += list.size
        println("${target.name}: ${list.size} áreas, ${target.length() / 1000} kB")
    }
    File(output, "cobertura.txt").writeText(out.toString())
    println("== $total áreas em ${out.lines().count { it.isNotBlank() }} quadrados")
}

/** Converte um quadrado (OSM XML de um arquivo, ou do stdin com "-") e registra no indice.txt. */
fun importTile(input: String, output: File, south: Double, west: Double, step: Double) {
    output.mkdirs()
    val name = "${south}_$west"
    val importer = OsmImporter()
    (if (input == "-") System.`in` else FileInputStream(input)).use { OsmXmlReader.read(it.buffered(1 shl 16), importer) }
    if (importer.ways == 0) { println("$name: vazio"); return }
    val g = importer.build()
    val out = File(output, "$name.navg")
    FileOutputStream(out).use { g.write(it) }
    val area = br.navbros.core.MapArea(south, west, south + step, west + step)
    File(output, "indice.txt").appendText("${area.encode()};${out.name};${out.length()};${importer.ways}\n")
    println("$name: ${importer.ways} vias, ${g.nodeCount} nós, ${g.featureCount} pontos, ${out.length() / 1000} kB")
}

// ----------------------------------------------------------------- medições

fun benchmark(file: File, count: Int) {
    val t0 = System.nanoTime()
    val graph = FileInputStream(file).use { BaseGraph.read(it) }
    val tLoad = (System.nanoTime() - t0) / 1e6
    val t1 = System.nanoTime()
    val net = RoutingNetwork(graph)
    val tIndex = (System.nanoTime() - t1) / 1e6
    println("Mapa: ${graph.nodeCount} nós, ${graph.edgeCount} arestas · leitura %.0f ms · índice %.0f ms".format(tLoad, tIndex))

    val router = Router(net)
    val rnd = Random(42)
    fun randomPoint() = rnd.nextInt(graph.nodeCount).let { LatLon(graph.nodeLat[it], graph.nodeLon[it]) }

    for (vehicle in Vehicle.entries) {
        for (pref in listOf(SurfacePreference.ACEITAR_TERRA, SurfacePreference.EVITAR_TERRA)) {
            if (vehicle == Vehicle.A_PE && pref == SurfacePreference.EVITAR_TERRA) continue
            val profile = Profile(vehicle, pref)
            runCatching { router.route(listOf(randomPoint(), randomPoint()), profile) } // aquecimento
            val times = ArrayList<Double>()
            var ok = 0
            var fail = 0
            var dist = 0.0
            repeat(count) {
                val a = randomPoint()
                val b = randomPoint()
                val s = System.nanoTime()
                try {
                    dist += router.route(listOf(a, b), profile).distance
                    ok++
                } catch (e: RoutingException) {
                    fail++
                }
                times.add((System.nanoTime() - s) / 1e6)
            }
            times.sort()
            println(
                "%-6s %-14s rotas %3d ok / %3d sem caminho · média %s · tempo mediano %.1f ms · p95 %.1f ms · máx %.1f ms".format(
                    vehicle.label, pref.label, ok, fail, Format.distance(dist / maxOf(ok, 1)),
                    times[times.size / 2], times[(times.size * 95) / 100], times.last(),
                ),
            )
        }
    }

    // Camada de caminhos gravados: quanto custa adicionar caminhos.
    for (n in listOf(1, 50, 200, 1000)) {
        val roads = (0 until n).map {
            val c = randomPoint()
            val pts = (0..20).map { k -> LatLon(c.lat + k * 0.0003, c.lon + k * 0.0002) }
            UserRoads.create(pts, Vehicle.CARRO)
        }
        net.setUserRoads(roads)
        println("Camada sobreposta com %4d caminhos gravados: refeita em %.1f ms".format(n, net.lastOverlayBuildMs))
    }
    net.setUserRoads(emptyList())
}

// ------------------------------------------------------- mapa sintético (testes)

/**
 * Malha artificial de lado × lado cruzamentos, com quarteirões de ~300 m,
 * estradas principais a cada 10 linhas e o resto misturando asfalto e terra.
 * Serve apenas para medir desempenho em escala de estado; não é um mapa real.
 */
fun synthetic(output: File, side: Int) {
    val rnd = Random(7)
    val b = GraphBuilder()
    val lat0 = -22.0
    val lon0 = -47.0
    val step = 0.0027
    val ids = Array(side) { r -> IntArray(side) { c ->
        b.addNode(lat0 + r * step + rnd.nextDouble(-0.0004, 0.0004), lon0 + c * step + rnd.nextDouble(-0.0004, 0.0004))
    } }
    fun cls(k: Int) = when {
        k % 50 == 0 -> RoadClass.PRIMARY
        k % 10 == 0 -> RoadClass.SECONDARY
        else -> RoadClass.UNCLASSIFIED
    }
    fun name(k: Int, horizontal: Boolean) = when (cls(k)) {
        RoadClass.PRIMARY -> "Rodovia Teste ${k / 50 + 1}"
        RoadClass.SECONDARY -> "Estrada ${if (horizontal) "Leste" else "Norte"} ${k / 10}"
        else -> null
    }
    fun add(a: Int, b2: Int, k: Int, horizontal: Boolean) {
        var c = cls(k)
        var surface = Surface.PAVED
        var flags = 0
        if (c == RoadClass.UNCLASSIFIED) {
            val x = rnd.nextDouble()
            when {
                x < 0.05 -> c = RoadClass.PATH
                x < 0.15 -> { c = RoadClass.TRACK; surface = Surface.UNPAVED; flags = WayFlags.ROUGH }
                x < 0.60 -> surface = Surface.UNPAVED
            }
        }
        b.addWay(intArrayOf(a, b2), c, surface, name(k, horizontal), 0, flags)
    }
    for (r in 0 until side) for (c in 0 until side - 1) {
        if (rnd.nextDouble() < 0.08 && r % 10 != 0) continue
        add(ids[r][c], ids[r][c + 1], r, true)
    }
    for (c in 0 until side) for (r in 0 until side - 1) {
        if (rnd.nextDouble() < 0.08 && c % 10 != 0) continue
        add(ids[r][c], ids[r + 1][c], c, false)
    }
    val g = b.build()
    FileOutputStream(output).use { g.write(it) }
    println("Mapa sintético: ${g.nodeCount} nós, ${g.edgeCount} arestas, cerca de ${(side * 0.3).toInt()} km de lado")
}
