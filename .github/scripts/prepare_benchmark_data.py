"""Descarga lo necesario para la prueba de referencia (tests/benchmark/bench_livingroom.py):
modelo exacto del living (livingroom.ply), trayectoria real de la cámara y profundidad real de
los 63 cuadros usados en la prueba. Fuente: Augmented ICL-NUIM publicado por Open3D en GitHub.
Uso: python prepare_benchmark_data.py CARPETA_SALIDA
"""
import io
import sys
import urllib.request
import zipfile
from pathlib import Path

BASE = "https://github.com/isl-org/open3d_downloads/releases/download/augmented-icl-nuim/"
out = Path(sys.argv[1] if len(sys.argv) > 1 else "bench_data")
(out / "depth").mkdir(parents=True, exist_ok=True)


def get(name: str) -> bytes:
    with urllib.request.urlopen(BASE + name, timeout=600) as r:
        return r.read()


(out / "livingroom1-traj.txt").write_bytes(get("livingroom1-traj.txt"))
with zipfile.ZipFile(io.BytesIO(get("livingroom.ply.zip"))) as z:
    member = next(m for m in z.namelist() if m.endswith(".ply"))
    (out / "livingroom.ply").write_bytes(z.read(member))
frames = {f"{i:05d}.png" for i in range(1300, 2851, 25)}
with zipfile.ZipFile(io.BytesIO(get("livingroom1-depth-clean.zip"))) as z:
    for m in z.namelist():
        name = m.rsplit("/", 1)[-1]
        if name in frames:
            (out / "depth" / name).write_bytes(z.read(m))
print("listo:", len(list((out / "depth").glob("*.png"))), "mapas de profundidad de referencia")
