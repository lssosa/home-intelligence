"""6. Multi-View Association: identifica el mismo objeto en fotos diferentes.

Dos evidencias, ambas reales:
1. Geométrica 2D: puntos ORB emparejados entre las dos fotos (filtrados con RANSAC) que caen
   dentro de las dos cajas de la misma clase.
2. Geométrica 3D: si hay reconstrucción, la distancia entre los centros 3D estimados.
"""
from __future__ import annotations

from typing import Optional

import cv2
import numpy as np

from .capture_validator import _geometric_inliers


class UnionFind:
    def __init__(self, n):
        self.p = list(range(n))

    def find(self, i):
        while self.p[i] != i:
            self.p[i] = self.p[self.p[i]]
            i = self.p[i]
        return i

    def union(self, a, b):
        self.p[self.find(a)] = self.find(b)


def _inside(pt, box, pad=0.0):
    x, y = pt
    w, h = box[2] - box[0], box[3] - box[1]
    return box[0] - pad * w <= x <= box[2] + pad * w and box[1] - pad * h <= y <= box[3] + pad * h


def _warp_box(box, H):
    pts = np.float32([[box[0], box[1]], [box[2], box[1]], [box[2], box[3]], [box[0], box[3]]]).reshape(-1, 1, 2)
    w = cv2.perspectiveTransform(pts, H).reshape(-1, 2)
    return [float(w[:, 0].min()), float(w[:, 1].min()), float(w[:, 0].max()), float(w[:, 1].max())]


def _iou(a, b) -> float:
    ix = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    iy = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return inter / union if union > 0 else 0.0


def match_pairs(images: list[np.ndarray], max_pairs: int = 400):
    """Devuelve, para cada par de fotos con correspondencias, la lista de puntos (pa, pb) inliers."""
    orb = cv2.ORB_create(nfeatures=3000)
    feats = []
    for im in images:
        g = cv2.cvtColor(im, cv2.COLOR_BGR2GRAY)
        feats.append(orb.detectAndCompute(g, None))
    bf = cv2.BFMatcher(cv2.NORM_HAMMING)
    out = {}
    n = len(images)
    pairs = [(i, j) for i in range(n) for j in range(i + 1, n)][:max_pairs]
    for i, j in pairs:
        (ka, da), (kb, db) = feats[i], feats[j]
        if da is None or db is None or len(ka) < 8 or len(kb) < 8:
            continue
        raw = bf.knnMatch(da, db, k=2)
        good = [m for m, *r in raw if r and m.distance < 0.75 * r[0].distance]
        if len(good) < 12:
            continue
        pa = np.float32([ka[m.queryIdx].pt for m in good])
        pb = np.float32([kb[m.trainIdx].pt for m in good])
        keep = _geometric_inliers(pa, pb)
        if keep.sum() >= 12:
            H, _ = cv2.findHomography(pa[keep], pb[keep], cv2.RANSAC, 4.0)
            out[(i, j)] = (pa[keep], pb[keep], H)
    return out


def associate(detections: list[dict], images: list[np.ndarray], centers3d: Optional[list] = None,
              dist_threshold: Optional[float] = None, min_shared: int = 6) -> list[list[int]]:
    """detections: lista plana con 'image_index', 'class', 'bbox'. Devuelve grupos de índices."""
    uf = UnionFind(len(detections))
    by_img: dict[int, list[int]] = {}
    for k, d in enumerate(detections):
        by_img.setdefault(d["image_index"], []).append(k)
    evidence = {}
    for (i, j), (pa, pb, H) in match_pairs(images).items():
        for a in by_img.get(i, []):
            for b in by_img.get(j, []):
                da, db = detections[a], detections[b]
                if da["class"] != db["class"]:
                    continue
                shared = sum(1 for p, q in zip(pa, pb) if _inside(p, da["bbox"]) and _inside(q, db["bbox"]))
                if shared >= min_shared:
                    evidence[(a, b)] = ("puntos compartidos", shared)
                elif H is not None and len(pa) >= 30:
                    # objetos chicos con pocos puntos: se proyecta la caja con la homografía del par
                    iou = _iou(_warp_box(da["bbox"], H), db["bbox"])
                    if iou >= 0.5:
                        evidence[(a, b)] = ("caja proyectada", iou)
    if centers3d is not None and dist_threshold:
        for a in range(len(detections)):
            for b in range(a + 1, len(detections)):
                da, db = detections[a], detections[b]
                if da["image_index"] == db["image_index"] or da["class"] != db["class"]:
                    continue
                ca, cb = centers3d[a], centers3d[b]
                if ca is not None and cb is not None and np.linalg.norm(np.array(ca) - np.array(cb)) < dist_threshold:
                    evidence.setdefault((a, b), ("cercanía 3D", float(np.linalg.norm(np.array(ca) - np.array(cb)))))
    # No unir dos detecciones de la misma foto (serían objetos distintos).
    groups_imgs: dict[int, set] = {k: {detections[k]["image_index"]} for k in range(len(detections))}
    for (a, b), _ in sorted(evidence.items(), key=lambda kv: -(kv[1][1] if kv[1][0] == "puntos compartidos" else 0)):
        ra, rb = uf.find(a), uf.find(b)
        if ra == rb or groups_imgs[ra] & groups_imgs[rb]:
            continue
        uf.union(a, b)
        groups_imgs[uf.find(a)] = groups_imgs[ra] | groups_imgs[rb]
    groups: dict[int, list[int]] = {}
    for k in range(len(detections)):
        groups.setdefault(uf.find(k), []).append(k)
    return list(groups.values())
