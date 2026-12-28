"""2. Visual Recognition: detección de objetos con modelos ONNX (onnxruntime, MIT).

Implementación incluida: YOLOX (Apache-2.0, código y pesos). Para sumar otro detector
(por ejemplo RT-DETR exportado a ONNX) se registra una clase nueva con @register("detector", ...).
"""
from __future__ import annotations

import numpy as np
import cv2

from .base import ModuleUnavailable, register
from .. import models_catalog

COCO = [
    "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat", "traffic light",
    "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat", "dog", "horse", "sheep", "cow",
    "elephant", "bear", "zebra", "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
    "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard",
    "tennis racket", "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
    "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
    "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse", "remote", "keyboard",
    "cell phone", "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase",
    "scissors", "teddy bear", "hair drier", "toothbrush",
]

# Nombre en español y categoría de vivienda para cada clase relevante.
HOME_LABELS = {
    "chair": ("Silla", "mueble"), "couch": ("Sillón", "mueble"), "bed": ("Cama", "mueble"),
    "dining table": ("Mesa", "mueble"), "bench": ("Banco", "mueble"),
    "tv": ("Televisor", "electrónica"), "laptop": ("Notebook", "electrónica"), "keyboard": ("Teclado", "electrónica"),
    "mouse": ("Mouse", "electrónica"), "remote": ("Control remoto", "electrónica"), "cell phone": ("Celular", "electrónica"),
    "microwave": ("Microondas", "electrodoméstico"), "oven": ("Horno", "electrodoméstico"),
    "toaster": ("Tostadora", "electrodoméstico"), "refrigerator": ("Heladera", "electrodoméstico"),
    "hair drier": ("Secador de pelo", "electrodoméstico"),
    "sink": ("Pileta / lavatorio", "sanitario"), "toilet": ("Inodoro", "sanitario"),
    "potted plant": ("Planta", "decoración"), "vase": ("Florero", "decoración"), "clock": ("Reloj", "decoración"),
    "book": ("Libro", "objeto"), "bottle": ("Botella", "objeto"), "cup": ("Taza", "objeto"),
    "bowl": ("Bowl", "objeto"), "wine glass": ("Copa", "objeto"), "teddy bear": ("Peluche", "objeto"),
    "backpack": ("Mochila", "objeto"), "handbag": ("Cartera", "objeto"), "suitcase": ("Valija", "objeto"),
    "umbrella": ("Paraguas", "objeto"), "scissors": ("Tijera", "objeto"),
    "person": ("Persona", "persona"), "cat": ("Gato", "mascota"), "dog": ("Perro", "mascota"),
}


def label_for(cls_name: str) -> tuple[str, str]:
    return HOME_LABELS.get(cls_name, (cls_name, "otro"))


def _nms(boxes: np.ndarray, scores: np.ndarray, iou: float) -> list[int]:
    idx = cv2.dnn.NMSBoxes(
        [[float(b[0]), float(b[1]), float(b[2] - b[0]), float(b[3] - b[1])] for b in boxes],
        scores.tolist(), 0.0, iou)
    return [int(i) for i in np.array(idx).reshape(-1)]


class YoloxDetector:
    """YOLOX ONNX oficial (entrada 640x640, BGR sin normalizar, salida 8400x85)."""

    input_size = 640

    def __init__(self, key: str = "yolox_m", score_threshold: float = 0.35, iou: float = 0.5):
        import onnxruntime as ort
        if not models_catalog.is_available(key):
            raise ModuleUnavailable(f"Falta el modelo {key}. Correr: python -m hie.models_catalog {key}")
        self.key = key
        self.session = ort.InferenceSession(str(models_catalog.model_path(key)), providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name
        self.score_threshold = score_threshold
        self.iou = iou
        self.info = models_catalog.CATALOG[key]
        self._grids = self._make_grids()

    def _make_grids(self):
        grids, strides = [], []
        for s in (8, 16, 32):
            n = self.input_size // s
            xv, yv = np.meshgrid(np.arange(n), np.arange(n))
            grids.append(np.stack((xv, yv), 2).reshape(-1, 2))
            strides.append(np.full((n * n, 1), s))
        return np.concatenate(grids, 0).astype(np.float32), np.concatenate(strides, 0).astype(np.float32)

    def _preprocess(self, img: np.ndarray):
        s = self.input_size
        r = min(s / img.shape[0], s / img.shape[1])
        resized = cv2.resize(img, (int(img.shape[1] * r), int(img.shape[0] * r)), interpolation=cv2.INTER_LINEAR)
        padded = np.full((s, s, 3), 114, dtype=np.uint8)
        padded[: resized.shape[0], : resized.shape[1]] = resized
        blob = padded.transpose(2, 0, 1)[None].astype(np.float32)
        return blob, r

    def detect(self, img: np.ndarray) -> list[dict]:
        blob, r = self._preprocess(img)
        out = self.session.run(None, {self.input_name: blob})[0][0]
        grid, stride = self._grids
        xy = (out[:, :2] + grid) * stride
        wh = np.exp(out[:, 2:4]) * stride
        obj = out[:, 4:5]
        cls_scores = out[:, 5:] * obj
        cls_ids = cls_scores.argmax(1)
        scores = cls_scores[np.arange(len(cls_ids)), cls_ids]
        keep = scores >= self.score_threshold
        if not keep.any():
            return []
        xy, wh, scores, cls_ids = xy[keep], wh[keep], scores[keep], cls_ids[keep]
        boxes = np.concatenate([xy - wh / 2, xy + wh / 2], 1) / r
        h, w = img.shape[:2]
        boxes[:, [0, 2]] = boxes[:, [0, 2]].clip(0, w - 1)
        boxes[:, [1, 3]] = boxes[:, [1, 3]].clip(0, h - 1)
        dets = []
        for c in np.unique(cls_ids):
            m = np.where(cls_ids == c)[0]
            for i in _nms(boxes[m], scores[m], self.iou):
                j = m[i]
                name = COCO[int(c)]
                if name not in HOME_LABELS:
                    continue  # clases COCO que no tienen sentido en una vivienda (autos, comida, deportes...)
                label, category = label_for(name)
                b = boxes[j]
                dets.append({
                    "class": name, "label": label, "category": category,
                    "confidence": round(float(scores[j]), 3),
                    "bbox": [round(float(v), 1) for v in b],
                })
        dets.sort(key=lambda d: -d["confidence"])
        return dets


@register("detector", "yolox_m")
def _yolox_m(score_threshold: float = 0.35):
    return YoloxDetector("yolox_m", score_threshold)


@register("detector", "yolox_s")
def _yolox_s(score_threshold: float = 0.35):
    return YoloxDetector("yolox_s", score_threshold)
