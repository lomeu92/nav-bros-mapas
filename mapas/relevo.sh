#!/usr/bin/env bash
# Gera o relevo sombreado de cada quadrado do mapa a partir do modelo de
# altitude Copernicus GLO-30 (aberto, na AWS). Para cada quadrado da lista
# de estradas sai uma imagem cinza r_<quadrado>.jpg (alinhada em latitude e
# longitude, como o mapa do app) e uma linha no relevo.txt.
#
# Uso: mapas/relevo.sh <indice.txt das estradas> <saida> [pixels por quadrado]
#
# Dados: Copernicus DEM GLO-30 © DLR e.V. 2010-2014 e © Airbus Defence and
# Space GmbH 2014-2018, fornecido no âmbito do COPERNICUS pela União Europeia e ESA.
set -euo pipefail
INDEX="$1"; OUT="$2"; N="${3:-2048}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$OUT" "$WORK/dem"

# Células de 1° que cobrem os quadrados (com uma folga para a borda).
python3 - "$INDEX" > "$WORK/celulas.txt" <<'EOF'
import math, sys
cells = set()
for line in open(sys.argv[1]):
    p = line.strip().split(';')
    if len(p) < 2: continue
    s, w, n, e = map(float, p[0].split(','))
    for lat in range(math.floor(s - 0.01), math.floor(n + 0.01) + 1):
        for lon in range(math.floor(w - 0.01), math.floor(e + 0.01) + 1):
            cells.add((lat, lon))
for lat, lon in sorted(cells):
    ns = ('N' if lat >= 0 else 'S') + '%02d' % abs(lat)
    ew = ('E' if lon >= 0 else 'W') + '%03d' % abs(lon)
    print(f"{ns}_00_{ew}")
EOF
echo "== baixando $(wc -l < "$WORK/celulas.txt") células de altitude"
while read -r c; do
  name="Copernicus_DSM_COG_10_${c}_00_DEM"
  # Células só de mar não existem (404): ficam com altitude 0.
  curl -sf --retry 4 -o "$WORK/dem/$c.tif" "https://copernicus-dem-30m.s3.amazonaws.com/$name/$name.tif" || rm -f "$WORK/dem/$c.tif"
done < "$WORK/celulas.txt"
ls "$WORK/dem" | wc -l
gdalbuildvrt -q -vrtnodata 0 -hidenodata "$WORK/todas.vrt" "$WORK"/dem/*.tif

echo "== sombreando os quadrados ($N px)"
: > "$OUT/relevo.txt"
while IFS=';' read -r bbox file _rest; do
  [ -n "$bbox" ] || continue
  IFS=',' read -r s w n e <<< "$bbox"
  name="${file%.navg}"
  # 2 pixels de folga para o sombreado não falhar na borda; depois recorta.
  te="$(python3 -c "p=($n-$s)/$N; print($w-2*p, $s-2*p, $e+2*p, $n+2*p)")"
  gdalwarp -q -overwrite -te $te -ts $((N + 4)) $((N + 4)) -r average "$WORK/todas.vrt" "$WORK/t.tif"
  gdaldem hillshade -q "$WORK/t.tif" "$WORK/hs.tif" -s 111120 -z 1.5 -compute_edges
  gdal_translate -q -srcwin 2 2 "$N" "$N" -of JPEG -co QUALITY=75 "$WORK/hs.tif" "$OUT/r_$name.jpg"
  rm -f "$OUT/r_$name.jpg.aux.xml"
  echo "$bbox;r_$name.jpg;$(stat -c %s "$OUT/r_$name.jpg")" >> "$OUT/relevo.txt"
done < "$INDEX"
echo "== pronto: $(wc -l < "$OUT/relevo.txt") imagens, $(du -ch "$OUT"/r_*.jpg | tail -1 | cut -f1)"
