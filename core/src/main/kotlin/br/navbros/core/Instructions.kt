package br.navbros.core

import kotlin.math.abs

enum class Maneuver(val arrow: String) {
    PARTIDA("↑"),
    SIGA("↑"),
    LEVE_DIREITA("↗"),
    DIREITA("→"),
    ACENTUADA_DIREITA("↘"),
    LEVE_ESQUERDA("↖"),
    ESQUERDA("←"),
    ACENTUADA_ESQUERDA("↙"),
    RETORNO("↶"),
    CURVA_FECHADA("⚠"),
    AVISO_TERRA("⚠"),
    AVISO_CAMINHO_GRAVADO("⚠"),
    AVISO_4X4("⚠"),
    AVISO_LIMITE("⚠"),
    AVISO_TRILHA("⚑"),
    FIM_DA_ESTRADA("⚑"),
    PARADA("⚑"),
    CHEGADA("⚑"),
}

class Instruction(
    val maneuver: Maneuver,
    /** Texto curto para a tela, ex.: "Vire à direita na Rua das Flores". */
    val text: String,
    /** Distância desde o início da rota até este ponto, em metros. */
    val distance: Double,
    val pointIndex: Int,
    /** Entra no modo de voz "só pontos críticos". */
    val critical: Boolean,
    /** Aviso antecipado (trecho de terra, caminho gravado, fim da estrada). */
    val isWarning: Boolean = false,
    val stopNumber: Int = 0,
    /** Faixas da via antes da manobra (turn:lanes), quando o mapa tem. */
    val lanes: String? = null,
)

/**
 * Gera as instruções de navegação a partir da geometria da rota. Funciona igual
 * no mapa base e nos caminhos gravados, porque usa só os ângulos e os cruzamentos.
 */
object InstructionBuilder {
    private const val BEARING_SPAN = 15.0

    fun build(route: Route): List<Instruction> {
        val pts = route.points
        val edges = route.edges
        val cum = route.cumulative
        val out = ArrayList<Instruction>()
        if (edges.isEmpty()) return out
        val motor = route.profile.vehicle != Vehicle.A_PE

        out += Instruction(Maneuver.PARTIDA, "Siga ${onRoad(edges[0])}", 0.0, 0, critical = false)
        val stopAt = HashMap<Int, Int>()
        route.stopPointIndex.forEachIndexed { k, idx -> stopAt[idx] = k + 1 }
        warnings(out, edges[0], null, 0, 0.0, motor)

        for (i in 1 until pts.size - 1) {
            val inEdge = edges[i - 1]
            val outEdge = edges[i]
            val stop = stopAt[i]
            if (stop != null && i != pts.size - 1) {
                out += Instruction(Maneuver.PARADA, "Chegada ao ponto $stop", cum[i], i, critical = true, stopNumber = stop)
            }
            val angle = Geo.turnAngle(bearingIn(route, i), bearingOut(route, i))
            val a = abs(angle)
            val junction = route.nodeDegree[i] > 2
            val changesRoad = identity(inEdge) != identity(outEdge)
            val maneuver: Maneuver? = when {
                a > 170 && (junction || stop != null) -> Maneuver.RETORNO
                junction && a >= 135 -> if (angle > 0) Maneuver.ACENTUADA_DIREITA else Maneuver.ACENTUADA_ESQUERDA
                junction && a >= 60 -> if (angle > 0) Maneuver.DIREITA else Maneuver.ESQUERDA
                junction && (a >= 30 || (changesRoad && a >= 15)) ->
                    if (angle > 0) Maneuver.LEVE_DIREITA else Maneuver.LEVE_ESQUERDA
                junction && changesRoad && outEdge.name != null -> Maneuver.SIGA
                else -> null
            }
            val sign = if (changesRoad) signText(outEdge) else null
            val m2 = maneuver ?: if (junction && sign != null) Maneuver.SIGA else null
            if (m2 != null) {
                val text = when {
                    // Placa de saída: "Mantenha-se à direita para BR-262 sentido Vitória".
                    sign != null && m2 != Maneuver.RETORNO -> "${if (m2 == Maneuver.SIGA) "Siga" else verb(m2)} $sign"
                    m2 == Maneuver.SIGA -> "Continue ${onRoad(outEdge)}"
                    m2 == Maneuver.RETORNO -> "Faça o retorno"
                    // A rua faz a curva no cruzamento: deixa claro que é a mesma rua.
                    !changesRoad && outEdge.name != null -> "${verb(m2)} para continuar ${onRoad(outEdge)}"
                    else -> "${verb(m2)} ${onRoad(outEdge)}"
                }
                out += Instruction(m2, text, cum[i], i, critical = m2.isSharp(), lanes = inEdge.lanes)
            } else if (!junction && a >= 110) {
                val side = if (angle > 0) "à direita" else "à esquerda"
                out += Instruction(Maneuver.CURVA_FECHADA, "Curva fechada $side", cum[i], i, critical = true, isWarning = true)
            }
            warnings(out, outEdge, inEdge, i, cum[i], motor)
        }

        val last = pts.size - 1
        if (route.endGap > 30) {
            out += Instruction(
                Maneuver.FIM_DA_ESTRADA,
                "Fim da estrada: siga ${Format.distance(route.endGap)} em linha reta até o destino",
                cum[last], last, critical = true, isWarning = true,
            )
        }
        out += Instruction(Maneuver.CHEGADA, "Chegada ao destino", cum[last], last, critical = true, stopNumber = route.stopPointIndex.size)
        return merge(out)
    }

    /** "para BR-262 sentido Vitória", a partir da placa (destination) da via. */
    fun signText(e: RouteEdge): String? {
        val d = e.destination ?: return null
        val ref = d.substringBefore('|').trim().replace(";", " / ")
        val to = d.substringAfter('|', "").trim()
        return when {
            ref.isNotEmpty() && to.isNotEmpty() -> "para $ref sentido $to"
            ref.isNotEmpty() -> "para $ref"
            to.isNotEmpty() -> "sentido $to"
            else -> null
        }
    }

    /** Avisos de terra e de caminho gravado ao entrar em [edge]. */
    private fun warnings(out: MutableList<Instruction>, edge: RouteEdge, prev: RouteEdge?, i: Int, at: Double, motor: Boolean) {
        if (edge.only4x4 && prev?.only4x4 != true) {
            out += Instruction(Maneuver.AVISO_4X4, "Trecho só para 4x4", at, i, critical = true, isWarning = true)
        }
        if ((edge.maxHeightDm in 1..29 || edge.maxWeightDt in 1..59) && motor &&
            (prev == null || prev.maxHeightDm != edge.maxHeightDm || prev.maxWeightDt != edge.maxWeightDt)
        ) {
            val parts = ArrayList<String>()
            if (edge.maxHeightDm in 1..29) parts += "altura máxima ${tenths(edge.maxHeightDm)} metros"
            if (edge.maxWeightDt in 1..59) parts += "peso máximo ${tenths(edge.maxWeightDt)} toneladas"
            out += Instruction(Maneuver.AVISO_LIMITE, "Atenção: " + parts.joinToString(" e "), at, i, critical = true, isWarning = true)
        }
        if (edge.trail != null && prev?.trail != edge.trail) {
            out += Instruction(Maneuver.AVISO_TRILHA, "Você está na ${edge.trail}", at, i, critical = false, isWarning = true)
        }
        if (edge.userRoadId != null && prev?.userRoadId != edge.userRoadId) {
            val label = edge.name?.let { "\"$it\"" } ?: "gravado por você"
            val text = if (edge.alert != null) "Caminho $label: ${edge.alert}" else "Caminho $label"
            out += Instruction(Maneuver.AVISO_CAMINHO_GRAVADO, text, at, i, critical = true, isWarning = true)
        } else if (prev != null && edge.isDirt && !prev.isDirt) {
            val what = if (edge.isRough) "Estrada ruim" else "Trecho de terra"
            out += Instruction(Maneuver.AVISO_TERRA, what, at, i, critical = true, isWarning = true)
        }
    }

    /** Remove instruções de curva repetidas muito próximas (ruído de geometria). */
    private fun merge(list: List<Instruction>): List<Instruction> {
        val out = ArrayList<Instruction>()
        for (ins in list) {
            val prev = out.lastOrNull()
            if (prev != null && prev.maneuver == ins.maneuver && ins.maneuver == Maneuver.CURVA_FECHADA &&
                ins.distance - prev.distance < 30
            ) continue
            out += ins
        }
        return out.sortedBy { it.distance }
    }

    private fun tenths(v: Int) = if (v % 10 == 0) "${v / 10}" else "${v / 10},${v % 10}"

    private fun Maneuver.isSharp() =
        this == Maneuver.ACENTUADA_DIREITA || this == Maneuver.ACENTUADA_ESQUERDA || this == Maneuver.RETORNO

    private fun verb(m: Maneuver) = when (m) {
        Maneuver.LEVE_DIREITA -> "Mantenha-se à direita"
        Maneuver.LEVE_ESQUERDA -> "Mantenha-se à esquerda"
        Maneuver.DIREITA -> "Vire à direita"
        Maneuver.ESQUERDA -> "Vire à esquerda"
        Maneuver.ACENTUADA_DIREITA -> "Vire acentuadamente à direita"
        Maneuver.ACENTUADA_ESQUERDA -> "Vire acentuadamente à esquerda"
        else -> "Siga"
    }

    private fun identity(e: RouteEdge) = e.userRoadId ?: e.name ?: e.roadClass.label

    /** "na Rua X", "na estrada de terra", "no caminho gravado"… */
    fun onRoad(e: RouteEdge): String {
        e.name?.let { n ->
            val ref = e.ref
            return if (ref != null && ref != n && !n.contains(ref)) "na $n ($ref)" else "na $n"
        }
        val label = if (e.roadClass != RoadClass.USER && e.isDirt && e.roadClass.ordinal <= RoadClass.SERVICE.ordinal) {
            "estrada de terra"
        } else {
            e.roadClass.label
        }
        val masculine = label.startsWith("acesso") || label.startsWith("caminho")
        return (if (masculine) "no " else "na ") + label
    }

    private fun bearingIn(r: Route, i: Int): Double {
        var j = i - 1
        while (j > 0 && r.cumulative[i] - r.cumulative[j] < BEARING_SPAN) j--
        return Geo.bearing(r.points[j], r.points[i])
    }

    private fun bearingOut(r: Route, i: Int): Double {
        var j = i + 1
        while (j < r.points.size - 1 && r.cumulative[j] - r.cumulative[i] < BEARING_SPAN) j++
        return Geo.bearing(r.points[i], r.points[j])
    }
}

object Format {
    /** "350 m", "1,2 km". */
    fun distance(m: Double): String = when {
        m < 1000 -> "${(Math.round(m / 10.0) * 10).coerceAtLeast(0)} m"
        m < 10_000 -> String.format(java.util.Locale("pt", "BR"), "%.1f km", m / 1000)
        else -> "${Math.round(m / 1000)} km"
    }

    /** Distância falada: "300 metros", "1,5 quilômetro". */
    fun spokenDistance(m: Double): String = when {
        m < 1000 -> "${(Math.round(m / 50.0) * 50).coerceAtLeast(50)} metros"
        else -> {
            val km = Math.round(m / 100.0) / 10.0
            val txt = if (km % 1.0 == 0.0) km.toLong().toString() else km.toString().replace('.', ',')
            if (km < 2) "$txt quilômetro" else "$txt quilômetros"
        }
    }

    /** "1 h 05 min", "12 min". */
    fun duration(seconds: Double): String {
        val min = Math.round(seconds / 60.0)
        return if (min >= 60) "${min / 60} h ${String.format("%02d", min % 60)} min" else "$min min"
    }
}

/** Uma faixa da via: para onde ela vai e se serve para a manobra. */
class Lane(val directions: List<String>, val active: Boolean)

/** Faixas (turn:lanes do OSM) com as que servem para a manobra destacadas. */
object Lanes {
    private fun accepted(m: Maneuver): List<Set<String>> = when (m) {
        Maneuver.DIREITA -> listOf(setOf("right"), setOf("slight_right", "sharp_right"))
        Maneuver.ACENTUADA_DIREITA -> listOf(setOf("sharp_right", "right"))
        Maneuver.LEVE_DIREITA -> listOf(setOf("slight_right", "merge_to_right"), setOf("right"), setOf("through"))
        Maneuver.ESQUERDA -> listOf(setOf("left"), setOf("slight_left", "sharp_left"))
        Maneuver.ACENTUADA_ESQUERDA -> listOf(setOf("sharp_left", "left"))
        Maneuver.LEVE_ESQUERDA -> listOf(setOf("slight_left", "merge_to_left"), setOf("left"), setOf("through"))
        Maneuver.RETORNO -> listOf(setOf("reverse"), setOf("left"))
        Maneuver.SIGA -> listOf(setOf("through", "none", ""))
        else -> emptyList()
    }

    /** null quando não ajuda (sem faixas, uma só, ou todas servem). */
    fun guide(raw: String?, m: Maneuver): List<Lane>? {
        if (raw.isNullOrBlank()) return null
        val lanes = raw.split('|').map { l -> l.split(';').map { it.trim().ifEmpty { "none" } } }
        if (lanes.size < 2) return null
        for (set in accepted(m)) {
            val act = lanes.map { l -> l.any { it in set || (it == "none" && "through" in set) } }
            if (act.any { it }) {
                if (act.all { it }) return null
                return lanes.mapIndexed { i, l -> Lane(l, act[i]) }
            }
        }
        return null
    }
}
