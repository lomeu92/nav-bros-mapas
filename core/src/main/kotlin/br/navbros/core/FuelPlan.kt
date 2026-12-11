package br.navbros.core

/**
 * Postos de combustível ao longo de uma rota e o maior trecho sem posto,
 * para avisar antes de entrar numa estrada longa (de terra, na serra...).
 */
object FuelPlan {
    /** Posto a até [MAX_DETOUR_M] da rota, a [along] metros do início. */
    class Station(val place: Place, val along: Double)

    class Gap(
        /** Começo do trecho (0 = partida) e fim (distância total = destino). */
        val from: Double,
        val to: Double,
        /** Posto onde o trecho começa (null = a partida). */
        val after: Station?,
        /** Quanto do trecho é de terra. */
        val dirt: Double,
    ) {
        val length get() = to - from
    }

    class Result(val stations: List<Station>, val longestGap: Gap?) {
        /** Trecho sem posto longo o bastante para avisar. */
        val warning: Gap? get() = longestGap?.takeIf { it.length >= WARN_GAP_M }
    }

    const val MAX_DETOUR_M = 400.0
    const val WARN_GAP_M = 40_000.0

    fun analyze(route: Route, places: List<Place>): Result {
        val pts = route.points
        if (pts.size < 2) return Result(emptyList(), null)
        // Só os postos na caixa da rota (com folga), para não medir a distância de todos.
        var s = 90.0; var n = -90.0; var w = 180.0; var e = -180.0
        for (p in pts) { s = minOf(s, p.lat); n = maxOf(n, p.lat); w = minOf(w, p.lon); e = maxOf(e, p.lon) }
        val m = 0.005
        // Grade com os trechos da rota (células de ~1 km): cada posto só mede os trechos da sua célula.
        val grid = HashMap<Long, IntList>()
        fun key(r: Int, c: Int) = r.toLong() * 1_000_003L + c
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val r0 = cell(minOf(a.lat, b.lat) - m); val r1 = cell(maxOf(a.lat, b.lat) + m)
            val c0 = cell(minOf(a.lon, b.lon) - m); val c1 = cell(maxOf(a.lon, b.lon) + m)
            // Trecho enorme (sem pontos no meio): não vale encher a grade; vai para a lista geral.
            if ((r1 - r0 + 1).toLong() * (c1 - c0 + 1) > 400) { grid.getOrPut(Long.MIN_VALUE) { IntList(4) }.add(i); continue }
            for (r in r0..r1) for (c in c0..c1) grid.getOrPut(key(r, c)) { IntList(4) }.add(i)
        }
        val long = grid[Long.MIN_VALUE]
        val stations = ArrayList<Station>()
        for (pl in places) {
            if (pl.kind != PlaceKind.COMBUSTIVEL) continue
            if (pl.lat < s - m || pl.lat > n + m || pl.lon < w - m || pl.lon > e + m) continue
            val near = grid[key(cell(pl.lat), cell(pl.lon))]
            if (near == null && long == null) continue
            var best = Double.MAX_VALUE; var along = 0.0
            for (list in listOfNotNull(near, long)) for (k in 0 until list.size) {
                val i = list[k]
                val a = pts[i - 1]; val b = pts[i]
                val pr = Geo.projectOnSegment(pl.lat, pl.lon, a.lat, a.lon, b.lat, b.lon)
                if (pr.distance < best) {
                    best = pr.distance
                    along = route.cumulative[i - 1] + pr.t * (route.cumulative[i] - route.cumulative[i - 1])
                }
            }
            if (best <= MAX_DETOUR_M) stations += Station(pl, along)
        }
        stations.sortBy { it.along }
        // Postos muito perto um do outro (dos dois lados da pista) contam como um só.
        val merged = ArrayList<Station>()
        for (st in stations) if (merged.isEmpty() || st.along - merged.last().along > 300) merged += st
        var longest: Gap? = null
        var from = 0.0; var after: Station? = null
        for (i in 0..merged.size) {
            val to = if (i < merged.size) merged[i].along else route.distance
            if (longest == null || to - from > longest.length) longest = Gap(from, to, after, dirtBetween(route, from, to))
            if (i < merged.size) { from = merged[i].along; after = merged[i] }
        }
        return Result(merged, longest)
    }

    private const val CELL = 0.01
    private fun cell(deg: Double) = Math.floor(deg / CELL).toInt()

    private fun dirtBetween(route: Route, from: Double, to: Double): Double {
        var d = 0.0
        for (i in route.edges.indices) {
            val a = route.cumulative[i]; val b = route.cumulative[i + 1]
            if (b <= from || a >= to || !route.edges[i].isDirt) continue
            d += minOf(b, to) - maxOf(a, from)
        }
        return d
    }
}
