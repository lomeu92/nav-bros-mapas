#!/usr/bin/env bash
# Gera os quadrados do mapa offline do nav-bros a partir de um arquivo .osm.pbf
# (ex.: o extrato do Sudeste da Geofabrik). Resultado: pasta de saída com
# um .navg por quadrado e o indice.txt que o app lê.
#
# Uso: mapas/gerar.sh <entrada.osm.pbf> <saida> [sul norte oeste leste passo]
set -euo pipefail
IN="$1"; OUT="$2"
SOUTH="${3:--25.5}"; NORTH="${4:--14.0}"; WEST="${5:--53.5}"; EAST="${6:--39.5}"; STEP="${7:-0.5}"
HERE="$(cd "$(dirname "$0")" && pwd)"
TOOL="${TOOL:-$HERE/../tools/build/install/tools/bin/tools}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

HW="motorway,motorway_link,trunk,trunk_link,primary,primary_link,secondary,secondary_link,tertiary,tertiary_link,unclassified,road,residential,living_street,service,track,path,bridleway,cycleway,footway,pedestrian,steps"
echo "== filtrando estradas"
osmium tags-filter "$IN" "w/highway=$HW" -o "$WORK/estradas.osm.pbf" --overwrite
rm -rf "$OUT"; mkdir -p "$OUT"

# Uma faixa de quadrados por vez, para não estourar a memória do osmium.
lat="$SOUTH"
while python3 -c "import sys; sys.exit(0 if $lat < $NORTH - 1e-9 else 1)"; do
  echo "== faixa $lat"
  rm -rf "$WORK/faixa"; mkdir -p "$WORK/faixa"
  python3 "$HERE/quadrados.py" "$lat" "$WEST" "$EAST" "$STEP" "$WORK/faixa" > "$WORK/config.json"
  osmium extract --config "$WORK/config.json" --strategy complete_ways "$WORK/estradas.osm.pbf" --overwrite
  "$TOOL" pasta "$WORK/faixa" "$OUT" "$STEP"
  lat=$(python3 -c "print(round($lat + $STEP, 6))")
done
echo "== pronto: $(wc -l < "$OUT/indice.txt") quadrados, $(du -sh "$OUT" | cut -f1)"
