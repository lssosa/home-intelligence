"""5. Spatial Understanding: posiciones y dimensiones de los objetos.

Niveles de información, de menor a mayor certeza (siempre se indica cuál se usó):
- "direccion": ángulo del objeto respecto del centro de la foto (geometría de la cámara).
- "profundidad_relativa": qué tan cerca está respecto de otros objetos de la misma foto.
- "posicion_3d": punto en la reconstrucción de COLMAP (unidades sin escala).
- "medidas": sólo si hay escala métrica; si no, no se informan.
"""
from __future__ import annotations

import math
from typing import Optional

import cv2
import numpy as np

DEFAULT_HFOV_DEG = 66.0  # cámara principal típica de un teléfono; se usa sólo si no llega el dato


def intrinsics(width: int, height: int, meta: dict) -> tuple[np.ndarray, str]:
    f = None
    src = ""
    ref_w = meta.get("ref_width") or width
    if meta.get("focal_length_px"):
        f = float(meta["focal_length_px"]) * width / ref_w
        src = "teléfono (focal en píxeles)"
    elif meta.get("focal_length_mm") and meta.get("sensor_width_mm"):
        f = float(meta["focal_length_mm"]) / float(meta["sensor_width_mm"]) * max(width, height)
        src = "teléfono (focal y sensor en mm)"
    if not f:
        f = (width / 2) / math.tan(math.radians(DEFAULT_HFOV_DEG / 2))
        src = f"supuesto: campo de visión horizontal de {DEFAULT_HFOV_DEG:.0f}°"
    K = np.array([[f, 0, width / 2], [0, f, height / 2], [0, 0, 1]], dtype=np.float64)
    return K, src


def bearing(bbox, K) -> dict:
    cx = (bbox[0] + bbox[2]) / 2
    cy = (bbox[1] + bbox[3]) / 2
    ax = math.degrees(math.atan2(cx - K[0, 2], K[0, 0]))
    ay = math.degrees(math.atan2(cy - K[1, 2], K[1, 1]))
    return {"horizontal_deg": round(ax, 1), "vertical_deg": round(-ay, 1)}


def relative_depth_ranks(disp: np.ndarray, masks: list[np.ndarray]) -> list[Optional[float]]:
    """Disparidad mediana dentro de cada máscara, normalizada 0..1 en la foto (1 = lo más cercano)."""
    lo, hi = np.percentile(disp, 2), np.percentile(disp, 98)
    out = []
    for m in masks:
        mm = cv2.erode(m.astype(np.uint8), np.ones((5, 5), np.uint8)) > 0
        if mm.sum() < 20:
            mm = m
        if mm.sum() == 0:
            out.append(None)
            continue
        v = float(np.median(disp[mm]))
        out.append(round(float(np.clip((v - lo) / max(1e-6, hi - lo), 0, 1)), 3))
    return out


def object_points_world(mask: np.ndarray, disp: np.ndarray, a: float, b: float, K: np.ndarray,
                        R: np.ndarray, t: np.ndarray, stride: int = 4) -> np.ndarray:
    """Proyecta a 3D (mundo de COLMAP) los píxeles de la máscara usando la profundidad alineada."""
    mm = cv2.erode(mask.astype(np.uint8), np.ones((7, 7), np.uint8)) > 0
    if mm.sum() < 30:
        mm = mask
    ys, xs = np.nonzero(mm)
    if len(xs) == 0:
        return np.zeros((0, 3))
    sel = slice(None, None, max(1, len(xs) // 4000 or 1))
    xs, ys = xs[sel], ys[sel]
    inv = a * disp[ys, xs] + b
    ok = inv > 1e-6
    xs, ys, z = xs[ok], ys[ok], 1.0 / inv[ok]
    x = (xs - K[0, 2]) / K[0, 0] * z
    y = (ys - K[1, 2]) / K[1, 1] * z
    pc = np.stack([x, y, z], 1)
    return (R.T @ (pc - t).T).T


def robust_box(points: np.ndarray, up: np.ndarray, e1: np.ndarray, e2: np.ndarray) -> Optional[dict]:
    if len(points) < 30:
        return None
    u, a, c = points @ e1, points @ e2, points @ up
    q = lambda v: (float(np.percentile(v, 10)), float(np.percentile(v, 90)))
    (u0, u1), (a0, a1), (c0, c1) = q(u), q(a), q(c)
    center = e1 * (u0 + u1) / 2 + e2 * (a0 + a1) / 2 + up * (c0 + c1) / 2
    return {"center": center, "size_e1": u1 - u0, "size_e2": a1 - a0, "size_up": c1 - c0,
            "n_points": int(len(points))}
