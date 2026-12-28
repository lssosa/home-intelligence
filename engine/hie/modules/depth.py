"""4. Depth Estimation: Depth Anything V2 Small (ONNX).

La salida es profundidad RELATIVA (disparidad afín: valores más altos = más cerca).
No es una medición: sólo se vuelve métrica si se alinea con la reconstrucción y hay una escala.
"""
from __future__ import annotations

import cv2
import numpy as np

from .base import ModuleUnavailable, register
from .. import models_catalog

MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)


class DepthAnythingV2Small:
    size = 518

    def __init__(self):
        import onnxruntime as ort
        key = "depth_anything_v2_small"
        if not models_catalog.is_available(key):
            raise ModuleUnavailable(f"Falta el modelo {key}. Correr: python -m hie.models_catalog {key}")
        self.session = ort.InferenceSession(str(models_catalog.model_path(key)), providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name
        self.info = models_catalog.CATALOG[key]

    def predict(self, img_bgr: np.ndarray) -> np.ndarray:
        """Devuelve un mapa float32 del tamaño de la imagen con disparidad relativa (>=0)."""
        h, w = img_bgr.shape[:2]
        rgb = cv2.cvtColor(img_bgr, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        x = cv2.resize(rgb, (self.size, self.size), interpolation=cv2.INTER_CUBIC)
        x = ((x - MEAN) / STD).transpose(2, 0, 1)[None].astype(np.float32)
        out = self.session.run(None, {self.input_name: x})[0]
        disp = np.asarray(out).reshape(self.size, self.size)
        disp = cv2.resize(disp, (w, h), interpolation=cv2.INTER_LINEAR)
        return np.maximum(disp, 0).astype(np.float32)


@register("depth", "depth_anything_v2_small")
def _da2s():
    return DepthAnythingV2Small()


def save_depth(disp: np.ndarray, png16_path, preview_path) -> dict:
    lo, hi = np.percentile(disp, 1), np.percentile(disp, 99)
    norm = np.clip((disp - lo) / max(1e-6, hi - lo), 0, 1)
    cv2.imwrite(str(png16_path), (norm * 65535).astype(np.uint16))
    color = cv2.applyColorMap((norm * 255).astype(np.uint8), cv2.COLORMAP_INFERNO)
    small = color if color.shape[1] <= 960 else cv2.resize(color, (960, int(color.shape[0] * 960 / color.shape[1])))
    cv2.imwrite(str(preview_path), small, [cv2.IMWRITE_JPEG_QUALITY, 85])
    return {"kind": "relative_disparity", "p1": float(lo), "p99": float(hi),
            "encoding": "PNG 16 bits, 0 = lejos, 65535 = cerca (normalizado por foto, sin unidades)"}
