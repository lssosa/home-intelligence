"""1. Capture Validator: evaluación real de cada foto y del solapamiento entre fotos.

- Nitidez: varianza del laplaciano sobre la imagen en escala de grises a 1000 px de ancho.
- Iluminación: brillo medio y porcentaje de píxeles quemados o negros.
- Solapamiento: puntos ORB emparejados entre fotos consecutivas, filtrados con RANSAC.
- Cobertura: si el teléfono manda el rumbo (yaw), se calcula qué sectores de 30° se cubrieron.
"""
from __future__ import annotations

import math
from typing import Optional

import cv2
import numpy as np

SHARPNESS_MIN = 60.0      # por debajo: borrosa
DARK_MEAN = 55.0          # brillo medio por debajo: oscura
BRIGHT_MEAN = 205.0       # brillo medio por encima: sobreexpuesta
CLIP_FRACTION = 0.18      # fracción de píxeles quemados o negros tolerada
OVERLAP_MIN = 0.20        # solapamiento mínimo recomendado entre fotos vecinas


def _gray_small(img: np.ndarray, width: int = 1000) -> np.ndarray:
    g = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY) if img.ndim == 3 else img
    h, w = g.shape[:2]
    if w > width:
        g = cv2.resize(g, (width, int(h * width / w)), interpolation=cv2.INTER_AREA)
    return g


def assess_image(img: np.ndarray) -> dict:
    g = _gray_small(img)
    sharp = float(cv2.Laplacian(g, cv2.CV_64F).var())
    mean = float(g.mean())
    dark = float((g < 16).mean())
    bright = float((g > 245).mean())
    issues = []
    if sharp < SHARPNESS_MIN:
        issues.append("borrosa")
    if mean < DARK_MEAN or dark > CLIP_FRACTION:
        issues.append("oscura")
    if mean > BRIGHT_MEAN or bright > CLIP_FRACTION:
        issues.append("sobreexpuesta")
    return {
        "sharpness": round(sharp, 1),
        "brightness": round(mean, 1),
        "dark_fraction": round(dark, 3),
        "bright_fraction": round(bright, 3),
        "issues": issues,
        "ok": not issues,
        "recommend_retake": bool(issues),
    }


_orb = None


def _features(img: np.ndarray):
    global _orb
    if _orb is None:
        _orb = cv2.ORB_create(nfeatures=2000)
    g = _gray_small(img, 960)
    kp, des = _orb.detectAndCompute(g, None)
    return kp, des, g.shape


def _geometric_inliers(pa: np.ndarray, pb: np.ndarray) -> np.ndarray:
    """Máscara de correspondencias coherentes: la mayor entre matriz fundamental (con desplazamiento)
    y homografía (giro en el lugar o fotos casi iguales, donde la fundamental degenera)."""
    best = np.zeros(len(pa), bool)
    _, mf = cv2.findFundamentalMat(pa, pb, cv2.FM_RANSAC, 2.0, 0.99)
    if mf is not None and len(mf) == len(pa):
        best = mf.ravel().astype(bool)
    _, mh = cv2.findHomography(pa, pb, cv2.RANSAC, 4.0)
    if mh is not None and mh.ravel().astype(bool).sum() > best.sum():
        best = mh.ravel().astype(bool)
    return best


def pair_overlap(img_a: np.ndarray, img_b: np.ndarray, feats_a=None, feats_b=None) -> dict:
    """Estima el solapamiento entre dos fotos con emparejamiento ORB + RANSAC (matriz fundamental)."""
    kp_a, des_a, _ = feats_a or _features(img_a)
    kp_b, des_b, _ = feats_b or _features(img_b)
    if des_a is None or des_b is None or len(kp_a) < 8 or len(kp_b) < 8:
        return {"matches": 0, "inliers": 0, "overlap": 0.0}
    bf = cv2.BFMatcher(cv2.NORM_HAMMING)
    raw = bf.knnMatch(des_a, des_b, k=2)
    good = [m for m, *rest in raw if rest and m.distance < 0.75 * rest[0].distance]
    if len(good) < 8:
        return {"matches": len(good), "inliers": 0, "overlap": 0.0}
    pa = np.float32([kp_a[m.queryIdx].pt for m in good])
    pb = np.float32([kp_b[m.trainIdx].pt for m in good])
    inl = int(_geometric_inliers(pa, pb).sum())
    overlap = inl / max(1, min(len(kp_a), len(kp_b)))
    return {"matches": len(good), "inliers": inl, "overlap": round(float(min(1.0, overlap * 2.5)), 3)}


def yaw_coverage(yaws: list[Optional[float]], sector_deg: int = 30) -> Optional[dict]:
    vals = [y for y in yaws if y is not None and not math.isnan(y)]
    if not vals:
        return None
    n = 360 // sector_deg
    covered = set()
    for y in vals:
        # una foto de teléfono abarca ~65° en horizontal: marca los sectores dentro de ±30°
        for d in range(-30, 31, 10):
            covered.add(int(((y + d) % 360) // sector_deg))
    return {
        "sectors_total": n,
        "sectors_covered": len(covered),
        "coverage": round(len(covered) / n, 3),
        "missing_sectors_deg": [s * sector_deg for s in range(n) if s not in covered],
        "source": "sensores de orientación del teléfono (supone que el usuario no se desplazó)",
    }


def assess_sequence(images: list[np.ndarray], yaws: list[Optional[float]]) -> dict:
    per = [assess_image(im) for im in images]
    feats = [_features(im) for im in images]
    pairs = []
    for i in range(len(images) - 1):
        o = pair_overlap(images[i], images[i + 1], feats[i], feats[i + 1])
        o.update({"a": i, "b": i + 1, "ok": o["overlap"] >= OVERLAP_MIN})
        pairs.append(o)
    recs = []
    for i, q in enumerate(per):
        if q["issues"]:
            recs.append({"image_index": i, "action": "repetir", "reason": ", ".join(q["issues"])})
    for p in pairs:
        if not p["ok"]:
            recs.append({"image_index": p["b"], "action": "agregar foto intermedia",
                         "reason": f"poco solapamiento con la foto anterior ({p['overlap']:.0%})"})
    return {"images": per, "pairs": pairs, "coverage": yaw_coverage(yaws), "recommendations": recs}
