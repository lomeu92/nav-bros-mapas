package br.navbros.core

import java.util.Locale

/**
 * Lugares da Overture Maps (https://overturemaps.org) como fonte principal do
 * comércio e dos serviços; o OpenStreetMap continua com as cidades, bairros,
 * endereços e a natureza (picos, cachoeiras, água) e completa onde a Overture
 * não tem nada.
 *
 * Linha do TSV gerado por mapas/overture.py:
 * categoria (hierarquia "a/b/c") · confiança · lat · lon · nome · telefone · marca.
 */
object LugaresOverture {
    /**
     * Categoria da Overture → tipo do app; regras na ordem (a primeira que casa vale).
     * Nada fica de fora: o que não tem tipo próprio vira [PlaceKind.OUTRO].
     */
    private val rules: List<Pair<String, PlaceKind>> = listOf(
        "geographic_entities" to PlaceKind.TURISMO,
        "sports_and_recreation/park/national_park" to PlaceKind.TURISMO,
        "travel_and_transportation/fueling_station/ev_charging_station" to PlaceKind.OUTRO,
        "travel_and_transportation/fueling_station" to PlaceKind.COMBUSTIVEL,
        "travel_and_transportation/vehicle_service/automotive_service/automotive_repair/tire_dealer_and_repair" to PlaceKind.BORRACHARIA,
        "travel_and_transportation/vehicle_service/automotive_service/tire_shop" to PlaceKind.BORRACHARIA,
        "travel_and_transportation/vehicle_service/motorcycle_service" to PlaceKind.OFICINA_MOTO,
        "travel_and_transportation/vehicle_service/automotive_service" to PlaceKind.OFICINA,
        "shopping/specialty_store/vehicle_parts_store/auto_parts_store" to PlaceKind.OFICINA,
        "shopping/specialty_store/pharmacy_and_drug_store" to PlaceKind.FARMACIA,
        "health_care/hospital" to PlaceKind.SAUDE,
        "health_care/emergency_or_urgent_care_facility" to PlaceKind.SAUDE,
        "health_care" to PlaceKind.SAUDE,
        "shopping/food_and_beverage_store" to PlaceKind.MERCADO,
        "shopping/convenience_store" to PlaceKind.MERCADO,
        "shopping/superstore" to PlaceKind.MERCADO,
        "shopping/warehouse_club_store" to PlaceKind.MERCADO,
        "shopping/department_store" to PlaceKind.MERCADO,
        "shopping/shopping_mall" to PlaceKind.MERCADO,
        "shopping/market" to PlaceKind.MERCADO,
        "food_and_drink/casual_eatery/bakery" to PlaceKind.PADARIA,
        "food_and_drink" to PlaceKind.COMIDA,
        "lodging/campground" to PlaceKind.CAMPING,
        "lodging/rv_park" to PlaceKind.CAMPING,
        "lodging" to PlaceKind.HOSPEDAGEM,
        "services_and_business/financial_service/bank_or_credit_union" to PlaceKind.BANCO,
        "services_and_business/financial_service/atm" to PlaceKind.BANCO,
        "cultural_and_historic/place_of_worship" to PlaceKind.IGREJA,
        "education/place_of_learning/school" to PlaceKind.ESCOLA,
        "education/place_of_learning/college_university" to PlaceKind.ESCOLA,
        "community_and_government/public_safety_service/police_station" to PlaceKind.SEGURANCA,
        "community_and_government/public_safety_service/fire_station" to PlaceKind.SEGURANCA,
        "community_and_government/government_office/town_hall" to PlaceKind.SERVICO,
        "community_and_government/government_office/courthouse" to PlaceKind.SERVICO,
        "services_and_business/shipping_or_delivery_service/post_office" to PlaceKind.SERVICO,
        "arts_and_entertainment/museum" to PlaceKind.TURISMO,
        "arts_and_entertainment/animal_attraction" to PlaceKind.TURISMO,
        "arts_and_entertainment/amusement_attraction/amusement_park" to PlaceKind.TURISMO,
        "sports_and_recreation/park/water_park" to PlaceKind.TURISMO,
        "shopping" to PlaceKind.LOJA,
    )

    /** Tipo do app para a categoria da Overture (sem categoria ou desconhecida: [PlaceKind.OUTRO]). */
    fun kindOf(category: String): PlaceKind {
        for ((prefix, kind) in rules) {
            if (category == prefix || category.startsWith("$prefix/")) return kind
        }
        return PlaceKind.OUTRO
    }

    /**
     * Comércio que abre e fecha: onde a Overture cobre bem a vizinhança, o que só o
     * OpenStreetMap tem provavelmente fechou. Escolas, igrejas, polícia, saúde e
     * serviços públicos dele ficam sempre (raramente somem).
     */
    val FECHA = setOf(
        PlaceKind.COMBUSTIVEL, PlaceKind.BORRACHARIA, PlaceKind.OFICINA_MOTO, PlaceKind.OFICINA, PlaceKind.FARMACIA,
        PlaceKind.MERCADO, PlaceKind.PADARIA, PlaceKind.COMIDA, PlaceKind.HOSPEDAGEM, PlaceKind.BANCO, PlaceKind.LOJA,
    )

    /** Tipos que a Overture também tem: aqui ela manda, e o OpenStreetMap só completa. */
    val COMERCIO = setOf(
        PlaceKind.COMBUSTIVEL, PlaceKind.BORRACHARIA, PlaceKind.OFICINA_MOTO, PlaceKind.OFICINA, PlaceKind.FARMACIA,
        PlaceKind.SAUDE, PlaceKind.MERCADO, PlaceKind.PADARIA, PlaceKind.COMIDA, PlaceKind.HOSPEDAGEM, PlaceKind.BANCO,
        PlaceKind.LOJA, PlaceKind.IGREJA, PlaceKind.ESCOLA, PlaceKind.SEGURANCA, PlaceKind.SERVICO, PlaceKind.TURISMO,
        PlaceKind.CAMPING, PlaceKind.OUTRO,
    )

    /** Natureza e localidades do OpenStreetMap: a página da Overture com o mesmo nome é repetida. */
    private val NATUREZA = setOf(PlaceKind.PICO, PlaceKind.CACHOEIRA, PlaceKind.MIRANTE, PlaceKind.AGUA)
    private val LOCALIDADE = setOf(PlaceKind.CIDADE, PlaceKind.VILA, PlaceKind.BAIRRO, PlaceKind.POVOADO)

    /** Um lugar do TSV; null se a linha não serve. */
    fun parse(line: String): Place? {
        if (line.isEmpty() || line[0] == '#') return null
        val f = line.split('\t')
        if (f.size < 5) return null
        val kind = kindOf(f[0])
        val lat = f[2].toDoubleOrNull() ?: return null
        val lon = f[3].toDoubleOrNull() ?: return null
        val name = f[4].trim().ifEmpty { f.getOrNull(6)?.trim().orEmpty() }
        if (name.isEmpty()) return null
        val phone = f.getOrNull(5)?.trim()?.ifEmpty { null }?.let(::phone)
        return Place(kind, lat, lon, name, phone)
    }

    /** "+5531999990000" → "(31) 99999-0000"; outros formatos ficam como estão. */
    fun phone(raw: String): String {
        val d = raw.filter { it.isDigit() }
        val n = if (d.startsWith("55") && (d.length == 12 || d.length == 13)) d.substring(2) else return raw
        val ddd = n.substring(0, 2)
        val rest = n.substring(2)
        val cut = rest.length - 4
        return "($ddd) ${rest.substring(0, cut)}-${rest.substring(cut)}"
    }

    class Merged(val places: List<Place>, val fromOverture: Int, val keptOsm: Int, val sameAsOsm: Int, val droppedOsm: Int)

    /**
     * Junta os lugares de um quadrado. A Overture é a fonte principal do comércio e
     * dos serviços; do OpenStreetMap:
     * - cidades, bairros, endereços e a natureza ficam sempre;
     * - o lugar que a Overture também tem (perto e com nome parecido, ou do mesmo tipo
     *   e sem nome) sai, mas empresta o horário e o telefone que a Overture não tem;
     * - o comércio que só ele tem fica no interior, onde a Overture é fraca, e sai onde ela
     *   cobre bem a vizinhança (ali, se ela não tem, provavelmente fechou); escolas,
     *   igrejas, polícia, saúde e serviços públicos ficam sempre.
     */
    fun merge(osm: List<Place>, overture: List<Place>): Merged {
        val grid = Grid(overture)
        val out = ArrayList<Place>(osm.size + overture.size)
        val enriched = HashMap<Place, Place>()
        var kept = 0; var same = 0; var dropped = 0
        for (o in osm) {
            if (o.kind !in COMERCIO) { out += o; continue }
            val match = grid.near(o.lat, o.lon, MATCH_NAME_M).filter { v ->
                val d = Geo.distance(o.lat, o.lon, v.lat, v.lon)
                (o.name.isNotEmpty() && similar(o.name, v.name) && d <= MATCH_NAME_M) ||
                    (v.kind == o.kind && (o.name.isEmpty() || similar(o.name, v.name)) && d <= MATCH_KIND_M)
            }.minByOrNull { Geo.distance(o.lat, o.lon, it.lat, it.lon) }
            if (match != null) {
                same++
                val base = enriched[match] ?: match
                if ((base.hours == null && o.hours != null) || (base.phone == null && o.phone != null)) {
                    enriched[match] = Place(base.kind, base.lat, base.lon, base.name, base.phone ?: o.phone, base.hours ?: o.hours, base.extra)
                }
                continue
            }
            if (o.kind in FECHA && grid.near(o.lat, o.lon, COVERAGE_M).count { Geo.distance(o.lat, o.lon, it.lat, it.lon) <= COVERAGE_M } >= COVERAGE_MIN) {
                dropped++
                continue
            }
            kept++
            out += o
        }
        // A cachoeira, o pico ou a cidade que a Overture repete (página com o mesmo nome) sai:
        // o do OpenStreetMap tem a posição e a altitude certas.
        val fixed = Grid(osm.filter { it.kind in NATUREZA || it.kind in LOCALIDADE })
        var repeated = 0
        for (v in overture) {
            if (v.kind == PlaceKind.TURISMO || v.kind == PlaceKind.OUTRO) {
                val twin = fixed.near(v.lat, v.lon, TWIN_M).any { o ->
                    Geo.distance(o.lat, o.lon, v.lat, v.lon) <= TWIN_M &&
                        (if (o.kind in LOCALIDADE) fold(o.name) == fold(v.name) else similar(o.name, v.name))
                }
                if (twin) { repeated++; continue }
            }
            out += enriched[v] ?: v
        }
        return Merged(out, overture.size - repeated, kept, same, dropped)
    }

    /** Nomes parecidos: um contém o outro, ou têm uma palavra própria em comum. */
    fun similar(a: String, b: String): Boolean {
        val x = words(a); val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return fold(a) == fold(b)
        val fa = x.joinToString(" "); val fb = y.joinToString(" ")
        if (fa.contains(fb) || fb.contains(fa)) return true
        return x.any { it.length >= 3 && it in y }
    }

    private val GENERIC = setOf(
        "de", "da", "do", "das", "dos", "e", "a", "o", "the", "and", "&", "-", "ltda", "me", "eireli", "sa", "s/a",
        "posto", "auto", "combustivel", "combustiveis", "farmacia", "drogaria", "drogarias", "restaurante", "bar",
        "lanchonete", "padaria", "panificadora", "mercado", "supermercado", "mercearia", "hotel", "pousada", "loja",
        "oficina", "borracharia", "banco", "igreja", "escola", "estadual", "municipal", "hospital", "clinica",
        "centro", "casa", "comercial", "ponto", "rede", "pizzaria", "acougue", "lanches", "mini", "moto", "motos",
    )

    private fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

    private fun words(s: String) = fold(s).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in GENERIC }

    /** Mesmo lugar: até 120 m com nome parecido, ou até 60 m do mesmo tipo. */
    const val MATCH_NAME_M = 120.0
    const val MATCH_KIND_M = 60.0
    /** Vizinhança bem coberta pela Overture: ao menos 5 lugares dela em 300 m. */
    const val COVERAGE_M = 300.0
    const val COVERAGE_MIN = 5
    /** Natureza ou localidade repetida pela Overture: até 1 km. */
    const val TWIN_M = 1000.0

    /** Grade de ~330 m para achar os vizinhos rápido. */
    private class Grid(places: List<Place>) {
        private val cells = HashMap<Long, ArrayList<Place>>()
        init { for (p in places) cells.getOrPut(key(cell(p.lat), cell(p.lon))) { ArrayList() }.add(p) }
        fun near(lat: Double, lon: Double, radius: Double): List<Place> {
            val r = Math.ceil(radius / 330.0).toInt()
            val cy = cell(lat); val cx = cell(lon)
            val out = ArrayList<Place>()
            for (dy in -r..r) for (dx in -r..r) cells[key(cy + dy, cx + dx)]?.let { out += it }
            return out
        }
        private fun cell(v: Double) = Math.floor(v / CELL).toInt()
        private fun key(a: Int, b: Int) = (a.toLong() shl 32) or (b.toLong() and 0xffffffffL)
        companion object { const val CELL = 0.003 }
    }
}
