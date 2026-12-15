#!/usr/bin/env python3
"""
Baixa os lugares da Overture Maps (https://overturemaps.org) de uma região e grava
um TSV compactado que o conversor junta aos lugares do mapa (tools overture).

Uso: mapas/overture.py <saida.tsv.gz> [oeste sul leste norte] [confiança mínima]

Colunas: categoria (hierarquia da taxonomia, separada por "/"; vazia se não tiver), confiança,
lat, lon, nome, telefone, marca. Todos os lugares com nome ou marca e confiança >= mínima;
os fechados (operating_status) ficam de fora.
Lê direto do bucket público da Overture na AWS (sem conta), a release mais nova.
Requer: pip install pyarrow
"""
import gzip
import os
import sys

import pyarrow.compute as pc
import pyarrow.dataset as ds
import pyarrow.fs as fs

BUCKET = "overturemaps-us-west-2"


def latest_release(s3):
    infos = s3.get_file_info(fs.FileSelector(BUCKET + "/release/"))
    names = sorted(i.base_name for i in infos if i.type == fs.FileType.Directory)
    if not names:
        raise SystemExit("nenhuma release da Overture encontrada")
    return names[-1]


def clean(s):
    return (s or "").replace("\t", " ").replace("\n", " ").replace("\r", " ").strip()


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    out = sys.argv[1]
    west, south, east, north = (float(v) for v in sys.argv[2:6]) if len(sys.argv) >= 6 else (-53.2, -25.4, -39.6, -14.2)
    min_conf = float(sys.argv[6]) if len(sys.argv) >= 7 else 0.7
    proxy = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")
    opts = {"anonymous": True, "region": "us-west-2"}
    if proxy:
        opts["proxy_options"] = proxy
    if os.environ.get("CA_BUNDLE"):
        opts["tls_ca_file_path"] = os.environ["CA_BUNDLE"]
    s3 = fs.S3FileSystem(**opts)
    release = latest_release(s3)
    print(f"Overture {release}: lugares entre {south},{west} e {north},{east}, confiança >= {min_conf}", flush=True)
    d = ds.dataset(f"{BUCKET}/release/{release}/theme=places/type=place/", filesystem=s3, format="parquet")
    x = pc.field(("bbox", "xmin"))
    y = pc.field(("bbox", "ymin"))
    flt = (x >= west) & (x <= east) & (y >= south) & (y <= north) & (pc.field("confidence") >= min_conf)
    cols = ["taxonomy", "confidence", "bbox", "names", "phones", "brand", "operating_status"]
    n = 0
    closed = 0
    with gzip.open(out, "wt", encoding="utf-8") as f:
        f.write(f"# overture {release}\n")
        for b in d.to_batches(columns=cols, filter=flt, batch_size=50000):
            for r in b.to_pylist():
                if r.get("operating_status") in ("permanently_closed", "temporarily_closed"):
                    closed += 1
                    continue
                # Sem categoria também entra (vira "Comércio ou serviço" no app).
                h = ((r.get("taxonomy") or {}).get("hierarchy")) or []
                name = clean(((r.get("names") or {}).get("primary")))
                brand = clean((((r.get("brand") or {}).get("names") or {}).get("primary")))
                if not name and not brand:
                    continue
                phone = clean(((r.get("phones") or [None])[0]))
                bb = r["bbox"]
                lat = (bb["ymin"] + bb["ymax"]) / 2
                lon = (bb["xmin"] + bb["xmax"]) / 2
                f.write(f"{'/'.join(h)}\t{r['confidence']:.2f}\t{lat:.6f}\t{lon:.6f}\t{name}\t{phone}\t{brand}\n")
                n += 1
    print(f"{n} lugares gravados em {out} ({closed} fechados ficaram de fora)")


if __name__ == "__main__":
    main()
