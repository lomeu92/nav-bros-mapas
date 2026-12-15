package br.navbros.core

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Tipo de lugar do mapa: localidades (cidade, bairro...) e pontos de interesse.
 * A ordem é a de importância (quem vem antes ganha o espaço no mapa).
 */
enum class PlaceKind(
    val code: Char,
    val label: String,
    val isArea: Boolean = false,
    /** Aparece já com o mapa um pouco afastado (útil na estrada). */
    val prominent: Boolean = false,
) {
    CIDADE('C', "Cidade", true),
    VILA('V', "Vila ou distrito", true),
    BAIRRO('B', "Bairro", true),
    POVOADO('P', "Povoado ou localidade", true),
    COMBUSTIVEL('f', "Posto de combustível", prominent = true),
    BORRACHARIA('y', "Borracharia", prominent = true),
    OFICINA_MOTO('z', "Oficina de moto", prominent = true),
    SAUDE('h', "Saúde", prominent = true),
    FARMACIA('r', "Farmácia", prominent = true),
    MERCADO('m', "Mercado", prominent = true),
    PADARIA('p', "Padaria", prominent = true),
    AGUA('g', "Água potável", prominent = true),
    CACHOEIRA('q', "Cachoeira", prominent = true),
    MIRANTE('x', "Mirante", prominent = true),
    PICO('n', "Pico", prominent = true),
    CAMPING('k', "Camping", prominent = true),
    HOSPEDAGEM('o', "Hospedagem", prominent = true),
    OFICINA('w', "Oficina", prominent = true),
    COMIDA('c', "Restaurante ou lanchonete"),
    BANCO('b', "Banco ou caixa eletrônico"),
    IGREJA('i', "Igreja"),
    ESCOLA('e', "Escola"),
    SEGURANCA('s', "Polícia ou bombeiros"),
    SERVICO('v', "Serviço público"),
    TURISMO('t', "Turismo"),
    LOJA('l', "Loja"),

    /**
     * Qualquer outro comércio ou serviço (salão, escritório, academia, consultório...).
     * Não aparece no mapa (seriam muitos); serve para a busca, lido do arquivo na hora.
     */
    OUTRO('u', "Comércio ou serviço"),

    /** Endereço com número (não aparece no mapa; serve para a busca). */
    ENDERECO('#', "Endereço"),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: Char) = byCode[code]
    }
}

/** Um lugar com nome (ou um ponto útil sem nome, como um posto). */
class Place(
    val kind: PlaceKind,
    val lat: Double,
    val lon: Double,
    /** Nome; num endereço, a rua. */
    val name: String,
    val phone: String? = null,
    val hours: String? = null,
    /** Dado a mais: altitude do pico (m), número do endereço. */
    val extra: String? = null,
) {
    /** Nome para mostrar: o próprio, ou o tipo quando não tem nome. */
    val title: String get() = when {
        kind == PlaceKind.ENDERECO -> if (extra != null) "$name, $extra" else name
        kind == PlaceKind.PICO && extra != null -> "${name.ifEmpty { kind.label }} · ${extra} m"
        else -> name.ifEmpty { kind.label }
    }
    val point get() = LatLon(lat, lon)
}

/**
 * Lugares do OpenStreetMap: como classificar as etiquetas e o arquivo
 * por quadrado (texto com gzip, uma linha por lugar, campos separados por tab).
 */
object Places {
    private val placeKinds = mapOf(
        "city" to PlaceKind.CIDADE, "town" to PlaceKind.CIDADE,
        "village" to PlaceKind.VILA,
        "suburb" to PlaceKind.BAIRRO, "quarter" to PlaceKind.BAIRRO, "neighbourhood" to PlaceKind.BAIRRO,
        "hamlet" to PlaceKind.POVOADO, "locality" to PlaceKind.POVOADO, "isolated_dwelling" to PlaceKind.POVOADO,
    )
    private val amenityKinds = mapOf(
        "fuel" to PlaceKind.COMBUSTIVEL,
        "pharmacy" to PlaceKind.FARMACIA,
        "hospital" to PlaceKind.SAUDE, "clinic" to PlaceKind.SAUDE, "doctors" to PlaceKind.SAUDE, "dentist" to PlaceKind.SAUDE,
        "restaurant" to PlaceKind.COMIDA, "fast_food" to PlaceKind.COMIDA, "cafe" to PlaceKind.COMIDA, "bar" to PlaceKind.COMIDA,
        "pub" to PlaceKind.COMIDA, "ice_cream" to PlaceKind.COMIDA, "food_court" to PlaceKind.COMIDA,
        "bank" to PlaceKind.BANCO, "atm" to PlaceKind.BANCO, "bureau_de_change" to PlaceKind.BANCO,
        "place_of_worship" to PlaceKind.IGREJA,
        "school" to PlaceKind.ESCOLA, "university" to PlaceKind.ESCOLA, "college" to PlaceKind.ESCOLA, "kindergarten" to PlaceKind.ESCOLA,
        "police" to PlaceKind.SEGURANCA, "fire_station" to PlaceKind.SEGURANCA,
        "townhall" to PlaceKind.SERVICO, "post_office" to PlaceKind.SERVICO, "courthouse" to PlaceKind.SERVICO, "marketplace" to PlaceKind.MERCADO,
        "car_wash" to PlaceKind.OFICINA, "vehicle_inspection" to PlaceKind.OFICINA,
        "drinking_water" to PlaceKind.AGUA, "water_point" to PlaceKind.AGUA,
    )
    private val shopKinds = mapOf(
        "supermarket" to PlaceKind.MERCADO, "convenience" to PlaceKind.MERCADO, "greengrocer" to PlaceKind.MERCADO,
        "butcher" to PlaceKind.MERCADO, "general" to PlaceKind.MERCADO, "mall" to PlaceKind.MERCADO,
        "department_store" to PlaceKind.MERCADO, "farm" to PlaceKind.MERCADO, "agrarian" to PlaceKind.LOJA,
        "bakery" to PlaceKind.PADARIA, "confectionery" to PlaceKind.PADARIA, "pastry" to PlaceKind.PADARIA,
        "car_repair" to PlaceKind.OFICINA, "tyres" to PlaceKind.BORRACHARIA, "car_parts" to PlaceKind.OFICINA,
        "motorcycle" to PlaceKind.OFICINA_MOTO, "motorcycle_repair" to PlaceKind.OFICINA_MOTO, "car" to PlaceKind.OFICINA,
        "chemist" to PlaceKind.FARMACIA,
    )
    private val tourismKinds = mapOf(
        "hotel" to PlaceKind.HOSPEDAGEM, "motel" to PlaceKind.HOSPEDAGEM, "guest_house" to PlaceKind.HOSPEDAGEM,
        "hostel" to PlaceKind.HOSPEDAGEM, "chalet" to PlaceKind.HOSPEDAGEM, "camp_site" to PlaceKind.CAMPING,
        "caravan_site" to PlaceKind.CAMPING, "wilderness_hut" to PlaceKind.CAMPING,
        "apartment" to PlaceKind.HOSPEDAGEM,
        "attraction" to PlaceKind.TURISMO, "viewpoint" to PlaceKind.MIRANTE, "museum" to PlaceKind.TURISMO,
        "picnic_site" to PlaceKind.TURISMO, "theme_park" to PlaceKind.TURISMO, "zoo" to PlaceKind.TURISMO,
    )

    /** Tipos que valem a pena mesmo sem nome (ex.: um posto na estrada). */
    private val usefulUnnamed = setOf(
        PlaceKind.COMBUSTIVEL, PlaceKind.FARMACIA, PlaceKind.SAUDE, PlaceKind.BANCO, PlaceKind.OFICINA, PlaceKind.SEGURANCA,
        PlaceKind.BORRACHARIA, PlaceKind.OFICINA_MOTO, PlaceKind.AGUA, PlaceKind.MIRANTE, PlaceKind.CAMPING, PlaceKind.CACHOEIRA,
    )

    fun classify(tags: Map<String, String>): PlaceKind? {
        tags["place"]?.let { p -> placeKinds[p]?.let { return it } }
        // Borracharia muitas vezes está como oficina comum: o nome entrega.
        val n = tags["name"]?.lowercase() ?: ""
        if ((tags["shop"] != null || tags["craft"] != null || tags["amenity"] != null) && n.contains("borrachar")) return PlaceKind.BORRACHARIA
        if (tags["natural"] == "peak") return PlaceKind.PICO
        if (tags["waterway"] == "waterfall" || tags["natural"] == "waterfall") return PlaceKind.CACHOEIRA
        tags["amenity"]?.let { a -> amenityKinds[a]?.let { return it } }
        tags["shop"]?.let { s -> if (s != "no" && s != "vacant") return shopKinds[s] ?: PlaceKind.LOJA }
        tags["tourism"]?.let { t -> tourismKinds[t]?.let { return it } }
        if (tags["healthcare"] != null) return PlaceKind.SAUDE
        return null
    }

    /** O lugar descrito pelas etiquetas, ou null se não interessa ao mapa. */
    fun fromTags(lat: Double, lon: Double, tags: Map<String, String>): Place? {
        val kind = classify(tags) ?: return address(lat, lon, tags)
        val name = clean(tags["name"] ?: tags["brand"] ?: tags["operator"].takeIf { kind == PlaceKind.COMBUSTIVEL || kind == PlaceKind.BANCO })
        val ele = if (kind == PlaceKind.PICO) tags["ele"]?.let { Regex("\\d{2,4}").find(it)?.value } else null
        if (name.isEmpty() && kind !in usefulUnnamed && ele == null) return null
        val phone = clean(tags["phone"] ?: tags["contact:phone"] ?: tags["contact:mobile"]).ifEmpty { null }
        val hours = clean(tags["opening_hours"]).ifEmpty { null }
        return Place(kind, lat, lon, name, phone, hours, ele)
    }

    /** Casa, prédio ou ponto com rua e número. */
    private fun address(lat: Double, lon: Double, tags: Map<String, String>): Place? {
        val number = clean(tags["addr:housenumber"]).ifEmpty { return null }
        val street = clean(tags["addr:street"] ?: tags["addr:place"]).ifEmpty { return null }
        return Place(PlaceKind.ENDERECO, lat, lon, street, extra = number)
    }

    private fun clean(v: String?) = v?.replace('\t', ' ')?.replace('\n', ' ')?.replace('\r', ' ')?.trim() ?: ""

    /**
     * Busca de endereço: "Rua das Flores 120" ou "rua das flores, 120" vira
     * (rua, número); null se a busca não termina em número.
     */
    fun parseAddress(q: String): Pair<String, String>? {
        val m = Regex("^(.*?\\D)[\\s,]*(?:n[º°o.]?\\s*)?(\\d{1,5}[a-zA-Z]?)$").find(q.trim()) ?: return null
        val street = m.groupValues[1].trim().trimEnd(',').trim()
        if (street.length < 3) return null
        return street to m.groupValues[2].uppercase()
    }

    fun write(places: List<Place>, out: OutputStream) {
        val sorted = places.sortedWith(compareBy({ it.kind.ordinal }, { it.lat }, { it.lon }, { it.name }, { it.extra ?: "" }))
        OutputStreamWriter(GZIPOutputStream(out), Charsets.UTF_8).buffered().use { w ->
            for (p in sorted) {
                w.append(p.kind.code).append('\t')
                    .append(String.format(Locale.ROOT, "%.6f", p.lat)).append('\t')
                    .append(String.format(Locale.ROOT, "%.6f", p.lon)).append('\t')
                    .append(clean(p.name)).append('\t').append(clean(p.phone)).append('\t').append(clean(p.hours))
                if (p.extra != null) w.append('\t').append(clean(p.extra))
                w.append('\n')
            }
        }
    }

    /** Lê um arquivo de lugares; [keep] escolhe os tipos (os outros nem são montados). */
    fun read(input: InputStream, keep: (PlaceKind) -> Boolean = { true }): List<Place> {
        val out = ArrayList<Place>()
        BufferedReader(InputStreamReader(GZIPInputStream(input), Charsets.UTF_8)).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                if (line.length < 2 || line[1] != '\t') continue
                val kind = PlaceKind.of(line[0]) ?: continue
                if (!keep(kind)) continue
                val f = line.split('\t')
                if (f.size < 4) continue
                val lat = f[1].toDoubleOrNull() ?: continue
                val lon = f[2].toDoubleOrNull() ?: continue
                out += Place(kind, lat, lon, f[3], f.getOrNull(4)?.ifEmpty { null }, f.getOrNull(5)?.ifEmpty { null }, f.getOrNull(6)?.ifEmpty { null })
            }
        }
        return out
    }
}
