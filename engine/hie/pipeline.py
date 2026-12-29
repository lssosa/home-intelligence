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
import os
import pickle

from .modules import base, capture_validator, depth as depth_mod, export, multiview, reconstruction, spatial
from .modules import architecture, furniture_library, fusion, game_export, geometry, objects3d, texturing
from .modules import recognition  # noqa: F401  (registra detectores)
from .modules.frame import RoomFrame
from .modules.segmentation import make_segmenter, save_masks
from .schemas import ProcessOptions

STAGES = [
    ("prepare", "Preparar fotos"),
    ("validate", "Validar captura"),
    ("detect", "Reconocer objetos"),
    ("segment", "Segmentar objetos"),
    ("depth", "Estimar profundidad"),
    ("reconstruct", "Reconstruir con COLMAP"),
    ("frame", "Orientar y escalar la habitación"),
    ("fusion", "Fusionar profundidad (TSDF)"),
    ("objects", "Ubicar y asociar objetos"),
    ("architecture", "Reconstruir la arquitectura"),
    ("texture", "Muebles y texturas"),
    ("export", "Generar resultados y GLB"),
]
WEIGHTS = {"prepare": 3, "validate": 4, "detect": 12, "segment": 12, "depth": 12, "reconstruct": 22,
           "frame": 3, "fusion": 10, "objects": 5, "architecture": 6, "texture": 5, "export": 6}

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
    dev_cache = _dev_cache_path(room_id, records, options)
    cached = _load_dev_cache(dev_cache) if dev_cache is not None else None
    if cached is not None:
        # sólo para desarrollo (HIE_DEV_CACHE): reutiliza las etapas 1-6 ya calculadas
        imgs, metas, per_img_dets, masks_all = cached["imgs"], cached["metas"], cached["per_img_dets"], cached["masks_all"]
        disps, sfm, capture, depth_info = cached["disps"], cached["sfm"], cached["capture"], cached["depth_info"]
        timings, notes, seg_name, det_key = cached["timings"], cached["notes"], cached["seg_name"], cached["det_key"]
        old_ids = cached.get("ids") or []
        ren = {f"{a}.jpg": f"{b.id}.jpg" for a, b in zip(old_ids, records)}
        if sfm.get("cameras"):
            sfm["cameras"] = {ren.get(k, k): v for k, v in sfm["cameras"].items()}
        idmap = {a: b.id for a, b in zip(old_ids, records)}
        for d in depth_info:
            d["image_id"] = idmap.get(d["image_id"], d["image_id"])
        for k in ("prepare", "validate", "detect", "segment", "depth", "reconstruct"):
            rep.finish(k, "done", "reutilizado (caché de desarrollo)")
    else:
        (imgs, metas, per_img_dets, masks_all, disps, sfm, capture, depth_info, timings, notes, seg_name,
         det_key) = _stages_1_to_6(room_id, room, records, out, options, rep, timings, notes)

    cached = cached is not None
    if dev_cache is not None and not cached:
        _save_dev_cache(dev_cache, dict(imgs=imgs, metas=metas, per_img_dets=per_img_dets, masks_all=masks_all,
                                        disps=disps, sfm=sfm, capture=capture, depth_info=depth_info,
                                        timings=timings, notes=notes, seg_name=seg_name, det_key=det_key,
                                        ids=[r.id for r in records]))

    # 7. marco de la habitación: arriba, paredes, piso y escala
    rep.start("frame")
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
    scale = None
    rframe: Optional[RoomFrame] = None
    aligned: dict = {}
    frame_info: dict = {}
    if sfm["ok"]:
        pts = sfm["points"]
        up = reconstruction.up_vector(sfm["cameras"])
        prelim = []
        for i, rec in enumerate(records):
            cam = sfm["cameras"].get(f"{rec.id}.jpg")
            if cam is None or disps[i] is None:
                continue
            R, tt = np.array(cam["R_cam_from_world"]), np.array(cam["t_cam_from_world"])
            f, cx, cy = cam["params"][:3]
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
            step = 8
            ys, xs = np.mgrid[0:hh:step, 0:ww:step]
            inv = a * disps[i][ys, xs] + b
            good = inv > 1e-6
            zz = 1.0 / inv[good]
            keep = zz < np.percentile(z[ok], 98) * 1.5
            px, py, zz = xs[good][keep], ys[good][keep], zz[keep]
            pc = np.stack([(px - cx) / f * zz, (py - cy) / f * zz, zz], 1)
            prelim.append((R.T @ (pc - tt).T).T)
        frame_src = np.concatenate(prelim) if prelim else pts
        fr = reconstruction.refine_frame(frame_src, up)
        if fr:
            up, e1, e2 = fr["up"], fr["e1"], fr["e2"]
        else:
            e1, e2 = reconstruction.horizontal_basis(up, pts)
        floor_raw = fr["floor"] if fr else float(np.percentile(pts @ up, 2))
        scale = reconstruction.estimate_scale(pts, up, room.width_m, room.length_m, room.height_m, e1, e2,
                                              floor=floor_raw if fr and fr.get("floor_found") else None,
                                              planes=fr.get("planes") if fr else None)
        if scale is None and fr and fr.get("floor_found"):
            scale = _scale_from_camera_height(sfm["cameras"], up, floor_raw)
        rframe = RoomFrame(e1=e1, up=up, e2=e2)
        rframe.origin = np.array([float(np.median(frame_src @ rframe.e1)), floor_raw,
                                  float(np.median(frame_src @ rframe.e2))])
        if scale:
            rframe.rescale(scale["scale"], metric=True)
        frame_info = {"floor_detected": bool(fr and fr.get("floor_found")),
                      "walls_detected": bool(fr and fr.get("walls_found")),
                      "planes": {k: round(v["distance"], 4) for k, v in (fr or {}).get("planes", {}).items()}}
    timings["frame"] = time.time() - t
    rep.finish("frame", "done" if sfm["ok"] else "skipped",
               (f"escala {scale['method']} ({scale['confidence']})" if scale else "sin escala métrica")
               if sfm["ok"] else "sin reconstrucción")

    # 8. fusión de profundidad (TSDF)
    rep.start("fusion")
    t = time.time()
    views: list[fusion.View] = []
    fused = None
    if sfm["ok"] and rframe is not None and aligned:
        for i, rec in enumerate(records):
            al = aligned.get(rec.id)
            cam = sfm["cameras"].get(f"{rec.id}.jpg")
            if al is None or cam is None:
                continue
            f, cx, cy = cam["params"][:3]
            K = np.array([[f, 0, cx], [0, f, cy], [0, 0, 1.0]])
            R_cr, t_cr, c = rframe.camera_to_room(cam["R_cam_from_world"], cam["t_cam_from_world"])
            ids = {int(o[5]) for o in cam["observations"] if len(o) >= 6}
            views.append(fusion.make_view(i, rec.id, imgs[i], disps[i], al["a"], al["b"], K, R_cr, t_cr, c,
                                          rframe.scale, masks_all[i], ids))
        if views:
            ext = float(np.linalg.norm(np.ptp(np.stack([v.center for v in views]), 0))) + 1.0
            fused = fusion.run(views, metric=rframe.metric, extent=ext)
            bad = set(fused["stats"].get("excluded_views") or [])
            if bad:
                notes.append(f"{len(bad)} foto(s) no coincidían con sus vecinas (posible ubicación errónea de COLMAP) "
                             "y se dejaron afuera de la reconstrucción 3D.")
                views = [v for v in views if v.id not in bad]
    timings["fusion"] = time.time() - t
    rep.finish("fusion", "done" if fused else "skipped",
               f"{len(views)} fotos fusionadas" if fused else "sin profundidad alineada")

    # 9. objetos: puntos 3D por detección y asociación entre fotos
    rep.start("objects")
    t = time.time()
    view_of = {v.index: v for v in views}
    det_pts = [np.zeros((0, 3))] * len(flat)
    boxes = [None] * len(flat)
    tracks = [set() for _ in flat]
    for i, rec in enumerate(records):
        cam = sfm["cameras"].get(f"{rec.id}.jpg") if sfm["ok"] else None
        ks = [k for k, d in enumerate(flat) if d["image_index"] == i]
        if not ks:
            continue
        if cam is not None:
            tr = multiview.track_ids_in_masks(cam["observations"], [masks_all[i][flat[k]["mask_index"]] for k in ks])
            for k, s_ in zip(ks, tr):
                tracks[k] = s_
        v = view_of.get(i)
        if v is None:
            continue
        for k in ks:
            P = objects3d.detection_points(masks_all[i][flat[k]["mask_index"]], v.depth_raw, v.K, v.R, v.t)
            det_pts[k] = P
            boxes[k] = objects3d.box_of(P)
    groups, assoc_used = multiview.associate_v2(flat, imgs, boxes, tracks)
    fused_objs = objects3d.fuse_groups(groups, flat, det_pts)
    timings["objects"] = time.time() - t
    rep.finish("objects", detail=f"{len(flat)} detecciones -> {len(fused_objs)} objetos")

    if dev_cache is not None and fused is not None:
        with open(dev_cache.with_suffix(".stage9.pkl"), "wb") as fh:
            pickle.dump({"views": views, "P": np.asarray(fused["structure_cloud"].points),
                         "N": np.asarray(fused["structure_cloud"].normals), "fused_objs": fused_objs, "flat": flat,
                         "rframe": rframe, "scale": scale}, fh)

    # 10. arquitectura
    rep.start("architecture")
    t = time.time()
    arch = None
    arch_note = None
    if fused is not None and len(fused["structure_cloud"].points) > 500:
        P = np.asarray(fused["structure_cloud"].points)
        N = np.asarray(fused["structure_cloud"].normals)
        cams_c = np.stack([v.center for v in views])
        obj_boxes = [{"min": o["box"]["min"], "max": o["box"]["max"]} for o in fused_objs if o["box"] is not None]
        try:
            arch = architecture.reconstruct(P, N, views, cams_c, obj_boxes,
                                            {"height_m": room.height_m, "width_m": room.width_m,
                                             "length_m": room.length_m})
        except Exception as e:  # noqa: BLE001
            traceback.print_exc()
            arch_note = f"No se pudo reconstruir la arquitectura: {type(e).__name__}: {e}"
        if arch is not None:
            # escala final: planta reconstruida contra las medidas cargadas
            k, scale = _refine_scale(arch, room, scale)
            poly = np.array(arch["polygon"])
            s0 = np.array([(poly[:, 0].min() + poly[:, 0].max()) / 2, arch["floor"]["y"],
                           (poly[:, 1].min() + poly[:, 1].max()) / 2])
            _transform_all(k, s0, views, fused, fused_objs, rframe)
            architecture.transform(arch, k, (s0[0], s0[2]), s0[1])
            if scale and k != 1.0:
                rframe.rescale(rframe.scale * k, metric=True)
    timings["architecture"] = time.time() - t
    rep.finish("architecture", "done" if arch else "skipped",
               (f"{len(arch['walls'])} paredes, {len(arch['openings'])} aberturas" if arch else (arch_note or "sin datos")))

    # 11. objetos finales (medidas, orientación, apoyo) y texturas
    rep.start("texture")
    t = time.time()
    from shapely.geometry import Polygon as _Poly
    poly_s = _Poly(arch["polygon"]) if arch else None
    walls = arch["walls"] if arch else []
    room_c = np.array([0.0, 0.0])
    objects = []
    for gi, o in enumerate(sorted(fused_objs, key=lambda o: -max(flat[k]["confidence"] for k in o["members"]))):
        g = o["members"]
        best = max(g, key=lambda k: flat[k]["confidence"])
        d0 = flat[best]
        geo = objects3d.build_object(o, flat, walls, room_c, 0.0, poly_s) if (scale or rframe is not None) else \
            {"class": d0["class"], "position_m": None, "size_m": None}
        cls = geo.get("class") or d0["class"]
        lab = next((flat[k]["label"] for k in g if flat[k]["class"] == cls), None) or recognition.label_for(cls)[0]
        cat = next((flat[k]["category"] for k in g if flat[k]["class"] == cls), None) or recognition.label_for(cls)[1]
        obj = {
            "id": f"obj_{gi + 1:03d}", "class": cls, "label": lab, "category": cat,
            "confidence": d0["confidence"], "color_rgb": d0.get("color_rgb"), "views": len(g),
            "association": "varias fotos" if len(g) > 1 else "una foto",
            "located": False,
            "detected_as": sorted({flat[k]["class"] for k in g}),
            "observations": [{
                "image_id": records[flat[k]["image_index"]].id, "bbox": flat[k]["bbox"],
                "confidence": flat[k]["confidence"], "relative_depth": flat[k].get("relative_depth"),
                "bearing": flat[k]["bearing"], "mask_value": flat[k]["mask_index"] + 1,
            } for k in g],
            "position": None, "position_m": None, "size_m": None, "size_confidence": "no disponible",
        }
        if not any(flat[k]["image_index"] in view_of for k in g):
            obj["association"] += " (no ubicada en 3D: puede ser el mismo objeto que otro de la lista)"
        if geo.get("position_m"):
            obj["located"] = True
            w, h, dd = geo["size_m"]
            x, y, z = geo["position_m"]
            obj["position"] = {"space": "habitacion", "units": "metros" if scale else "unidades de COLMAP (sin escala)",
                               "xyz": [x, round(y + h / 2, 3), z]}
            if scale:
                obj["position_m"] = geo["position_m"]
                obj["size_m"] = geo["size_m"]
                obj["size_confidence"] = ("media" if len(g) >= 2 and scale["confidence"] == "media" else "baja")
            for kk in ("yaw_deg", "yaw_rad", "front", "orientation", "size_source", "notes", "points"):
                obj[kk] = geo.get(kk)
            mname, _, generic = furniture_library.build(cls, max(w, 0.05), max(h, 0.05), max(dd, 0.05))
            obj["model"] = {"name": mname, "procedural": True, "generic": generic}
        objects.append(obj)
    tex = None
    if arch is not None and views:
        try:
            tex = texturing.build_textures(arch, views, out / "reconstruction" / "texturas")
            _add_closed_doors(arch, tex)
        except Exception as e:  # noqa: BLE001
            traceback.print_exc()
            notes.append(f"No se pudieron generar las texturas: {type(e).__name__}: {e}")
    timings["texture"] = time.time() - t
    rep.finish("texture", "done" if tex else "skipped",
               f"{len(tex['surfaces'])} superficies" if tex else "sin arquitectura")

    # 12. resultados y exportación
    rep.start("export")
    t = time.time()
    obj_of = {}
    for o in objects:
        for ob in o["observations"]:
            obj_of[(ob["image_id"], tuple(ob["bbox"]))] = o
    for i, (rec, img) in enumerate(zip(records, imgs)):
        _annotate(img, per_img_dets[i], masks_all[i], rec, obj_of, out / "annotated" / f"{rec.id}.jpg")

    pc_info = {"sparse": None, "dense": None, "preview": None}
    camera_data = {"images": {}, "up_vector": rframe.up.tolist() if rframe is not None else None,
                   "room_frame": rframe.to_json() if rframe is not None else None}
    for i, rec in enumerate(records):
        K, ksrc = spatial.intrinsics(imgs[i].shape[1], imgs[i].shape[0], metas[i])
        cam = sfm.get("cameras", {}).get(f"{rec.id}.jpg") if sfm["ok"] else None
        entry = {
            "width": imgs[i].shape[1], "height": imgs[i].shape[0],
            "intrinsics_source": "COLMAP (refinada)" if cam else ksrc,
            "K": ([[cam["params"][0], 0, cam["params"][1]], [0, cam["params"][0], cam["params"][2]], [0, 0, 1]]
                  if cam else K.tolist()),
            "pose": ({"R_cam_from_world": cam["R_cam_from_world"], "t_cam_from_world": cam["t_cam_from_world"],
                      "center_world": cam["center_world"]} if cam else None),
            "phone_sensors": {k: metas[i].get(k) for k in ("yaw_deg", "pitch_deg", "roll_deg")},
            "depth_alignment": aligned.get(rec.id),
        }
        v = view_of.get(i)
        if v is not None:
            entry["pose_room"] = {"R_cam_from_room": v.R.round(9).tolist(), "t_cam_from_room": v.t.round(6).tolist(),
                                  "center_room": v.center.round(4).tolist(), "fusion": v.stats}
        camera_data["images"][rec.id] = entry
    recon_extra = {}
    if sfm["ok"] and rframe is not None:
        sp = rframe.to_room(sfm["points"])
        reconstruction.save_ply(out / "point_cloud" / "sparse.ply", sp, sfm["colors"])
        pc_info["sparse"] = {"file": "point_cloud/sparse.ply", "points": int(len(sp)), "source": "COLMAP (triangulado)"}
        if fused is not None and len(fused["cloud"].points):
            DP = np.asarray(fused["cloud"].points)
            DC = (np.asarray(fused["cloud"].colors) * 255).astype(np.uint8)
            reconstruction.save_ply(out / "point_cloud" / "dense.ply", DP, DC)
            pc_info["dense"] = {"file": "point_cloud/dense.ply", "points": int(len(DP)),
                                "source": "fusión TSDF de la profundidad alineada y filtrada entre fotos"}
            recon_extra["tsdf"] = _save_tsdf_mesh(fused["mesh"], out / "reconstruction" / "malla_fotogrametrica.glb")
        pc_info["units"] = "metros (escala estimada)" if scale else "sin escala"
        pc_info["frame"] = "Y arriba, piso en Y = 0, origen en el centro de la planta (marco dextrógiro, como Godot)"
        _plan_preview(np.asarray(fused["cloud"].points) if fused is not None else sp,
                      (np.asarray(fused["cloud"].colors) * 255).astype(np.uint8) if fused is not None else sfm["colors"],
                      arch, objects, out / "point_cloud" / "preview.png", metric=scale is not None)
        pc_info["preview"] = "point_cloud/preview.png"

    glb = {"ok": False, "reason": "sin arquitectura reconstruida (hace falta la reconstrucción 3D con profundidad)"}
    geo_info = None
    if arch is not None:
        try:
            geo = geometry.build(arch)
            geo_info = {"watertight": geo["watertight"], "volume_m3": geo["volume_m3"],
                        "wall_thickness_m": geo["wall_thickness_m"], "slab_thickness_m": geo["slab_thickness_m"],
                        "parts": {k: int(len(v.faces)) for k, v in geo["parts"].items()}}
            glb = game_export.export(arch, geo, tex, objects, out / "reconstruction",
                                     {"version": VERSION, "room_name": room.name,
                                      "scale_note": (f"{scale['method']} ({scale['confidence']})" if scale else "sin escala")})
        except Exception as e:  # noqa: BLE001
            traceback.print_exc()
            glb = {"ok": False, "reason": f"error al generar la geometría: {type(e).__name__}: {e}"}
    if arch is not None:
        arch_pub = architecture.public(arch)
        arch_pub["solid"] = geo_info
        if tex:
            arch_pub["textures"] = {k: {kk: vv for kk, vv in v.items() if not kk.startswith("_")}
                                    for k, v in tex["surfaces"].items()}
            arch_pub["textures_note"] = ("Texturas proyectadas desde las fotos (conservan la luz del momento). "
                                         "Las versiones '_plana' quitan la iluminación de baja frecuencia (aproximado).")
        storage.write_json(out / "reconstruction" / "architecture.json", arch_pub)
    storage.write_json(out / "camera_data.json", camera_data)
    timings["export"] = time.time() - t

    cats = Counter(o["category"] for o in objects)
    det_info = models_catalog.CATALOG[det_key]
    quality = _quality(arch, geo_info, fused, objects, scale, room, tex, assoc_used, len(flat))
    result = {
        "room_id": room_id,
        "engine_version": VERSION,
        "generated_at": storage.now_iso(),
        "summary": {
            "images": len(records),
            "images_ok": sum(1 for q in capture["images"] if q["ok"]),
            "detections": len(flat),
            "objects": len(objects),
            "objects_located": sum(1 for o in objects if o.get("located")),
            "categories": dict(cats),
            "reconstruction": "ok" if sfm["ok"] else "no",
            "registered_images": sfm.get("registered", 0),
            "metric_scale": scale is not None,
            "glb": bool(glb.get("ok")),
            "architecture": bool(arch),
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
        "architecture": _arch_summary(arch, geo_info) if arch else {"ok": False, "reason": arch_note or "sin datos"},
        "reconstruction": {
            "ok": sfm["ok"], "reason": sfm.get("reason"), "registered": sfm.get("registered", 0),
            "total": len(records), "mean_reprojection_error_px": sfm.get("mean_reproj_error"),
            "scale": scale, "glb": glb,
            "room_frame": {**frame_info, **(rframe.to_json() if rframe is not None else {})},
            "fusion": fused["stats"] if fused else None,
            **recon_extra,
        },
        "quality": quality,
        "models": {
            "detector": {"name": det_info.key, "code_license": det_info.code_license,
                         "weights_license": det_info.weights_license, "classes": sorted(recognition.HOME_LABELS)},
            "depth": {"name": "depth_anything_v2_small", **({"license": models_catalog.CATALOG["depth_anything_v2_small"].weights_license})},
            "segmentation": seg_name,
            "reconstruction": "COLMAP (pycolmap) BSD-3-Clause",
            "fusion": "Open3D TSDF (MIT)",
            "geometry": "trimesh (MIT) + manifold3d (Apache-2.0) + shapely (BSD-3-Clause)",
        },
        "timings_s": {k: round(v, 2) for k, v in timings.items()},
        "notes": notes + _honesty_notes(sfm, scale, arch),
    }
    storage.write_json(out / "results.json", result)
    rep.finish("export", detail=f"{len(objects)} objetos")
    return result


# ---------------------------------------------------------------- ayudas de la 0.2
def _scale_from_camera_height(cameras: dict, up: np.ndarray, floor: float) -> Optional[dict]:
    """Sin medidas cargadas: el teléfono se suele sostener a ~1,40 m del piso al sacar fotos de una
    habitación. Da una escala aproximada (confianza baja), siempre marcada como tal."""
    h = [float(np.dot(np.array(c["center_world"]), up) - floor) for c in cameras.values()]
    h = [v for v in h if v > 0]
    if len(h) < 3:
        return None
    med = float(np.median(h))
    return {"scale": 1.40 / med, "ratios": [round(1.40 / med, 4)], "references": ["altura típica del teléfono (1,40 m)"],
            "spread": None, "method": "altura típica de la cámara", "confidence": "baja",
            "source": "sin medidas cargadas: se supone el teléfono a 1,40 m del piso (puede variar ±20 %)"}


def _refine_scale(arch: dict, room, scale: Optional[dict]) -> tuple[float, Optional[dict]]:
    """Compara la planta reconstruida (ya en metros preliminares) con las medidas cargadas."""
    if scale is None:
        return 1.0, None
    bx, bz = arch["bbox_m"]["x"], arch["bbox_m"]["z"]
    H = arch["height_m"]
    ratios, refs = [], []
    user = [v for v in (room.width_m, room.length_m) if v]
    meas = sorted([bx, bz], reverse=True)
    walls_meas = [w for w in arch["walls"] if w["status"] == "medida"]
    if len(user) == 2 and len(walls_meas) >= 3:
        for u, m in zip(sorted(user, reverse=True), meas):
            ratios.append(u / m); refs.append("planta reconstruida vs ancho/largo cargados")
    if room.height_m and arch["ceiling"]["status"] == "medido":
        ratios.append(room.height_m / H); refs.append("piso-techo reconstruido vs alto cargado")
    if not ratios:
        return 1.0, scale
    k = float(np.median(ratios))
    spread = float(np.std(ratios) / k) if len(ratios) > 1 else None
    new = dict(scale)
    new.update({"scale": scale["scale"] * k, "method": "arquitectura (planta y alto reconstruidos)",
                "ratios": [round(scale["scale"] * r, 4) for r in ratios], "references": refs, "spread": spread,
                "confidence": "media" if (len(ratios) >= 2 and spread is not None and spread < 0.05) else "baja",
                "preliminary": {"scale": scale["scale"], "method": scale["method"]}})
    mism = []
    if len(user) == 2:
        um = sorted(user, reverse=True)
        mm = sorted([bx * k, bz * k], reverse=True)
        for name, u, m in (("lado largo", um[0], mm[0]), ("lado corto", um[1], mm[1])):
            if abs(m / u - 1) > 0.08:
                mism.append(f"{name}: cargado {u:.2f} m, reconstruido {m:.2f} m")
    if mism:
        new["declared_mismatch"] = mism
    return k, new


def _transform_all(k: float, s0: np.ndarray, views, fused, fused_objs, rframe) -> None:
    """Lleva todo al marco final: P' = (P - s0) * k (recentrado en la planta y escala refinada)."""
    import open3d as o3d
    for v in views:
        v.t = k * (v.t + v.R @ s0)
        v.center = (v.center - s0) * k
        v.depth = v.depth * k
        v.depth_raw = v.depth_raw * k
    if fused is not None:
        for key in ("cloud", "structure_cloud"):
            pc = fused[key]
            pc.points = o3d.utility.Vector3dVector((np.asarray(pc.points) - s0) * k)
        m = fused["mesh"]
        m.vertices = o3d.utility.Vector3dVector((np.asarray(m.vertices) - s0) * k)
    for o in fused_objs:
        if len(o["points"]):
            o["points"] = (o["points"] - s0) * k
            o["box"] = objects3d.box_of(o["points"])
    if rframe is not None:
        rframe.shift(s0)


def _add_closed_doors(arch: dict, tex: dict) -> None:
    """Puertas cerradas (al ras de la pared): marco detectado en la textura rectificada."""
    for w in arch["walls"]:
        name = w["id"].replace("pared", "Pared")
        ti = tex["surfaces"].get(name)
        if not ti or w["status"] != "medida":
            continue
        cands = texturing.detect_door_frames(ti["_img"], ti["_cov"], ti["px_per_m"], w["height_m"])
        ax = 0 if w["axis"] == "x" else 2
        reverse = (w["normal"][ax] > 0) == (ax == 0)
        u0, u1 = w["u_range"]
        for c in cands:
            a, b = c["u_px"][0] / ti["px_per_m"], c["u_px"][1] / ti["px_per_m"]
            ua, ub = (u1 - b, u1 - a) if reverse else (u0 + a, u0 + b)
            if any(o["wall"] == w["id"] and not (ub < o["u_range"][0] or ua > o["u_range"][1]) for o in arch["openings"]):
                continue
            if ua < u0 + 0.05 or ub > u1 - 0.05:
                continue
            center = [0.0, round(c["top_m"] / 2, 3), 0.0]
            center[ax] = w["pos"]; center[2 if ax == 0 else 0] = round((ua + ub) / 2, 3)
            arch["openings"].append({
                "id": f"abertura_{len(arch['openings']) + 1:02d}", "wall": w["id"], "kind": "puerta",
                "u_range": [round(ua, 3), round(ub, 3)], "y_range": [0.0, round(c["top_m"], 3)],
                "width_m": round(ub - ua, 2), "height_m": round(c["top_m"], 2), "sill_m": 0.0, "center": center,
                "fill": None, "closed": True, "confidence": "baja", "status": "medida",
                "method": "puerta cerrada: marco (dos verticales desde el piso y dintel) en la textura de la pared",
            })


def _save_tsdf_mesh(mesh, path: Path) -> dict:
    import trimesh
    m = mesh
    n0 = len(m.triangles)
    if n0 > 200000:
        m = m.simplify_quadric_decimation(200000)
    V = np.asarray(m.vertices); F = np.asarray(m.triangles)
    C = (np.asarray(m.vertex_colors) * 255).astype(np.uint8) if m.has_vertex_colors() else None
    tm = trimesh.Trimesh(V, F, vertex_colors=C, process=False)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(tm.export(file_type="glb"))
    return {"file": f"reconstruction/{path.name}", "triangles": int(len(F)), "triangles_before_simplify": int(n0),
            "note": "malla de la fusión de las fotos (visual, no es la geometría del juego)"}


def _arch_summary(arch: dict, geo_info: Optional[dict]) -> dict:
    ws = arch["walls"]
    return {
        "ok": True, "file": "reconstruction/architecture.json",
        "height_m": arch["height_m"], "area_m2": arch["area_m2"], "bbox_m": arch["bbox_m"],
        "walls": len(ws), "walls_measured": sum(1 for w in ws if w["status"] == "medida"),
        "walls_estimated": sum(1 for w in ws if w["status"] != "medida"),
        "floor": arch["floor"]["status"], "ceiling": arch["ceiling"]["status"],
        "openings": [{"id": o["id"], "kind": o["kind"], "wall": o["wall"], "width_m": o["width_m"],
                      "height_m": o["height_m"], "confidence": o["confidence"]} for o in arch["openings"]],
        "columns": len(arch["columns"]), "corners": len(arch["corners"]),
        "solid": geo_info,
    }


def _quality(arch, geo_info, fused, objects, scale, room, tex, assoc_used, n_dets) -> dict:
    """Métricas internas (sin referencia externa): sirven para saber cuánto confiar en el resultado."""
    q = {}
    if arch:
        ws = arch["walls"]
        cov = [w["coverage"] for w in ws]
        res = [w["plane_residual_m"] for w in ws if w.get("plane_residual_m") is not None]
        q["architecture"] = {
            "walls_measured": f"{sum(1 for w in ws if w['status'] == 'medida')} de {len(ws)}",
            "wall_coverage_mean": round(float(np.mean(cov)), 3) if cov else None,
            "plane_residual_median_m": round(float(np.median(res)), 4) if res else None,
            "floor": arch["floor"]["status"], "ceiling": arch["ceiling"]["status"],
            "solid_closed": bool(geo_info and geo_info.get("watertight")),
            "floating_pieces": 0 if geo_info else None,
            "openings": len(arch["openings"]),
        }
        if tex:
            q["textures"] = {k: v["coverage"] for k, v in tex["surfaces"].items()}
    if fused:
        q["fusion"] = fused["stats"]
    placed = [o for o in objects if o.get("position_m")]
    q["objects"] = {
        "detections": n_dets, "objects": len(objects), "placed_in_3d": len(placed),
        "without_position": len(objects) - len(placed),
        "multi_view": sum(1 for o in objects if o["views"] > 1),
        "adjusted_sizes": sum(1 for o in placed if "ajustado" in (o.get("size_source") or "")),
        "association_evidence": assoc_used,
    }
    if scale:
        q["scale"] = {"method": scale["method"], "confidence": scale["confidence"],
                      "declared_mismatch": scale.get("declared_mismatch")}
    return q


def _annotate(img, dets, masks, rec, obj_of, path: Path):
    ann = img.copy()
    overlay = ann.copy()
    for d, m in zip(dets, masks):
        o = obj_of.get((rec.id, tuple(d["bbox"])))
        color = PALETTE[(int(o["id"][4:]) - 1) % len(PALETTE)] if o else (200, 200, 200)
        overlay[m] = color[::-1]
    ann = cv2.addWeighted(overlay, 0.35, ann, 0.65, 0)
    for d in dets:
        o = obj_of.get((rec.id, tuple(d["bbox"])))
        color = PALETTE[(int(o["id"][4:]) - 1) % len(PALETTE)] if o else (200, 200, 200)
        x0, y0, x1, y1 = [int(v) for v in d["bbox"]]
        cv2.rectangle(ann, (x0, y0), (x1, y1), color[::-1], 3)
        txt = f"{o['id'][4:] if o else ''} {(o['label'] if o else d['label'])} {d['confidence']:.0%}"
        (tw, th), _ = cv2.getTextSize(txt, cv2.FONT_HERSHEY_SIMPLEX, 0.7, 2)
        cv2.rectangle(ann, (x0, max(0, y0 - th - 10)), (x0 + tw + 8, y0), color[::-1], -1)
        cv2.putText(ann, txt, (x0 + 4, y0 - 6), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 255), 2, cv2.LINE_AA)
    cv2.imwrite(str(path), ann, [cv2.IMWRITE_JPEG_QUALITY, 85])


def _plan_preview(pts, cols, arch, objects, path: Path, metric: bool, size: int = 900):
    """Planta vista desde arriba: nube, paredes (llenas = medidas, rayadas = estimadas), aberturas y
    muebles con su huella orientada. PNG para el teléfono."""
    img = np.full((size, size, 3), 24, np.uint8)
    if arch:
        poly = np.array(arch["polygon"])
        lo, hi = poly.min(0) - 0.4, poly.max(0) + 0.4
    elif len(pts):
        xz = pts[:, [0, 2]]
        lo, hi = np.percentile(xz, 1, 0), np.percentile(xz, 99, 0)
    else:
        return
    span = float(max(hi - lo)) + 1e-6
    c = (lo + hi) / 2

    def to_px(p):
        p = np.asarray(p, float)
        return (((p - c) / span + 0.5) * (size - 80) + 40).astype(int)
    if len(pts):
        sel = (pts[:, 1] < (arch["height_m"] - 0.15 if arch else np.inf)) if arch else np.ones(len(pts), bool)
        order = np.argsort(pts[sel][:, 1])
        pp = to_px(pts[sel][order][:, [0, 2]])
        ok = (pp >= 0).all(1) & (pp < size).all(1)
        img[pp[ok, 1], pp[ok, 0]] = (cols[sel][order][ok][:, ::-1] * 0.55).astype(np.uint8)
    if arch:
        for w in arch["walls"]:
            a, b = to_px(np.array(w["start"])[[0, 2]]), to_px(np.array(w["end"])[[0, 2]])
            col = (235, 235, 235) if w["status"] == "medida" else (240, 160, 60)
            if w["status"] == "medida":
                cv2.line(img, tuple(a), tuple(b), col, 6)
            else:
                n = max(2, int(np.linalg.norm(b - a) / 14))
                for k in range(0, n, 2):
                    p0 = a + (b - a) * k / n; p1 = a + (b - a) * min(n, k + 1) / n
                    cv2.line(img, tuple(p0.astype(int)), tuple(p1.astype(int)), col, 6)
        for o in arch["openings"]:
            w = next(w for w in arch["walls"] if w["id"] == o["wall"])
            ax = 0 if w["axis"] == "x" else 2
            p0 = np.zeros(2); p1 = np.zeros(2)
            if ax == 0:
                p0[:] = [w["pos"], o["u_range"][0]]; p1[:] = [w["pos"], o["u_range"][1]]
            else:
                p0[:] = [o["u_range"][0], w["pos"]]; p1[:] = [o["u_range"][1], w["pos"]]
            col = (255, 210, 90) if o["kind"] == "ventana" else (90, 220, 110)
            cv2.line(img, tuple(to_px(p0)), tuple(to_px(p1)), col, 10)
        for cl in arch["columns"]:
            cx, _, cz = cl["center"]; sx, _, sz = cl["size_m"]
            cv2.rectangle(img, tuple(to_px([cx - sx / 2, cz - sz / 2])), tuple(to_px([cx + sx / 2, cz + sz / 2])),
                          (200, 200, 200), -1)
    import math as _m
    for o in objects:
        if not o.get("position_m") or not o.get("size_m"):
            continue
        color = PALETTE[(int(o["id"][4:]) - 1) % len(PALETTE)][::-1]
        x, _, z = o["position_m"]; w, h, d = o["size_m"]
        th = o.get("yaw_rad") or 0.0
        corners = []
        for sx, sz in ((-1, -1), (1, -1), (1, 1), (-1, 1)):
            lx, lz = sx * w / 2, sz * d / 2
            corners.append([x + lx * _m.cos(th) + lz * _m.sin(th), z - lx * _m.sin(th) + lz * _m.cos(th)])
        pts_px = np.array([to_px(p) for p in corners], np.int32)
        cv2.polylines(img, [pts_px], True, color, 2)
        if o.get("front"):
            f = np.array(o["front"])[[0, 2]]
            q0 = to_px([x, z]); q1 = to_px(np.array([x, z]) + f * max(0.25, d / 2 + 0.15))
            cv2.arrowedLine(img, tuple(q0), tuple(q1), color, 2, tipLength=0.3)
        q = to_px([x, z])
        cv2.putText(img, f"{o['id'][4:]} {o['label']}", (int(q[0]) + 8, int(q[1]) - 6),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1, cv2.LINE_AA)
    if metric:
        px_per_m = (size - 80) / span
        cv2.line(img, (40, size - 25), (40 + int(px_per_m), size - 25), (255, 255, 255), 3)
        cv2.putText(img, "1 m", (40, size - 35), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 255, 255), 1, cv2.LINE_AA)
    cv2.putText(img, "Planta: paredes medidas (blanco), estimadas (azul), puertas (verde), ventanas (celeste)",
                (20, 26), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1, cv2.LINE_AA)
    cv2.imwrite(str(path), img)


def _honesty_notes(sfm, scale, arch=None) -> list[str]:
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


def _stages_1_to_6(room_id, room, records, out, options, rep, timings, notes):
    """Etapas 1 a 6 (sin cambios de fondo respecto de la 0.1)."""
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

    return (imgs, metas, per_img_dets, masks_all, disps, sfm, capture, depth_info, timings, notes, seg_name,
            detector.info.key)


def _dev_cache_path(room_id, records, options) -> Optional[Path]:
    """Caché de desarrollo (variable HIE_DEV_CACHE): misma tanda de fotos = mismas etapas 1-6."""
    if not os.environ.get("HIE_DEV_CACHE"):
        return None
    import hashlib
    h = hashlib.sha1()
    for rec in records:
        h.update((storage.images_dir(room_id) / rec.filename).read_bytes())
    h.update(repr(options.model_dump()).encode())
    return Path(os.environ["HIE_DEV_CACHE"]) / f"{h.hexdigest()[:16]}.pkl"


def _save_dev_cache(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "wb") as f:
        pickle.dump(data, f)


def _load_dev_cache(path: Path):
    if path is None or not path.exists():
        return None
    with open(path, "rb") as f:
        return pickle.load(f)
