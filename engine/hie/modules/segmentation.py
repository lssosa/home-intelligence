"""3. Segmentation Engine.

- "grabcut": OpenCV GrabCut inicializado con la caja del detector. No usa pesos; es el valor por defecto.
- "sam2": SAM 2 (Apache-2.0 código y pesos) si está instalado el paquete `sam2` y el checkpoint
  models/sam2.1_hiera_tiny.pt. Se activa solo cuando existe; en esta versión NO se pudo probar
  porque el servidor de descarga de los pesos no era accesible desde el entorno de desarrollo.
"""
from __future__ import annotations

import cv2
import numpy as np

from .base import ModuleUnavailable, register
from ..config import settings


class GrabCutSegmenter:
    name = "grabcut"
    max_crop_side = 420

    def segment(self, img: np.ndarray, boxes: list[list[float]]) -> list[np.ndarray]:
        h, w = img.shape[:2]
        masks = []
        for b in boxes:
            x0, y0, x1, y1 = [int(round(v)) for v in b]
            bw, bh = max(2, x1 - x0), max(2, y1 - y0)
            mx, my = int(bw * 0.12) + 4, int(bh * 0.12) + 4
            cx0, cy0 = max(0, x0 - mx), max(0, y0 - my)
            cx1, cy1 = min(w, x1 + mx), min(h, y1 + my)
            crop = img[cy0:cy1, cx0:cx1]
            s = min(1.0, self.max_crop_side / max(crop.shape[:2]))
            small = cv2.resize(crop, (max(4, int(crop.shape[1] * s)), max(4, int(crop.shape[0] * s))),
                               interpolation=cv2.INTER_AREA)
            rect = (int((x0 - cx0) * s), int((y0 - cy0) * s), max(2, int(bw * s)), max(2, int(bh * s)))
            rect = (rect[0], rect[1], min(rect[2], small.shape[1] - rect[0] - 1), min(rect[3], small.shape[0] - rect[1] - 1))
            m = np.zeros(small.shape[:2], np.uint8)
            full = np.zeros((h, w), bool)
            try:
                bgd, fgd = np.zeros((1, 65), np.float64), np.zeros((1, 65), np.float64)
                cv2.grabCut(small, m, rect, bgd, fgd, 4, cv2.GC_INIT_WITH_RECT)
                fg = ((m == cv2.GC_FGD) | (m == cv2.GC_PR_FGD)).astype(np.uint8)
                fg = cv2.resize(fg, (crop.shape[1], crop.shape[0]), interpolation=cv2.INTER_NEAREST).astype(bool)
                full[cy0:cy1, cx0:cx1] = fg
                full[:y0, :] = False
                full[y1:, :] = False
                full[:, :x0] = False
                full[:, x1:] = False
            except cv2.error:
                full[y0:y1, x0:x1] = True
            if full.sum() < 0.05 * bw * bh:  # GrabCut falló: se usa la caja y se marca
                full[:] = False
                full[y0:y1, x0:x1] = True
            masks.append(full)
        return masks


class Sam2Segmenter:  # pragma: no cover - no probado en v0.1 (ver docstring del módulo)
    name = "sam2"

    def __init__(self):
        ckpt = settings.models_dir / "sam2.1_hiera_tiny.pt"
        try:
            from sam2.build_sam import build_sam2
            from sam2.sam2_image_predictor import SAM2ImagePredictor
        except Exception as e:  # noqa: BLE001
            raise ModuleUnavailable("Paquete sam2 no instalado") from e
        if not ckpt.exists():
            raise ModuleUnavailable(f"Falta {ckpt}")
        self.predictor = SAM2ImagePredictor(build_sam2("configs/sam2.1/sam2.1_hiera_t.yaml", str(ckpt), device="cpu"))

    def segment(self, img: np.ndarray, boxes: list[list[float]]) -> list[np.ndarray]:
        self.predictor.set_image(cv2.cvtColor(img, cv2.COLOR_BGR2RGB))
        out = []
        for b in boxes:
            masks, scores, _ = self.predictor.predict(box=np.array(b), multimask_output=False)
            out.append(masks[0].astype(bool))
        return out


@register("segmenter", "grabcut")
def _gc():
    return GrabCutSegmenter()


@register("segmenter", "sam2")
def _sam2():
    return Sam2Segmenter()


def make_segmenter(name: str):
    if name in ("auto", "sam2"):
        try:
            return Sam2Segmenter()
        except ModuleUnavailable:
            if name == "sam2":
                raise
    return GrabCutSegmenter()


def save_masks(masks: list[np.ndarray], shape, path) -> None:
    """PNG de 8 bits: 0 = fondo, i = objeto i (en el orden de objects.json de esa foto)."""
    lab = np.zeros(shape[:2], np.uint8)
    for i, m in enumerate(masks, start=1):
        lab[m & (lab == 0)] = min(i, 255)
    cv2.imwrite(str(path), lab)
