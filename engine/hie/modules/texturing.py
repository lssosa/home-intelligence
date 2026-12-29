"""Texturas fotográficas de las superficies reconstruidas (suelo, techo y cada pared).

Geometría, materiales, texturas e iluminación van separados:
- la GEOMETRÍA sale del módulo de arquitectura (no de las fotos);
- cada superficie recibe una TEXTURA rectificada: para cada texel se elige la foto que lo ve de
  frente, más cerca y SIN algo delante (prueba de oclusión con la profundidad de esa foto), con
  compensación de exposición entre fotos;
- el MATERIAL guarda el color medio de la superficie (sirve sin texturas);
- la ILUMINACIÓN: las fotos traen la luz del momento. Se genera además una versión "plana" que
  divide por la luz de baja frecuencia (sombras suaves y degradados). Es una aproximación y queda
  indicada; no es una separación física exacta.
Las fotos nunca generan geometría acá: sólo color sobre superficies ya reconstruidas.
"""
from __future__ import annotations

from pathlib import Path

import cv2
import numpy as np

PX_PER_M = 120


def surface_grid(kind: str, arch: dict, wall: dict | None, px_per_m: int = PX_PER_M):
    """Puntos 3D de cada texel de la superficie y su normal (hacia adentro de la habitación)."""
    H = arch["height_m"]
    if kind in ("Suelo", "Techo"):
        poly = np.array(arch["polygon"])
        (x0, z0), (x1, z1) = poly.min(0), poly.max(0)
        nx, nz = max(2, int((x1 - x0) * px_per_m)), max(2, int((z1 - z0) * px_per_m))
        xs = x0 + (np.arange(nx) + 0.5) / px_per_m
        zs = z0 + (np.arange(nz) + 0.5) / px_per_m
        X, Z = np.meshgrid(xs, zs)
        if kind == "Suelo":
            Z = Z[::-1]  # fila 0 de la imagen = z máximo (coincide con el UV)
            Y, n = np.zeros_like(X), np.array([0, 1.0, 0])
        else:
            Y, n = np.full_like(X, H), np.array([0, -1.0, 0])
        P = np.stack([X, Y, Z], -1)
        return P, n, ((float(x0), float(z0)), (float(x1), float(z1)))
    ax = 0 if wall["axis"] == "x" else 2
    other = 2 if ax == 0 else 0
    u0, u1 = wall["u_range"]
    nu, nh = max(2, int((u1 - u0) * px_per_m)), max(2, int(H * px_per_m))
    us = u0 + (np.arange(nu) + 0.5) / px_per_m
    if (wall["normal"][ax] > 0) == (ax == 0):
        us = us[::-1]  # visto desde adentro (igual que planar_uv)
    ys = H - (np.arange(nh) + 0.5) / px_per_m
    U, Yg = np.meshgrid(us, ys)
    P = np.zeros(U.shape + (3,))
    P[..., ax] = wall["pos"]; P[..., other] = U; P[..., 1] = Yg
    return P, np.array(wall["normal"], float), None


def _sample(view, P):
    pc = P @ view.R.T + view.t
    z = pc[:, 2]
    zs = np.maximum(z, 1e-6)
    u = pc[:, 0] / zs * view.K[0, 0] + view.K[0, 2]
    v = pc[:, 1] / zs * view.K[1, 1] + view.K[1, 2]
    return u, v, z


def _bilinear(img: np.ndarray, u: np.ndarray, v: np.ndarray) -> np.ndarray:
    h, w = img.shape[:2]
    u = np.clip(u, 0, w - 1.001); v = np.clip(v, 0, h - 1.001)
    x0, y0 = np.floor(u).astype(int), np.floor(v).astype(int)
    fx, fy = (u - x0)[:, None], (v - y0)[:, None]
    I = img.astype(np.float64)
    return (I[y0, x0] * (1 - fx) * (1 - fy) + I[y0, x0 + 1] * fx * (1 - fy) +
            I[y0 + 1, x0] * (1 - fx) * fy + I[y0 + 1, x0 + 1] * fx * fy)


def project_surface(P_grid, normal, views, depth_tol: float = 0.06):
    """Color por texel con la mejor foto. Devuelve (imagen BGR float, cobertura, foto elegida)."""
    shp = P_grid.shape[:2]
    P = P_grid.reshape(-1, 3)
    best_score = np.zeros(len(P))
    best_col = np.zeros((len(P), 3))
    best_view = np.full(len(P), -1, int)
    obs = []  # para la exposición: (texel, vista, luminancia)
    for vi, v in enumerate(views):
        u, vv, z = _sample(v, P)
        h, w = v.depth_raw.shape
        ui, vj = np.round(u).astype(int), np.round(vv).astype(int)
        ok = (z > 0.1) & (ui >= 1) & (ui < w - 1) & (vj >= 1) & (vj < h - 1)
        if not ok.any():
            continue
        idx = np.where(ok)[0]
        dz = v.depth_raw[vj[idx], ui[idx]]
        vis = (dz > 0) & (np.abs(dz - z[idx]) < np.maximum(depth_tol, 0.06 * z[idx]))
        idx = idx[vis]
        if len(idx) == 0:
            continue
        ray = P[idx] - v.center
        dist = np.linalg.norm(ray, axis=1)
        cosang = np.clip(-(ray @ normal) / np.maximum(dist, 1e-6), 0, 1)
        score = cosang ** 2 / np.maximum(dist, 0.3)
        # bordes de la foto: peor calidad
        edge = np.minimum.reduce([u[idx], w - u[idx], vv[idx], h - vv[idx]]) / (0.1 * min(w, h))
        score *= np.clip(edge, 0.2, 1.0)
        col = _bilinear(v.img, u[idx], vv[idx])
        lum = col.mean(1)
        sel = np.random.default_rng(vi).random(len(idx)) < 0.05
        obs.append((idx[sel], np.full(sel.sum(), vi), lum[sel]))
        better = score > best_score[idx]
        best_score[idx[better]] = score[better]
        best_col[idx[better]] = col[better]
        best_view[idx[better]] = vi
    return best_col, best_view, best_score, obs, shp


def exposure_gains(all_obs, n_views: int) -> np.ndarray:
    """Ganancia por foto (log) por mínimos cuadrados con los texels vistos por varias fotos."""
    rows, vals = [], []
    by_texel: dict = {}
    for surf, (idx, vi, lum) in all_obs:
        for t, v, l in zip(idx, vi, lum):
            if l > 5:
                by_texel.setdefault((surf, int(t)), []).append((int(v), float(np.log(l))))
    for _, lst in by_texel.items():
        if len(lst) < 2:
            continue
        for a in range(len(lst)):
            for b in range(a + 1, len(lst)):
                rows.append((lst[a][0], lst[b][0])); vals.append(lst[a][1] - lst[b][1])
    if not rows:
        return np.ones(n_views)
    A = np.zeros((len(rows) + 1, n_views)); y = np.zeros(len(rows) + 1)
    for k, (a, b) in enumerate(rows):
        A[k, a], A[k, b] = 1, -1
        y[k] = -vals[k]          # g_a - g_b = log lum_b - log lum_a
    A[-1] = 1.0                  # media de las ganancias = 0
    g, *_ = np.linalg.lstsq(A, y, rcond=None)
    return np.exp(np.clip(g, -0.7, 0.7))


def flatten_lighting(img: np.ndarray, cov: np.ndarray) -> np.ndarray:
    """Quita la iluminación de baja frecuencia (aproximación)."""
    f = img.astype(np.float64)
    lum = f.mean(2)
    m = cov.astype(np.float64)
    k = max(15, int(min(img.shape[:2]) / 6) | 1)
    num = cv2.GaussianBlur(lum * m, (k, k), 0)
    den = cv2.GaussianBlur(m, (k, k), 0)
    low = num / np.maximum(den, 1e-6)
    ref = np.median(lum[cov]) if cov.any() else 128
    out = f * (ref / np.maximum(low, 1.0))[..., None]
    return np.clip(out, 0, 255).astype(np.uint8)


def detect_door_frames(tex: np.ndarray, cov: np.ndarray, px_per_m: int, height: float) -> list[dict]:
    """Puertas cerradas: rectángulo de marco (dos verticales desde el piso y un dintel) sobre la
    textura rectificada de la pared. Devuelve candidatos en coordenadas de la textura (metros)."""
    g = cv2.cvtColor(tex, cv2.COLOR_BGR2GRAY)
    g = cv2.GaussianBlur(g, (3, 3), 0)
    e = cv2.Canny(g, 20, 60)
    e[~cov] = 0
    nh, nw = g.shape
    lines = cv2.HoughLinesP(e, 1, np.pi / 180, threshold=int(0.8 * px_per_m), minLineLength=int(1.2 * px_per_m),
                            maxLineGap=int(0.08 * px_per_m))
    if lines is None:
        return []
    vert = []
    for x1, y1, x2, y2 in np.asarray(lines).reshape(-1, 4):
        if abs(x1 - x2) <= 0.03 * px_per_m:
            top, bot = min(y1, y2), max(y1, y2)
            vert.append(((x1 + x2) / 2, top, bot))
    out = []
    for i in range(len(vert)):
        for j in range(i + 1, len(vert)):
            (xa, ta, ba), (xb, tb, bb) = vert[i], vert[j]
            wid = abs(xa - xb) / px_per_m
            if not 0.6 <= wid <= 1.3:
                continue
            bot_m = (nh - max(ba, bb)) / px_per_m
            top_m = (nh - min(ta, tb)) / px_per_m
            if bot_m > 0.25 or not 1.8 <= top_m <= min(2.45, height - 0.05) or abs(ta - tb) > 0.12 * px_per_m:
                continue
            # dintel horizontal
            y = int(min(ta, tb))
            xl, xr = int(min(xa, xb)), int(max(xa, xb))
            band = e[max(0, y - 4):y + 5, xl:xr]
            if band.size == 0 or (band.max(0) > 0).mean() < 0.6:
                continue
            out.append({"u_px": (xl, xr), "top_m": top_m, "width_m": wid})
    # quitar repetidos
    out.sort(key=lambda c: -c["width_m"])
    final = []
    for c in out:
        if all(abs(c["u_px"][0] - f["u_px"][0]) > 0.2 * px_per_m for f in final):
            final.append(c)
    return final


def build_textures(arch: dict, views: list, out_dir: Path, px_per_m: int = PX_PER_M) -> dict:
    """Genera las texturas y devuelve su información (archivos, cobertura, color medio)."""
    out_dir.mkdir(parents=True, exist_ok=True)
    surfaces = [("Suelo", None), ("Techo", None)] + [(w["id"].replace("pared", "Pared"), w) for w in arch["walls"]]
    raw = {}
    all_obs = []
    for name, w in surfaces:
        P, n, bounds = surface_grid(name if w is None else "Pared", arch, w, px_per_m)
        col, vsel, score, obs, shp = project_surface(P, n, views)
        raw[name] = (col, vsel, score, shp, bounds, w)
        all_obs += [(name, o) for o in obs]
    gains = exposure_gains(all_obs, len(views))
    info = {}
    for name, (col, vsel, score, shp, bounds, w) in raw.items():
        cov = (vsel >= 0).reshape(shp)
        c = col.copy()
        ok = vsel >= 0
        c[ok] *= gains[vsel[ok]][:, None]
        img = np.clip(c, 0, 255).reshape(shp + (3,)).astype(np.uint8)
        med = np.median(img[cov], 0) if cov.any() else np.array([200, 200, 200])
        img[~cov] = med.astype(np.uint8)
        # suavizar la costura entre fotos sin borrar detalle
        img = cv2.bilateralFilter(img, 5, 20, 5)
        fname = f"{name.lower()}.jpg"
        cv2.imwrite(str(out_dir / fname), img, [cv2.IMWRITE_JPEG_QUALITY, 88])
        flat = flatten_lighting(img, cov)
        cv2.imwrite(str(out_dir / f"{name.lower()}_plana.jpg"), flat, [cv2.IMWRITE_JPEG_QUALITY, 88])
        info[name] = {"file": fname, "flat_file": f"{name.lower()}_plana.jpg", "coverage": round(float(cov.mean()), 3),
                      "size_px": [int(shp[1]), int(shp[0])], "px_per_m": px_per_m,
                      "color_rgb": [int(med[2]), int(med[1]), int(med[0])], "bounds": bounds,
                      "_img": img, "_cov": cov}
    return {"surfaces": info, "exposure_gain_range": [round(float(gains.min()), 3), round(float(gains.max()), 3)]}
