#!/usr/bin/env python3
"""Gera a configuração do osmium extract para uma faixa de quadrados.

Uso: quadrados.py <sul> <oeste> <leste> <passo> <pasta> > config.json
Cria um extract por quadrado da faixa [sul, sul+passo] x [oeste, leste],
com arquivo <pasta>/<sul>_<oeste>.osm (XML, que o conversor do app lê).
"""
import json
import sys

south, west, east, step = (float(x) for x in sys.argv[1:5])
folder = sys.argv[5]
extracts = []
lon = west
while lon < east - 1e-9:
    name = f"{round(south, 6)}_{round(lon, 6)}"
    extracts.append({
        "output": f"{name}.osm",
        "output_format": "osm",
        "bbox": [lon, south, lon + step, south + step],
    })
    lon += step
print(json.dumps({"directory": folder, "extracts": extracts}, indent=1))
