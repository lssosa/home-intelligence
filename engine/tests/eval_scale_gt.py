"""Compara la escala estimada por el motor con la escala real usando profundidad de referencia
(dataset sintético Augmented ICL-NUIM 'livingroom1', profundidad en mm).

Uso: python tests/eval_scale_gt.py DATA_DIR ROOM_ID CARPETA_DEPTH_GT FRAMES_DIR
"""
import json
import sys
from pathlib import Path

import cv2
import numpy as np
import pycolmap

data, room_id, gt_dir, frames_dir = sys.argv[1:5]
room = next(Path(data).glob(f"projects/*/rooms/{room_id}"))
imgs = json.loads((room / "images.json").read_text())
files = sorted(Path(frames_dir).glob("*.jpg"))
id2frame = {im["id"]: files[im["meta"]["sequence"]].stem for im in imgs}
res = json.loads((room / "results" / "results.json").read_text())
est = res["reconstruction"]["scale"]["scale"]
sparse = room / "results" / "reconstruction" / "colmap" / "sparse"
recs = [pycolmap.Reconstruction(str(d)) for d in sparse.iterdir() if d.is_dir()]
rec = max(recs, key=lambda r: r.num_reg_images())
ratios = []
for img in rec.images.values():
    if not img.has_pose:
        continue
    gt = cv2.imread(str(Path(gt_dir) / f"{id2frame[img.name[:-4]]}.png"), cv2.IMREAD_UNCHANGED).astype(np.float64) / 1000.0
    pose = img.cam_from_world()
    for p2 in img.points2D:
        if not p2.has_point3D():
            continue
        X = rec.points3D[p2.point3D_id].xyz
        z = (pose.rotation.matrix() @ X + pose.translation)[2]
        x, y = int(round(p2.xy[0])), int(round(p2.xy[1]))
        if 0 <= x < gt.shape[1] and 0 <= y < gt.shape[0] and gt[y, x] > 0.1 and z > 0:
            ratios.append(gt[y, x] / z)
true = float(np.median(ratios))
print(json.dumps({"escala_real": round(true, 4), "escala_estimada": round(est, 4),
                  "error_relativo": round(est / true - 1, 3), "muestras": len(ratios)}, ensure_ascii=False))
