#!/usr/bin/env python3
"""
Baixa a cobertura do solo da Overture Maps (land_cover: floresta, arbustos, campo,
lavoura, solo exposto, área construída, brejo e mangue, de imagens de satélite de 10 m)
de uma região e grava, por quadrado do mapa, um arquivo bruto que o conversor transforma
no formato de áreas do app (tools cobertura).

Uso: mapas/cobertura.py <pasta-saida> [oeste sul leste norte] [passo]

Arquivo bruto c_<sul>_<oeste>.raw: int32 little-endian; por área, o código do tipo
(AreaKind), a quantidade de anéis e, de cada anel, a quantidade de vértices e depois
lat, lon de cada um em milionésimos de grau (sem repetir o primeiro no fim). O primeiro
anel é o contorno; os outros, buracos. Simplificado (~30 m), cortado no quadrado e sem
manchas menores que 3 ha (nem buracos menores que isso).
Requer: pip install pyarrow shapely numpy
"""
import math
import os
import sys
import time
from collections import defaultdict

import numpy as np
import pyarrow.compute as pc
import pyarrow.dataset as ds
import pyarrow.fs as fs
import shapely

BUCKET = "overturemaps-us-west-2"
# Códigos de AreaKind (core/Areas.kt).
KINDS = {"forest": 12, "shrub": 13, "grass": 14, "crop": 15, "barren": 16, "urban": 17, "wetland": 18, "mangrove": 19}
TOLERANCE = 0.0003  # grau (~30 m)
MIN_HA = 3.0


def latest_release(s3):
    infos = s3.get_file_info(fs.FileSelector(BUCKET + "/release/"))
    names = sorted(i.base_name for i in infos if i.type == fs.FileType.Directory)
    if not names:
        raise SystemExit("nenhuma release da Overture encontrada")
    return names[-1]


def ring_ints(ring):
    c = np.asarray(ring.coords)[:-1]  # sem repetir o primeiro
    if len(c) < 3:
        return None
    lat = np.round(c[:, 1] * 1e6).astype(np.int64)
    lon = np.round(c[:, 0] * 1e6).astype(np.int64)
    out = np.empty(1 + 2 * len(c), np.int64)
    out[0] = len(c)
    out[1::2] = lat
    out[2::2] = lon
    return out


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    out = sys.argv[1]
    west, south, east, north = (float(v) for v in sys.argv[2:6]) if len(sys.argv) >= 6 else (-53.2, -25.4, -39.6, -14.2)
    step = float(sys.argv[6]) if len(sys.argv) >= 7 else 0.5
    os.makedirs(out, exist_ok=True)
    proxy = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")
    opts = {"anonymous": True, "region": "us-west-2"}
    if proxy:
        opts["proxy_options"] = proxy
    if os.environ.get("CA_BUNDLE"):
        opts["tls_ca_file_path"] = os.environ["CA_BUNDLE"]
    s3 = fs.S3FileSystem(**opts)
    release = latest_release(s3)
    print(f"Overture {release}: cobertura do solo entre {south},{west} e {north},{east}", flush=True)
    d = ds.dataset(f"{BUCKET}/release/{release}/theme=base/type=land_cover/", filesystem=s3, format="parquet")
    flt = ((pc.field(("bbox", "xmax")) >= west) & (pc.field(("bbox", "xmin")) <= east)
           & (pc.field(("bbox", "ymax")) >= south) & (pc.field(("bbox", "ymin")) <= north)
           # Só o nível detalhado (o outro é o resumo para o mapa do mundo).
           & (pc.field(("cartography", "min_zoom")) >= 8))
    t0 = time.time()
    total = 0
    counts = defaultdict(int)
    for batch in d.to_batches(columns=["subtype", "geometry"], filter=flt, batch_size=50_000):
        kinds = [KINDS.get(k) for k in batch.column(0).to_pylist()]
        g = shapely.from_wkb(batch.column(1).to_numpy(zero_copy_only=False))
        g = shapely.simplify(g, TOLERANCE)
        bounds = shapely.bounds(g)
        pending = defaultdict(list)
        for i, geom in enumerate(g):
            k = kinds[i]
            if k is None or geom is None or geom.is_empty:
                continue
            x0, y0, x1, y1 = bounds[i]
            if x1 < west or x0 > east or y1 < south or y0 > north:
                continue
            for ts in range(math.floor(y0 / step), math.floor(y1 / step) + 1):
                for tw in range(math.floor(x0 / step), math.floor(x1 / step) + 1):
                    s, w = ts * step, tw * step
                    inside = x0 >= w and x1 <= w + step and y0 >= s and y1 <= s + step
                    part = geom if inside else shapely.clip_by_rect(geom, w, s, w + step, s + step)
                    if part.is_empty:
                        continue
                    min_deg2 = MIN_HA * 1e4 / (111_320.0 ** 2 * math.cos(math.radians(s + step / 2)))
                    for poly in shapely.get_parts(part):
                        if poly.geom_type != "Polygon" or poly.area < min_deg2:
                            continue
                        rings = [ring_ints(poly.exterior)]
                        rings += [ring_ints(r) for r in poly.interiors if shapely.Polygon(r).area >= min_deg2]
                        rings = [r for r in rings if r is not None]
                        if not rings or rings[0][0] < 3:
                            continue
                        rec = np.concatenate([np.array([k, len(rings)], np.int64)] + rings)
                        pending[f"c_{ts * step}_{tw * step}.raw"].append(rec.astype("<i4").tobytes())
                        counts[k] += 1
                        total += 1
        for name, recs in pending.items():
            with open(os.path.join(out, name), "ab") as f:
                f.write(b"".join(recs))
        print(f"  {total} áreas ({time.time() - t0:.0f} s)", flush=True)
    names = {v: k for k, v in KINDS.items()}
    print(f"{total} áreas gravadas em {out}, {time.time() - t0:.0f} s: "
          + ", ".join(f"{names[k]} {n}" for k, n in sorted(counts.items())))


if __name__ == "__main__":
    main()
