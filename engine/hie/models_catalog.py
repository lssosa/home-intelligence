"""Catálogo de modelos descargables, con licencia de código y de pesos por separado.

Sólo se listan modelos cuya licencia de código Y de pesos permite uso comercial.
Los archivos se bajan de las publicaciones oficiales en GitHub y se verifica el SHA-256.
"""
from __future__ import annotations

import hashlib
import shutil
import sys
import urllib.request
from dataclasses import dataclass
from pathlib import Path

from .config import settings


@dataclass(frozen=True)
class ModelFile:
    key: str
    filename: str
    url: str
    sha256: str
    size_mb: float
    module: str
    code_license: str
    weights_license: str
    source: str
    notes: str = ""


CATALOG: dict[str, ModelFile] = {
    "yolox_m": ModelFile(
        key="yolox_m",
        filename="yolox_m.onnx",
        url="https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_m.onnx",
        sha256="21ff6cfdeb53b013bac2249599e55f00bff3cfdfdab37ed7a4620818c1d15b3f",
        size_mb=96.6,
        module="visual_recognition",
        code_license="Apache-2.0 (Megvii-BaseDetection/YOLOX)",
        weights_license="Apache-2.0 (publicados en la release oficial 0.1.1rc0 del mismo repositorio)",
        source="https://github.com/Megvii-BaseDetection/YOLOX",
        notes="Detector COCO de 80 clases. Elegido en lugar de Ultralytics YOLO, que es AGPL-3.0.",
    ),
    "yolox_s": ModelFile(
        key="yolox_s",
        filename="yolox_s.onnx",
        url="https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_s.onnx",
        sha256="c5c2d13e59ae883e6af3b45daea64af4833a4951c92d116ec270d9ddbe998063",
        size_mb=34.2,
        module="visual_recognition",
        code_license="Apache-2.0 (Megvii-BaseDetection/YOLOX)",
        weights_license="Apache-2.0 (release oficial 0.1.1rc0)",
        source="https://github.com/Megvii-BaseDetection/YOLOX",
        notes="Versión más liviana y rápida, menos precisa.",
    ),
    "depth_anything_v2_small": ModelFile(
        key="depth_anything_v2_small",
        filename="depth_anything_v2_vits.onnx",
        url="https://github.com/fabio-sim/Depth-Anything-ONNX/releases/download/v2.0.0/depth_anything_v2_vits.onnx",
        sha256="d2b11a11c1d4a12b47608fa65a17ee9a4c605b55ee1730c8e3b526304f2562be",
        size_mb=94.8,
        module="depth_estimation",
        code_license="Apache-2.0 (DepthAnything/Depth-Anything-V2 y fabio-sim/Depth-Anything-ONNX)",
        weights_license="Apache-2.0 sólo para la variante Small (Base/Large/Giant son CC-BY-NC-4.0 y NO se usan)",
        source="https://github.com/DepthAnything/Depth-Anything-V2",
        notes="Exportación ONNX de los pesos Small oficiales. Da profundidad relativa, no métrica.",
    ),
}


def model_path(key: str) -> Path:
    return settings.models_dir / CATALOG[key].filename


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def is_available(key: str) -> bool:
    return model_path(key).exists()


def download(key: str, force: bool = False) -> Path:
    m = CATALOG[key]
    dst = model_path(key)
    if dst.exists() and not force:
        return dst
    tmp = dst.with_suffix(".part")
    print(f"Descargando {m.filename} ({m.size_mb:.0f} MB) desde {m.url}", flush=True)
    with urllib.request.urlopen(m.url) as r, open(tmp, "wb") as f:  # noqa: S310 (URL fija del catálogo)
        shutil.copyfileobj(r, f, length=1 << 20)
    digest = sha256_of(tmp)
    if digest != m.sha256:
        tmp.unlink(missing_ok=True)
        raise RuntimeError(f"SHA-256 inesperado para {m.filename}: {digest}")
    tmp.replace(dst)
    return dst


if __name__ == "__main__":
    keys = sys.argv[1:] or ["yolox_m", "depth_anything_v2_small"]
    for k in keys:
        p = download(k)
        print(f"OK {k}: {p}")
