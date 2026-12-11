package br.navbros.core

/** Classe da via, derivada da etiqueta highway do OpenStreetMap. */
enum class RoadClass(val label: String) {
    MOTORWAY("rodovia"),
    TRUNK("rodovia"),
    PRIMARY("estrada"),
    SECONDARY("estrada"),
    TERTIARY("estrada"),
    UNCLASSIFIED("estrada vicinal"),
    RESIDENTIAL("rua"),
    LIVING_STREET("rua"),
    SERVICE("acesso"),
    TRACK("estrada de terra"),
    PATH("trilha"),
    FOOTWAY("caminho de pedestres"),
    STEPS("escadaria"),

    /** Caminho aprendido pelo próprio app. */
    USER("caminho gravado");

    val isMajor get() = ordinal <= TERTIARY.ordinal
}

enum class Surface { PAVED, UNPAVED, UNKNOWN }

/** Indicadores da via (bits). */
object WayFlags {
    /** Proibido para veículos motorizados. */
    const val NO_MOTOR = 1

    /** Proibido para pedestres. */
    const val NO_FOOT = 2

    /** Estrada ruim (tracktype grade4/5 ou smoothness ruim). */
    const val ROUGH = 4

    /** Trecho com pedágio (praça de pedágio ou via toll=yes). */
    const val TOLL = 8

    /** Travessia de rio sem ponte (vau). */
    const val FORD = 16

    /** Só para 4x4 (smoothness muito ruim, 4wd_only). */
    const val VERY_ROUGH = 32

    /** Terra firme e boa (tracktype grade1/2, smoothness boa). */
    const val FIRM = 64

    /** Só para quem vai até ali (access=destination): não serve de passagem. */
    const val LOCAL = 128
}

/** Pontos na via que merecem aviso ou que atrasam a viagem. */
enum class RoadFeature(
    val code: Int,
    val label: String,
    /** Plural para o resumo da rota ("3 radares"). */
    val plural: String,
    /** Tempo médio perdido ao passar, em segundos (carro). */
    val delay: Double,
    /** Distância em que o aviso falado começa (m); 0 = não fala. */
    val warnAt: Double,
) {
    RADAR(1, "Radar", "radares", 0.0, 400.0),
    LOMBADA(2, "Lombada", "lombadas", 4.0, 150.0),
    SEMAFORO(3, "Semáforo", "semáforos", 15.0, 0.0),
    PASSAGEM_NIVEL(4, "Passagem de trem", "passagens de trem", 6.0, 300.0),
    PEDAGIO(5, "Pedágio", "pedágios", 30.0, 1000.0),
    PORTEIRA(6, "Porteira", "porteiras", 40.0, 300.0),
    MATA_BURRO(7, "Mata-burro", "mata-burros", 2.0, 150.0),
    VAU(8, "Travessia de rio", "travessias de rio", 30.0, 500.0),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: Int) = byCode[code]
    }
}

/** Atributos extras de uma via do mapa (versão 2 do arquivo). */
data class WayExtra(
    /** Limite de velocidade em km/h (0 = desconhecido). */
    val maxspeed: Int = 0,
    /** Número da estrada (BR-262, MG-111). */
    val ref: String? = null,
    /** Placa de direção (destination / destination:ref), "ref|destino". */
    val destination: String? = null,
    /** Faixas (turn:lanes) no sentido da via e no contrário. */
    val lanesForward: String? = null,
    val lanesBackward: String? = null,
    /** Altura máxima em decímetros (0 = sem limite). */
    val maxHeightDm: Int = 0,
    /** Peso máximo em décimos de tonelada (0 = sem limite). */
    val maxWeightDt: Int = 0,
    /** Trilha ou rota turística da qual a via faz parte (Estrada Real...). */
    val trail: String? = null,
) {
    companion object { val NONE = WayExtra() }
}

enum class Vehicle(val label: String) {
    CARRO("Carro"),
    CAMINHONETE("4x4"),
    MOTO("Moto"),
    A_PE("A pé");

    val bit get() = 1 shl ordinal

    /**
     * Veículos que podem usar, por padrão, um caminho gravado com este veículo.
     * Um caminho feito de carro serve também para 4x4, moto e a pé; uma trilha
     * feita a pé só serve para quem está a pé.
     */
    fun defaultAllowed(): Set<Vehicle> = when (this) {
        CARRO -> setOf(CARRO, CAMINHONETE, MOTO, A_PE)
        CAMINHONETE -> setOf(CAMINHONETE, MOTO, A_PE)
        MOTO -> setOf(MOTO, A_PE)
        A_PE -> setOf(A_PE)
    }

    companion object {
        const val ALL_MASK = 0b1111
        fun mask(set: Set<Vehicle>) = set.fold(0) { m, v -> m or v.bit }
        fun fromMask(mask: Int) = entries.filter { mask and it.bit != 0 }.toSet()
    }
}

enum class SurfacePreference(val label: String) {
    EVITAR_TERRA("Evitar terra"),
    ACEITAR_TERRA("Aceitar terra"),
    MAIS_CURTO("Mais curto"),
}

/** Caminho aprendido pelo app (gravado pelo GPS ou desenhado). */
data class UserRoad(
    /** Identificador único, para a futura sincronização com servidor. */
    val id: String,
    val name: String,
    val points: List<LatLon>,
    val vehicles: Set<Vehicle>,
    val recordedWith: Vehicle,
    val surface: Surface = Surface.UNPAVED,
    val notes: String = "",
    val author: String = "eu",
    val createdAt: Long,
    val updatedAt: Long,
    /** Quantas vezes o caminho já foi percorrido (cada passagem corrige o traçado). */
    val passes: Int = 1,
    /** Aviso falado quando uma rota entra neste caminho (ex.: "porteira à frente"). */
    val alert: String = "",
    /** O usuário já revisou (deu nome, observações etc.). Caminhos novos começam como false. */
    val reviewed: Boolean = false,
) {
    val length get() = Geo.length(points)
}
