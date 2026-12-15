# nav-bros-mapas

Mapa offline do **nav-bros**, gerado a partir do [OpenStreetMap](https://www.openstreetmap.org)
(ruas, cidades, bairros, endereços e natureza) e da [Overture Maps](https://overturemaps.org)
(comércio e serviços: postos, farmácias, mercados, restaurantes, hospedagem...; contornos de
prédios e casas; cobertura do solo: floresta, campo, lavoura, cidade...).

O GitHub Actions (`.github/workflows/mapas.yml`) baixa o extrato do Sudeste da
[Geofabrik](https://download.geofabrik.de/south-america/brazil.html), filtra as
estradas, corta em quadrados de 0,5° e converte cada um para o formato do app
(`.navg`). Os quadrados e o `indice.txt` ficam na release **sudeste**; o app
baixa só os quadrados da área escolhida.

- Os lugares da Overture vêm do bucket público dela na AWS (`mapas/overture.py`, requer `pyarrow`)
  e são juntados aos do OpenStreetMap por `tools overture`: onde os dois têm o mesmo lugar, fica o da
  Overture (com o horário do OpenStreetMap); comércio que só o OpenStreetMap tem sai onde a Overture
  cobre bem a vizinhança (provavelmente fechou) e fica no interior.
- Prédios e casas (`mapas/predios.py` + `tools predios`, release **sudeste-predios**) e cobertura
  do solo (`mapas/cobertura.py` + `tools cobertura`, release **sudeste-cobertura**) também vêm da
  Overture, em jobs à parte.
- Roda sozinho todo dia 1º e 25 do mês, e também pela aba **Actions → Gerar mapa do Sudeste → Run workflow**.
- Para gerar no computador: `./gradlew :tools:installDist && mapas/gerar.sh sudeste.osm.pbf saida`
  (requer `osmium-tool` e JDK 17).

Dados © colaboradores do OpenStreetMap, licença [ODbL](https://opendatacommons.org/licenses/odbl/).
Lugares, prédios e cobertura do solo também da Overture Maps Foundation ([licenças](https://docs.overturemaps.org/attribution/)).
Cobertura do solo: ESA WorldCover © ESA, contém dados modificados do Copernicus Sentinel, licença
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

Relevo: Copernicus DEM GLO-30 © DLR e.V. 2010-2014 e © Airbus Defence and Space GmbH 2014-2018, fornecido no âmbito do COPERNICUS pela União Europeia e ESA.
