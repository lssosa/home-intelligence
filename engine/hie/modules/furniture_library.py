"""Biblioteca de modelos 3D procedurales (código propio del proyecto, misma licencia que el repo).

Cada modelo es paramétrico: recibe ancho (X), alto (Y) y profundidad (Z) medidos y arma las
partes reconocibles del mueble. Marco local: origen en el centro de la base, +Y arriba,
+Z = frente del mueble (asiento, pantalla, puertas), ancho a lo largo de X.

Prioridad pedida: sofá, silla, mesa, cama, armario, televisor, escritorio y lámpara. También
planta, heladera, aparador, banco, mesa de luz, horno y caja genérica (cuando no hay modelo).
No se usan modelos descargados: así no hay licencias de terceros que verificar. Si más adelante
se suman modelos libres (por ejemplo CC0), van en otra carpeta con su licencia.
"""
from __future__ import annotations

import math

import numpy as np

# materiales PBR: color base (RGB 0..255 o None = color estimado del objeto), metálico, rugosidad
MATERIALS = {
    "principal": (None, 0.0, 0.85),     # tela/tapizado o superficie principal (color estimado)
    "madera": ((120, 84, 52), 0.0, 0.7),
    "madera_clara": ((196, 160, 116), 0.0, 0.7),
    "metal": ((170, 172, 176), 0.9, 0.35),
    "metal_oscuro": ((60, 62, 66), 0.8, 0.4),
    "pantalla": ((12, 12, 14), 0.2, 0.15),
    "plastico_negro": ((25, 25, 28), 0.0, 0.5),
    "colchon": ((236, 234, 228), 0.0, 0.95),
    "almohada": ((245, 245, 242), 0.0, 0.95),
    "hojas": ((62, 122, 58), 0.0, 0.8),
    "maceta": ((176, 98, 62), 0.0, 0.8),
    "pantalla_lampara": ((246, 236, 214), 0.0, 0.9),
    "blanco": ((236, 236, 232), 0.0, 0.6),
}


def _box(ext, center):
    import trimesh
    m = trimesh.creation.box(extents=[max(1e-3, e) for e in ext])
    m.apply_translation(center)
    return m


def _cyl(r, h, center, sections=20):
    import trimesh
    m = trimesh.creation.cylinder(radius=max(1e-3, r), height=max(1e-3, h), sections=sections)
    m.apply_transform([[1, 0, 0, 0], [0, 0, -1, 0], [0, 1, 0, 0], [0, 0, 0, 1]])  # eje Z -> Y
    m.apply_translation(center)
    return m


def _cone(r0, r1, h, center, sections=24):
    """Tronco de cono (pantalla de lámpara, maceta)."""
    import trimesh
    ang = np.linspace(0, 2 * math.pi, sections, endpoint=False)
    bot = np.stack([r0 * np.cos(ang), np.zeros(sections), r0 * np.sin(ang)], 1)
    top = np.stack([r1 * np.cos(ang), np.full(sections, h), r1 * np.sin(ang)], 1)
    V = np.vstack([bot, top, [[0, 0, 0]], [[0, h, 0]]])
    F = []
    for i in range(sections):
        j = (i + 1) % sections
        F += [[i, sections + i, j], [j, sections + i, sections + j]]
        F += [[2 * sections, i, j], [2 * sections + 1, sections + j, sections + i]]
    m = trimesh.Trimesh(V, F, process=True)
    m.fix_normals()
    m.apply_translation(np.asarray(center) - [0, h / 2, 0])
    return m


def _sphere(r, center):
    import trimesh
    m = trimesh.creation.icosphere(subdivisions=2, radius=max(1e-3, r))
    m.apply_translation(center)
    return m


def sofa(w, h, d):
    seat_h = min(0.45, h * 0.5); arm_w = min(0.18, w * 0.1); back_t = min(0.2, d * 0.22)
    base_h = seat_h * 0.55; leg = 0.06
    P = [(_box((w, base_h, d), (0, leg + base_h / 2, 0)), "principal")]
    n = 3 if w > 1.8 else 2
    cw = (w - 2 * arm_w) / n
    for i in range(n):
        x = -w / 2 + arm_w + cw * (i + 0.5)
        P.append((_box((cw * 0.97, seat_h - base_h - leg, d - back_t), (x, leg + base_h + (seat_h - base_h - leg) / 2, back_t / 2)), "principal"))
    P.append((_box((w, h - leg, back_t), (0, leg + (h - leg) / 2, -d / 2 + back_t / 2)), "principal"))
    arm_h = min(h, seat_h + 0.2)
    for s in (-1, 1):
        P.append((_box((arm_w, arm_h - leg, d), (s * (w / 2 - arm_w / 2), leg + (arm_h - leg) / 2, 0)), "principal"))
        for z in (-1, 1):
            P.append((_cyl(0.025, leg, (s * (w / 2 - 0.06), leg / 2, z * (d / 2 - 0.06))), "metal_oscuro"))
    return P


def chair(w, h, d):
    seat_h = min(0.47, h * 0.5); t = 0.05; leg = min(0.04, w * 0.08)
    P = [(_box((w, t, d), (0, seat_h, 0)), "principal"),
         (_box((w, h - seat_h, t), (0, seat_h + (h - seat_h) / 2, -d / 2 + t / 2)), "principal")]
    for sx in (-1, 1):
        for sz in (-1, 1):
            P.append((_box((leg, seat_h, leg), (sx * (w / 2 - leg), seat_h / 2, sz * (d / 2 - leg))), "metal"))
    return P


def table(w, h, d, top_mat="madera"):
    top = min(0.05, h * 0.1); leg = min(0.07, w * 0.08, d * 0.12)
    P = [(_box((w, top, d), (0, h - top / 2, 0)), top_mat)]
    for sx in (-1, 1):
        for sz in (-1, 1):
            P.append((_box((leg, h - top, leg), (sx * (w / 2 - leg), (h - top) / 2, sz * (d / 2 - leg))), top_mat))
    return P


def desk(w, h, d):
    top = 0.035
    P = [(_box((w, top, d), (0, h - top / 2, 0)), "madera_clara"),
         (_box((0.03, h - top, d), (-w / 2 + 0.015, (h - top) / 2, 0)), "madera_clara"),
         (_box((min(0.45, w * 0.35), h - top, d * 0.95), (w / 2 - min(0.45, w * 0.35) / 2, (h - top) / 2, 0)), "madera_clara")]
    dw = min(0.45, w * 0.35)
    for k in range(3):
        y = (h - top) * (k + 0.5) / 3
        P.append((_box((dw * 0.6, 0.02, 0.012), (w / 2 - dw / 2, y, d / 2 * 0.95 + 0.006)), "metal"))
    return P


def bed(w, h, d):
    base = min(0.35, h * 0.4); mat = min(0.22, h * 0.3)
    P = [(_box((w, base, d), (0, base / 2, 0)), "madera"),
         (_box((w * 0.97, mat, d * 0.97), (0, base + mat / 2, 0.0)), "colchon"),
         (_box((w, max(h, base + mat + 0.4), 0.06), (0, max(h, base + mat + 0.4) / 2, -d / 2 + 0.03)), "madera")]
    for s in (-1, 1):
        P.append((_box((w * 0.4, 0.12, 0.35), (s * w * 0.22, base + mat + 0.06, -d / 2 + 0.3)), "almohada"))
    return P


def wardrobe(w, h, d, mat="madera_clara"):
    P = [(_box((w, h, d), (0, h / 2, 0)), mat)]
    n = max(2, int(round(w / 0.5)))
    for i in range(n):
        x = -w / 2 + w * (i + 0.5) / n
        P.append((_box((0.015, 0.18, 0.02), (x + (0.06 if i % 2 == 0 else -0.06) * (1 if i % 2 == 0 else 1), h * 0.5, d / 2 + 0.01)), "metal"))
        if i:
            P.append((_box((0.004, h * 0.96, 0.004), (-w / 2 + w * i / n, h / 2, d / 2 + 0.002)), "metal_oscuro"))
    return P


def cabinet(w, h, d):
    return wardrobe(w, h, d, "madera")


def tv(w, h, d):
    panel_t = min(0.06, max(0.02, d * 0.5))
    if d > 0.15:  # en mueble: con pie
        foot_h = 0.05
        return [(_box((w, h - foot_h, panel_t), (0, foot_h + (h - foot_h) / 2, 0)), "plastico_negro"),
                (_box((w * 0.97, (h - foot_h) * 0.94, 0.004), (0, foot_h + (h - foot_h) / 2, panel_t / 2 + 0.002)), "pantalla"),
                (_box((w * 0.3, foot_h, min(d, 0.25)), (0, foot_h / 2, 0)), "plastico_negro")]
    return [(_box((w, h, panel_t), (0, h / 2, 0)), "plastico_negro"),
            (_box((w * 0.97, h * 0.94, 0.004), (0, h / 2, panel_t / 2 + 0.002)), "pantalla")]


def lamp(w, h, d):
    r = min(w, d) / 2
    shade_h = min(0.35, h * 0.25)
    if h > 1.0:  # de pie
        return [(_cyl(r * 0.6, 0.03, (0, 0.015, 0)), "metal"),
                (_cyl(0.012, h - shade_h * 0.5, (0, (h - shade_h * 0.5) / 2, 0)), "metal"),
                (_cone(r, r * 0.8, shade_h, (0, h - shade_h / 2, 0)), "pantalla_lampara")]
    return [(_cone(r * 0.5, r * 0.35, h - shade_h, (0, (h - shade_h) / 2, 0)), "blanco"),
            (_cone(r, r * 0.75, shade_h, (0, h - shade_h / 2, 0)), "pantalla_lampara")]


def plant(w, h, d):
    r = min(w, d) / 2
    pot_h = min(0.35, h * 0.3)
    P = [(_cone(r * 0.45, r * 0.6, pot_h, (0, pot_h / 2, 0)), "maceta")]
    rng = np.random.default_rng(int(w * 1000 + h * 100))
    for k in range(7):
        a = rng.uniform(0, 2 * math.pi); rr = rng.uniform(0, r * 0.5)
        y = rng.uniform(pot_h + (h - pot_h) * 0.3, h - r * 0.3)
        P.append((_sphere(rng.uniform(r * 0.3, r * 0.5), (rr * math.cos(a), y, rr * math.sin(a))), "hojas"))
    return P


def fridge(w, h, d):
    return [(_box((w, h, d), (0, h / 2, 0)), "blanco"),
            (_box((0.02, 0.3, 0.03), (w / 2 - 0.08, h * 0.7, d / 2 + 0.015)), "metal"),
            (_box((w, 0.005, 0.005), (0, h * 0.62, d / 2 + 0.003)), "metal_oscuro")]


def generic(w, h, d):
    return [(_box((w, h, d), (0, h / 2, 0)), "principal")]


LIBRARY = {
    "couch": ("sofá", sofa), "bench": ("banco", lambda w, h, d: table(w, h, d, "madera")),
    "chair": ("silla", chair), "dining table": ("mesa", table), "coffee table": ("mesa baja", table),
    "desk": ("escritorio", desk), "bed": ("cama", bed), "wardrobe": ("armario", wardrobe),
    "cabinet": ("aparador", cabinet), "nightstand": ("mesa de luz", cabinet), "tv": ("televisor", tv),
    "laptop": ("notebook", generic), "lamp": ("lámpara", lamp), "potted plant": ("planta", plant),
    "refrigerator": ("heladera", fridge), "oven": ("horno", generic), "microwave": ("microondas", generic),
}


def build(cls: str, w: float, h: float, d: float):
    """Devuelve (nombre del modelo, [(malla, material)], es_generico)."""
    name, fn = LIBRARY.get(cls, ("caja genérica", generic))
    return name, fn(w, h, d), cls not in LIBRARY


def material(key: str, object_rgb=None):
    from trimesh.visual.material import PBRMaterial
    rgb, metal, rough = MATERIALS.get(key, MATERIALS["principal"])
    if rgb is None:
        rgb = tuple(int(c) for c in (object_rgb or (150, 150, 150)))
    return PBRMaterial(name=key, baseColorFactor=[*rgb, 255], metallicFactor=metal, roughnessFactor=rough)
