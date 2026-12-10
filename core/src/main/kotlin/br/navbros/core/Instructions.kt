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

        out += Instruction(Maneuver.PARTIDA, "Siga ${onRoad(edges[0])}", 0.0, 0, critical = false)
        val stopAt = HashMap<Int, Int>()
        route.stopPointIndex.forEachIndexed { k, idx -> stopAt[idx] = k + 1 }
        warnings(out, edges[0], null, 0, 0.0)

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
            if (maneuver != null) {
                val text = when (maneuver) {
                    Maneuver.SIGA -> "Continue ${onRoad(outEdge)}"
                    Maneuver.RETORNO -> "Faça o retorno"
                    else -> "${verb(maneuver)} ${onRoad(outEdge)}"
                }
                out += Instruction(maneuver, text, cum[i], i, critical = maneuver.isSharp())
            } else if (!junction && a >= 110) {
                val side = if (angle > 0) "à direita" else "à esquerda"
                out += Instruction(Maneuver.CURVA_FECHADA, "Curva fechada $side", cum[i], i, critical = true, isWarning = true)
            }
            warnings(out, outEdge, inEdge, i, cum[i])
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

    /** Avisos de terra e de caminho gravado ao entrar em [edge]. */
    private fun warnings(out: MutableList<Instruction>, edge: RouteEdge, prev: RouteEdge?, i: Int, at: Double) {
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
        e.name?.let { return "na $it" }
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
