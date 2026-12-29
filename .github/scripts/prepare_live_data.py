"""Datos de referencia para probar el escaneo en vivo (Augmented ICL-NUIM livingroom1, publicado por Open3D).

Descarga la trayectoria real, la profundidad simulada con ruido de sensor y las fotos, y deja:
  OUT/            carpeta con livingroom1-traj.txt, depth_noisy/, depth/ y color/ (para las pruebas del motor en la PC)
  --assets DIR    además, cuadros compactos para la prueba en el emulador: depth 160x120 uint16 (mm) y color 320x240 JPEG
Sólo se usan para medir el motor; no forman parte de la app.
"""
import argparse
import io
import shutil
import urllib.request
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

BASE = "https://github.com/isl-org/open3d_downloads/releases/download/augmented-icl-nuim/"
ap = argparse.ArgumentParser()
ap.add_argument("out")
ap.add_argument("--assets")
ap.add_argument("--first", type=int, default=1300)
ap.add_argument("--last", type=int, default=2850)
ap.add_argument("--step", type=int, default=10)
ap.add_argument("--asset-step", type=int, default=20)
a = ap.parse_args()
out = Path(a.out)
frames = set(range(a.first, a.last + 1, a.step))


def fetch(name: str) -> Path:
    p = out / ".dl" / name
    if not p.exists():
        p.parent.mkdir(parents=True, exist_ok=True)
        with urllib.request.urlopen(BASE + name, timeout=900) as r, open(p, "wb") as f:
            shutil.copyfileobj(r, f, 1 << 20)
    return p


out.mkdir(parents=True, exist_ok=True)
(out / "livingroom1-traj.txt").write_bytes(fetch("livingroom1-traj.txt").read_bytes())
for zname, sub in (("livingroom1-depth-simulated.zip", "depth_noisy"), ("livingroom1-color.zip", "color")):
    (out / sub).mkdir(exist_ok=True)
    with zipfile.ZipFile(fetch(zname)) as z:
        for m in z.namelist():
            n = m.rsplit("/", 1)[-1]
            if n[:5].isdigit() and int(n[:5]) in frames:
                (out / sub / n).write_bytes(z.read(m))
    print(sub, len(list((out / sub).iterdir())))
shutil.rmtree(out / ".dl", ignore_errors=True)

if a.assets:
    d = Path(a.assets)
    d.mkdir(parents=True, exist_ok=True)
    traj = (out / "livingroom1-traj.txt").read_text().split("\n")
    keep = sorted(f for f in frames if (f - a.first) % a.asset_step == 0)
    lines = []
    for i in keep:
        dep = np.array(Image.open(out / "depth_noisy" / f"{i:05d}.png"))
        small = dep[2::4, 2::4].astype("<u2")                       # 160x120, mm
        (d / f"{i:05d}.d16").write_bytes(small.tobytes())
        cf = next((out / "color").glob(f"{i:05d}.*"))
        Image.open(cf).convert("RGB").resize((320, 240), Image.BILINEAR).save(d / f"{i:05d}.jpg", quality=88)
        lines.append(" ".join([str(i)] + traj[i * 5 + 1:i * 5 + 5]))
    (d / "frames.txt").write_text("\n".join(lines) + "\n")
    print("assets", len(keep))
