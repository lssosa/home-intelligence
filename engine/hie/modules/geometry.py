"""Geometría sólida de la arquitectura (mallas trianguladas, listas para un motor de juegos).

Construcción (sin superficies duplicadas ni agujeros accidentales):
  cáscara = (planta ensanchada por el grosor de pared) extruida desde -losa hasta alto+losa
            MENOS (planta interior) extruida de 0 a alto
            MENOS un prisma por cada abertura (atraviesa la pared)
Las operaciones booleanas usan manifold3d (Apache-2.0), que garantiza un sólido cerrado
(watertight). Después cada cara se etiqueta (suelo, techo, pared N, columna, exterior) para poder
mostrar, texturizar y exportar cada parte por separado sin duplicar geometría.

Marco: metros, Y arriba, piso interior en Y = 0 (igual que Godot 4).
"""
from __future__ import annotations

import numpy as np

WALL_T = 0.12
SLAB_T = 0.10

# rotación que lleva la extrusión de trimesh (polígono en XY, altura en +Z) al marco Y arriba
# (x, y, z)local -> (x, z, -y)mundo ; el polígono se arma con (x, -z) de la planta
_ROT = np.array([[1, 0, 0, 0], [0, 0, 1, 0], [0, -1, 0, 0], [0, 0, 0, 1]], float)


def _extrude(poly_xz, y0: float, y1: float):
    import trimesh
    from shapely import affinity
    p = affinity.scale(poly_xz, xfact=1.0, yfact=-1.0, origin=(0, 0))
    m = trimesh.creation.extrude_polygon(p, y1 - y0)
    m.apply_transform(_ROT)
    m.apply_translation([0, y0, 0])
    return m


def _box(lo, hi):
    import trimesh
    lo, hi = np.asarray(lo, float), np.asarray(hi, float)
    m = trimesh.creation.box(extents=hi - lo)
    m.apply_translation((lo + hi) / 2)
    return m


def opening_box(o: dict, wall: dict, wall_t: float):
    ax = 0 if wall["axis"] == "x" else 2
    other = 2 if ax == 0 else 0
    inward = wall["normal"][ax]
    lo, hi = np.zeros(3), np.zeros(3)
    a, b = wall["pos"] + inward * 0.05, wall["pos"] - inward * (wall_t + 0.05)
    lo[ax], hi[ax] = min(a, b), max(a, b)
    lo[other], hi[other] = o["u_range"]
    lo[1], hi[1] = o["y_range"][0], o["y_range"][1]
    if lo[1] < 0.01:          # puerta: corta también el zócalo hasta el piso
        lo[1] = 0.0
    return lo, hi


def build(arch: dict, wall_t: float = WALL_T, slab_t: float = SLAB_T) -> dict:
    """Devuelve {'solid': malla cerrada, 'parts': {nombre: malla}, 'labels': etiqueta por cara, ...}."""
    import trimesh
    from shapely.geometry import Polygon
    poly = Polygon(arch["polygon"])
    H = float(arch["height_m"])
    outer = poly.buffer(wall_t, join_style=2)  # esquinas a inglete (rectas)
    shell = _extrude(outer, -slab_t, H + slab_t)
    hollow = _extrude(poly, 0.0, H)
    cutters = [hollow]
    walls = {w["id"]: w for w in arch["walls"]}
    for o in arch.get("openings", []):
        w = walls.get(o["wall"])
        if w is None:
            continue
        lo, hi = opening_box(o, w, wall_t)
        if hi[1] - lo[1] > 0.05:
            cutters.append(_box(lo, hi))
    solid = trimesh.boolean.difference([shell] + cutters, engine="manifold")
    cols = []
    for c in arch.get("columns", []):
        cx, _, cz = c["center"]
        sx, _, sz = c["size_m"]
        cols.append((c["id"], _box([cx - sx / 2, 0.0, cz - sz / 2], [cx + sx / 2, H, cz + sz / 2])))
    if cols:
        solid = trimesh.boolean.union([solid] + [m for _, m in cols], engine="manifold")
    labels = label_faces(solid, arch, poly, H, wall_t, cols)
    parts = {}
    for name in sorted(set(labels)):
        idx = np.where(np.array(labels) == name)[0]
        parts[name] = solid.submesh([idx], append=True)
    return {"solid": solid, "parts": parts, "labels": labels, "watertight": bool(solid.is_watertight),
            "volume_m3": round(float(solid.volume), 3), "wall_thickness_m": wall_t, "slab_thickness_m": slab_t}


def label_faces(mesh, arch, poly, H, wall_t, cols) -> list[str]:
    from shapely.geometry import Point
    C = mesh.triangles_center
    Nf = mesh.face_normals
    walls = arch["walls"]
    labels = []
    col_boxes = [(cid, m.bounds) for cid, m in cols]
    for c, n in zip(C, Nf):
        x, y, z = c
        lab = "Exterior"
        inside_xz = poly.buffer(1e-4).contains(Point(x, z))
        for cid, b in col_boxes:
            if np.all(c >= b[0] - 1e-3) and np.all(c <= b[1] + 1e-3) and inside_xz:
                lab = cid
                break
        if lab != "Exterior":
            labels.append(lab); continue
        if n[1] > 0.9 and abs(y) < 1e-3 and inside_xz:
            lab = "Suelo"
        elif n[1] < -0.9 and abs(y - H) < 1e-3 and inside_xz:
            lab = "Techo"
        else:
            # cara de una pared (interior o marco de abertura): a menos del grosor de la planta
            d = poly.exterior.distance(Point(x, z))
            if d <= wall_t + 1e-3 and -1e-3 <= y <= H + 1e-3:
                is_outer_face = abs(d - wall_t) < 1e-3 and abs(n[1]) < 0.1 and not inside_xz
                if not is_outer_face:
                    best, bd = None, 1e9
                    for w in walls:
                        a, b = np.array(w["start"])[[0, 2]], np.array(w["end"])[[0, 2]]
                        ab = b - a
                        t = float(np.clip(np.dot(np.array([x, z]) - a, ab) / max(1e-9, np.dot(ab, ab)), 0, 1))
                        dd = float(np.linalg.norm(np.array([x, z]) - (a + t * ab)))
                        if dd < bd:
                            best, bd = w, dd
                    if best is not None:
                        lab = best["id"].replace("pared", "Pared")
        labels.append(lab)
    return labels


def planar_uv(mesh, kind: str, wall: dict | None = None, bounds=None) -> np.ndarray:
    """UV en metros normalizados al rectángulo de la superficie (para las texturas proyectadas)."""
    V = mesh.vertices
    if kind in ("Suelo", "Techo"):
        (x0, z0), (x1, z1) = bounds
        u = (V[:, 0] - x0) / max(1e-6, x1 - x0)
        v = (V[:, 2] - z0) / max(1e-6, z1 - z0)
        return np.stack([u, 1 - v if kind == "Suelo" else v], 1)
    ax = 0 if wall["axis"] == "x" else 2
    other = 2 if ax == 0 else 0
    u0, u1 = wall["u_range"]
    H = wall["height_m"]
    u = (V[:, other] - u0) / max(1e-6, u1 - u0)
    # la textura se mira desde adentro: si la normal interior apunta a -eje, se invierte u
    if (wall["normal"][ax] > 0) == (ax == 0):
        u = 1 - u
    v = 1 - V[:, 1] / max(1e-6, H)
    return np.stack([u, v], 1)


def navmesh(arch: dict, obstacles_xz: list, agent_radius: float = 0.25, wall_t: float = WALL_T):
    """Superficie transitable: planta menos huellas de muebles y columnas (ensanchadas por el radio
    del personaje) más el paso por las puertas. Devuelve (malla, área)."""
    import trimesh
    from shapely.geometry import Polygon, box as sbox
    from shapely.ops import unary_union
    poly = Polygon(arch["polygon"])
    walk = poly.buffer(-agent_radius, join_style=2)
    walls = {w["id"]: w for w in arch["walls"]}
    for o in arch.get("openings", []):
        if o["kind"] not in ("puerta", "abertura") or o["y_range"][0] > 0.25:
            continue
        w = walls.get(o["wall"])
        lo, hi = opening_box(o, w, wall_t)
        u0, u1 = sorted([lo[2] if w["axis"] == "x" else lo[0], hi[2] if w["axis"] == "x" else hi[0]])
        shrink = min(agent_radius, (u1 - u0) / 2 - 0.05)
        if shrink <= 0:
            continue
        if w["axis"] == "x":
            walk = walk.union(sbox(lo[0] - agent_radius, u0 + shrink, hi[0] + agent_radius, u1 - shrink))
        else:
            walk = walk.union(sbox(u0 + shrink, lo[2] - agent_radius, u1 - shrink, hi[2] + agent_radius))
    obs = [p.buffer(agent_radius, join_style=2) for p in obstacles_xz if p is not None and not p.is_empty]
    for c in arch.get("columns", []):
        cx, _, cz = c["center"]; sx, _, sz = c["size_m"]
        obs.append(sbox(cx - sx / 2, cz - sz / 2, cx + sx / 2, cz + sz / 2).buffer(agent_radius, join_style=2))
    if obs:
        walk = walk.difference(unary_union(obs))
    if walk.is_empty:
        return None, 0.0
    geoms = list(walk.geoms) if walk.geom_type == "MultiPolygon" else [walk]
    meshes = []
    for g in geoms:
        if g.area < 0.05:
            continue
        v2, f = trimesh.creation.triangulate_polygon(g)
        v3 = np.stack([v2[:, 0], np.full(len(v2), 0.01), v2[:, 1]], 1)
        m = trimesh.Trimesh(v3, f[:, ::-1], process=True)
        if m.face_normals[:, 1].mean() < 0:
            m.invert()
        meshes.append(m)
    if not meshes:
        return None, 0.0
    m = trimesh.util.concatenate(meshes)
    return m, float(sum(g.area for g in geoms if g.area >= 0.05))
