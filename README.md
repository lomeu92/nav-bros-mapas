# nav-bros-mapas

Mapa offline do **nav-bros**, gerado a partir do [OpenStreetMap](https://www.openstreetmap.org).

O GitHub Actions (`.github/workflows/mapas.yml`) baixa o extrato do Sudeste da
[Geofabrik](https://download.geofabrik.de/south-america/brazil.html), filtra as
estradas, corta em quadrados de 0,5° e converte cada um para o formato do app
(`.navg`). Os quadrados e o `indice.txt` ficam na release **sudeste**; o app
baixa só os quadrados da área escolhida.

- Roda sozinho todo dia 1º do mês, e também pela aba **Actions → Gerar mapa do Sudeste → Run workflow**.
- Para gerar no computador: `./gradlew :tools:installDist && mapas/gerar.sh sudeste.osm.pbf saida`
  (requer `osmium-tool` e JDK 17).

Dados © colaboradores do OpenStreetMap, licença [ODbL](https://opendatacommons.org/licenses/odbl/).
