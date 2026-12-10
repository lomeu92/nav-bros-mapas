#!/usr/bin/env bash
# Gera os quadrados do mapa offline do nav-bros a partir de um arquivo .osm.pbf
# (ex.: o extrato do Sudeste da Geofabrik). Resultado: pasta de saída com
# um .navg por quadrado e o indice.txt que o app lê, mais os lugares (cidades,
# bairros, comércio) em l_<quadrado>.txt.gz com o índice lugares.txt.
#
# Uso: mapas/gerar.sh <entrada.osm.pbf> <saida> [passo]
#
# Memória pequena: o osmium só filtra as estradas e anexa as coordenadas às
# vias; o conversor separa as vias por quadrado (em disco) e converte um
# quadrado por vez.
set -euo pipefail
IN="$1"; OUT="$2"; STEP="${3:-0.5}"
HERE="$(cd "$(dirname "$0")" && pwd)"
TOOL="${TOOL:-$HERE/../tools/build/install/tools/bin/tools}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

HW="motorway,motorway_link,trunk,trunk_link,primary,primary_link,secondary,secondary_link,tertiary,tertiary_link,unclassified,road,residential,living_street,service,track,path,bridleway,cycleway,footway,pedestrian,steps"
echo "== filtrando estradas"
osmium tags-filter "$IN" "w/highway=$HW" -o "$WORK/estradas.osm.pbf" --overwrite
echo "== filtrando lugares"
osmium tags-filter "$IN" nw/place nw/amenity nw/shop nw/tourism nw/healthcare n/natural=peak \
  nw/waterway=waterfall n/natural=waterfall -o "$WORK/lugares.osm.pbf" --overwrite
if [ "${APAGAR_ENTRADA:-0}" = "1" ]; then rm -f "$IN"; fi
ls -lh "$WORK/estradas.osm.pbf"
free -m 2>/dev/null || true
rm -rf "$OUT"; mkdir -p "$OUT"
echo "== separando em quadrados de $STEP°"
osmium add-locations-to-ways --ignore-missing-nodes -f osm "$WORK/estradas.osm.pbf" -o - | "$TOOL" fatiar "$OUT" "$STEP"
echo "== separando os lugares"
osmium add-locations-to-ways --ignore-missing-nodes -f osm "$WORK/lugares.osm.pbf" -o - | "$TOOL" lugares "$OUT" "$STEP"
echo "== pronto: $(wc -l < "$OUT/indice.txt") quadrados, $(du -sh "$OUT" | cut -f1)"
