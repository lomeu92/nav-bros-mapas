#!/usr/bin/env python3
"""
Baixa os contornos de prédios e casas da Overture Maps (Google Open Buildings,
Microsoft e OpenStreetMap) de uma região e grava, por quadrado do mapa, um arquivo
bruto que o conversor transforma no formato do app (tools predios).

Uso: mapas/predios.py <pasta-saida> [oeste sul leste norte] [passo]

Arquivo bruto p_<sul>_<oeste>.raw: int32 little-endian; por prédio, a quantidade de
vértices e depois lat, lon de cada um em 0,00001 grau (sem repetir o primeiro no fim).
Contornos simplificados (~0,5 m) e sem vértices repetidos; menos de 3 vértices, fora.
Requer: pip install pyarrow shapely numpy
"""
import os
import sys
import time

import numpy as np
import pyarrow.compute as pc
import pyarrow.dataset as ds
import pyarrow.fs as fs
import shapely

BUCKET = "overturemaps-us-west-2"
UNIT = 1e5  # 1 / 0,00001 grau


def latest_release(s3):
    infos = s3.get_file_info(fs.FileSelector(BUCKET + "/release/"))
    names = sorted(i.base_name for i in infos if i.type == fs.FileType.Directory)
    if not names:
        raise SystemExit("nenhuma release da Overture encontrada")
    return names[-1]


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    out = sys.argv[1]
    west, south, east, north = (float(v) for v in sys.argv[2:6]) if len(sys.argv) >= 6 else (-53.2, -25.4, -39.6, -14.2)
    step = float(sys.argv[6]) if len(sys.argv) >= 7 else 0.5
    side = int(round(step * UNIT))
    os.makedirs(out, exist_ok=True)
    proxy = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")
    opts = {"anonymous": True, "region": "us-west-2"}
    if proxy:
        opts["proxy_options"] = proxy
    if os.environ.get("CA_BUNDLE"):
        opts["tls_ca_file_path"] = os.environ["CA_BUNDLE"]
    s3 = fs.S3FileSystem(**opts)
    release = latest_release(s3)
    print(f"Overture {release}: prédios entre {south},{west} e {north},{east}", flush=True)
    d = ds.dataset(f"{BUCKET}/release/{release}/theme=buildings/type=building/", filesystem=s3, format="parquet")
    x = pc.field(("bbox", "xmin"))
    y = pc.field(("bbox", "ymin"))
    flt = (x >= west) & (x <= east) & (y >= south) & (y <= north) & (pc.field("is_underground") != True)
    t0 = time.time()
    total = 0
    dropped = 0
    for batch in d.to_batches(columns=["geometry"], filter=flt, batch_size=200_000):
        g = shapely.from_wkb(batch.column(0).to_numpy(zero_copy_only=False))
        # Multipolígono: fica a maior parte.
        multi = shapely.get_type_id(g) == 6
        if multi.any():
            parts = g[multi]
            g[multi] = [max(shapely.get_parts(p), key=shapely.area) for p in parts]
        g = shapely.simplify(g, 0.000005)
        ring = shapely.get_exterior_ring(g)
        coords, idx = shapely.get_coordinates(ring, return_index=True)
        if len(idx) == 0:
            continue
        lat = np.round(coords[:, 1] * UNIT).astype(np.int64)
        lon = np.round(coords[:, 0] * UNIT).astype(np.int64)
        # Fora o último vértice de cada anel (repete o primeiro) e os repetidos em seguida.
        last = np.ones(len(idx), bool)
        last[:-1] = idx[1:] != idx[:-1]
        same = np.zeros(len(idx), bool)
        same[1:] = (idx[1:] == idx[:-1]) & (lat[1:] == lat[:-1]) & (lon[1:] == lon[:-1])
        keep = ~last & ~same
        lat, lon, idx = lat[keep], lon[keep], idx[keep]
        n_per = np.bincount(idx, minlength=len(g))
        good = n_per >= 3
        dropped += int((~good & (n_per > 0)).sum())
        sel = good[idx]
        lat, lon, idx = lat[sel], lon[sel], idx[sel]
        if len(idx) == 0:
            continue
        # Renumera os prédios que ficaram (0..B-1, na ordem).
        ids, idx = np.unique(idx, return_inverse=True)
        n = np.bincount(idx).astype(np.int64)
        first = np.concatenate(([0], np.cumsum(n)[:-1]))
        # Registro de cada prédio: n, lat0, lon0, lat1, lon1...
        size = 1 + 2 * n
        start = np.concatenate(([0], np.cumsum(size)[:-1]))
        flat = np.empty(int(size.sum()), np.int32)
        flat[start] = n
        k = np.arange(len(idx)) - first[idx]
        pos = start[idx] + 1 + 2 * k
        flat[pos] = lat
        flat[pos + 1] = lon
        # Quadrado de cada prédio (pelo primeiro vértice).
        ts = np.floor_divide(lat[first], side)
        tw = np.floor_divide(lon[first], side)
        owner = np.repeat(np.arange(len(n)), size)
        key = ts * 100_000 + tw
        for kk in np.unique(key):
            s_, w_ = divmod(int(kk), 100_000)
            if w_ > 50_000:  # divmod de negativos
                s_ += 1
                w_ -= 100_000
            name = f"p_{s_ * step}_{w_ * step}.raw"
            mask = (key == kk)[owner]
            with open(os.path.join(out, name), "ab") as f:
                f.write(flat[mask].astype("<i4").tobytes())
        total += len(n)
        if total and total % 2_000_000 < len(n):
            print(f"  {total} prédios ({time.time() - t0:.0f} s)", flush=True)
    print(f"{total} prédios gravados em {out} ({dropped} pequenos demais), {time.time() - t0:.0f} s")


if __name__ == "__main__":
    main()
