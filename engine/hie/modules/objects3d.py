"""Reconstrucción híbrida de objetos (muebles).

1. Detectar (detector) -> 2. clasificar -> 3. asociar entre fotos -> 4. medir -> 5. orientar ->
6. elegir modelo de la biblioteca -> 7. ajustar escala y posición -> 8. color estimado.

Los puntos 3D de cada detección salen de la profundidad alineada dentro de su máscara (erosionada
para no tomar el fondo). Con varias fotos se juntan todos los puntos del mismo objeto.
Medidas: rectángulo de área mínima de la huella en planta (orientación) y percentiles de altura.
Regularización: el giro se ajusta a las paredes si está a menos de 12° (los muebles suelen estar
alineados); el frente se orienta hacia el lado contrario a la pared más cercana. Los objetos que
apoyan en el piso se bajan al piso; si una medida sale fuera de lo razonable para la clase se
corrige con el rango típico y queda marcada como "ajustada".
"""
from __future__ import annotations

import math
from typing import Optional

import cv2
import numpy as np

# familias de clases que el detector suele confundir entre sí
FAMILY = {
    "couch": "asiento", "chair": "asiento", "bench": "asiento", "bed": "cama_asiento",
    "dining table": "mesa", "desk": "mesa", "coffee table": "mesa",
    "tv": "pantalla", "laptop": "pantalla", "monitor": "pantalla",
    "potted plant": "planta", "vase": "recipiente", "bowl": "recipiente", "cup": "recipiente",
    "refrigerator": "electro", "oven": "electro", "microwave": "electro",
    "cabinet": "guardado", "wardrobe": "guardado", "shelf": "guardado", "nightstand": "guardado",
    "lamp": "lampara",
}
SAME_FAMILY_MERGE = {("asiento", "cama_asiento"), ("cama_asiento", "asiento")}

# rangos razonables (m): ancho (lado largo), alto, profundidad (lado corto)
SIZE_RANGE = {
    "couch": ((1.2, 3.4), (0.6, 1.1), (0.7, 1.2)),
    "chair": ((0.38, 0.9), (0.7, 1.2), (0.38, 0.95)),
    "bench": ((0.8, 2.2), (0.35, 0.9), (0.3, 0.6)),
    "bed": ((1.4, 2.3), (0.35, 1.2), (0.8, 2.2)),
    "dining table": ((0.6, 2.6), (0.35, 0.85), (0.5, 1.4)),
    "desk": ((0.8, 2.0), (0.65, 0.85), (0.45, 0.9)),
    "tv": ((0.5, 2.2), (0.3, 1.3), (0.03, 0.4)),
    "potted plant": ((0.15, 1.2), (0.2, 2.2), (0.15, 1.2)),
    "refrigerator": ((0.5, 1.0), (1.2, 2.1), (0.55, 0.85)),
    "lamp": ((0.2, 0.6), (0.3, 2.0), (0.2, 0.6)),
    "cabinet": ((0.4, 2.6), (0.4, 2.4), (0.3, 0.7)),
    "wardrobe": ((0.6, 3.0), (1.6, 2.6), (0.45, 0.75)),
}
FLOOR_CLASSES = {"couch", "chair", "bench", "bed", "dining table", "desk", "potted plant", "refrigerator",
                 "oven", "toilet", "cabinet", "wardrobe", "lamp", "sink"}
FRONT_CLASSES = {"couch", "chair", "bench", "bed", "tv", "cabinet", "wardrobe", "desk", "refrigerator", "oven"}


def detection_points(mask: np.ndarray, depth: np.ndarray, K: np.ndarray, R: np.ndarray, t: np.ndarray,
                     max_pts: int = 3000) -> np.ndarray:
    """Puntos 3D (habitación) de una detección: máscara erosionada, sin bordes de profundidad."""
    h, w = depth.shape
    if mask.shape != depth.shape:
        mask = cv2.resize(mask.astype(np.uint8), (w, h), interpolation=cv2.INTER_NEAREST).astype(bool)
    k = max(3, int(round(min(h, w) / 90)) | 1)
    mm = cv2.erode(mask.astype(np.uint8), np.ones((k, k), np.uint8)) > 0
    if mm.sum() < 25:
        mm = mask
    lz = np.log(np.maximum(depth, 1e-6))
    g = np.maximum(np.abs(cv2.Sobel(lz, cv2.CV_64F, 1, 0, ksize=3)), np.abs(cv2.Sobel(lz, cv2.CV_64F, 0, 1, ksize=3))) / 8
    mm &= (g < 0.05) & (depth > 0)
    ys, xs = np.nonzero(mm)
    if len(xs) == 0:
        return np.zeros((0, 3))
    if len(xs) > max_pts:
        sel = np.random.default_rng(0).choice(len(xs), max_pts, replace=False)
        xs, ys = xs[sel], ys[sel]
    z = depth[ys, xs].astype(np.float64)
    pc = np.stack([(xs - K[0, 2]) / K[0, 0] * z, (ys - K[1, 2]) / K[1, 1] * z, z], 1)
    P = (pc - t) @ R
    # el objeto es el grupo de puntos más cercano a la cámara dentro de la máscara: se recorta el fondo
    med = np.median(z)
    keep = np.abs(z - med) < max(0.35, 0.35 * med)
    return P[keep]


def box_of(P: np.ndarray) -> Optional[dict]:
    if len(P) < 20:
        return None
    lo = np.percentile(P, 5, axis=0); hi = np.percentile(P, 95, axis=0)
    return {"min": lo, "max": hi, "center": (lo + hi) / 2, "n": int(len(P))}


def iou3d(a, b) -> float:
    lo = np.maximum(a["min"], b["min"]); hi = np.minimum(a["max"], b["max"])
    inter = float(np.prod(np.clip(hi - lo, 0, None)))
    va = float(np.prod(np.clip(a["max"] - a["min"], 1e-6, None)))
    vb = float(np.prod(np.clip(b["max"] - b["min"], 1e-6, None)))
    return inter / (va + vb - inter + 1e-12)


def inside(c, b, pad=0.0) -> bool:
    return bool(np.all(c >= b["min"] - pad) and np.all(c <= b["max"] + pad))


def footprint_obb(P: np.ndarray):
    """Rectángulo de área mínima de la huella (x, z). Devuelve centro, (lado largo, lado corto), giro."""
    xz = P[:, [0, 2]].astype(np.float32)
    if len(xz) < 5:
        return None
    lo, hi = np.percentile(xz, 3, 0), np.percentile(xz, 97, 0)
    xz = xz[np.all((xz >= lo) & (xz <= hi), 1)]
    (cx, cz), (w, d), ang = cv2.minAreaRect(xz)
    yaw = math.radians(ang)   # dirección del lado "w"
    if d > w:
        w, d = d, w
        yaw += math.pi / 2
    return np.array([cx, cz]), (float(w), float(d)), yaw


def snap_yaw(yaw: float, tol_deg: float = 12.0) -> tuple[float, bool]:
    q = round(yaw / (math.pi / 2)) * (math.pi / 2)
    if abs(math.degrees(yaw - q)) <= tol_deg:
        return q, True
    return yaw, False


def footprint_poly(P: np.ndarray):
    """Huella orientada (shapely) de una nube de puntos en planta."""
    from shapely.geometry import Polygon
    fo = footprint_obb(P) if len(P) >= 20 else None
    if fo is None:
        return None
    c, (w, d), yaw = fo
    ca, sa = math.cos(yaw), math.sin(yaw)
    ax1, ax2 = np.array([ca, sa]) * w / 2, np.array([-sa, ca]) * d / 2
    return Polygon([c - ax1 - ax2, c + ax1 - ax2, c + ax1 + ax2, c - ax1 + ax2]).buffer(0)


def _same_object(a, b, dets) -> bool:
    fa = {FAMILY.get(dets[k]["class"], dets[k]["class"]) for k in a["members"]}
    fb = {FAMILY.get(dets[k]["class"], dets[k]["class"]) for k in b["members"]}
    compatible = bool(fa & fb) or any((x, y) in SAME_FAMILY_MERGE for x in fa for y in fb)
    if not compatible or a["box"] is None or b["box"] is None:
        return False
    # separación vertical entre las dos cajas (negativa = se solapan)
    gap = max(a["box"]["min"][1], b["box"]["min"][1]) - min(a["box"]["max"][1], b["box"]["max"][1])
    if gap > 0.15:
        return False
    pa, pb = a.get("fp"), b.get("fp")
    if pa is not None and pb is not None and pa.area > 1e-4 and pb.area > 1e-4:
        inter = pa.intersection(pb).area
        # una huella casi dentro de la otra (un extremo del sofá detectado como silla) o mucha superposición
        return inter / min(pa.area, pb.area) >= 0.5 or inter / max(pa.area, pb.area) >= 0.3
    return gap <= 0 and iou3d(a["box"], b["box"]) >= 0.2


def fuse_groups(groups: list[list[int]], dets: list[dict], det_pts: list[np.ndarray]) -> list[dict]:
    """Junta los puntos de cada grupo y une grupos que resultan ser el mismo objeto en 3D
    (misma familia de clase y huellas en planta superpuestas)."""
    objs = []
    for g in groups:
        pts = [det_pts[k] for k in g if len(det_pts[k])]
        P = np.concatenate(pts) if pts else np.zeros((0, 3))
        objs.append({"members": list(g), "points": P, "box": box_of(P), "fp": footprint_poly(P), "merged_from": 1})
    changed = True
    while changed:
        changed = False
        # primero los más grandes absorben a los chicos
        order = sorted(range(len(objs)), key=lambda i: -(objs[i]["fp"].area if objs[i]["fp"] is not None else 0))
        for ii, i in enumerate(order):
            for j in order[ii + 1:]:
                a, b = objs[i], objs[j]
                if _same_object(a, b, dets):
                    P = np.concatenate([a["points"], b["points"]])
                    objs[i] = {"members": a["members"] + b["members"], "points": P, "box": box_of(P),
                               "fp": footprint_poly(P), "merged_from": a["merged_from"] + b["merged_from"]}
                    objs.pop(j)
                    changed = True
                    break
            if changed:
                break
    return objs


def decide_class(members: list[int], dets: list[dict], size_wh: Optional[tuple]) -> str:
    votes: dict[str, float] = {}
    for k in members:
        votes[dets[k]["class"]] = votes.get(dets[k]["class"], 0.0) + dets[k]["confidence"]
    cls = max(votes, key=votes.get)
    if size_wh and cls in ("chair", "couch", "bench", "bed"):
        w, h = size_wh
        if cls == "chair" and w > 1.3 and votes.get("couch"):
            cls = "couch"
        if cls == "bed" and h > 0.75 and votes.get("couch"):
            cls = "couch"
    return cls


def nearest_wall(c_xz: np.ndarray, walls: list[dict]) -> tuple[Optional[dict], float]:
    best, bd = None, 1e9
    for w in walls:
        a, b = np.array(w["start"])[[0, 2]], np.array(w["end"])[[0, 2]]
        ab = b - a
        t = float(np.clip(np.dot(c_xz - a, ab) / max(1e-9, np.dot(ab, ab)), 0, 1))
        d = float(np.linalg.norm(c_xz - (a + t * ab)))
        if d < bd:
            best, bd = w, d
    return best, bd


def build_object(o: dict, dets: list[dict], walls: list[dict], room_center: np.ndarray,
                 floor_y: float = 0.0, poly=None) -> dict:
    """Medidas, orientación y apoyo de un objeto fusionado."""
    P = o["points"]
    res = {"position_m": None, "size_m": None, "yaw_deg": None, "size_source": None, "notes": []}
    if len(P) < 20:
        res["class"] = decide_class(o["members"], dets, None)
        return res
    fo = footprint_obb(P)
    y_lo, y_hi = float(np.percentile(P[:, 1], 3)), float(np.percentile(P[:, 1], 97))
    c_xz, (w, d), yaw = fo
    h = max(0.02, y_hi - y_lo)
    cls = decide_class(o["members"], dets, (w, h))
    yaw, snapped = snap_yaw(yaw)
    # frente: contrario a la pared más cercana (si está cerca), si no hacia el centro de la habitación
    front = None
    if cls in FRONT_CLASSES:
        long_dir = np.array([math.cos(yaw), math.sin(yaw)])
        n1 = np.array([-long_dir[1], long_dir[0]])
        wall, dist = nearest_wall(c_xz, walls) if walls else (None, 1e9)
        if wall is not None and dist < max(0.9, d):
            wn = np.array(wall["normal"])[[0, 2]]
            front = n1 if np.dot(n1, wn) > 0 else -n1
            res["notes"].append(f"frente opuesto a {wall['id']}")
        else:
            to_c = room_center - c_xz
            front = n1 if np.dot(n1, to_c) > 0 else -n1
            res["notes"].append("frente hacia el centro de la habitación (inferido)")
    # el modelo procedural mira hacia +Z local: giro para que +Z local apunte al frente
    if front is not None:
        yaw_model = math.atan2(front[0], front[1])
    else:
        yaw_model = -yaw  # sólo alinea el lado largo con X local
    adjusted = []
    rng = SIZE_RANGE.get(cls)
    if rng:
        w2 = float(np.clip(w, *rng[0])); h2 = float(np.clip(h, *rng[1])); d2 = float(np.clip(d, *rng[2]))
        if abs(w2 - w) > 0.05: adjusted.append("ancho")
        if abs(h2 - h) > 0.05: adjusted.append("alto")
        if abs(d2 - d) > 0.05: adjusted.append("profundidad")
        w, h, d = w2, h2, d2
    bottom = y_lo
    if cls in FLOOR_CLASSES and y_lo - floor_y < 0.35:
        h = h + (y_lo - floor_y) if cls not in ("tv",) else h
        bottom = floor_y
        res["notes"].append("apoyado en el piso")
    if rng and cls in FLOOR_CLASSES:
        h = float(np.clip(h, *rng[1]))
    # no atravesar paredes: se empuja hacia adentro si la huella sale del polígono
    if poly is not None:
        from shapely.geometry import Point
        from shapely import affinity
        from shapely.geometry import box as sbox
        fp = affinity.rotate(sbox(-w / 2, -d / 2, w / 2, d / 2), yaw, origin=(0, 0), use_radians=True)
        fp = affinity.translate(fp, c_xz[0], c_xz[1])
        if not poly.contains(fp):
            inner = poly.buffer(-0.01)
            outside = fp.difference(inner)
            if not outside.is_empty:
                # desplazamiento mínimo: hacia el punto más cercano del interior
                pc = np.array(outside.centroid.coords[0])
                nearest = inner.exterior.interpolate(inner.exterior.project(Point(*pc)))
                shift = np.array(nearest.coords[0]) - pc
                if np.linalg.norm(shift) < 0.6:
                    c_xz = c_xz + shift * 1.2
                    res["notes"].append("corrido para no atravesar la pared")
    res.update({
        "class": cls,
        "position_m": [round(float(c_xz[0]), 3), round(float(bottom), 3), round(float(c_xz[1]), 3)],
        "size_m": [round(w, 2), round(h, 2), round(d, 2)],
        "yaw_deg": round(math.degrees(yaw_model), 1),
        "yaw_rad": float(yaw_model),
        "front": [round(float(front[0]), 3), 0.0, round(float(front[1]), 3)] if front is not None else None,
        "orientation": "alineada con las paredes" if snapped else "medida (no alineada)",
        "size_source": "medida en la nube" + (f" (ajustado: {', '.join(adjusted)})" if adjusted else ""),
        "points": int(len(P)),
    })
    return res
