"""Architectural Reconstruction Engine: estructura de la habitación a partir de la nube fusionada.

Entrada (marco de la habitación, Y arriba, X/Z alineados con las paredes):
- nube de ESTRUCTURA con normales (TSDF sin los píxeles de objetos detectados);
- vistas con profundidad filtrada y poses (para el "espacio libre" y para ver a través de aberturas);
- cajas 3D de los objetos (para no confundir un mueble con una columna);
- medidas y aberturas cargadas en el teléfono (sólo como apoyo, nunca como medición).

Métodos (todos geométricos, sin modelos entrenados):
- Planos horizontales: histogramas de altura de puntos con normal vertical -> piso y techo.
- Manhattan World: el marco ya está alineado con la orientación dominante de las paredes; las
  paredes candidatas son planos verticales perpendiculares a X o a Z (histograma 1D por eje y
  por sentido de la normal), con filtro de altura (un mueble no llega al techo).
- Distribución (room layout): descomposición en celdas por las líneas de pared candidatas y
  relleno desde las cámaras; se cruza el borde entre dos celdas sólo si casi no hay pared
  observada en ese borde y la celda vecina tiene piso observado o espacio libre (rayos de cámara).
  Resultado: polígono rectilíneo (rectangular, en L, en U...).
- Cobertura de cada pared: fracción de su superficie con puntos observados -> "medida" o
  "estimada". Una pared nunca fotografiada queda estimada y marcada.
- Aberturas: zonas de la pared por donde las cámaras ven puntos más allá de la pared y donde no
  hay superficie observada -> puerta, abertura de paso o ventana según su forma y altura.
- Columnas: celdas interiores con superficie vertical del piso al techo que no son muebles.
- Esquinas: vértices del polígono (90° o 270°).

Limitaciones: paredes no perpendiculares (no Manhattan), techos inclinados y escaleras no se
reconstruyen todavía; se informan como limitaciones en docs/LIMITATIONS.md.
"""
from __future__ import annotations

from typing import Optional

import cv2
import numpy as np

BEYOND_M = 0.45  # los rayos que cruzan una pared y terminan al menos esto detrás marcan una abertura
AX = {"x": 0, "z": 2}


def _peaks_1d(v: np.ndarray, w: Optional[np.ndarray], lo: float, hi: float, bin_m: float,
              min_count: float, smooth: int = 3) -> list[tuple[float, float]]:
    if len(v) == 0 or hi <= lo:
        return []
    nb = max(3, int(np.ceil((hi - lo) / bin_m)))
    h, e = np.histogram(v, bins=nb, range=(lo, hi), weights=w)
    if smooth > 1:
        h = np.convolve(h, np.ones(smooth) / smooth, mode="same")
    out = []
    for i in range(nb):
        if h[i] < min_count:
            continue
        a, b = max(0, i - 3), min(nb, i + 4)
        if h[i] == h[a:b].max() and (i == 0 or h[i] > h[i - 1] or h[i] >= h[min(nb - 1, i + 1)]):
            out.append((float((e[i] + e[i + 1]) / 2), float(h[i])))
    # quitar picos repetidos (mesetas)
    ded = []
    for p in out:
        if ded and abs(p[0] - ded[-1][0]) < 2.5 * bin_m:
            if p[1] > ded[-1][1]:
                ded[-1] = p
            continue
        ded.append(p)
    return ded


# ---------------------------------------------------------------- piso y techo
def floor_ceiling(P: np.ndarray, N: np.ndarray, cam_y: np.ndarray, declared_h: Optional[float]) -> dict:
    up = N[:, 1] > 0.9
    down = N[:, 1] < -0.9
    lo, hi = float(np.percentile(P[:, 1], 0.2)) - 0.2, float(np.percentile(P[:, 1], 99.8)) + 0.2
    out = {}
    cmin = float(np.min(cam_y)) if len(cam_y) else hi
    cmax = float(np.max(cam_y)) if len(cam_y) else lo
    fpk = [p for p in _peaks_1d(P[up, 1], None, lo, hi, 0.01, max(150, 0.02 * up.sum())) if p[0] < cmin - 0.3]
    if fpk:
        best = max(fpk, key=lambda p: p[1])
        # alfombras: si hay otro pico apenas más abajo con bastante apoyo, ese es el piso
        lower = [p for p in fpk if best[0] - 0.06 <= p[0] < best[0] - 0.005 and p[1] > 0.3 * best[1]]
        if lower:
            best = min(lower, key=lambda p: p[0])
        out["floor"] = {"y": best[0], "status": "medido", "support": int(best[1])}
    else:
        out["floor"] = {"y": float(np.percentile(P[:, 1], 1)), "status": "estimado",
                        "note": "no se vio un piso continuo; se usa el punto más bajo observado"}
    fy = out["floor"]["y"]
    cpk = [p for p in _peaks_1d(P[down, 1], None, lo, hi, 0.01, max(150, 0.02 * max(1, down.sum())))
           if p[0] > cmax + 0.1]
    if cpk:
        best = max(cpk, key=lambda p: p[1])
        out["ceiling"] = {"y": best[0], "status": "medido", "support": int(best[1])}
    elif declared_h:
        out["ceiling"] = {"y": fy + declared_h, "status": "estimado",
                          "note": "techo no observado: se usa la altura cargada en el teléfono"}
    else:
        out["ceiling"] = {"y": fy + 2.5, "status": "estimado",
                          "note": "techo no observado y sin altura cargada: valor típico de 2,50 m (no medido)"}
    out["height"] = out["ceiling"]["y"] - fy
    return out


# ---------------------------------------------------------------- paredes candidatas
def wall_candidates(P: np.ndarray, N: np.ndarray, H: float, bin_m: float = 0.02) -> list[dict]:
    """Planos verticales perpendiculares a X o Z con apoyo suficiente y altura de pared."""
    cands = []
    mid = (P[:, 1] > 0.05) & (P[:, 1] < H - 0.05)
    for name, ax in AX.items():
        other = 2 if ax == 0 else 0
        for sign in (1, -1):
            sel = mid & (N[:, ax] * sign > 0.85)
            if sel.sum() < 50:
                continue
            v = P[sel, ax]
            lo, hi = float(v.min()) - 0.05, float(v.max()) + 0.05
            for pos, cnt in _peaks_1d(v, None, lo, hi, bin_m, max(60, 0.01 * sel.sum())):
                near = sel & (np.abs(P[:, ax] - pos) < 0.06)
                q = P[near]
                if len(q) < 60:
                    continue
                yr = (float(np.percentile(q[:, 1], 3)), float(np.percentile(q[:, 1], 97)))
                ur = (float(np.percentile(q[:, other], 1)), float(np.percentile(q[:, other], 99)))
                tall = (yr[1] - yr[0]) >= 0.55 * H or yr[1] > H - 0.35
                if not tall:
                    continue  # frente de un mueble, no una pared
                cands.append({"axis": name, "sign": sign, "pos": float(np.median(q[:, ax])),
                              "support": int(len(q)), "u_range": ur, "y_range": yr})
    return cands


def _merge_lines(vals: list[tuple[float, float]], tol: float) -> list[float]:
    vals = sorted(vals)
    out = []
    for v, w in vals:
        if out and v - out[-1][0] / out[-1][1] < tol:
            out[-1] = (out[-1][0] + v * w, out[-1][1] + w)
        else:
            out.append((v * w, w))
    return [a / b for a, b in out]


# ---------------------------------------------------------------- espacio libre (rayos)
def free_space_grid(views, x0, z0, nx, nz, res, floor_y, H, step=8, max_rays=400000):
    """Celdas de planta atravesadas por rayos de cámara (espacio libre observado)."""
    free = np.zeros((nz, nx), np.int32)
    rays = []
    for v in views:
        h, w = v.depth.shape
        ys, xs = np.mgrid[0:h:step, 0:w:step]
        z = v.depth[ys, xs]
        ok = z > 0
        if not ok.any():
            continue
        xs, ys, z = xs[ok], ys[ok], z[ok]
        pc = np.stack([(xs - v.K[0, 2]) / v.K[0, 0] * z, (ys - v.K[1, 2]) / v.K[1, 1] * z, z], 1)
        P = (pc - v.t) @ v.R
        inside_h = (P[:, 1] > floor_y + 0.05) & (P[:, 1] < floor_y + H - 0.05)
        P = P[inside_h]
        rays.append((np.repeat(v.center[None], len(P), 0), P))
    if not rays:
        return free
    C = np.concatenate([r[0] for r in rays])
    E = np.concatenate([r[1] for r in rays])
    if len(C) > max_rays:
        idx = np.random.default_rng(0).choice(len(C), max_rays, replace=False)
        C, E = C[idx], E[idx]
    d = E - C
    L = np.linalg.norm(d[:, [0, 2]], axis=1)
    nsteps = np.maximum(1, (L / res).astype(int))
    for chunk in range(0, len(C), 20000):
        sl = slice(chunk, chunk + 20000)
        m = int(nsteps[sl].max())
        tt = np.linspace(0, 1, m + 1)[None, :]
        # se detiene 15 cm antes de la superficie
        stop = np.clip(1 - 0.15 / np.maximum(L[sl], 1e-6), 0, 1)[:, None]
        tt = tt * stop
        px = C[sl, 0:1] + d[sl, 0:1] * tt
        pz = C[sl, 2:3] + d[sl, 2:3] * tt
        ix = ((px - x0) / res).astype(int).ravel()
        iz = ((pz - z0) / res).astype(int).ravel()
        ok = (ix >= 0) & (ix < nx) & (iz >= 0) & (iz < nz)
        np.add.at(free, (iz[ok], ix[ok]), 1)
    return free


# ---------------------------------------------------------------- distribución
def layout(P, N, views, floor_y, H, cands, cams_xz, obj_boxes, res=0.05, replace=None):
    xs = _merge_lines([(c["pos"], c["support"]) for c in cands if c["axis"] == "x"], 0.10)
    zs = _merge_lines([(c["pos"], c["support"]) for c in cands if c["axis"] == "z"], 0.10)
    # límites de seguridad: extensión de la nube (si una pared nunca se vio)
    est_lines = {"x": [], "z": []}
    notes = []
    side = {}
    for name, arr in (("x", xs), ("z", zs)):
        ax = AX[name]
        lo, hi = float(np.percentile(P[:, ax], 0.5)), float(np.percentile(P[:, ax], 99.5))
        side[name] = [True, True]  # [mínimo observado, máximo observado]
        if not arr or arr[0] > lo + 0.15:
            arr.insert(0, lo); est_lines[name].append(lo); side[name][0] = False
        if arr[-1] < hi - 0.15:
            arr.append(hi); est_lines[name].append(hi); side[name][1] = False
    # reemplazos pedidos por reconstruct() (pared ubicada con la medida cargada)
    force_band = {}
    for name, arr in (("x", xs), ("z", zs)):
        for old, new in (replace or {}).get(name, []):
            if old in arr:
                arr.remove(old)
            if old in est_lines[name]:
                est_lines[name].remove(old)
            arr.append(new); est_lines[name].append(new)
            force_band[name] = (min(old, new), max(old, new))
    xs, zs = sorted(xs), sorted(zs)
    x0, x1, z0, z1 = xs[0] - 0.3, xs[-1] + 0.3, zs[0] - 0.3, zs[-1] + 0.3
    nx, nz = int((x1 - x0) / res) + 1, int((z1 - z0) / res) + 1
    # pruebas en grilla fina
    floor_pts = P[(N[:, 1] > 0.8) & (np.abs(P[:, 1] - floor_y) < 0.06)]
    fl = np.zeros((nz, nx), bool)
    if len(floor_pts):
        ix = ((floor_pts[:, 0] - x0) / res).astype(int).clip(0, nx - 1)
        iz = ((floor_pts[:, 2] - z0) / res).astype(int).clip(0, nz - 1)
        fl[iz, ix] = True
    free = free_space_grid(views, x0, z0, nx, nz, res, floor_y, H) > 2
    # bajo los muebles no se ve el piso: cuenta como interior
    under = np.zeros((nz, nx), bool)
    for b in obj_boxes:
        lo, hi = b["min"], b["max"]
        a0, a1 = int((lo[0] - x0) / res), int((hi[0] - x0) / res)
        c0, c1 = int((lo[2] - z0) / res), int((hi[2] - z0) / res)
        under[max(0, c0):max(0, c1 + 1), max(0, a0):max(0, a1 + 1)] = True
    inside_ev = fl | free | under
    # pared observada (para los bordes entre celdas): puntos verticales en banda de altura
    vert = (np.abs(N[:, 1]) < 0.3) & (P[:, 1] > floor_y + 0.1) & (P[:, 1] < floor_y + H - 0.1)
    V = P[vert]

    def cell_ev(i, j):
        for name, (lo_b, hi_b) in force_band.items():
            lo_c, hi_c = (xs[i], xs[i + 1]) if name == "x" else (zs[j], zs[j + 1])
            if lo_c >= lo_b - 1e-6 and hi_c <= hi_b + 1e-6:
                return 1.0   # franja agregada por la medida cargada
        a0, a1 = int((xs[i] - x0) / res), int((xs[i + 1] - x0) / res)
        c0, c1 = int((zs[j] - z0) / res), int((zs[j + 1] - z0) / res)
        blk = inside_ev[c0:c1, a0:a1]
        return float(blk.mean()) if blk.size else 0.0

    def force_cell(i, j):
        for name, (lo_b, hi_b) in force_band.items():
            lo_c, hi_c = (xs[i], xs[i + 1]) if name == "x" else (zs[j], zs[j + 1])
            if lo_c >= lo_b - 1e-6 and hi_c <= hi_b + 1e-6:
                return True
        return False

    def edge_wall(axis, pos, a, b):
        """Fracción de la franja (a..b) x altura cubierta por pared observada en el plano axis=pos."""
        ax = AX[axis]; other = 2 if ax == 0 else 0
        q = V[np.abs(V[:, ax] - pos) < 0.08]
        q = q[(q[:, other] >= a) & (q[:, other] <= b)]
        if len(q) == 0:
            return 0.0
        nu = max(1, int((b - a) / 0.1)); nh = max(1, int(H / 0.1))
        g = np.zeros((nh, nu), bool)
        iu = ((q[:, other] - a) / 0.1).astype(int).clip(0, nu - 1)
        iy = ((q[:, 1] - floor_y) / 0.1).astype(int).clip(0, nh - 1)
        g[iy, iu] = True
        return float(g.mean())

    ni, nj = len(xs) - 1, len(zs) - 1
    ev = np.array([[cell_ev(i, j) for j in range(nj)] for i in range(ni)])
    # techo visto en cada celda: lo que se ve por una ventana (un balcón, la calle) no tiene el techo de
    # la habitación a la misma altura; una parte de la habitación en L sí
    cpts = P[(N[:, 1] < -0.85) & (np.abs(P[:, 1] - (floor_y + H)) < 0.08)]

    def ceil_cover(i, j, r=0.1):
        q = cpts[(cpts[:, 0] >= xs[i]) & (cpts[:, 0] < xs[i + 1]) & (cpts[:, 2] >= zs[j]) & (cpts[:, 2] < zs[j + 1])]
        nu, nv = max(1, int((xs[i + 1] - xs[i]) / r)), max(1, int((zs[j + 1] - zs[j]) / r))
        g = np.zeros((nu, nv), bool)
        if len(q):
            g[((q[:, 0] - xs[i]) / r).astype(int).clip(0, nu - 1), ((q[:, 2] - zs[j]) / r).astype(int).clip(0, nv - 1)] = True
        return float(g.mean())
    cc = np.array([[ceil_cover(i, j) for j in range(nj)] for i in range(ni)])
    inside = np.zeros((ni, nj), bool)
    seeds = []
    for c in cams_xz:
        i = int(np.searchsorted(xs, c[0]) - 1); j = int(np.searchsorted(zs, c[1]) - 1)
        if 0 <= i < ni and 0 <= j < nj:
            seeds.append((i, j))
    if not seeds:
        seeds = [tuple(np.unravel_index(np.argmax(ev), ev.shape))]
    stack = list(set(seeds))
    for s in stack:
        inside[s] = True
    seed_c = float(np.median([cc[s] for s in stack])) if stack else 0.0
    min_c = max(0.04, 0.3 * seed_c) if seed_c > 0.08 else 0.0   # sin techo visto, no se usa
    while stack:
        i, j = stack.pop()
        for di, dj in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            a, b = i + di, j + dj
            if not (0 <= a < ni and 0 <= b < nj) or inside[a, b]:
                continue
            if di:  # cruzar la línea x = xs[max(i,a)]
                wall = edge_wall("x", xs[max(i, a)], zs[j], zs[j + 1])
            else:
                wall = edge_wall("z", zs[max(j, b)], xs[i], xs[i + 1])
            if wall < 0.25 and ev[a, b] > 0.35 and (wall < 0.08 or cc[a, b] >= min_c or force_cell(a, b)):
                inside[a, b] = True
                stack.append((a, b))
    # franjas de menos de 45 cm pegadas al borde y casi sin techo visto: el hueco de una ventana o lo que
    # se ve detrás de ella, no la habitación
    seed_set = set(seeds)
    changed = True
    while changed:
        changed = False
        for i in range(ni):
            for j in range(nj):
                if not inside[i, j] or (i, j) in seed_set or force_cell(i, j):
                    continue
                for (da, db), thick in (((1, 0), xs[i + 1] - xs[i]), ((0, 1), zs[j + 1] - zs[j])):
                    if thick >= 0.45:
                        continue
                    n1 = 0 <= i + da < ni and 0 <= j + db < nj and inside[i + da, j + db]
                    n2 = 0 <= i - da < ni and 0 <= j - db < nj and inside[i - da, j - db]
                    if n1 != n2 and cc[i, j] < 0.5 * seed_c:
                        inside[i, j] = False
                        notes.append(f"se quitó una franja de {thick:.2f} m sin techo visto (hueco de ventana o exterior)")
                        changed = True
                        break
    from shapely.geometry import box as sbox
    from shapely.ops import unary_union
    cells = [sbox(xs[i], zs[j], xs[i + 1], zs[j + 1]) for i in range(ni) for j in range(nj) if inside[i, j]]
    poly = unary_union(cells)
    if poly.geom_type == "MultiPolygon":
        poly = max(poly.geoms, key=lambda g: g.area)
    from shapely.geometry import Polygon
    poly = Polygon(poly.exterior).simplify(0.001)
    # salientes de menos de 60 cm (por ejemplo un pedazo de balcón visto por la esquina de una ventana)
    # no son parte de la habitación: deformarían la planta y la pared que se ubica con las medidas
    op = poly.buffer(-0.3, join_style=2).buffer(0.3, join_style=2)
    if op.geom_type == "MultiPolygon":
        op = max(op.geoms, key=lambda g: g.area)
    if not op.is_empty and op.area > 0.75 * poly.area and poly.area - op.area > 0.02:
        notes.append(f"se quitó un saliente angosto de la planta ({poly.area - op.area:.2f} m²)")
        poly = Polygon(op.exterior).simplify(0.001)
    from shapely.geometry.polygon import orient
    poly = orient(poly, sign=1.0)
    return poly, {"x_lines": [round(v, 3) for v in xs], "z_lines": [round(v, 3) for v in zs],
                  "estimated_lines": est_lines, "notes": notes, "cells_inside": int(inside.sum()), "cells": int(ni * nj),
                  "grid": {"x0": x0, "z0": z0, "res": res, "nx": nx, "nz": nz},
                  "free": free, "floor_seen": fl}


def complete_with_declared(poly, lay, declared) -> Optional[dict]:
    """Si de un eje se vio una pared y la de enfrente no, la de enfrente se ubica con la medida
    cargada en el teléfono (ancho o largo). Es un dato del usuario, no una medición: la pared queda
    'estimada'."""
    dec = [v for v in ((declared or {}).get("width_m"), (declared or {}).get("length_m")) if v]
    if len(dec) != 2:
        return None
    minx, minz, maxx, maxz = poly.bounds
    est = lay["estimated_lines"]
    def is_est(name, v):
        return any(abs(v - e) < 0.02 for e in est.get(name, []))
    sides = {"x": (minx, maxx), "z": (minz, maxz)}
    status = {n: (not is_est(n, lo), not is_est(n, hi)) for n, (lo, hi) in sides.items()}
    ext = {n: hi - lo for n, (lo, hi) in sides.items()}
    opts = [(dec[0], dec[1]), (dec[1], dec[0])]
    def cost(a):
        return sum(abs(np.log(d / max(1e-3, ext[n]))) + (5.0 if d < ext[n] - 0.25 else 0.0)
                   for n, d in zip(("x", "z"), a))
    dx, dz = min(opts, key=cost)
    rep, notes = {}, []
    for name, d in (("x", dx), ("z", dz)):
        (lo, hi), (lo_ok, hi_ok) = sides[name], status[name]
        if lo_ok and not hi_ok and d >= ext[name] - 0.25 and abs(d - ext[name]) > 0.03:
            rep.setdefault(name, []).append((hi, lo + d))
            notes.append(f"pared en {name} = {lo + d:.2f}: no se vio; ubicada con la medida cargada ({d:.2f} m)")
        elif hi_ok and not lo_ok and d >= ext[name] - 0.25 and abs(d - ext[name]) > 0.03:
            rep.setdefault(name, []).append((lo, hi - d))
            notes.append(f"pared en {name} = {hi - d:.2f}: no se vio; ubicada con la medida cargada ({d:.2f} m)")
    return {"replace": rep, "notes": notes} if rep else None


def merge_openings(openings: list[dict]) -> list[dict]:
    """Une partes de una misma abertura cortadas por una franja sin datos (mismo tramo horizontal)."""
    out = []
    for o in sorted(openings, key=lambda o: (o["wall"], o["y_range"][0])):
        m = next((p for p in out if p["wall"] == o["wall"]
                  and min(p["u_range"][1], o["u_range"][1]) - max(p["u_range"][0], o["u_range"][0])
                  >= 0.6 * min(p["width_m"], o["width_m"])
                  and o["y_range"][0] - p["y_range"][1] <= 0.4), None)
        if m is None:
            out.append(dict(o)); continue
        m["u_range"] = [min(m["u_range"][0], o["u_range"][0]), max(m["u_range"][1], o["u_range"][1])]
        m["y_range"] = [min(m["y_range"][0], o["y_range"][0]), max(m["y_range"][1], o["y_range"][1])]
        m["width_m"] = round(m["u_range"][1] - m["u_range"][0], 2)
        m["height_m"] = round(m["y_range"][1] - m["y_range"][0], 2)
        m["sill_m"] = round(m["y_range"][0], 2)
        m["center"][1] = round((m["center"][1] - (m["y_range"][0] + m["y_range"][1]) / 2) * 0 + 0, 3)
        m["merged"] = True
    for k, o in enumerate(out):
        o["id"] = f"abertura_{k + 1:02d}"
    return out


def classify_opening(o: dict, floor_y: float) -> None:
    y0, hei, wid = o["y_range"][0], o["height_m"], o["width_m"]
    if y0 <= 0.3 and 1.7 <= hei <= 2.6 and wid <= 2.2:
        o["kind"] = "puerta"
    elif y0 <= 0.3:
        o["kind"] = "abertura"
    else:
        o["kind"] = "ventana"


# ---------------------------------------------------------------- paredes del polígono
def walls_from_polygon(poly, P, N, floor_y, H, est_lines) -> list[dict]:
    coords = list(poly.exterior.coords)[:-1]
    walls = []
    for k in range(len(coords)):
        a, b = np.array(coords[k]), np.array(coords[(k + 1) % len(coords)])
        d = b - a
        L = float(np.linalg.norm(d))
        if L < 1e-6:
            continue
        axis = "x" if abs(d[0]) < abs(d[1]) else "z"   # pared perpendicular a X si corre a lo largo de Z
        ax = AX[axis]; other = 2 if ax == 0 else 0
        pos = float(a[0] if axis == "x" else a[1])
        mid = (a + b) / 2
        # normal hacia adentro: lado del polígono
        n2 = np.array([-d[1], d[0]]) / L
        from shapely.geometry import Point
        inward = n2 if poly.contains(Point(*(mid + 0.05 * n2))) else -n2
        nrm = np.array([inward[0], 0.0, inward[1]])
        u0, u1 = sorted([float(a[1] if axis == "x" else a[0]), float(b[1] if axis == "x" else b[0])])
        # puntos de esta pared (normal compatible, cerca del plano, dentro del tramo)
        sel = (np.abs(P[:, ax] - pos) < 0.10) & (P[:, other] >= u0) & (P[:, other] <= u1) & \
              (P[:, 1] > floor_y + 0.03) & (P[:, 1] < floor_y + H - 0.03) & (N[:, ax] * nrm[ax] > 0.6)
        q = P[sel]
        offs = q[:, ax] - pos if len(q) else np.zeros(0)
        nu, nh = max(1, int((u1 - u0) / 0.05)), max(1, int(H / 0.05))
        cov = np.zeros((nh, nu), bool)
        if len(q):
            iu = ((q[:, other] - u0) / 0.05).astype(int).clip(0, nu - 1)
            iy = ((q[:, 1] - floor_y) / 0.05).astype(int).clip(0, nh - 1)
            cov[iy, iu] = True
        coverage = float(cov.mean())
        on_est_line = any(abs(pos - v) < 0.02 for v in est_lines.get(axis, []))
        status = "medida" if (coverage >= 0.12 and len(q) >= 80 and not on_est_line) else "estimada"
        walls.append({
            "id": f"pared_{len(walls) + 1:02d}", "axis": axis, "pos": pos, "normal": nrm.round(4).tolist(),
            "start": [float(a[0]), 0.0, float(a[1])], "end": [float(b[0]), 0.0, float(b[1])],
            "u_range": [u0, u1], "length_m": round(L, 3), "height_m": round(H, 3),
            "coverage": round(coverage, 3), "status": status,
            "plane_residual_m": round(float(np.std(offs)), 4) if len(offs) > 10 else None,
            "plane_offset_m": round(float(np.median(offs)), 4) if len(offs) > 10 else None,
            "support_points": int(len(q)), "_cov": cov,
        })
    return walls


def raw_depth_support(walls, poly, views, floor_y, H, res=0.05):
    """Pared estimada: si la profundidad de las fotos (sin filtrar) la ve, se corrige su posición
    con esos puntos y pasa a 'medida' (fuente: profundidad de las fotos)."""
    from shapely.geometry import Polygon
    coords = [list(c) for c in list(poly.exterior.coords)[:-1]]
    pts = []
    for v in views:
        d = v.depth_raw if v.depth_raw is not None else v.depth
        h, w = d.shape
        ys, xs = np.mgrid[0:h:4, 0:w:4]
        z = d[ys, xs]
        ok = z > 0
        pc = np.stack([(xs[ok] - v.K[0, 2]) / v.K[0, 0] * z[ok], (ys[ok] - v.K[1, 2]) / v.K[1, 1] * z[ok], z[ok]], 1)
        pts.append((pc - v.t) @ v.R)
    if not pts:
        return poly, walls
    Q = np.concatenate(pts)
    Q = Q[(Q[:, 1] > floor_y + 0.1) & (Q[:, 1] < floor_y + H - 0.1)]
    for k, wobj in enumerate(walls):
        if wobj["status"] == "medida":
            continue
        ax = AX[wobj["axis"]]; other = 2 if ax == 0 else 0
        u0, u1 = wobj["u_range"]
        inward = wobj["normal"][ax]
        near = Q[(Q[:, other] > u0 + 0.1) & (Q[:, other] < u1 - 0.1) & (np.abs(Q[:, ax] - wobj["pos"]) < 0.35)]
        if len(near) < 300:
            continue
        pk = _peaks_1d(near[:, ax], None, wobj["pos"] - 0.35, wobj["pos"] + 0.35, 0.02, 0.15 * len(near) / 35)
        if not pk:
            continue
        newpos = max(pk, key=lambda p: p[1])[0]   # la superficie con más apoyo
        band = near[np.abs(near[:, ax] - newpos) < 0.06]
        nu, nh = max(1, int((u1 - u0) / res)), max(1, int(H / res))
        cov = np.zeros((nh, nu), bool)
        iu = ((band[:, other] - u0) / res).astype(int).clip(0, nu - 1)
        iy = ((band[:, 1] - floor_y) / res).astype(int).clip(0, nh - 1)
        cov[iy, iu] = True
        if cov.mean() < 0.2 or abs(newpos - wobj["pos"]) > 0.3:
            continue
        newpos = float(np.median(band[:, ax]))
        idx = 0 if wobj["axis"] == "x" else 1
        coords[k][idx] = newpos
        coords[(k + 1) % len(coords)][idx] = newpos
        wobj.update({"pos": newpos, "status": "medida", "coverage": round(float(cov.mean()), 3), "_cov": cov,
                     "source": "profundidad de las fotos (la nube fusionada casi no tenía puntos en esta pared)",
                     "plane_residual_m": round(float(np.std(band[:, ax] - newpos)), 4)})
    new_poly = Polygon(coords)
    if not new_poly.is_valid or abs(new_poly.area - poly.area) > 0.5 * poly.area:
        return poly, walls
    return new_poly, walls


# ---------------------------------------------------------------- aberturas
def find_openings(walls, P, views, floor_y, H, poly, res=0.05) -> list[dict]:
    from shapely.geometry import Point
    openings = []
    # rayos de todas las vistas (submuestreados)
    C_list, E_list = [], []
    for v in views:
        h, w = v.depth.shape
        ys, xs = np.mgrid[0:h:3, 0:w:3]
        z = v.depth[ys, xs]
        ok = z > 0
        xs, ys, z = xs[ok], ys[ok], z[ok]
        pc = np.stack([(xs - v.K[0, 2]) / v.K[0, 0] * z, (ys - v.K[1, 2]) / v.K[1, 1] * z, z], 1)
        E = (pc - v.t) @ v.R
        C_list.append(np.repeat(v.center[None], len(E), 0)); E_list.append(E)
    if not E_list:
        return openings
    C = np.concatenate(C_list); E = np.concatenate(E_list)
    for wobj in walls:
        if wobj["status"] != "medida":
            wobj["_see"] = None
            continue   # en una pared no observada no se puede saber si hay aberturas
        ax = AX[wobj["axis"]]; other = 2 if ax == 0 else 0
        pos = wobj["pos"]; inward = wobj["normal"][ax]
        u0, u1 = wobj["u_range"]
        # rayos que salen de adentro y terminan del otro lado de la pared
        sc = (C[:, ax] - pos) * inward
        se = (E[:, ax] - pos) * inward
        cross = (sc > 0.05) & (se < -0.15)
        if cross.sum() < 30:
            wobj["_see"] = None
            continue
        c, e = C[cross], E[cross]
        tpar = (pos - c[:, ax]) / (e[:, ax] - c[:, ax])
        hit = c + (e - c) * tpar[:, None]
        nu, nh = max(1, int((u1 - u0) / res)), max(1, int(H / res))
        g = np.zeros((nh, nu), np.int32)
        beyond = np.zeros((nh, nu))
        iu = ((hit[:, other] - u0) / res).astype(int)
        iy = ((hit[:, 1] - floor_y) / res).astype(int)
        ok = (iu >= 0) & (iu < nu) & (iy >= 0) & (iy < nh)
        np.add.at(g, (iy[ok], iu[ok]), 1)
        np.add.at(beyond, (iy[ok], iu[ok]), -se[cross][ok])
        cov = wobj["_cov"]
        if cov.shape != g.shape:
            cov = cv2.resize(cov.astype(np.uint8), (nu, nh), interpolation=cv2.INTER_NEAREST).astype(bool)
        # una superficie apenas detrás del plano (nicho o error de profundidad) no es una abertura:
        # lo que se ve a través tiene que estar lejos (otro ambiente, el exterior)
        far = beyond / np.maximum(g, 1) >= BEYOND_M
        see = (g >= 3) & ~cov & far
        see = cv2.morphologyEx(see.astype(np.uint8), cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
        see = cv2.morphologyEx(see, cv2.MORPH_OPEN, np.ones((3, 3), np.uint8))
        wobj["_see"] = see
        n, lab, st, _ = cv2.connectedComponentsWithStats(see)
        for k in range(1, n):
            x, y, w, h, area = st[k]
            wid, hei = w * res, h * res
            if wid < 0.35 or hei < 0.35 or area * res * res < 0.15:
                continue
            fill = area / float(w * h)
            if fill < 0.45:
                continue
            ou0, ou1 = u0 + x * res, u0 + (x + w) * res
            # la grilla tiene la fila 0 abajo (y = piso)
            oy0, oy1 = y * res, (y + h) * res   # sobre el piso
            at_ceiling = oy1 >= H - 0.08
            at_end = ou0 <= u0 + 0.1 or ou1 >= u1 - 0.1
            if at_ceiling and at_end:
                continue   # rincón entre pared y techo: casi siempre falta de datos, no una abertura
            if oy0 <= 0.2 and 1.7 <= hei <= 2.6 and wid <= 2.2:
                kind = "puerta"
                # ¿se ve piso del otro lado a la misma altura? -> abertura de paso
            elif oy0 <= 0.2:
                kind = "abertura"
            else:
                kind = "ventana"
            center = np.zeros(3)
            center[ax] = pos; center[other] = (ou0 + ou1) / 2; center[1] = floor_y + (oy0 + oy1) / 2
            conf = "media" if fill > 0.7 and (g[lab == k] >= 6).mean() > 0.5 else "baja"
            openings.append({
                "id": f"abertura_{len(openings) + 1:02d}", "wall": wobj["id"], "kind": kind,
                "u_range": [round(ou0, 3), round(ou1, 3)], "y_range": [round(oy0, 3), round(oy1, 3)],
                "width_m": round(wid, 2), "height_m": round(hei, 2), "sill_m": round(oy0, 2),
                "center": center.round(3).tolist(), "fill": round(fill, 2),
                "method": "las cámaras ven a través de la pared (puntos detrás del plano) y no hay superficie",
                "confidence": conf, "status": "medida",
            })
    return openings


# ---------------------------------------------------------------- columnas
def find_columns(P, N, poly, floor_y, H, obj_boxes, res=0.05) -> list[dict]:
    from shapely.geometry import Point, box as sbox
    vert = (np.abs(N[:, 1]) < 0.4) & (P[:, 1] > floor_y + 0.05) & (P[:, 1] < floor_y + H - 0.05)
    q = P[vert]
    if len(q) < 100:
        return []
    minx, minz, maxx, maxz = poly.bounds
    nx, nz = int((maxx - minx) / res) + 1, int((maxz - minz) / res) + 1
    nh = max(1, int(H / 0.1))
    occ = np.zeros((nz, nx, nh), bool)
    ix = ((q[:, 0] - minx) / res).astype(int); iz = ((q[:, 2] - minz) / res).astype(int)
    iy = ((q[:, 1] - floor_y) / 0.1).astype(int).clip(0, nh - 1)
    ok = (ix >= 0) & (ix < nx) & (iz >= 0) & (iz < nz)
    occ[iz[ok], ix[ok], iy[ok]] = True
    top = occ[:, :, -max(1, nh // 6):].mean(2) > 0.5
    bot = occ[:, :, :max(1, nh // 6)].mean(2) > 0.5
    full = (occ.mean(2) > 0.8) & top & bot
    inner = poly.buffer(-0.12)
    n, lab, st, _ = cv2.connectedComponentsWithStats(full.astype(np.uint8))
    cols = []
    for k in range(1, n):
        x, y, w, h, area = st[k]
        sx, sz = w * res, h * res
        if not (0.12 <= sx <= 1.2 and 0.12 <= sz <= 1.2):
            continue
        cx, cz = minx + (x + w / 2) * res, minz + (y + h / 2) * res
        if inner.is_empty or not inner.contains(Point(cx, cz)):
            continue
        fp = sbox(minx + x * res, minz + y * res, minx + (x + w) * res, minz + (y + h) * res)
        if any(fp.intersects(sbox(b["min"][0], b["min"][2], b["max"][0], b["max"][2])) for b in obj_boxes):
            continue
        cols.append({"id": f"columna_{len(cols) + 1:02d}", "center": [round(cx, 3), floor_y, round(cz, 3)],
                     "size_m": [round(sx, 2), round(H, 2), round(sz, 2)], "confidence": "baja",
                     "status": "medida", "method": "superficie vertical continua del piso al techo"})
    return cols


def corners(poly, walls) -> list[dict]:
    coords = list(poly.exterior.coords)[:-1]
    out = []
    n = len(coords)
    for k in range(n):
        p0, p1, p2 = np.array(coords[k - 1]), np.array(coords[k]), np.array(coords[(k + 1) % n])
        a, b = p1 - p0, p2 - p1
        cr = a[0] * b[1] - a[1] * b[0]
        ang = 90 if cr > 0 else 270   # polígono antihorario: giro a la izquierda = esquina convexa
        wa, wb = walls[k - 1] if walls else None, walls[k] if k < len(walls) else None
        st = "medida" if (wa and wb and wa["status"] == "medida" and wb["status"] == "medida") else "estimada"
        out.append({"id": f"esquina_{k + 1:02d}", "position": [round(float(p1[0]), 3), 0.0, round(float(p1[1]), 3)],
                    "interior_angle_deg": ang, "walls": [wa["id"] if wa else None, wb["id"] if wb else None],
                    "status": st})
    return out


def reconstruct(P: np.ndarray, N: np.ndarray, views: list, cam_centers: np.ndarray, obj_boxes: list,
                declared: dict) -> dict:
    """P, N: nube de estructura (marco de la habitación, metros o unidades). Devuelve la arquitectura."""
    fc = floor_ceiling(P, N, cam_centers[:, 1], declared.get("height_m"))
    fy, H = fc["floor"]["y"], fc["height"]
    cands = wall_candidates(P - np.array([0.0, fy, 0.0]), N, H)
    poly, lay = layout(P, N, views, fy, H, cands, cam_centers[:, [0, 2]], obj_boxes)
    rep = complete_with_declared(poly, lay, declared)
    if rep:
        poly, lay2 = layout(P, N, views, fy, H, cands, cam_centers[:, [0, 2]], obj_boxes, replace=rep["replace"])
        lay2["notes"] = lay.get("notes", []) + rep["notes"]
        lay = lay2
    walls = walls_from_polygon(poly, P, N, fy, H, lay["estimated_lines"])
    poly2, walls = raw_depth_support(walls, poly, views, fy, H)
    if poly2 is not poly:
        poly = poly2
        upd = {w["id"]: w for w in walls}
        walls = walls_from_polygon(poly, P, N, fy, H, {"x": [], "z": []})
        for w in walls:
            old = upd.get(w["id"])
            if old is not None and old.get("source"):
                w.update({k: old[k] for k in ("status", "coverage", "_cov", "source", "plane_residual_m")})
            elif old is not None and old["status"] != "medida":
                w["status"] = "estimada"
    openings = merge_openings(find_openings(walls, P, views, fy, H, poly))
    for o in openings:
        w = next(w for w in walls if w["id"] == o["wall"])
        ax = AX[w["axis"]]; other = 2 if ax == 0 else 0
        c = [0.0, 0.0, 0.0]
        c[ax] = w["pos"]; c[other] = (o["u_range"][0] + o["u_range"][1]) / 2
        c[1] = fy + (o["y_range"][0] + o["y_range"][1]) / 2
        o["center"] = [round(float(v), 3) for v in c]
        classify_opening(o, fy)
    cols = find_columns(P, N, poly, fy, H, obj_boxes)
    crn = corners(poly, walls)
    minx, minz, maxx, maxz = poly.bounds
    arch = {
        "floor": fc["floor"], "ceiling": fc["ceiling"], "height_m": round(H, 3),
        "polygon": [[round(x, 4), round(z, 4)] for x, z in list(poly.exterior.coords)[:-1]],
        "area_m2": round(poly.area, 3), "bbox_m": {"x": round(maxx - minx, 3), "z": round(maxz - minz, 3)},
        "walls": walls, "openings": openings, "columns": cols, "corners": crn,
        "layout": {k: v for k, v in lay.items() if k not in ("free", "floor_seen", "grid")},
        "notes": lay.get("notes", []),
        "wall_candidates": len(cands),
        "_layout_grids": {"free": lay["free"], "floor_seen": lay["floor_seen"], "grid": lay["grid"]},
    }
    return arch


def public(arch: dict) -> dict:
    """Copia sin los campos internos (grillas) para guardar en JSON."""
    out = {k: v for k, v in arch.items() if not k.startswith("_")}
    out["walls"] = [{k: v for k, v in w.items() if not k.startswith("_")} for w in arch["walls"]]
    return out


def transform(arch: dict, scale: float, shift_xz: tuple[float, float], floor_y: float) -> dict:
    """Escala y traslada la arquitectura (después de refinar la escala o recentrar)."""
    sx, sz = shift_xz

    def p3(v):
        return [round((v[0] - sx) * scale, 4), round((v[1] - floor_y) * scale, 4), round((v[2] - sz) * scale, 4)]
    a = arch
    a["floor"]["y"] = round((a["floor"]["y"] - floor_y) * scale, 4)
    a["ceiling"]["y"] = round((a["ceiling"]["y"] - floor_y) * scale, 4)
    a["height_m"] = round(a["height_m"] * scale, 3)
    a["polygon"] = [[round((x - sx) * scale, 4), round((z - sz) * scale, 4)] for x, z in a["polygon"]]
    a["area_m2"] = round(a["area_m2"] * scale * scale, 3)
    a["bbox_m"] = {k: round(v * scale, 3) for k, v in a["bbox_m"].items()}
    for w in a["walls"]:
        off = sx if w["axis"] == "x" else sz
        w["pos"] = round((w["pos"] - off) * scale, 4)
        w["start"], w["end"] = p3(w["start"]), p3(w["end"])
        uoff = sz if w["axis"] == "x" else sx
        w["u_range"] = [round((u - uoff) * scale, 4) for u in w["u_range"]]
        w["length_m"] = round(w["length_m"] * scale, 3); w["height_m"] = round(w["height_m"] * scale, 3)
        for k in ("plane_residual_m", "plane_offset_m"):
            if w.get(k) is not None:
                w[k] = round(w[k] * scale, 4)
    for o in a["openings"]:
        w = next(w for w in a["walls"] if w["id"] == o["wall"])
        uoff = sz if w["axis"] == "x" else sx
        o["u_range"] = [round((u - uoff) * scale, 3) for u in o["u_range"]]
        o["y_range"] = [round(v * scale, 3) for v in o["y_range"]]
        for k in ("width_m", "height_m", "sill_m"):
            o[k] = round(o[k] * scale, 3)
        o["center"] = p3(o["center"])
    for c in a["columns"]:
        c["center"] = p3(c["center"]); c["size_m"] = [round(v * scale, 3) for v in c["size_m"]]
    for c in a["corners"]:
        c["position"] = p3(c["position"])
    return a
