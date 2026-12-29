"""Fusión multivista de profundidad (TSDF).

Problema de la 0.1: cada foto aportaba su propia nube (profundidad monocular alineada con COLMAP)
sin comprobar si las fotos coincidían entre sí. Los bordes de los objetos generaban "puntos
voladores" y las pequeñas diferencias de escala entre fotos dejaban superficies dobles.

Acá:
1. Profundidad métrica por foto: la disparidad de Depth Anything se convierte con el ajuste
   1/z = a·d + b contra los puntos reales de COLMAP (escala de la habitación aplicada).
2. Se descartan los píxeles de bordes de profundidad (saltos bruscos: ahí nacen los puntos
   voladores).
3. Consistencia geométrica: un píxel se conserva sólo si al proyectarlo en las fotos vecinas
   coincide con lo que esas fotos ven (y no aparece "en el aire" delante de una superficie vista).
4. TSDF (Open3D, MIT): todas las profundidades filtradas se integran en un volumen y se extrae
   una malla única. Se hace dos veces: escena completa y sólo estructura (sin los píxeles de
   objetos detectados), que es la entrada del módulo de arquitectura.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Optional

import cv2
import numpy as np

# observaciones mínimas por vóxel para extraer superficie (Open3D usa 3 por defecto)
WEIGHT_MIN = 3.0


@dataclass
class View:
    id: str
    index: int
    img: np.ndarray            # BGR a resolución de fusión
    depth: np.ndarray          # metros (o unidades de la habitación), 0 = sin dato
    K: np.ndarray              # intrínsecos a resolución de fusión
    R: np.ndarray              # cámara <- habitación
    t: np.ndarray
    center: np.ndarray         # centro de la cámara en la habitación
    obj_mask: np.ndarray       # True = píxel de un objeto detectado
    point_ids: set = field(default_factory=set)
    stats: dict = field(default_factory=dict)
    depth_raw: Optional[np.ndarray] = None   # profundidad sin filtrar (pruebas de oclusión, objetos)


def fusion_size(w: int, h: int, max_side: int = 640) -> tuple[int, int, float]:
    s = min(1.0, max_side / max(w, h))
    return int(round(w * s)), int(round(h * s)), s


def make_view(idx: int, rid: str, img: np.ndarray, disp: np.ndarray, a: float, b: float,
              K_work: np.ndarray, R_cr: np.ndarray, t_cr: np.ndarray, center: np.ndarray,
              scale: float, masks: list, point_ids: set, max_side: int = 640) -> View:
    h, w = img.shape[:2]
    fw, fh, s = fusion_size(w, h, max_side)
    im = cv2.resize(img, (fw, fh), interpolation=cv2.INTER_AREA)
    d = cv2.resize(disp, (fw, fh), interpolation=cv2.INTER_LINEAR).astype(np.float64)
    inv = a * d + b
    z = np.where(inv > 1e-6, 1.0 / np.maximum(inv, 1e-6), 0.0) * scale
    K = K_work.copy().astype(np.float64)
    K[:2] *= s
    om = np.zeros((fh, fw), bool)
    for m in masks:
        if m is not None and m.any():
            om |= cv2.resize(m.astype(np.uint8), (fw, fh), interpolation=cv2.INTER_NEAREST).astype(bool)
    z = z.astype(np.float32)
    return View(id=rid, index=idx, img=im, depth=z, K=K, R=np.asarray(R_cr, float),
                t=np.asarray(t_cr, float), center=np.asarray(center, float), obj_mask=om, point_ids=point_ids,
                depth_raw=z.copy())


def depth_edges(z: np.ndarray, rel_thr: float = 0.05) -> np.ndarray:
    """Píxeles con salto de profundidad relativo grande respecto de sus vecinos (bordes)."""
    lz = np.log(np.maximum(z, 1e-6))
    gx = np.abs(cv2.Sobel(lz, cv2.CV_64F, 1, 0, ksize=3)) / 8
    gy = np.abs(cv2.Sobel(lz, cv2.CV_64F, 0, 1, ksize=3)) / 8
    e = (np.maximum(gx, gy) > rel_thr) | (z <= 0)
    return cv2.dilate(e.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool)


def backproject(v: View, step: int = 1, mask: Optional[np.ndarray] = None):
    h, w = v.depth.shape
    ys, xs = np.mgrid[0:h:step, 0:w:step]
    z = v.depth[ys, xs]
    ok = z > 0
    if mask is not None:
        ok &= mask[ys, xs]
    xs, ys, z = xs[ok], ys[ok], z[ok]
    fx, fy, cx, cy = v.K[0, 0], v.K[1, 1], v.K[0, 2], v.K[1, 2]
    pc = np.stack([(xs - cx) / fx * z, (ys - cy) / fy * z, z], 1)
    P = (pc - v.t) @ v.R          # R^T (pc - t)
    return P, xs, ys


def project(v: View, P: np.ndarray):
    pc = P @ v.R.T + v.t
    z = pc[:, 2]
    zs = np.where(z > 1e-6, z, 1e-6)
    u = pc[:, 0] / zs * v.K[0, 0] + v.K[0, 2]
    vv = pc[:, 1] / zs * v.K[1, 1] + v.K[1, 2]
    return u, vv, z


def neighbors(views: list[View], k: int = 6, min_shared: int = 25) -> dict[int, list[int]]:
    out = {}
    for i, a in enumerate(views):
        sc = []
        for j, b in enumerate(views):
            if i == j:
                continue
            n = len(a.point_ids & b.point_ids) if a.point_ids and b.point_ids else 0
            if n >= min_shared:
                sc.append((n, j))
        if not sc:  # sin ids: por cercanía de cámaras
            d = sorted((float(np.linalg.norm(a.center - b.center)), j) for j, b in enumerate(views) if j != i)
            sc = [(0, j) for _, j in d[:k]]
        out[i] = [j for _, j in sorted(sc, reverse=True)[:k]]
    return out


def filter_views(views: list[View], tol: float = 0.05, edge_thr: float = 0.05) -> None:
    """Deja en v.depth sólo los píxeles fiables (in place). Guarda estadísticas en v.stats."""
    edges = [depth_edges(v.depth, edge_thr) for v in views]
    nb = neighbors(views)
    new_depths = []
    for i, v in enumerate(views):
        valid = (v.depth > 0) & ~edges[i]
        P, xs, ys = backproject(v, 1, valid)
        support = np.zeros(len(P), np.int16)
        conflict = np.zeros(len(P), np.int16)
        for j in nb[i]:
            w = views[j]
            u, vv, z = project(w, P)
            hh, ww = w.depth.shape
            ui, vi = np.round(u).astype(int), np.round(vv).astype(int)
            inside = (z > 1e-3) & (ui >= 0) & (ui < ww) & (vi >= 0) & (vi < hh)
            zo = np.zeros(len(P))
            zo[inside] = w.depth[vi[inside], ui[inside]]
            has = inside & (zo > 0) & ~edges[j][np.clip(vi, 0, hh - 1), np.clip(ui, 0, ww - 1)]
            rel = np.zeros(len(P))
            rel[has] = (z[has] - zo[has]) / zo[has]
            support += (has & (np.abs(rel) < tol)).astype(np.int16)
            # el punto quedaría flotando delante de una superficie que la otra foto ve detrás
            conflict += (has & (rel < -2.5 * tol)).astype(np.int16)
        keep = (support >= 2) | ((support >= 1) & (conflict == 0))
        nd = np.zeros_like(v.depth)
        nd[ys[keep], xs[keep]] = v.depth[ys[keep], xs[keep]]
        new_depths.append(nd)
        v.stats = {"pixels": int(valid.sum()), "kept": int(keep.sum()),
                   "kept_fraction": round(float(keep.sum()) / max(1, int((v.depth > 0).sum())), 3),
                   "neighbors": len(nb[i])}
    for v, nd in zip(views, new_depths):
        v.depth = nd


def tsdf(views: list[View], voxel: float, trunc: float, exclude_objects: bool = False,
         depth_trunc: float = 12.0):
    """TSDF disperso (VoxelBlockGrid de Open3D: sólo reserva memoria cerca de las superficies).
    Nota: en Open3D 0.20 el ScalableTSDFVolume clásico no devuelve geometría; por eso se usa este."""
    import open3d as o3d
    import open3d.core as o3c
    dev = o3c.Device("CPU:0")
    res = 16
    # memoria: se reservan sólo los bloques que tocan las superficies vistas (antes se reservaban
    # 60.000 bloques fijos, unos 5 GB, y una PC con poca RAM se quedaba sin memoria)
    count = _estimate_blocks(views, voxel * res, trunc)
    vbg = o3d.t.geometry.VoxelBlockGrid(
        attr_names=("tsdf", "weight", "color"), attr_dtypes=(o3c.float32, o3c.float32, o3c.float32),
        attr_channels=((1), (1), (3)), voxel_size=voxel, block_resolution=res,
        block_count=int(count * 1.5) + 2000, device=dev)
    for v in views:
        d = v.depth.copy()
        if exclude_objects:
            om = cv2.dilate(v.obj_mask.astype(np.uint8), np.ones((5, 5), np.uint8)).astype(bool)
            d[om] = 0
        if not (d > 0).any():
            continue
        depth = o3d.t.geometry.Image(o3c.Tensor(np.ascontiguousarray(d.astype(np.float32))))
        color = o3d.t.geometry.Image(o3c.Tensor(np.ascontiguousarray(
            cv2.cvtColor(v.img, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0)))
        K = o3c.Tensor(np.ascontiguousarray(v.K, dtype=np.float64))
        ext = np.eye(4)
        ext[:3, :3] = v.R
        ext[:3, 3] = v.t
        E = o3c.Tensor(ext)
        blocks = vbg.compute_unique_block_coordinates(depth, K, E, 1.0, depth_trunc, trunc_voxel_multiplier=trunc / voxel)
        vbg.integrate(blocks, depth, color, K, K, E, 1.0, depth_trunc, trunc_voxel_multiplier=trunc / voxel)
    return vbg


def _estimate_blocks(views, block: float, trunc: float) -> int:
    keys = set()
    for v in views:
        P, _, _ = backproject(v, 4)
        if len(P) == 0:
            continue
        for off in (-trunc, 0.0, trunc):
            d = P - v.center
            d /= np.maximum(np.linalg.norm(d, axis=1, keepdims=True), 1e-9)
            q = np.floor((P + d * off) / block).astype(np.int64)
            keys.update(map(tuple, np.unique(q, axis=0)))
    return max(1000, len(keys))


def clean_mesh(mesh, min_fraction: float = 0.002):
    """Quita islas chicas de la malla TSDF (geometría flotante)."""
    import open3d as o3d  # noqa: F401
    if len(mesh.triangles) == 0:
        return mesh, 0
    labels, counts, _ = mesh.cluster_connected_triangles()
    labels, counts = np.asarray(labels), np.asarray(counts)
    small = counts[labels] < max(30, min_fraction * len(labels))
    removed = int((counts < max(30, min_fraction * len(labels))).sum())
    mesh.remove_triangles_by_mask(small)
    mesh.remove_unreferenced_vertices()
    return mesh, removed


def run(views: list[View], metric: bool, extent: float) -> dict:
    """Filtra y fusiona. Devuelve mallas y nubes de Open3D más estadísticas."""
    filter_views(views)
    # una foto mal ubicada por COLMAP casi no coincide con sus vecinas: se deja afuera de la fusión
    excluded = [v.id for v in views if v.stats.get("kept_fraction", 1) < 0.2]
    for v in views:
        if v.id in excluded:
            v.depth = np.zeros_like(v.depth)
    voxel = 0.02 if metric else extent / 300
    trunc = 4 * voxel
    vol_all = tsdf(views, voxel, trunc, exclude_objects=False)
    # una superficie tiene que verse en al menos 3 fotos (con 1 o 2 entra demasiado ruido; las paredes
    # vistas pocas veces se recuperan después con la profundidad de las fotos, ver architecture.py)
    mesh = vol_all.extract_triangle_mesh(weight_threshold=WEIGHT_MIN).to_legacy()
    mesh, islands = clean_mesh(mesh)
    mesh.compute_vertex_normals()
    full_pc = vol_all.extract_point_cloud(weight_threshold=WEIGHT_MIN).to_legacy()
    del vol_all
    vol_struct = tsdf(views, voxel, trunc, exclude_objects=True)
    struct_pc = vol_struct.extract_point_cloud(weight_threshold=WEIGHT_MIN).to_legacy()
    del vol_struct
    if len(struct_pc.points) and not struct_pc.has_normals():
        import open3d as o3d
        struct_pc.estimate_normals(o3d.geometry.KDTreeSearchParamHybrid(radius=4 * voxel, max_nn=30))
    kept = [v.stats.get("kept_fraction", 0) for v in views]
    return {"mesh": mesh, "structure_cloud": struct_pc, "cloud": full_pc, "voxel": voxel,
            "stats": {"views": len(views), "voxel_m" if metric else "voxel": voxel,
                      "mesh_triangles": int(len(mesh.triangles)), "islands_removed": islands,
                      "kept_fraction_median": round(float(np.median(kept)), 3) if kept else None,
                      "excluded_views": excluded}}
