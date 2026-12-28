"""8. Export Engine: estructura de resultados exportable y GLB compatible con Godot 4.

Geometría visual y de colisión van en archivos separados:
- reconstruction/room_visual.glb: habitación + muebles procedurales (Y arriba, metros).
- reconstruction/room_collision.glb: cajas simples; cada nodo termina en "-colonly", que Godot 4
  importa como colisión sin malla visible.
Los muebles son modelos procedurales simples (no una copia del mueble real) con el tamaño,
la posición y la orientación estimadas, y el color medio de sus píxeles en las fotos.
"""
from __future__ import annotations

import io
import json
import zipfile
from pathlib import Path
from typing import Optional

import numpy as np

# Tamaños de plantilla (ancho, alto, profundidad) en metros, sólo si no hay medida.
TEMPLATES = {
    "chair": (0.5, 0.9, 0.5), "couch": (2.0, 0.85, 0.9), "bed": (1.6, 0.6, 2.0),
    "dining table": (1.4, 0.75, 0.8), "bench": (1.2, 0.45, 0.4), "tv": (1.1, 0.65, 0.08),
    "refrigerator": (0.7, 1.8, 0.7), "oven": (0.6, 0.9, 0.6), "microwave": (0.5, 0.3, 0.4),
    "sink": (0.6, 0.2, 0.5), "toilet": (0.4, 0.75, 0.65), "potted plant": (0.4, 0.8, 0.4),
    "laptop": (0.35, 0.25, 0.25), "clock": (0.3, 0.3, 0.05), "vase": (0.15, 0.3, 0.15),
}


def _box(extents, center, color):
    import trimesh
    m = trimesh.creation.box(extents=extents)
    m.apply_translation(center)
    m.visual.face_colors = np.array([*color, 255], dtype=np.uint8)
    return m


def _furniture_parts(cls: str, w: float, h: float, d: float):
    """Partes (extents, centro relativo a la base) de un mueble procedural simple."""
    leg = min(0.06, w * 0.1, d * 0.1)
    if cls == "dining table" or cls == "bench":
        top = 0.04
        parts = [((w, top, d), (0, h - top / 2, 0))]
        for sx in (-1, 1):
            for sz in (-1, 1):
                parts.append(((leg, h - top, leg), (sx * (w / 2 - leg), (h - top) / 2, sz * (d / 2 - leg))))
        return parts
    if cls == "chair":
        seat_h = min(0.47, h * 0.5)
        parts = [((w, 0.05, d), (0, seat_h, 0)), ((w, h - seat_h, 0.05), (0, seat_h + (h - seat_h) / 2, -d / 2 + 0.025))]
        for sx in (-1, 1):
            for sz in (-1, 1):
                parts.append(((leg, seat_h, leg), (sx * (w / 2 - leg), seat_h / 2, sz * (d / 2 - leg))))
        return parts
    if cls == "couch":
        seat_h = min(0.45, h * 0.55)
        arm = min(0.2, w * 0.12)
        return [((w, seat_h, d), (0, seat_h / 2, 0)),
                ((w, h - seat_h, 0.2), (0, seat_h + (h - seat_h) / 2, -d / 2 + 0.1)),
                ((arm, h * 0.75 - seat_h, d), (-w / 2 + arm / 2, seat_h + (h * 0.75 - seat_h) / 2, 0)),
                ((arm, h * 0.75 - seat_h, d), (w / 2 - arm / 2, seat_h + (h * 0.75 - seat_h) / 2, 0))]
    if cls == "bed":
        base = min(0.5, h * 0.7)
        return [((w, base, d), (0, base / 2, 0)), ((w, h, 0.08), (0, h / 2, -d / 2 + 0.04))]
    return [((w, h, d), (0, h / 2, 0))]


def build_glb(objects: list[dict], room: dict, frame: Optional[dict], out_visual: Path, out_collision: Path) -> dict:
    """objects: con 'position_m' (x, y, z en marco Godot) y 'size_m' (w, h, d) ya en metros."""
    import trimesh

    vis = trimesh.Scene()
    col = trimesh.Scene()
    W, L, H = room.get("width_m"), room.get("length_m"), room.get("height_m")
    shell = None
    if W and L:
        H = H or 2.6
        t = 0.1
        shell = [("Piso", (W, t, L), (0, -t / 2, 0), (176, 160, 140)),
                 ("Pared_Norte", (W, H, t), (0, H / 2, -L / 2 - t / 2), (225, 225, 220)),
                 ("Pared_Sur", (W, H, t), (0, H / 2, L / 2 + t / 2), (225, 225, 220)),
                 ("Pared_Oeste", (t, H, L), (-W / 2 - t / 2, H / 2, 0), (225, 225, 220)),
                 ("Pared_Este", (t, H, L), (W / 2 + t / 2, H / 2, 0), (225, 225, 220))]
        for name, ext, c, colr in shell:
            vis.add_geometry(_box(ext, c, colr), node_name=name, geom_name=name)
            col.add_geometry(_box(ext, c, colr), node_name=f"{name}-colonly", geom_name=f"{name}-colonly")
    placed = 0
    for o in objects:
        if o.get("position_m") is None:
            continue
        cls = o["class"]
        w, h, d = o.get("size_m") or TEMPLATES.get(cls, (0.4, 0.4, 0.4))
        x, y, z = o["position_m"]
        color = tuple(int(c) for c in o.get("color_rgb", (150, 150, 150)))
        yaw = float(o.get("yaw_rad", 0.0))
        T = trimesh.transformations.rotation_matrix(yaw, [0, 1, 0])
        T[:3, 3] = [x, y, z]
        name = f"{o['id']}_{cls.replace(' ', '_')}"
        parts = [_box(ext, c, color) for ext, c in _furniture_parts(cls, w, h, d)]
        mesh = trimesh.util.concatenate(parts)
        mesh.apply_transform(T)
        vis.add_geometry(mesh, node_name=name, geom_name=name)
        cbox = _box((w, h, d), (0, h / 2, 0), color)
        cbox.apply_transform(T)
        col.add_geometry(cbox, node_name=f"{name}-colonly", geom_name=f"{name}-colonly")
        placed += 1
    out_visual.parent.mkdir(parents=True, exist_ok=True)
    if len(vis.geometry) == 0:
        return {"ok": False, "reason": "no hay objetos ubicados en 3D ni medidas de la habitación"}
    out_visual.write_bytes(vis.export(file_type="glb"))
    out_collision.write_bytes(col.export(file_type="glb"))
    return {"ok": True, "objects_placed": placed, "room_shell": shell is not None,
            "units": "metros", "up_axis": "Y", "visual": out_visual.name, "collision": out_collision.name}


def zip_dir(root: Path, entries: dict[str, Path | bytes | str]) -> bytes:
    """entries: ruta dentro del zip -> archivo, carpeta, bytes o texto."""
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for arc, src in entries.items():
            if isinstance(src, (bytes, str)):
                z.writestr(arc, src if isinstance(src, bytes) else src.encode("utf-8"))
            elif src.is_dir():
                for f in sorted(src.rglob("*")):
                    if f.is_file():
                        z.write(f, f"{arc}/{f.relative_to(src).as_posix()}")
            elif src.exists():
                z.write(src, arc)
    return buf.getvalue()


def dumps(data) -> str:
    return json.dumps(data, ensure_ascii=False, indent=2)
