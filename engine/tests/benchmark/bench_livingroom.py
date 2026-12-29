"""Prueba de referencia del motor contra el modelo exacto del living de prueba (Augmented ICL-NUIM).

Mide, con números, qué tan bien reconstruye el motor la habitación:
- cámaras: error de escala, error de posición (ATE), error de la dirección "arriba";
- nube densificada: puntos fuera de superficie (flotantes) y cobertura de la referencia;
- arquitectura: error de cada pared, piso y techo, cobertura de superficies estructurales,
  superficies abiertas, piezas flotantes, aberturas encontradas;
- objetos: encontrados, omitidos, duplicados, falsos, error de posición y de tamaño.

Sirve igual para resultados de la versión 0.1 y de la 0.2 (lee lo que exista).

Uso:
  python tests/benchmark/bench_livingroom.py --room-dir DATA/projects/<p>/rooms/<r> \
      --frames-dir CARPETA_FOTOS --dataset-dir CARPETA_REDWOOD_LIVINGROOM1 --out informe.json
La carpeta del dataset es la que crea open3d.data.RedwoodIndoorLivingRoom1() (livingroom.ply,
livingroom1-traj.txt, depth/).
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import cv2
import numpy as np

HERE = Path(__file__).parent
GT_FILE = HERE / "livingroom1_gt.json"
FX = FY = 525.0
CX, CY = 319.5, 239.5

# clases que se consideran el mismo tipo de objeto al comparar
COMPATIBLE = {
    "couch": {"couch", "bench", "sofa"},
    "chair": {"chair", "armchair", "stool"},
    "dining table": {"dining table", "coffee table", "desk", "table"},
    "tv": {"tv", "monitor", "laptop"},
    "lamp": {"lamp", "floor lamp"},
    "potted plant": {"potted plant", "vase", "plant"},
    "bowl": {"bowl", "vase", "cup"},
    "cabinet": {"cabinet", "sideboard", "wardrobe", "shelf", "nightstand"},
    "curtain": {"curtain"},
    "picture": {"picture"},
}


# ---------------------------------------------------------------- utilidades
def umeyama(src: np.ndarray, dst: np.ndarray, with_scale: bool = True, allow_reflection: bool = False):
    """dst ≈ s·R·src + t (Umeyama 1991). Con allow_reflection, R puede ser un espejo (det = -1)."""
    mu_s, mu_d = src.mean(0), dst.mean(0)
    S, D = src - mu_s, dst - mu_d
    cov = D.T @ S / len(src)
    U, sig, Vt = np.linalg.svd(cov)
    E = np.eye(3)
    if np.linalg.det(U) * np.linalg.det(Vt) < 0 and not allow_reflection:
        E[2, 2] = -1
    R = U @ E @ Vt
    s = float(np.trace(np.diag(sig) @ E) / (S ** 2).sum(1).mean()) if with_scale else 1.0
    t = mu_d - s * R @ mu_s
    return s, R, t


def read_traj(path: Path) -> list[np.ndarray]:
    lines = [l for l in path.read_text().splitlines() if l.strip()]
    out = []
    for i in range(0, len(lines), 5):
        out.append(np.array([[float(v) for v in lines[i + k].split()] for k in range(1, 5)]))
    return out


def load_gt_cloud(dataset: Path, voxel: float):
    import open3d as o3d
    pc = o3d.io.read_point_cloud(str(dataset / "livingroom.ply")).voxel_down_sample(voxel)
    return np.asarray(pc.points)


def kd_dist(ref: np.ndarray, q: np.ndarray) -> np.ndarray:
    from scipy.spatial import cKDTree
    if len(ref) == 0:
        return np.full(len(q), np.inf)
    return cKDTree(ref).query(q, k=1, workers=-1)[0]


def read_ply_points(path: Path) -> np.ndarray:
    import open3d as o3d
    return np.asarray(o3d.io.read_point_cloud(str(path)).points)


# ---------------------------------------------------------------- cámaras
def camera_centers_room(room_dir: Path, res: dict) -> dict[str, np.ndarray]:
    """Centro de cada cámara en el marco de la habitación (metros estimados, Y arriba)."""
    cams = json.loads((room_dir / "results" / "camera_data.json").read_text())["images"]
    frame = (res.get("reconstruction") or {}).get("room_frame") or {}
    M = frame.get("room_from_colmap")
    if M is None:
        # resultados 0.1: el marco no se guardaba. Se recupera comparando la nube de COLMAP
        # con sparse.ply (son los mismos puntos, en el mismo orden).
        import pycolmap
        sparse = room_dir / "results" / "reconstruction" / "colmap" / "sparse"
        recs = [pycolmap.Reconstruction(str(d)) for d in sparse.iterdir() if d.is_dir()]
        rec = max(recs, key=lambda r: r.num_reg_images())
        P = np.array([p.xyz for p in rec.points3D.values()])
        Q = read_ply_points(room_dir / "results" / "point_cloud" / "sparse.ply").astype(np.float64)
        if len(P) != len(Q):
            raise SystemExit("no se pudo recuperar el marco de la habitación (nubes distintas)")
        # mismo conjunto de puntos en otro orden: se ordenan por distancia al centro (no cambia
        # con rotación, traslación, escala ni espejo) y se ajusta una transformación lineal
        ip = np.argsort(np.linalg.norm(P - P.mean(0), axis=1))
        iq = np.argsort(np.linalg.norm(Q - Q.mean(0), axis=1))
        A = np.c_[P[ip], np.ones(len(P))]
        X, *_ = np.linalg.lstsq(A, Q[iq], rcond=None)
        if np.median(np.abs(A @ X - Q[iq])) > 1e-4:
            raise SystemExit("el marco recuperado no coincide con sparse.ply")
        M = np.eye(4); M[:3, :3] = X[:3].T; M[:3, 3] = X[3]
    M = np.array(M)
    mirrored = bool(np.linalg.det(M[:3, :3]) < 0)
    out = {}
    for iid, c in cams.items():
        if c.get("pose"):
            cw = np.array(c["pose"]["center_world"])
            out[iid] = M[:3, :3] @ cw + M[:3, 3]
    return out, mirrored


# ---------------------------------------------------------------- arquitectura
def load_structural_mesh(room_dir: Path):
    """Triángulos estructurales (piso, paredes, techo) del GLB visual, en el marco de la habitación."""
    import trimesh
    res_dir = room_dir / "results" / "reconstruction"
    cands = [res_dir / "architecture.glb", res_dir / "room_visual.glb"]
    glb = next((c for c in cands if c.exists()), None)
    if glb is None:
        return None, {}
    scene = trimesh.load(str(glb), force="scene")
    parts = {}
    exterior = {}
    for node in scene.graph.nodes_geometry:
        T, gname = scene.graph[node]
        low = node.lower()
        if any(k in low for k in ("-col", "nav", "marco")):
            continue
        if low == "exterior":
            m = scene.geometry[gname].copy(); m.apply_transform(T); exterior[node] = m
            continue
        if not any(k in low for k in ("piso", "suelo", "pared", "muro", "techo", "columna")):
            continue
        m = scene.geometry[gname].copy()
        m.apply_transform(T)
        parts[node] = m
    return glb.name, parts, exterior


def surface_samples(parts: dict, spacing: float = 0.03):
    import trimesh
    pts, nrm, names = [], [], []
    for name, m in parts.items():
        n = max(50, int(m.area / spacing ** 2))
        p, fi = trimesh.sample.sample_surface_even(m, n, seed=0) if hasattr(trimesh.sample, "sample_surface_even") \
            else trimesh.sample.sample_surface(m, n)
        pts.append(p); nrm.append(m.face_normals[fi]); names += [name] * len(p)
    if not pts:
        return np.zeros((0, 3)), np.zeros((0, 3)), []
    return np.concatenate(pts), np.concatenate(nrm), names


def mesh_health(parts: dict) -> dict:
    """Superficies abiertas y piezas flotantes de la geometría arquitectónica.
    Las partes se evalúan juntas (en la 0.2 son caras de un único sólido)."""
    import trimesh
    if not parts:
        return {}
    allm = trimesh.util.concatenate(list(parts.values()))
    allm.merge_vertices(digits_vertex=5, merge_tex=True, merge_norm=True)
    e = allm.edges_sorted
    uniq, cnt = np.unique(e, axis=0, return_counts=True)
    boundary_edges = int((cnt == 1).sum())
    open_parts = [] if boundary_edges == 0 else [n for n, m in parts.items() if not m.is_watertight]
    # pieza flotante: su caja no toca la caja de ninguna otra pieza (margen 2 cm)
    boxes = {n: m.bounds for n, m in parts.items()}
    floating = []
    for n, b in boxes.items():
        touch = False
        for k, c in boxes.items():
            if k == n:
                continue
            if np.all(b[0] <= c[1] + 0.02) and np.all(c[0] <= b[1] + 0.02):
                touch = True
                break
        if not touch and len(boxes) > 1:
            floating.append(n)
    return {"pieces": len(parts), "closed_surface": boundary_edges == 0, "open_pieces": open_parts,
            "boundary_edges": boundary_edges, "floating_pieces": floating}


# ---------------------------------------------------------------- objetos
def gt_points_in_box(G: np.ndarray, o: dict, pad=0.0):
    lo, hi = np.array(o["min"]) - pad, np.array(o["max"]) + pad
    return G[np.all((G >= lo) & (G <= hi), 1)]


def visibility(G_obj: np.ndarray, poses: list[np.ndarray], depths: list[np.ndarray]) -> int:
    """Cantidad de fotos del subconjunto donde se ve al menos el 15 % del objeto (sin taparse)."""
    if len(G_obj) == 0:
        return 0
    n = 0
    for T, D in zip(poses, depths):
        Rinv = T[:3, :3].T
        pc = (Rinv @ (G_obj - T[:3, 3]).T).T
        z = pc[:, 2]
        ok = z > 0.1
        u = np.round(pc[ok, 0] / z[ok] * FX + CX).astype(int)
        v = np.round(pc[ok, 1] / z[ok] * FY + CY).astype(int)
        inside = (u >= 0) & (u < D.shape[1]) & (v >= 0) & (v < D.shape[0])
        if inside.sum() == 0:
            continue
        d = D[v[inside], u[inside]]
        seen = np.abs(d - z[ok][inside]) < 0.05
        if seen.sum() >= 0.15 * len(G_obj):
            n += 1
    return n


def draw_plan(path, gt, parts, to_gt, objs, s, report, label, C_gt, est, ids, frame_of, traj, px=110):
    """Planta (vista desde arriba) en el marco de la referencia: verde = referencia, blanco = paredes
    reconstruidas, colores = muebles reconstruidos. Todo alineado con las cámaras (Sim3)."""
    import math
    room = gt["room"]
    wx = {w["id"]: w["pos"] for w in room["walls"]}
    x0, x1, z0, z1 = wx["x-"] - 1.0, wx["x+"] + 1.0, wx["z-"] - 1.0, wx["z+"] + 1.0
    W, H = int((x1 - x0) * px), int((z1 - z0) * px) + 90
    img = np.full((H, W, 3), 22, np.uint8)
    P = lambda x, z: (int((x - x0) * px), int((z - z0) * px) + 60)
    cv2.rectangle(img, P(wx["x-"], wx["z-"]), P(wx["x+"], wx["z+"]), (90, 200, 90), 3)
    for o in gt["objects"]:
        cv2.rectangle(img, P(o["min"][0], o["min"][2]), P(o["max"][0], o["max"][2]), (70, 150, 70), 1)
    if parts:
        S, Nn, _ = surface_samples(parts, 0.03)
        Sg = to_gt(S)
        R_only = to_gt(np.eye(3)) - to_gt(np.zeros((1, 3)))
        Ng = Nn @ R_only.T
        walls = np.abs(Ng[:, 1]) < 0.3
        for q in Sg[walls][::2]:
            cv2.circle(img, P(q[0], q[2]), 1, (235, 235, 235), -1)
    pal = [(245, 135, 66), (35, 166, 245), (120, 200, 80), (90, 80, 230), (240, 110, 160), (200, 190, 40)]
    for k, o in enumerate(objs):
        if not o.get("position_m") or not o.get("size_m"):
            continue
        w, h, d = o["size_m"]; x, y, z = o["position_m"]
        th = o.get("yaw_rad") or 0.0
        cs = []
        for sx, sz in ((-1, -1), (1, -1), (1, 1), (-1, 1)):
            lx, lz = sx * w / 2, sz * d / 2
            cs.append([x + lx * math.cos(th) + lz * math.sin(th), y, z - lx * math.sin(th) + lz * math.cos(th)])
        q = to_gt(np.array(cs))
        col = pal[k % len(pal)]
        cv2.polylines(img, [np.array([P(p[0], p[2]) for p in q], np.int32)], True, col, 2)
        c = q.mean(0)
        cv2.putText(img, f"{o['id'][4:]} {o['class']}", P(c[0] - 0.3, c[2]), cv2.FONT_HERSHEY_SIMPLEX, 0.38, col, 1, cv2.LINE_AA)
    for c in C_gt:
        cv2.circle(img, P(c[0], c[2]), 2, (60, 60, 200), -1)
    a = report.get("architecture", {}); ob = report.get("objects", {}); cam = report.get("cameras", {})
    lines = [f"{label}: verde = modelo exacto; blanco = paredes reconstruidas; color = muebles",
             f"superficies {a.get('planes_found', '-')}, error medio {a.get('mean_abs_plane_error_m', '-')} m, "
             f"cobertura {a.get('structural_coverage_10cm_metric', '-')}, escala {cam.get('scale_error', '-'):+}, "
             f"espejada {'sí' if cam.get('mirrored_room_frame') else 'no'}",
             f"muebles: encontrados {ob.get('found', '-')}, duplicados {ob.get('duplicates', '-')}, "
             f"falsos {len(ob.get('false_positives', []))}, flotando {len(ob.get('floating_or_sunken', []))}"]
    for i, t in enumerate(lines):
        cv2.putText(img, t, (10, 18 + i * 17), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (255, 255, 255), 1, cv2.LINE_AA)
    cv2.imwrite(str(path), img)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--room-dir", required=True)
    ap.add_argument("--frames-dir", required=True)
    ap.add_argument("--dataset-dir", required=True)
    ap.add_argument("--out", default=None)
    ap.add_argument("--label", default="")
    ap.add_argument("--plan-png", default=None, help="planta comparada con la referencia (PNG)")
    a = ap.parse_args()
    room_dir, frames, dataset = Path(a.room_dir), Path(a.frames_dir), Path(a.dataset_dir)
    gt = json.loads(GT_FILE.read_text(encoding="utf-8"))
    res = json.loads((room_dir / "results" / "results.json").read_text(encoding="utf-8"))
    imgs = json.loads((room_dir / "images.json").read_text(encoding="utf-8"))
    files = sorted(frames.glob("*.jpg"))
    frame_of = {im["id"]: int(files[im["meta"]["sequence"]].stem) for im in imgs}
    traj = read_traj(dataset / "livingroom1-traj.txt")
    report = {"label": a.label, "engine_version": res.get("engine_version"), "images": len(imgs)}

    # ---------- cámaras
    est, mirrored = camera_centers_room(room_dir, res)
    ids = [i for i in est if i in frame_of]
    C_est = np.stack([est[i] for i in ids])
    C_gt = np.stack([traj[frame_of[i]][:3, 3] for i in ids])
    s, R, t = umeyama(C_est, C_gt, allow_reflection=mirrored)
    cam_err = np.linalg.norm(s * (R @ C_est.T).T + t - C_gt, axis=1)
    ate = float(np.sqrt((cam_err ** 2).mean()))
    up_err = float(np.degrees(np.arccos(np.clip((R @ np.array([0, 1.0, 0]))[1], -1, 1))))
    # con espejo, las normales también se transforman con R (det -1 conserva perpendicularidad)
    # rotación con escala propia (para medir errores en metros reales del modelo)
    t_metric = C_gt.mean(0) - R @ C_est.mean(0)

    def to_gt(P, metric=False):
        P = np.atleast_2d(P)
        return (R @ P.T).T + t_metric if metric else s * (R @ P.T).T + t

    report["cameras"] = {
        "registered": len(ids),
        "mirrored_room_frame": mirrored,
        "scale_error": round(1.0 / s - 1.0, 4),
        "scale_error_note": "positivo = el modelo es más grande que la realidad",
        "ate_m_after_scale": round(ate, 4),
        "camera_error_median_m": round(float(np.median(cam_err)), 4),
        "cameras_off_by_more_than_30cm": int((cam_err > 0.3).sum()),
        "up_error_deg": round(up_err, 2),
    }

    G = load_gt_cloud(dataset, 0.02)
    depths, poses = [], []
    for i in ids:
        f = frame_of[i]
        dpath = dataset / "depth" / f"{f:05d}.png"
        if dpath.exists():
            depths.append(cv2.imread(str(dpath), cv2.IMREAD_UNCHANGED).astype(np.float64) / 1000.0)
            poses.append(traj[f])

    # ---------- profundidad monocular alineada vs profundidad de referencia
    sc = ((res.get("reconstruction") or {}).get("scale") or {}).get("scale") or 1.0
    cams_all = json.loads((room_dir / "results" / "camera_data.json").read_text())["images"]
    dinfo = {d["image_id"]: d for d in (res.get("depth_maps") or []) if isinstance(d, dict)}
    rels, used_imgs = [], 0
    for i in ids:
        al = (cams_all.get(i) or {}).get("depth_alignment")
        di = dinfo.get(i)
        f = frame_of[i]
        dpath = dataset / "depth" / f"{f:05d}.png"
        mpath = room_dir / "results" / "depth_maps" / f"{i}.png"
        if not al or not di or not dpath.exists() or not mpath.exists():
            continue
        if "metric_png_scale" in di:
            z = cv2.imread(str(mpath), cv2.IMREAD_UNCHANGED).astype(np.float64) / di["metric_png_scale"]
            z_m = z * s  # metros del motor -> metros reales
        else:
            v = cv2.imread(str(mpath), cv2.IMREAD_UNCHANGED).astype(np.float64) / 65535.0
            disp = di["p1"] + v * (di["p99"] - di["p1"])
            inv = al["a"] * disp + al["b"]
            z_m = np.where(inv > 1e-6, 1.0 / np.maximum(inv, 1e-6), 0) * sc * s
        g = cv2.imread(str(dpath), cv2.IMREAD_UNCHANGED).astype(np.float64) / 1000.0
        if g.shape != z_m.shape:
            z_m = cv2.resize(z_m, (g.shape[1], g.shape[0]), interpolation=cv2.INTER_NEAREST)
        ok = (g > 0.1) & (z_m > 0.05)
        if ok.sum() < 100:
            continue
        rels.append(float(np.median(np.abs(z_m[ok] - g[ok]) / g[ok])))
        used_imgs += 1
    report["depth"] = {"images": used_imgs,
                       "abs_rel_median": round(float(np.median(rels)), 4) if rels else None,
                       "abs_rel_worst": round(float(np.max(rels)), 4) if rels else None,
                       "note": "error relativo de la profundidad por foto después de corregir la escala global"}

    # GT visible en el subconjunto (para medir cobertura sólo de lo fotografiado)
    Gs = G[::3]
    vis = np.zeros(len(Gs), bool)
    for T, D in zip(poses, depths):
        pc = (T[:3, :3].T @ (Gs - T[:3, 3]).T).T
        z = pc[:, 2]
        ok = z > 0.1
        u = np.full(len(Gs), -1); v = np.full(len(Gs), -1)
        u[ok] = np.round(pc[ok, 0] / z[ok] * FX + CX).astype(int)
        v[ok] = np.round(pc[ok, 1] / z[ok] * FY + CY).astype(int)
        inside = ok & (u >= 0) & (u < D.shape[1]) & (v >= 0) & (v < D.shape[0])
        idx = np.where(inside)[0]
        vis[idx[np.abs(D[v[idx], u[idx]] - z[idx]) < 0.04]] = True
    room = gt["room"]
    wx = {w["id"]: w for w in room["walls"]}
    x0, x1 = wx["x-"]["pos"], wx["x+"]["pos"]
    z0, z1 = wx["z-"]["pos"], wx["z+"]["pos"]
    fl, ce = room["floor_y"], room["ceiling_y"]
    in_fp = (Gs[:, 0] > x0 - 0.05) & (Gs[:, 0] < x1 + 0.05) & (Gs[:, 2] > z0 - 0.05) & (Gs[:, 2] < z1 + 0.05)
    struct = in_fp & ((np.abs(Gs[:, 1] - fl) < 0.03) | (np.abs(Gs[:, 1] - ce) < 0.03) |
                      (np.abs(Gs[:, 0] - x0) < 0.03) | (np.abs(Gs[:, 0] - x1) < 0.03) |
                      (np.abs(Gs[:, 2] - z0) < 0.03) | (np.abs(Gs[:, 2] - z1) < 0.03))
    report["reference"] = {"structural_points_visible": int((struct & vis).sum()),
                           "structural_points_total": int(struct.sum())}

    # ---------- nube densificada
    pc_info = res.get("point_cloud") or {}
    dense_file = (pc_info.get("dense") or {}).get("file")
    if dense_file and (room_dir / "results" / dense_file).exists():
        Dn = read_ply_points(room_dir / "results" / dense_file)
        Dg = to_gt(Dn)
        d = kd_dist(G, Dg)
        dd = kd_dist(Dg, Gs[struct & vis])
        report["dense_cloud"] = {
            "points": len(Dn),
            "median_error_m": round(float(np.median(d)), 4),
            "p90_error_m": round(float(np.percentile(d, 90)), 4),
            "floating_fraction_gt_10cm": round(float((d > 0.10).mean()), 4),
            "structural_coverage_10cm": round(float((dd < 0.10).mean()), 4),
        }
    tsdf_file = (res.get("reconstruction") or {}).get("tsdf", {}) or {}
    if isinstance(tsdf_file, dict) and tsdf_file.get("file") and (room_dir / "results" / tsdf_file["file"]).exists():
        import trimesh
        m = trimesh.load(str(room_dir / "results" / tsdf_file["file"]), force="mesh")
        P = to_gt(np.asarray(m.sample(200000)))
        d = kd_dist(G, P)
        report["tsdf_mesh"] = {"median_error_m": round(float(np.median(d)), 4),
                               "floating_fraction_gt_10cm": round(float((d > 0.10).mean()), 4),
                               "structural_coverage_10cm": round(float((kd_dist(P, Gs[struct & vis]) < 0.10).mean()), 4)}

    # ---------- arquitectura
    glb_name, parts, exterior = load_structural_mesh(room_dir)
    arch = {"source": glb_name, "pieces": len(parts)}
    if parts:
        S, Nn, names = surface_samples(parts)
        Sg_m = to_gt(S, metric=True)
        Sg = to_gt(S)
        Ng = (R @ Nn.T).T
        planes = {}
        defs = [("piso", 1, fl, 1), ("techo", 1, ce, -1)] + \
               [(f"pared {w['id']}", 0 if w["axis"] == "x" else 2, w["pos"], w["inward"]) for w in room["walls"]]
        for name, ax, pos, inward in defs:
            for key, P in (("metric", Sg_m), ("after_scale", Sg)):
                sel = (Ng[:, ax] * inward > 0.9) & (np.abs(P[:, ax] - pos) < 0.6)
                if sel.sum() < 20:
                    planes.setdefault(name, {})[key] = None
                    continue
                off = float(np.median(P[sel, ax]) - pos)
                planes.setdefault(name, {})[key] = round(off, 3)
        arch["plane_offsets_m"] = planes
        found = [v["metric"] for v in planes.values() if v.get("metric") is not None]
        arch["planes_found"] = f"{len(found)} de {len(defs)}"
        arch["mean_abs_plane_error_m"] = round(float(np.mean(np.abs(found))), 3) if found else None
        found_s = [v["after_scale"] for v in planes.values() if v.get("after_scale") is not None]
        arch["mean_abs_plane_error_after_scale_m"] = round(float(np.mean(np.abs(found_s))), 3) if found_s else None
        target = Gs[struct & vis]
        arch["structural_coverage_10cm"] = round(float((kd_dist(Sg, target) < 0.10).mean()), 4)
        arch["structural_coverage_10cm_metric"] = round(float((kd_dist(Sg_m, target) < 0.10).mean()), 4)
        # superficies de más: muestras estructurales lejos de cualquier superficie real
        dd = kd_dist(G, Sg)
        arch["surface_far_from_reference_fraction"] = round(float((dd > 0.15).mean()), 4)
        arch.update(mesh_health({**parts, **exterior}))
    report["architecture"] = arch

    # aberturas
    arch_json = room_dir / "results" / "reconstruction" / "architecture.json"
    op_rep = {"reference": len(gt["openings"]), "found": 0, "matched": []}
    if arch_json.exists():
        A = json.loads(arch_json.read_text(encoding="utf-8"))
        ops = A.get("openings", [])
        op_rep["found"] = len(ops)
        for g in gt["openings"]:
            w = wx[g["wall"]]
            ax = 0 if w["axis"] == "x" else 2
            uax = 2 if ax == 0 else 0
            best = None
            for o in ops:
                c = to_gt(np.array(o["center"]))[0]
                if abs(c[ax] - w["pos"]) > 0.4:
                    continue
                inside = g["u"][0] - 0.3 <= c[uax] <= g["u"][1] + 0.3 and g["y"][0] - 0.3 <= c[1] <= g["y"][1] + 0.3
                if inside:
                    best = {"reference": g["kind"], "found_as": o.get("kind"), "width_m": o.get("width_m"),
                            "height_m": o.get("height_m"),
                            "reference_width_m": round(g["u"][1] - g["u"][0], 2),
                            "reference_height_m": round(g["y"][1] - g["y"][0], 2)}
                    break
            op_rep["matched"].append(best or {"reference": g["kind"], "found_as": None})
    report["openings"] = op_rep

    # ---------- objetos
    objs = res.get("objects") or []
    gt_objs = gt["objects"]
    for g in gt_objs:
        g["_visible_frames"] = visibility(gt_points_in_box(G, g, 0.0)[::2], poses, depths)
    placed = []
    for o in objs:
        if not o.get("position_m") or not o.get("size_m"):
            continue
        w, h, d = o["size_m"]
        x, y, z = o["position_m"]
        c = np.array([x, y + h / 2, z])
        placed.append({"id": o["id"], "class": o["class"], "center_s": to_gt(c)[0], "center_m": to_gt(c, True)[0],
                       "size": np.array([w, h, d]) / s, "bottom": y})
    used = {}
    matches, false_pos = [], []
    for p in placed:
        best, bd = None, 1e9
        for g in gt_objs:
            if p["class"] not in COMPATIBLE.get(g["class"], {g["class"]}):
                continue
            lo, hi = np.array(g["min"]) - 0.3, np.array(g["max"]) + 0.3
            if np.all(p["center_s"] >= lo) and np.all(p["center_s"] <= hi):
                gc = (np.array(g["min"]) + np.array(g["max"])) / 2
                dist = float(np.linalg.norm((p["center_s"] - gc)[[0, 2]]))
                if dist < bd:
                    best, bd = g, dist
        if best is None:
            false_pos.append(p["id"] + " " + p["class"])
            continue
        used.setdefault(best["id"], []).append((bd, p))
    dup = 0
    for gid, lst in used.items():
        lst.sort(key=lambda t: t[0])
        g = next(o for o in gt_objs if o["id"] == gid)
        gsz = np.array(g["max"]) - np.array(g["min"])
        d, p = lst[0]
        hs_est, hs_gt = sorted(p["size"][[0, 2]]), sorted(gsz[[0, 2]])
        gc = (np.array(g["min"]) + np.array(g["max"])) / 2
        matches.append({"reference": gid, "found": p["id"], "class": p["class"],
                        "position_error_m": round(d, 3),
                        "position_error_metric_m": round(float(np.linalg.norm((p["center_m"] - gc)[[0, 2]])), 3),
                        "size_error_m": [round(float(abs(hs_est[0] - hs_gt[0])), 2), round(float(abs(p["size"][1] - gsz[1])), 2),
                                         round(float(abs(hs_est[1] - hs_gt[1])), 2)],
                        "extra_copies": len(lst) - 1})
        dup += len(lst) - 1
    detectable = {"couch", "chair", "dining table", "tv", "potted plant", "bowl"}
    det_classes = set(((res.get("models") or {}).get("detector") or {}).get("classes") or [])
    if det_classes:
        detectable = {g["class"] for g in gt_objs if (COMPATIBLE.get(g["class"], {g["class"]}) & det_classes)}
    visible = [g for g in gt_objs if g["_visible_frames"] >= 2]
    omitted = [g["id"] for g in visible if g["id"] not in used and g["class"] in detectable]
    not_detectable = [g["id"] for g in visible if g["class"] not in detectable]
    floating = [p["id"] for p in placed if p["class"] in ("couch", "chair", "dining table", "bed", "potted plant")
                and abs(p["bottom"]) > 0.10]
    report["objects"] = {
        "reported": len(objs), "placed_in_3d": len(placed), "without_position": len(objs) - len(placed),
        "reference_visible": len(visible), "reference_visible_ids": [g["id"] for g in visible],
        "found": len(matches), "omitted": omitted, "not_detectable_with_current_model": not_detectable,
        "duplicates": dup, "false_positives": false_pos,
        "mean_position_error_m": round(float(np.mean([m["position_error_m"] for m in matches])), 3) if matches else None,
        "floating_or_sunken": floating,
        "matches": matches,
    }
    if a.plan_png:
        draw_plan(Path(a.plan_png), gt, parts, to_gt, objs, s, report, a.label, C_gt, est, ids, frame_of, traj)
    txt = json.dumps(report, ensure_ascii=False, indent=2, default=lambda o: o.tolist() if hasattr(o, "tolist") else str(o))
    if a.out:
        Path(a.out).write_text(txt, encoding="utf-8")
    print(txt)


if __name__ == "__main__":
    main()
