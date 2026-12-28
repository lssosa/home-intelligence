"""Descarga datos públicos de prueba (Open3D / Augmented ICL-NUIM, living room sintético) y arma carpetas:
  test_images/livingroom/  -> 63 cuadros (1300..2850 cada 25) para la prueba completa del motor
  test_images/poster.jpg   -> imagen que se usa como póster en la escena virtual de la cámara del emulador
"""
import shutil
import sys
import zipfile
from pathlib import Path

import open3d as o3d

out = Path(sys.argv[1] if len(sys.argv) > 1 else "test_images")
(out / "livingroom").mkdir(parents=True, exist_ok=True)
if "--poster-only" in sys.argv:
    # liviano (3,7 MB): 5 cuadros del mismo living, con un sillón en primer plano
    s = o3d.data.SampleRedwoodRGBDImages()
    shutil.copy(s.color_paths[0], out / "poster.jpg")
    print("póster listo")
    sys.exit(0)
d = o3d.data.RedwoodIndoorLivingRoom1()
color_zip = Path(d.download_dir) / "livingroom1-color.zip"
with zipfile.ZipFile(color_zip) as z:
    for i in range(1300, 2851, 25):
        name = f"{i:05d}.jpg"
        member = next(m for m in z.namelist() if m.endswith(name))
        (out / "livingroom" / name).write_bytes(z.read(member))
shutil.copy(out / "livingroom" / "01450.jpg", out / "poster.jpg")
print("listo", len(list((out / "livingroom").glob("*.jpg"))), "fotos")
