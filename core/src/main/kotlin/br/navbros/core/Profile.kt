package br.navbros.core

/**
 * Regras de acesso, velocidade e custo de cada veículo.
 * Velocidades em km/h, já pensando em estradas brasileiras.
 */
class Profile(val vehicle: Vehicle, val preference: SurfacePreference = SurfacePreference.ACEITAR_TERRA) {

    /** Velocidade máxima possível neste perfil, em m/s (usada na estimativa do A*). */
    val maxSpeed: Double = when (vehicle) {
        Vehicle.CARRO, Vehicle.CAMINHONETE -> 110.0
        Vehicle.MOTO -> 110.0
        Vehicle.A_PE -> 5.0
    } / 3.6

    /** Velocidade base no asfalto, em km/h; 0 = sem acesso. */
    private fun baseSpeed(cls: RoadClass): Double = when (vehicle) {
        Vehicle.CARRO, Vehicle.CAMINHONETE, Vehicle.MOTO -> when (cls) {
            RoadClass.MOTORWAY -> 110.0
            RoadClass.TRUNK -> 90.0
            RoadClass.PRIMARY -> 80.0
            RoadClass.SECONDARY -> 70.0
            RoadClass.TERTIARY -> 60.0
            RoadClass.UNCLASSIFIED -> 50.0
            RoadClass.RESIDENTIAL -> 30.0
            RoadClass.LIVING_STREET -> 15.0
            RoadClass.SERVICE -> 20.0
            RoadClass.TRACK -> 35.0
            RoadClass.PATH -> if (vehicle == Vehicle.MOTO) 15.0 else 0.0
            RoadClass.FOOTWAY, RoadClass.STEPS -> 0.0
            RoadClass.USER -> 30.0
        }
        Vehicle.A_PE -> when (cls) {
            RoadClass.MOTORWAY, RoadClass.TRUNK -> 0.0
            RoadClass.STEPS -> 2.0
            else -> 4.5
        }
    }

    /** Quanto a velocidade cai na terra (multiplicador). */
    private val unpavedFactor = when (vehicle) {
        Vehicle.CARRO -> 0.6
        Vehicle.CAMINHONETE -> 0.8
        Vehicle.MOTO -> 0.7
        Vehicle.A_PE -> 1.0
    }

    /** Quanto a velocidade cai em estrada ruim (multiplicador). */
    private val roughFactor = when (vehicle) {
        Vehicle.CARRO -> 0.4
        Vehicle.CAMINHONETE -> 0.85
        Vehicle.MOTO -> 0.6
        Vehicle.A_PE -> 0.9
    }

    /** Se o piso não é conhecido, assume asfalto nas vias principais e terra nas demais. */
    fun effectiveSurface(cls: RoadClass, surface: Surface): Surface = when {
        surface != Surface.UNKNOWN -> surface
        cls.ordinal <= RoadClass.SECONDARY.ordinal -> Surface.PAVED
        cls == RoadClass.RESIDENTIAL || cls == RoadClass.LIVING_STREET -> Surface.PAVED
        cls == RoadClass.TRACK || cls == RoadClass.PATH || cls == RoadClass.USER -> Surface.UNPAVED
        else -> Surface.UNKNOWN
    }

    /** Velocidade em km/h nesta via; 0 = sem acesso. */
    fun speedKmh(cls: RoadClass, surface: Surface, flags: Int, vehicleMask: Int): Double {
        if (vehicleMask and vehicle.bit == 0) return 0.0
        val motor = vehicle != Vehicle.A_PE
        if (motor && flags and WayFlags.NO_MOTOR != 0) return 0.0
        if (!motor && flags and WayFlags.NO_FOOT != 0) return 0.0
        var v = baseSpeed(cls)
        if (v == 0.0) return 0.0
        when (effectiveSurface(cls, surface)) {
            Surface.UNPAVED -> v *= unpavedFactor
            Surface.UNKNOWN -> v *= (1.0 + unpavedFactor) / 2
            Surface.PAVED -> {}
        }
        if (flags and WayFlags.ROUGH != 0) v *= roughFactor
        return v
    }

    /**
     * Custo de percorrer [length] metros nesta via. Em "mais curto" o custo é a
     * distância; nos outros casos é o tempo em segundos, com penalidade para a
     * terra quando o usuário pede para evitá-la. Infinito = sem acesso.
     */
    fun cost(length: Double, cls: RoadClass, surface: Surface, flags: Int, vehicleMask: Int): Double {
        val v = speedKmh(cls, surface, flags, vehicleMask)
        if (v <= 0.0) return Double.POSITIVE_INFINITY
        if (preference == SurfacePreference.MAIS_CURTO) return length
        var c = length / (v / 3.6)
        if (preference == SurfacePreference.EVITAR_TERRA && vehicle != Vehicle.A_PE) {
            c *= when (effectiveSurface(cls, surface)) {
                Surface.UNPAVED -> 3.0
                Surface.UNKNOWN -> 1.6
                Surface.PAVED -> 1.0
            }
            if (flags and WayFlags.ROUGH != 0) c *= 2.0
        }
        return c
    }

    /** Estimativa otimista do custo restante (não pode superar o custo real). */
    fun heuristic(distance: Double): Double =
        if (preference == SurfacePreference.MAIS_CURTO) distance else distance / maxSpeed

    /** Tempo em segundos para percorrer a via (para a hora prevista de chegada). */
    fun seconds(length: Double, cls: RoadClass, surface: Surface, flags: Int, vehicleMask: Int): Double {
        val v = speedKmh(cls, surface, flags, vehicleMask)
        return if (v <= 0) 0.0 else length / (v / 3.6)
    }
}
