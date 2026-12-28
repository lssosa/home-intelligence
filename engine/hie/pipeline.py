"""Orquestación del procesamiento de una habitación. Cada etapa usa un módulo reemplazable."""
from __future__ import annotations

import shutil
import time
import traceback
from collections import Counter
from pathlib import Path
from typing import Callable, Optional

import cv2
import numpy as np
from PIL import Image, ImageOps

from . import models_catalog, storage
from .config import VERSION, settings
from .modules import base, capture_validator, depth as depth_mod, export, multiview, reconstruction, spatial
from .modules import recognition  # noqa: F401  (registra detectores)
from .modules.segmentation import make_segmenter, save_masks
from .schemas import ProcessOptions

STAGES = [
    ("prepare", "Preparar fotos"),
    ("validate", "Validar captura"),
    ("detect", "Reconocer objetos"),
    ("segment", "Segmentar objetos"),
    ("depth", "Estimar profundidad"),
    ("reconstruct", "Reconstruir con COLMAP"),
    ("spatial", "Ubicar objetos en 3D"),
    ("associate", "Asociar objetos entre fotos"),
    ("export", "Generar resultados"),
]
WEIGHTS = {"prepare": 3, "validate": 5, "detect": 15, "segment": 15, "depth": 15, "reconstruct": 25,
           "spatial": 8, "associate": 6, "export": 8}

PALETTE = [(66, 135, 245), (245, 166, 35), (80, 200, 120), (230, 80, 90), (160, 110, 240),
           (40, 190, 200), (240, 120, 200), (150, 160, 60), (90, 90, 90), (250, 210, 70)]


class StageReporter:
    def __init__(self, cb: Callable[[str, str, str, float], None]):
        self.cb = cb
        self.done = 0.0

    def start(self, key, detail=""):
        self.cb(key, "running", detail, self.done / sum(WEIGHTS.values()))

    def finish(self, key, status="done", detail=""):
        self.done += WEIGHTS[key]
        self.cb(key, status, detail, self.done / sum(WEIGHTS.values()))

    def partial(self, key, frac, detail=""):
        self.cb(key, "running", detail, (self.done + WEIGHTS[key] * frac) / sum(WEIGHTS.values()))


def _load_upright(path: Path, max_side: int) -> tuple[np.ndarray, float, tuple[int, int]]:
    im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
    ow, oh = im.size
    s = min(1.0, max_side / max(ow, oh))
    if s < 1.0:
        im = im.resize((round(ow * s), round(oh * s)), Image.LANCZOS)
    return cv2.cvtColor(np.asarray(im), cv2.COLOR_RGB2BGR), s, (ow, oh)


def process_room(room_id: str, options: ProcessOptions, report: Callable) -> dict:
    t_start = time.time()
    rep = StageReporter(report)
    room = storage.get_room(room_id)
    records = storage.list_images(room_id)
    if not records:
        raise ValueError("La habitación no tiene fotos.")
    out = storage.results_dir(room_id)
    for sub in ("work", "annotated", "depth_maps", "segmentation_masks", "point_cloud", "reconstruction"):
        d = out / sub
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True)
    timings, notes = {}, []

    # 1. preparar
    rep.start("prepare")
    t = time.time()
    imgs, metas = [], []
    for rec in records:
        img, s, (ow, oh) = _load_upright(storage.images_dir(room_id) / rec.filename, settings.work_max_side)
        cv2.imwrite(str(out / "work" / f"{rec.id}.jpg"), img, [cv2.IMWRITE_JPEG_QUALITY, 95])
        m = rec.meta.model_dump()
        m["ref_width"] = ow if ow >= oh else oh
        if m.get("focal_length_px"):
            # la focal del teléfono viene referida al lado largo del sensor
            m["focal_length_px"] = float(m["focal_length_px"])
        imgs.append(img)
        metas.append(m)
    h0, w0 = imgs[0].shape[:2]
    timings["prepare"] = time.time() - t
    rep.finish("prepare", detail=f"{len(imgs)} fotos")

    # 2. validar
    rep.start("validate")
    t = time.time()
    capture = capture_validator.assess_sequence(imgs, [m.get("yaw_deg") for m in metas])
    for rec, q in zip(records, capture["images"]):
        rec.quality = q
    storage.save_images(room_id, records)
    storage.write_json(out / "capture.json", capture)
    timings["validate"] = time.time() - t
    bad = sum(1 for q in capture["images"] if not q["ok"])
    rep.finish("validate", detail=f"{bad} foto(s) con problemas" if bad else "todas las fotos pasan")

    # 3. detectar
    rep.start("detect")
    t = time.time()
    detector = base.create("detector", settings.detector, score_threshold=settings.detector_score_threshold)
    per_img_dets = []
    for i, img in enumerate(imgs):
        per_img_dets.append([d for d in detector.detect(img) if d["category"] not in ("persona",)])
        rep.partial("detect", (i + 1) / len(imgs), f"foto {i + 1}/{len(imgs)}")
    timings["detect"] = time.time() - t
    n_dets = sum(len(d) for d in per_img_dets)
    rep.finish("detect", detail=f"{n_dets} detecciones con {detector.info.key}")

    # 4. segmentar
    masks_all: list[list[np.ndarray]] = []
    seg_name = "ninguno"
    if options.run_segmentation:
        rep.start("segment")
        t = time.time()
        seg = make_segmenter(settings.segmenter)
        seg_name = seg.name
        for i, (img, dets) in enumerate(zip(imgs, per_img_dets)):
            ms = seg.segment(img, [d["bbox"] for d in dets])
            masks_all.append(ms)
            save_masks(ms, img.shape, out / "segmentation_masks" / f"{records[i].id}.png")
            rep.partial("segment", (i + 1) / len(imgs), f"foto {i + 1}/{len(imgs)}")
        timings["segment"] = time.time() - t
        rep.finish("segment", detail=f"{seg_name}")
    else:
        rep.finish("segment", "skipped", "desactivado")
    if not masks_all:
        masks_all = [[_box_mask(img.shape, d["bbox"]) for d in dets] for img, dets in zip(imgs, per_img_dets)]

    # colores medios
    for img, dets, ms in zip(imgs, per_img_dets, masks_all):
        for d, m in zip(dets, ms):
            px = img[m] if m.any() else img.reshape(-1, 3)
            b, g, r = np.median(px, 0)
            d["color_rgb"] = [int(r), int(g), int(b)]

    # 5. profundidad
    disps: list[Optional[np.ndarray]] = [None] * len(imgs)
    depth_info = []
    if options.run_depth:
        rep.start("depth")
        t = time.time()
        try:
            dm = base.create("depth", "depth_anything_v2_small")
            for i, img in enumerate(imgs):
                disps[i] = dm.predict(img)
                info = depth_mod.save_depth(disps[i], out / "depth_maps" / f"{records[i].id}.png",
                                            out / "depth_maps" / f"{records[i].id}_preview.jpg")
                depth_info.append({"image_id": records[i].id, **info})
                ranks = spatial.relative_depth_ranks(disps[i], masks_all[i])
                for d, r in zip(per_img_dets[i], ranks):
                    d["relative_depth"] = r
                rep.partial("depth", (i + 1) / len(imgs), f"foto {i + 1}/{len(imgs)}")
            timings["depth"] = time.time() - t
            rep.finish("depth", detail="Depth Anything V2 Small (relativa)")
        except base.ModuleUnavailable as e:
            notes.append(f"Profundidad no disponible: {e}")
            rep.finish("depth", "skipped", str(e))
    else:
        rep.finish("depth", "skipped", "desactivado")

    # 6. reconstrucción
    sfm = {"ok": False, "reason": "desactivada"}
    if options.run_reconstruction and len(imgs) >= 3:
        rep.start("reconstruct", "COLMAP: puntos, emparejamiento y poses")
        t = time.time()
        focal = None
        if metas[0].get("focal_length_px"):
            focal = metas[0]["focal_length_px"] * max(w0, h0) / metas[0]["ref_width"]
        elif metas[0].get("focal_length_mm") and metas[0].get("sensor_width_mm"):
            focal = metas[0]["focal_length_mm"] / metas[0]["sensor_width_mm"] * max(w0, h0)
        same_size = all(im.shape[:2] == (h0, w0) for im in imgs)
        try:
            if not same_size:
                raise RuntimeError("las fotos tienen tamaños distintos (mezcla de vertical y horizontal)")
            sfm = reconstruction.run_sfm(out / "work", out / "reconstruction" / "colmap", focal, (w0, h0))
        except Exception as e:  # noqa: BLE001
            sfm = {"ok": False, "reason": f"error de COLMAP: {e}"}
        timings["reconstruct"] = time.time() - t
        rep.finish("reconstruct", "done" if sfm["ok"] else "failed",
                   f"{sfm.get('registered', 0)}/{len(imgs)} fotos ubicadas" if sfm["ok"] else sfm["reason"])
    else:
        if len(imgs) < 3:
            sfm = {"ok": False, "reason": "hacen falta al menos 3 fotos"}
        rep.finish("reconstruct", "skipped", sfm["reason"])

    # 7. ubicación espacial
    rep.start("spatial")
    t = time.time()
    flat = []
    for i, dets in enumerate(per_img_dets):
        for j, d in enumerate(dets):
            d = dict(d)
            d["image_index"] = i
            d["mask_index"] = j
            K, ksrc = spatial.intrinsics(imgs[i].shape[1], imgs[i].shape[0], metas[i])
            d["bearing"] = spatial.bearing(d["bbox"], K)
            if metas[i].get("yaw_deg") is not None:
                d["bearing"]["compass_deg"] = round((metas[i]["yaw_deg"] + d["bearing"]["horizontal_deg"]) % 360, 1)
            flat.append(d)
    centers: list[Optional[np.ndarray]] = [None] * len(flat)
    boxes3d: list[Optional[dict]] = [None] * len(flat)
    scale = None
    up = e1 = e2 = None
    dense_pts, dense_cols = [], []
    aligned = {}
    frame = None
    frame_info = {}
    if sfm["ok"]:
        pts = sfm["points"]
        up = reconstruction.up_vector(sfm["cameras"])
        e1, e2 = reconstruction.horizontal_basis(up, pts)
        for i, rec in enumerate(records):
            cam = sfm["cameras"].get(f"{rec.id}.jpg")
            if cam is None or disps[i] is None:
                continue
            R, tt = np.array(cam["R_cam_from_world"]), np.array(cam["t_cam_from_world"])
            f, cx, cy = cam["params"][:3]
            K = np.array([[f, 0, cx], [0, f, cy], [0, 0, 1.0]])
            obs = cam["observations"]
            if len(obs) < 12:
                continue
            xy = np.array([[o[0], o[1]] for o in obs])
            Xw = np.array([[o[2], o[3], o[4]] for o in obs])
            z = (R @ Xw.T).T[:, 2] + tt[2]
            hh, ww = disps[i].shape
            xi = np.clip(np.round(xy[:, 0]).astype(int), 0, ww - 1)
            yi = np.clip(np.round(xy[:, 1]).astype(int), 0, hh - 1)
            ok = z > 1e-6
            a, b, frac = reconstruction.fit_inverse_depth(disps[i][yi[ok], xi[ok]], z[ok])
            if a is None or frac < 0.4:
                continue
            aligned[rec.id] = {"a": a, "b": b, "inlier_fraction": round(frac, 3), "points": int(ok.sum())}
            # nube densificada
            step = 6
            ys, xs = np.mgrid[0:hh:step, 0:ww:step]
            inv = a * disps[i][ys, xs] + b
            good = inv > 1e-6
            zz = 1.0 / inv[good]
            near_far = np.percentile(z[ok], 98) * 1.5
            keep = zz < near_far
            px, py, zz = xs[good][keep], ys[good][keep], zz[keep]
            pc = np.stack([(px - cx) / f * zz, (py - cy) / f * zz, zz], 1)
            dense_pts.append((R.T @ (pc - tt).T).T)
            dense_cols.append(imgs[i][py, px][:, ::-1])
            aligned[rec.id].update({"_K": K, "_R": R, "_t": tt, "_i": i})
        # marco de la habitación: piso y paredes detectados en la nube (Open3D)
        frame_src = np.concatenate(dense_pts) if dense_pts else pts
        frame = reconstruction.refine_frame(frame_src, up)
        if frame:
            up, e1, e2 = frame["up"], frame["e1"], frame["e2"]
        scale = reconstruction.estimate_scale(pts, up, room.width_m, room.length_m, room.height_m, e1, e2,
                                              floor=frame["floor"] if frame else None,
                                              planes=frame.get("planes") if frame else None)
        for rid, al in aligned.items():
            i = al["_i"]
            for k, d in enumerate(flat):
                if d["image_index"] != i:
                    continue
                wp = spatial.object_points_world(masks_all[i][d["mask_index"]], disps[i], al["a"], al["b"],
                                                 al["_K"], al["_R"], al["_t"])
                bx = spatial.robust_box(wp, up, e1, e2)
                if bx:
                    boxes3d[k] = bx
                    centers[k] = bx["center"]
        for al in aligned.values():
            for key in ("_K", "_R", "_t", "_i"):
                al.pop(key, None)
        frame_info = {"floor_detected": bool(frame and frame.get("floor_found")),
                      "walls_detected": bool(frame and frame.get("walls_found")),
                      "planes": {k: round(v["distance"], 4) for k, v in (frame or {}).get("planes", {}).items()}}
    timings["spatial"] = time.time() - t
    rep.finish("spatial", detail=(f"{sum(c is not None for c in centers)} detecciones ubicadas en 3D"
                                  if sfm["ok"] else "sin reconstrucción: sólo dirección y profundidad relativa"))

    # 8. asociación entre fotos
    rep.start("associate")
    t = time.time()
    thr = None
    if sfm["ok"] and len(sfm["points"]):
        ext = np.percentile(sfm["points"], 95, 0) - np.percentile(sfm["points"], 5, 0)
        thr = (0.6 / scale["scale"]) if scale else float(np.linalg.norm(ext)) * 0.08
    groups = multiview.associate(flat, imgs, centers if sfm["ok"] else None, thr)
    timings["associate"] = time.time() - t
    rep.finish("associate", detail=f"{len(flat)} detecciones -> {len(groups)} objetos")

    # 9. resultados
    rep.start("export")
    t = time.time()
    origin = None
    if sfm["ok"]:
        P = sfm["points"]
        floor_h = frame["floor"] if frame and frame.get("floor_found") else float(np.percentile(P @ up, 2))
        origin = (float(np.median(P @ e1)), floor_h, float(np.median(P @ e2)))
    objects = []
    for gi, g in enumerate(sorted(groups, key=lambda g: -max(flat[k]["confidence"] for k in g))):
        best = max(g, key=lambda k: flat[k]["confidence"])
        d0 = flat[best]
        obj = {
            "id": f"obj_{gi + 1:03d}", "class": d0["class"], "label": d0["label"], "category": d0["category"],
            "confidence": d0["confidence"], "color_rgb": d0.get("color_rgb"),
            "views": len(g),
            "association": "varias fotos" if len(g) > 1 else "una foto",
            "observations": [{
                "image_id": records[flat[k]["image_index"]].id, "bbox": flat[k]["bbox"],
                "confidence": flat[k]["confidence"], "relative_depth": flat[k].get("relative_depth"),
                "bearing": flat[k]["bearing"], "mask_value": flat[k]["mask_index"] + 1,
            } for k in g],
            "position": None, "size_m": None, "size_confidence": "no disponible",
            "position_m": None,
        }
        bx = [boxes3d[k] for k in g if boxes3d[k] is not None]
        if bx and origin is not None:
            c = np.median(np.stack([b["center"] for b in bx]), 0)
            sizes = np.median(np.array([[b["size_e1"], b["size_up"], b["size_e2"]] for b in bx]), 0)
            local = np.array([c @ e1 - origin[0], c @ up - origin[1], c @ e2 - origin[2]])
            obj["position"] = {"space": "reconstruccion", "units": "metros" if scale else "unidades de COLMAP (sin escala)",
                               "xyz": [round(float(v * (scale["scale"] if scale else 1.0)), 3) for v in local]}
            if scale:
                s = scale["scale"]
                w, h, dd = (float(v * s) for v in sizes)
                base_y = max(0.0, float((local[1] * s) - h / 2))
                obj["position_m"] = [round(float(local[0] * s), 3), round(base_y, 3), round(float(local[2] * s), 3)]
                obj["size_m"] = [round(w, 2), round(h, 2), round(dd, 2)]
                obj["size_confidence"] = "media" if (len(bx) >= 2 and scale["confidence"] == "media") else "baja"
        objects.append(obj)

    # imágenes anotadas
    obj_of = {}
    for o in objects:
        for ob in o["observations"]:
            obj_of[(ob["image_id"], tuple(ob["bbox"]))] = o
    for i, (rec, img) in enumerate(zip(records, imgs)):
        ann = img.copy()
        overlay = ann.copy()
        for d, m in zip(per_img_dets[i], masks_all[i]):
            o = obj_of.get((rec.id, tuple(d["bbox"])))
            color = PALETTE[(int(o["id"][4:]) - 1) % len(PALETTE)] if o else (200, 200, 200)
            overlay[m] = color[::-1]
        ann = cv2.addWeighted(overlay, 0.35, ann, 0.65, 0)
        for d in per_img_dets[i]:
            o = obj_of.get((rec.id, tuple(d["bbox"])))
            color = PALETTE[(int(o["id"][4:]) - 1) % len(PALETTE)] if o else (200, 200, 200)
            x0, y0, x1, y1 = [int(v) for v in d["bbox"]]
            cv2.rectangle(ann, (x0, y0), (x1, y1), color[::-1], 3)
            txt = f"{o['id'][4:] if o else ''} {d['label']} {d['confidence']:.0%}"
            (tw, th), _ = cv2.getTextSize(txt, cv2.FONT_HERSHEY_SIMPLEX, 0.7, 2)
            cv2.rectangle(ann, (x0, max(0, y0 - th - 10)), (x0 + tw + 8, y0), color[::-1], -1)
            cv2.putText(ann, txt, (x0 + 4, y0 - 6), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 255), 2, cv2.LINE_AA)
        cv2.imwrite(str(out / "annotated" / f"{rec.id}.jpg"), ann, [cv2.IMWRITE_JPEG_QUALITY, 85])

    pc_info = {"sparse": None, "dense": None, "preview": None}
    camera_data = {"images": {}, "up_vector": up.tolist() if up is not None else None}
    for i, rec in enumerate(records):
        K, ksrc = spatial.intrinsics(imgs[i].shape[1], imgs[i].shape[0], metas[i])
        cam = sfm.get("cameras", {}).get(f"{rec.id}.jpg") if sfm["ok"] else None
        camera_data["images"][rec.id] = {
            "width": imgs[i].shape[1], "height": imgs[i].shape[0],
            "intrinsics_source": "COLMAP (refinada)" if cam else ksrc,
            "K": ([[cam["params"][0], 0, cam["params"][1]], [0, cam["params"][0], cam["params"][2]], [0, 0, 1]]
                  if cam else K.tolist()),
            "pose": ({"R_cam_from_world": cam["R_cam_from_world"], "t_cam_from_world": cam["t_cam_from_world"],
                      "center_world": cam["center_world"]} if cam else None),
            "phone_sensors": {k: metas[i].get(k) for k in ("yaw_deg", "pitch_deg", "roll_deg")},
            "depth_alignment": aligned.get(rec.id),
        }
    if sfm["ok"]:
        s = scale["scale"] if scale else 1.0

        def to_local(P):
            return np.stack([(P @ e1 - origin[0]) * s, (P @ up - origin[1]) * s, (P @ e2 - origin[2]) * s], 1)
        sp = to_local(sfm["points"])
        reconstruction.save_ply(out / "point_cloud" / "sparse.ply", sp, sfm["colors"])
        pc_info["sparse"] = {"file": "point_cloud/sparse.ply", "points": int(len(sp)), "source": "COLMAP (triangulado)"}
        if dense_pts:
            DP, DC = np.concatenate(dense_pts), np.concatenate(dense_cols)
            ext = float(np.linalg.norm(np.percentile(sfm["points"], 95, 0) - np.percentile(sfm["points"], 5, 0)))
            DP, DC = reconstruction.clean_cloud(DP, DC, voxel=ext / 400)
            dp = to_local(DP)
            reconstruction.save_ply(out / "point_cloud" / "dense.ply", dp, DC)
            pc_info["dense"] = {"file": "point_cloud/dense.ply", "points": int(len(dp)),
                                "source": "profundidad monocular alineada con COLMAP (aproximada)"}
            preview_src = (dp, DC)
        else:
            preview_src = (sp, sfm["colors"])
        _cloud_preview(preview_src[0], preview_src[1], objects, out / "point_cloud" / "preview.png",
                       metric=scale is not None)
        pc_info["preview"] = "point_cloud/preview.png"
        pc_info["units"] = "metros (escala estimada)" if scale else "sin escala"
        pc_info["frame"] = "Y arriba; origen en el centro horizontal de la nube y el piso estimado"

    glb = {"ok": False, "reason": "falta escala métrica: cargá ancho, largo y alto de la habitación"}
    if scale or (room.width_m and room.length_m):
        glb = export.build_glb(objects, room.model_dump(), None,
                               out / "reconstruction" / "room_visual.glb",
                               out / "reconstruction" / "room_collision.glb")
    storage.write_json(out / "camera_data.json", camera_data)
    timings["export"] = time.time() - t

    cats = Counter(o["category"] for o in objects)
    det_info = models_catalog.CATALOG[detector.info.key]
    result = {
        "room_id": room_id,
        "engine_version": VERSION,
        "generated_at": storage.now_iso(),
        "summary": {
            "images": len(records),
            "images_ok": sum(1 for q in capture["images"] if q["ok"]),
            "detections": len(flat),
            "objects": len(objects),
            "categories": dict(cats),
            "reconstruction": "ok" if sfm["ok"] else "no",
            "registered_images": sfm.get("registered", 0),
            "metric_scale": scale is not None,
            "glb": bool(glb.get("ok")),
            "processing_seconds": round(time.time() - t_start, 1),
        },
        "images": [{
            "id": rec.id,
            "quality": capture["images"][i],
            "detections": len(per_img_dets[i]),
            "in_reconstruction": bool(sfm["ok"] and f"{rec.id}.jpg" in sfm["cameras"]),
            "files": {
                "annotated": f"annotated/{rec.id}.jpg",
                "depth_preview": f"depth_maps/{rec.id}_preview.jpg" if disps[i] is not None else None,
                "depth_map": f"depth_maps/{rec.id}.png" if disps[i] is not None else None,
                "mask": f"segmentation_masks/{rec.id}.png" if options.run_segmentation else None,
            },
        } for i, rec in enumerate(records)],
        "objects": objects,
        "capture": {"pairs": capture["pairs"], "coverage": capture["coverage"],
                    "recommendations": capture["recommendations"]},
        "depth_maps": depth_info,
        "point_cloud": pc_info,
        "reconstruction": {
            "ok": sfm["ok"], "reason": sfm.get("reason"), "registered": sfm.get("registered", 0),
            "total": len(records), "mean_reprojection_error_px": sfm.get("mean_reproj_error"),
            "scale": scale, "glb": glb, "room_frame": frame_info,
        },
        "models": {
            "detector": {"name": det_info.key, "code_license": det_info.code_license, "weights_license": det_info.weights_license},
            "depth": {"name": "depth_anything_v2_small", **({"license": models_catalog.CATALOG["depth_anything_v2_small"].weights_license})},
            "segmentation": seg_name,
            "reconstruction": "COLMAP (pycolmap) BSD-3-Clause",
        },
        "timings_s": {k: round(v, 2) for k, v in timings.items()},
        "notes": notes + _honesty_notes(sfm, scale),
    }
    storage.write_json(out / "results.json", result)
    rep.finish("export", detail=f"{len(objects)} objetos")
    return result


def _honesty_notes(sfm, scale) -> list[str]:
    n = ["La profundidad de Depth Anything es relativa: no es una medición."]
    if not sfm["ok"]:
        n.append("Sin reconstrucción 3D: las posiciones son sólo dirección en la foto y cercanía relativa.")
    if sfm["ok"] and not scale:
        n.append("La reconstrucción no tiene escala métrica: cargá las medidas de la habitación para obtener metros.")
    if scale:
        n.append(f"Medidas con escala estimada a partir de las medidas cargadas (confianza {scale['confidence']}).")
    n.append("Los muebles del GLB son modelos procedurales con tamaño y posición estimados, no una copia del mueble real.")
    return n


def _box_mask(shape, bbox):
    m = np.zeros(shape[:2], bool)
    x0, y0, x1, y1 = [int(v) for v in bbox]
    m[y0:y1, x0:x1] = True
    return m


def _cloud_preview(pts: np.ndarray, cols: np.ndarray, objects: list, path: Path, metric: bool, size: int = 900):
    """Vista cenital de la nube (X, Z) con los objetos ubicados. Imagen PNG para el teléfono."""
    if len(pts) == 0:
        return
    img = np.full((size, size, 3), 24, np.uint8)
    xz = pts[:, [0, 2]]
    lo, hi = np.percentile(xz, 1, 0), np.percentile(xz, 99, 0)
    span = float(max(hi - lo)) * 1.1 + 1e-6
    c = (lo + hi) / 2
    to_px = lambda p: (((p - c) / span + 0.5) * (size - 60) + 30).astype(int)
    order = np.argsort(pts[:, 1])
    pp = to_px(xz[order])
    ok = (pp >= 0).all(1) & (pp < size).all(1)
    img[pp[ok, 1], pp[ok, 0]] = cols[order][ok][:, ::-1]
    for o in objects:
        if o.get("position_m") is None and not o.get("position"):
            continue
        p = o["position_m"] or o["position"]["xyz"]
        q = to_px(np.array([p[0], p[2]]))
        color = PALETTE[(int(o["id"][4:]) - 1) % len(PALETTE)][::-1]
        cv2.circle(img, tuple(int(v) for v in q), 9, color, -1)
        cv2.putText(img, f"{o['id'][4:]} {o['label']}", (int(q[0]) + 12, int(q[1]) + 5),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.55, (255, 255, 255), 1, cv2.LINE_AA)
    if metric:
        px_per_m = (size - 60) / span
        cv2.line(img, (30, size - 25), (30 + int(px_per_m), size - 25), (255, 255, 255), 3)
        cv2.putText(img, "1 m", (30, size - 35), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 255, 255), 1, cv2.LINE_AA)
    cv2.putText(img, "Vista desde arriba", (30, 28), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 255), 2, cv2.LINE_AA)
    cv2.imwrite(str(path), img)


def safe_process(room_id: str, options: ProcessOptions, report: Callable) -> tuple[Optional[dict], Optional[str]]:
    try:
        return process_room(room_id, options, report), None
    except base.ModuleUnavailable as e:
        return None, str(e)
    except Exception as e:  # noqa: BLE001
        traceback.print_exc()
        return None, f"{type(e).__name__}: {e}"
