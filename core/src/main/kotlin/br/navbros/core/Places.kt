package br.navbros.core

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Tipo de lugar do mapa: localidades (cidade, bairro...) e pontos de interesse. */
enum class PlaceKind(val code: Char, val label: String, val isArea: Boolean = false) {
    CIDADE('C', "Cidade", true),
    VILA('V', "Vila ou distrito", true),
    BAIRRO('B', "Bairro", true),
    POVOADO('P', "Povoado ou localidade", true),
    COMBUSTIVEL('f', "Posto de combustível"),
    MERCADO('m', "Mercado"),
    PADARIA('p', "Padaria"),
    FARMACIA('r', "Farmácia"),
    SAUDE('h', "Saúde"),
    COMIDA('c', "Restaurante ou lanchonete"),
    HOSPEDAGEM('o', "Hospedagem"),
    BANCO('b', "Banco ou caixa eletrônico"),
    OFICINA('w', "Oficina ou borracharia"),
    IGREJA('i', "Igreja"),
    ESCOLA('e', "Escola"),
    SEGURANCA('s', "Polícia ou bombeiros"),
    SERVICO('v', "Serviço público"),
    TURISMO('t', "Turismo ou natureza"),
    LOJA('l', "Loja"),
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
    val name: String,
    val phone: String? = null,
    val hours: String? = null,
) {
    /** Nome para mostrar: o próprio, ou o tipo quando não tem nome. */
    val title get() = name.ifEmpty { kind.label }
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
    )
    private val shopKinds = mapOf(
        "supermarket" to PlaceKind.MERCADO, "convenience" to PlaceKind.MERCADO, "greengrocer" to PlaceKind.MERCADO,
        "butcher" to PlaceKind.MERCADO, "general" to PlaceKind.MERCADO, "mall" to PlaceKind.MERCADO,
        "department_store" to PlaceKind.MERCADO, "farm" to PlaceKind.MERCADO, "agrarian" to PlaceKind.LOJA,
        "bakery" to PlaceKind.PADARIA, "confectionery" to PlaceKind.PADARIA, "pastry" to PlaceKind.PADARIA,
        "car_repair" to PlaceKind.OFICINA, "tyres" to PlaceKind.OFICINA, "car_parts" to PlaceKind.OFICINA,
        "motorcycle" to PlaceKind.OFICINA, "motorcycle_repair" to PlaceKind.OFICINA, "car" to PlaceKind.OFICINA,
        "chemist" to PlaceKind.FARMACIA,
    )
    private val tourismKinds = mapOf(
        "hotel" to PlaceKind.HOSPEDAGEM, "motel" to PlaceKind.HOSPEDAGEM, "guest_house" to PlaceKind.HOSPEDAGEM,
        "hostel" to PlaceKind.HOSPEDAGEM, "chalet" to PlaceKind.HOSPEDAGEM, "camp_site" to PlaceKind.HOSPEDAGEM,
        "apartment" to PlaceKind.HOSPEDAGEM,
        "attraction" to PlaceKind.TURISMO, "viewpoint" to PlaceKind.TURISMO, "museum" to PlaceKind.TURISMO,
        "picnic_site" to PlaceKind.TURISMO, "theme_park" to PlaceKind.TURISMO, "zoo" to PlaceKind.TURISMO,
    )

    /** Tipos que valem a pena mesmo sem nome (ex.: um posto na estrada). */
    private val usefulUnnamed = setOf(
        PlaceKind.COMBUSTIVEL, PlaceKind.FARMACIA, PlaceKind.SAUDE, PlaceKind.BANCO, PlaceKind.OFICINA, PlaceKind.SEGURANCA,
    )

    fun classify(tags: Map<String, String>): PlaceKind? {
        tags["place"]?.let { p -> placeKinds[p]?.let { return it } }
        tags["amenity"]?.let { a -> amenityKinds[a]?.let { return it } }
        tags["shop"]?.let { s -> if (s != "no" && s != "vacant") return shopKinds[s] ?: PlaceKind.LOJA }
        tags["tourism"]?.let { t -> tourismKinds[t]?.let { return it } }
        if (tags["natural"] == "peak" || tags["waterway"] == "waterfall" || tags["natural"] == "waterfall") return PlaceKind.TURISMO
        if (tags["healthcare"] != null) return PlaceKind.SAUDE
        return null
    }

    /** O lugar descrito pelas etiquetas, ou null se não interessa ao mapa. */
    fun fromTags(lat: Double, lon: Double, tags: Map<String, String>): Place? {
        val kind = classify(tags) ?: return null
        val name = clean(tags["name"] ?: tags["brand"] ?: tags["operator"].takeIf { kind == PlaceKind.COMBUSTIVEL || kind == PlaceKind.BANCO })
        if (name.isEmpty() && kind !in usefulUnnamed) return null
        val phone = clean(tags["phone"] ?: tags["contact:phone"] ?: tags["contact:mobile"]).ifEmpty { null }
        val hours = clean(tags["opening_hours"]).ifEmpty { null }
        return Place(kind, lat, lon, name, phone, hours)
    }

    private fun clean(v: String?) = v?.replace('\t', ' ')?.replace('\n', ' ')?.replace('\r', ' ')?.trim() ?: ""

    fun write(places: List<Place>, out: OutputStream) {
        val sorted = places.sortedWith(compareBy({ it.kind.ordinal }, { it.lat }, { it.lon }, { it.name }))
        OutputStreamWriter(GZIPOutputStream(out), Charsets.UTF_8).buffered().use { w ->
            for (p in sorted) {
                w.append(p.kind.code).append('\t')
                    .append(String.format(Locale.ROOT, "%.6f", p.lat)).append('\t')
                    .append(String.format(Locale.ROOT, "%.6f", p.lon)).append('\t')
                    .append(clean(p.name)).append('\t').append(clean(p.phone)).append('\t').append(clean(p.hours)).append('\n')
            }
        }
    }

    fun read(input: InputStream): List<Place> {
        val out = ArrayList<Place>()
        BufferedReader(InputStreamReader(GZIPInputStream(input), Charsets.UTF_8)).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                val f = line.split('\t')
                if (f.size < 4 || f[0].length != 1) continue
                val kind = PlaceKind.of(f[0][0]) ?: continue
                val lat = f[1].toDoubleOrNull() ?: continue
                val lon = f[2].toDoubleOrNull() ?: continue
                out += Place(kind, lat, lon, f[3], f.getOrNull(4)?.ifEmpty { null }, f.getOrNull(5)?.ifEmpty { null })
            }
        }
        return out
    }
}
