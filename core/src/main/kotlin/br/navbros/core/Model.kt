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
