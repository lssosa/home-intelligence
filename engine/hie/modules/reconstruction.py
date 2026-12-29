"""7. Reconstruction Engine: fotogrametría con COLMAP (pycolmap, BSD-3) + Open3D (MIT).

- Estructura desde movimiento incremental: poses de cámara y nube de puntos dispersa REAL.
- Densificación: la profundidad monocular de cada foto se alinea (escala y desplazamiento en
  1/z) con los puntos de COLMAP vistos en esa foto, y se proyecta a 3D. Es una aproximación y
  se marca como tal.
- Escala métrica: COLMAP no conoce la escala. Si el usuario cargó las medidas de la habitación,
  se estima un factor comparando la extensión de la nube con esas medidas (confianza baja).
"""
from __future__ import annotations

import shutil
from pathlib import Path
from typing import Optional

import numpy as np


def run_sfm(image_dir: Path, work_dir: Path, focal_px: Optional[float], size: tuple[int, int]) -> dict:
    import pycolmap

    if work_dir.exists():
        shutil.rmtree(work_dir)
    work_dir.mkdir(parents=True)
    db = work_dir / "database.db"
    ro = pycolmap.ImageReaderOptions()
    ro.camera_model = "SIMPLE_RADIAL"
    w, h = size
    if focal_px:
        ro.camera_params = f"{focal_px},{w / 2},{h / 2},0"
    pycolmap.extract_features(db, image_dir, camera_mode=pycolmap.CameraMode.SINGLE,
                              reader_options=ro, device=pycolmap.Device.cpu)
    n_images = len(list(image_dir.glob("*.jpg")))
    if n_images <= 80:
        pycolmap.match_exhaustive(db, device=pycolmap.Device.cpu)
    else:
        pycolmap.match_sequential(db, device=pycolmap.Device.cpu)
    out = work_dir / "sparse"
    out.mkdir()
    maps = pycolmap.incremental_mapping(db, image_dir, out)
    if not maps:
        return {"ok": False, "reason": "COLMAP no pudo registrar suficientes fotos (falta solapamiento o textura)",
                "registered": 0, "total": n_images}
    rec = max(maps.values(), key=lambda r: r.num_reg_images())
    cams = {}
    for img in rec.images.values():
        if not img.has_pose:
            continue
        pose = img.cam_from_world()
        R = np.array(pose.rotation.matrix())
        t = np.array(pose.translation)
        cam = img.camera
        cams[img.name] = {
            "R_cam_from_world": R.tolist(),
            "t_cam_from_world": t.tolist(),
            "center_world": (-R.T @ t).tolist(),
            "camera_model": str(cam.model_name) if hasattr(cam, "model_name") else "SIMPLE_RADIAL",
            "params": [float(v) for v in cam.params],
            "width": int(cam.width), "height": int(cam.height),
            "observations": _observations(img, rec),
        }
    pts = np.array([p.xyz for p in rec.points3D.values()], dtype=np.float64)
    cols = np.array([p.color for p in rec.points3D.values()], dtype=np.uint8)
    return {"ok": True, "registered": len(cams), "total": n_images, "cameras": cams,
            "points": pts, "colors": cols, "mean_reproj_error": float(np.mean([p.error for p in rec.points3D.values()]))}


def _observations(img, rec) -> list:
    obs = []
    for p2 in img.points2D:
        if p2.has_point3D():
            obs.append([float(p2.xy[0]), float(p2.xy[1]), int(p2.point3D_id)])
    # Guardamos coordenadas 3D directamente para no depender del objeto de COLMAP.
    # [x, y, X, Y, Z, id del punto 3D] (el id permite asociar objetos entre fotos por sus puntos)
    out = []
    for x, y, pid in obs:
        xyz = rec.points3D[pid].xyz
        out.append([x, y, float(xyz[0]), float(xyz[1]), float(xyz[2]), pid])
    return out


def up_vector(cameras: dict) -> np.ndarray:
    """Dirección 'arriba' del mundo: opuesto al promedio de los ejes Y (abajo en imagen) de las cámaras.
    Supone fotos sacadas con el teléfono derecho, como hace el alineador de COLMAP."""
    downs = []
    for c in cameras.values():
        R = np.array(c["R_cam_from_world"])
        downs.append(R.T @ np.array([0.0, 1.0, 0.0]))
    v = -np.mean(downs, 0)
    return v / (np.linalg.norm(v) + 1e-9)


def horizontal_basis(up: np.ndarray, pts: np.ndarray):
    """Base ortonormal (e1, e2) del plano horizontal orientada con las direcciones principales de la nube."""
    a = np.array([1.0, 0, 0]) if abs(up[0]) < 0.9 else np.array([0, 1.0, 0])
    e1 = np.cross(up, a); e1 /= np.linalg.norm(e1)
    e2 = np.cross(e1, up)  # marco dextrógiro (x, y=arriba, z)
    if len(pts) >= 10:
        P = np.stack([pts @ e1, pts @ e2], 1)
        P -= P.mean(0)
        _, _, vt = np.linalg.svd(P, full_matrices=False)
        d = vt[0]
        e1n = d[0] * e1 + d[1] * e2
        e2n = np.cross(e1n, up)
        e1, e2 = e1n / np.linalg.norm(e1n), e2n / np.linalg.norm(e2n)
    return e1, e2


def refine_frame(pts: np.ndarray, up0: np.ndarray) -> Optional[dict]:
    """Piso y orientación de paredes a partir de la nube (Open3D):
    - piso: plano RANSAC casi horizontal más bajo con suficientes puntos;
    - paredes: normales horizontales agrupadas cada 90° (supuesto de habitación con paredes rectas)."""
    import open3d as o3d
    if len(pts) < 200:
        return None
    pc = o3d.geometry.PointCloud(o3d.utility.Vector3dVector(pts.astype(np.float64)))
    ext = float(np.linalg.norm(np.percentile(pts, 95, 0) - np.percentile(pts, 5, 0)))
    pc = pc.voxel_down_sample(ext / 300)
    up = up0 / np.linalg.norm(up0)
    floor = None
    floor_found = False
    rest = pc
    best = None
    for _ in range(6):
        if len(rest.points) < 100:
            break
        model, inl = rest.segment_plane(distance_threshold=ext / 150, ransac_n=3, num_iterations=400)
        n = np.array(model[:3]); n /= np.linalg.norm(n)
        if np.dot(n, up) < 0:
            n, d = -n, -model[3]
        else:
            d = model[3]
        if np.degrees(np.arccos(np.clip(np.dot(n, up), -1, 1))) < 25 and len(inl) > 0.04 * len(pc.points):
            height = -d  # n·x + d = 0  ->  n·x = -d
            if best is None or height < best[1]:
                best = (n, height)
        rest = rest.select_by_index(inl, invert=True)
    if best is not None:
        up = best[0]
        floor = float(best[1])
        floor_found = True
    else:
        floor = float(np.percentile(np.asarray(pc.points) @ up, 2))
    # orientación de las paredes
    pc.estimate_normals(o3d.geometry.KDTreeSearchParamHybrid(radius=ext / 60, max_nn=30))
    N = np.asarray(pc.normals)
    a = np.array([1.0, 0, 0]) if abs(up[0]) < 0.9 else np.array([0, 1.0, 0])
    b1 = np.cross(up, a); b1 /= np.linalg.norm(b1)
    b2 = np.cross(up, b1)
    hn = np.stack([N @ b1, N @ b2], 1)
    horiz = np.linalg.norm(hn, axis=1) > 0.9  # normales casi horizontales = paredes o caras verticales
    walls_found = False
    if horiz.sum() > 100:
        ang = np.arctan2(hn[horiz, 1], hn[horiz, 0]) % (np.pi / 2)
        hist, edges = np.histogram(ang, bins=90, range=(0, np.pi / 2))
        hist = np.convolve(np.r_[hist[-2:], hist, hist[:2]], np.ones(5) / 5, mode="valid")
        theta = (edges[np.argmax(hist)] + edges[1] / 2)
        walls_found = hist.max() > 2.5 * hist.mean()
        e1 = np.cos(theta) * b1 + np.sin(theta) * b2
    else:
        e1, _ = horizontal_basis(up, np.asarray(pc.points))
    e1 /= np.linalg.norm(e1)
    e2 = np.cross(e1, up)  # dextrógiro: en la 0.1 era up x e1 y la habitación salía espejada
    P = np.asarray(pc.points)
    return {"up": up, "e1": e1, "e2": e2, "floor": floor, "floor_found": floor_found, "walls_found": bool(walls_found),
            "planes": measure_planes(P, N, up, e1, e2, floor if floor_found else None, ext)}


def _peaks(coord: np.ndarray, bin_size: float, min_frac: float):
    if len(coord) < 50:
        return []
    lo, hi = coord.min(), coord.max()
    nb = max(10, int((hi - lo) / bin_size))
    hist, edges = np.histogram(coord, bins=nb)
    thr = max(min_frac * len(coord), 3 * hist.mean())
    return [float((edges[i] + edges[i + 1]) / 2) for i in range(nb) if hist[i] >= thr
            and hist[i] == hist[max(0, i - 2):i + 3].max()]


def measure_planes(P: np.ndarray, N: np.ndarray, up, e1, e2, floor, ext) -> dict:
    """Distancias entre paredes opuestas y entre piso y techo, en unidades de la reconstrucción.
    Sólo se informa una distancia si se detectaron los DOS planos (por ejemplo las dos paredes)."""
    out = {}
    bin_size = ext / 120
    for name, ax in (("e1", e1), ("e2", e2)):
        sel = np.abs(N @ ax) > 0.9
        pk = _peaks(P[sel] @ ax, bin_size, 0.02)
        if len(pk) >= 2 and (pk[-1] - pk[0]) > ext * 0.15:
            out[name] = {"walls": [pk[0], pk[-1]], "distance": pk[-1] - pk[0]}
    sel = np.abs(N @ up) > 0.9
    pk = _peaks(P[sel] @ up, bin_size, 0.02)
    if floor is not None and pk and pk[-1] - floor > ext * 0.1:
        out["height"] = {"floor": floor, "ceiling": pk[-1], "distance": pk[-1] - floor}
    return out


def estimate_scale(pts: np.ndarray, up: np.ndarray, width_m, length_m, height_m,
                   e1: Optional[np.ndarray] = None, e2: Optional[np.ndarray] = None,
                   floor: Optional[float] = None, planes: Optional[dict] = None) -> Optional[dict]:
    """Factor métrico a partir de las medidas que cargó el usuario.

    Prioridad: distancias entre planos detectados (paredes opuestas, piso-techo). Si no hay planos,
    se usa la extensión de la nube, que tiende a subestimar si las fotos no cubren toda la habitación."""
    if len(pts) < 30 or not any([width_m, length_m, height_m]):
        return None
    if e1 is None or e2 is None:
        e1, e2 = horizontal_basis(up, pts)
    ratios, used = [], []
    planes = planes or {}
    horiz_planes = sorted([planes[k]["distance"] for k in ("e1", "e2") if k in planes], reverse=True)
    user_h = sorted([v for v in (width_m, length_m) if v], reverse=True)
    if len(horiz_planes) == 2 and len(user_h) == 2:
        for u, m in zip(user_h, horiz_planes):
            ratios.append(u / m); used.append("paredes opuestas")
    h_ratio = (height_m / planes["height"]["distance"]) if (height_m and "height" in planes) else None
    if horiz_planes and user_h and not (len(horiz_planes) == 2 and len(user_h) == 2):
        # una sola distancia entre paredes: no se sabe si es el ancho o el largo. Se elige la que
        # coincide con la escala de piso a techo; sin altura, no se usa (sería adivinar).
        if h_ratio is not None:
            m = horiz_planes[0]
            ratios.append(min((u / m for u in user_h), key=lambda r: abs(np.log(r / h_ratio))))
            used.append("paredes opuestas (ancho o largo, elegido por coherencia con la altura)")
    if h_ratio is not None:
        ratios.append(h_ratio); used.append("piso y techo")
    method = "planos"
    if not ratios:
        method = "extensión de la nube"
        ext = lambda v: float(np.percentile(v, 98) - np.percentile(v, 2))
        horiz = sorted([ext(pts @ e1), ext(pts @ e2)], reverse=True)
        for u, m in zip(user_h, horiz):
            if m > 1e-6:
                ratios.append(u / m); used.append("extensión horizontal")
        vert = float(np.percentile(pts @ up, 98) - (floor if floor is not None else np.percentile(pts @ up, 2)))
        if height_m and vert > 1e-6:
            ratios.append(height_m / vert); used.append("extensión vertical")
    if not ratios:
        return None
    s = float(np.median(ratios))
    spread = float(np.std(ratios) / s) if len(ratios) > 1 else None
    conf = "baja"
    if method == "planos" and len(ratios) >= 2 and spread is not None and spread < 0.08:
        conf = "media"
    return {"scale": s, "ratios": [round(r, 4) for r in ratios], "references": used, "spread": spread,
            "method": method,
            "source": "medidas de la habitación cargadas por el usuario comparadas con la reconstrucción",
            "confidence": conf}


def align_depth(disp: np.ndarray, observations: list, min_points: int = 12) -> Optional[dict]:
    """Ajusta 1/z = a*disp + b con los puntos de COLMAP vistos en la foto (RANSAC simple)."""
    if len(observations) < min_points:
        return None
    h, w = disp.shape
    xs, inv_z = [], []
    for x, y, X, Y, Z, *_ in observations:
        xi, yi = int(round(x)), int(round(y))
        if 0 <= xi < w and 0 <= yi < h:
            xs.append(disp[yi, xi])
            inv_z.append((X, Y, Z))
    return {"samples": np.array(xs, np.float64), "world": np.array(inv_z, np.float64)} if len(xs) >= min_points else None


def fit_inverse_depth(d: np.ndarray, z: np.ndarray, iters: int = 200, tol: float = 0.15, seed: int = 0):
    """RANSAC de una recta 1/z = a*d + b. Devuelve (a, b, fracción de inliers)."""
    rng = np.random.default_rng(seed)
    inv = 1.0 / z
    best = (None, None, 0.0)
    n = len(d)
    for _ in range(iters):
        i, j = rng.choice(n, 2, replace=False)
        if abs(d[i] - d[j]) < 1e-6:
            continue
        a = (inv[i] - inv[j]) / (d[i] - d[j])
        b = inv[i] - a * d[i]
        if a <= 0:
            continue
        pred = a * d + b
        ok = np.abs(1.0 / np.maximum(pred, 1e-6) - z) < tol * z
        frac = ok.mean()
        if frac > best[2]:
            A = np.stack([d[ok], np.ones(ok.sum())], 1)
            sol, *_ = np.linalg.lstsq(A, inv[ok], rcond=None)
            best = (float(sol[0]), float(sol[1]), float(frac))
    return best


def save_ply(path: Path, pts: np.ndarray, cols: np.ndarray) -> None:
    """PLY binario con coordenadas float32 (lo leen Open3D, Blender, Godot y el visor web)."""
    pts = np.asarray(pts, dtype=np.float32).reshape(-1, 3)
    has_col = cols is not None and len(cols) == len(pts)
    dt = [("x", "<f4"), ("y", "<f4"), ("z", "<f4")]
    if has_col:
        dt += [("red", "u1"), ("green", "u1"), ("blue", "u1")]
    arr = np.empty(len(pts), dtype=dt)
    arr["x"], arr["y"], arr["z"] = pts[:, 0], pts[:, 1], pts[:, 2]
    head = ["ply", "format binary_little_endian 1.0", "comment Home Intelligence",
            f"element vertex {len(pts)}", "property float x", "property float y", "property float z"]
    if has_col:
        c = np.clip(np.asarray(cols), 0, 255).astype(np.uint8).reshape(-1, 3)
        arr["red"], arr["green"], arr["blue"] = c[:, 0], c[:, 1], c[:, 2]
        head += ["property uchar red", "property uchar green", "property uchar blue"]
    head.append("end_header")
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "wb") as f:
        f.write(("\n".join(head) + "\n").encode("ascii"))
        f.write(arr.tobytes())


def clean_cloud(pts: np.ndarray, cols: np.ndarray, voxel: float):
    import open3d as o3d
    pc = o3d.geometry.PointCloud(o3d.utility.Vector3dVector(pts))
    pc.colors = o3d.utility.Vector3dVector(cols.astype(np.float64) / 255.0)
    if voxel > 0:
        pc = pc.voxel_down_sample(voxel)
    if len(pc.points) > 50:
        pc, _ = pc.remove_statistical_outlier(nb_neighbors=16, std_ratio=2.0)
    return np.asarray(pc.points), (np.asarray(pc.colors) * 255).astype(np.uint8)
