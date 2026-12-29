"""Salida para videojuegos (GLB compatible con Godot 4).

escena_juego.glb (todo en un archivo, Y arriba, metros):
  Habitacion
  ├─ Arquitectura                (geometría sólida; una malla por superficie, con textura)
  │   ├─ Suelo, Techo, Pared_01..N, Columna_01.., Exterior
  │   └─ Aberturas               (nodos vacíos con tipo, medidas y confianza en "extras")
  ├─ Muebles
  │   └─ obj_001_couch           (nodo con su giro y posición; una malla por material)
  ├─ Colisiones                  (sufijo -colonly: Godot crea sólo la colisión)
  │   ├─ Arquitectura-colonly    (el sólido cerrado, con los huecos de puertas)
  │   └─ obj_001-colonly         (caja orientada de cada mueble)
  ├─ Navegacion
  │   └─ Suelo_transitable-navmesh  (Godot crea una NavigationRegion3D)
  └─ Interaccion                 (nodos vacíos: asientos, puertas, superficies, pantallas)

Los "extras" de glTF (Godot 4.3+ los importa como metadatos del nodo) guardan si cada parte es
medida o estimada, su confianza y el origen del dato.
Además se escriben room_visual.glb y room_collision.glb (compatibilidad con la 0.1) y
architecture.glb (sólo la arquitectura, para inspección y pruebas).
"""
from __future__ import annotations

import io
import json
import math
import struct
from pathlib import Path

import numpy as np

from . import furniture_library, geometry


def _pbr(name, rgb, metal=0.0, rough=0.9, tex=None, double=False):
    from trimesh.visual.material import PBRMaterial
    return PBRMaterial(name=name, baseColorFactor=[*[int(c) for c in rgb], 255] if tex is None else [255, 255, 255, 255],
                       baseColorTexture=tex, metallicFactor=metal, roughnessFactor=rough, doubleSided=double)


def _with_material(mesh, mat, uv=None):
    import trimesh
    m = mesh.copy()
    m.visual = trimesh.visual.TextureVisuals(uv=uv, material=mat)
    return m


def patch_extras(glb: bytes, node_extras: dict, scene_extras: dict | None = None) -> bytes:
    """Agrega 'extras' a nodos del GLB (por nombre) sin tocar la geometría."""
    magic, ver, _ = struct.unpack("<III", glb[:12])
    jlen, jtype = struct.unpack("<II", glb[12:20])
    js = json.loads(glb[20:20 + jlen])
    rest = glb[20 + jlen:]
    for n in js.get("nodes", []):
        ex = node_extras.get(n.get("name"))
        if ex:
            n["extras"] = ex
    if scene_extras:
        js.setdefault("scenes", [{}])[js.get("scene", 0)]["extras"] = scene_extras
        js.setdefault("asset", {})["extras"] = scene_extras
    data = json.dumps(js, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    data += b" " * ((4 - len(data) % 4) % 4)
    total = 12 + 8 + len(data) + len(rest)
    return struct.pack("<III", magic, ver, total) + struct.pack("<II", len(data), jtype) + data + rest


def _object_transform(o):
    import trimesh
    T = trimesh.transformations.rotation_matrix(o.get("yaw_rad", 0.0), [0, 1, 0])
    T[:3, 3] = o["position_m"]
    return T


def _footprint(o):
    from shapely import affinity
    from shapely.geometry import box as sbox
    w, h, d = o["size_m"]
    th = o.get("yaw_rad", 0.0)
    fp = sbox(-w / 2, -d / 2, w / 2, d / 2)
    # rotación alrededor de Y con ángulo th lleva (x, z) a (x cos + z sin, -x sin + z cos)
    fp = affinity.affine_transform(fp, [math.cos(th), math.sin(th), -math.sin(th), math.cos(th), 0, 0])
    return affinity.translate(fp, o["position_m"][0], o["position_m"][2])


def interaction_points(arch: dict, objects: list) -> list[dict]:
    pts = []
    for o in arch.get("openings", []):
        w = next(w for w in arch["walls"] if w["id"] == o["wall"])
        pts.append({"name": f"Puerta_{o['id']}" if o["kind"] in ("puerta", "abertura") else f"Ventana_{o['id']}",
                    "position": o["center"], "normal": w["normal"],
                    "extras": {"tipo": o["kind"], "ancho_m": o["width_m"], "alto_m": o["height_m"],
                               "confianza": o["confidence"], "origen": o.get("method", "")}})
    for o in objects:
        if not o.get("position_m") or not o.get("size_m"):
            continue
        x, y, z = o["position_m"]; w, h, d = o["size_m"]
        f = np.array(o.get("front") or [0, 0, 0], float)
        cls = o["class"]
        if cls in ("couch", "chair", "bench"):
            seat_y = y + min(0.45, h * 0.5)
            n = 3 if (cls == "couch" and w > 1.8) else (2 if cls == "couch" else 1)
            yaw = o.get("yaw_rad", 0.0)
            ax = np.array([math.cos(yaw), 0, -math.sin(yaw)])
            for k in range(n):
                off = (k - (n - 1) / 2) * (w / n) * ax
                p = np.array([x, seat_y, z]) + off + f * (d * 0.1)
                pts.append({"name": f"Asiento_{o['id']}_{k + 1}", "position": p.round(3).tolist(),
                            "normal": f.round(3).tolist(), "extras": {"tipo": "asiento", "objeto": o["id"]}})
        elif cls in ("dining table", "desk", "coffee table"):
            pts.append({"name": f"Superficie_{o['id']}", "position": [x, round(y + h, 3), z], "normal": [0, 1, 0],
                        "extras": {"tipo": "superficie", "objeto": o["id"], "ancho_m": w, "prof_m": d}})
        elif cls == "tv":
            p = np.array([x, y + h / 2, z]) + f * 2.0
            pts.append({"name": f"Mirar_{o['id']}", "position": p.round(3).tolist(), "normal": (-f).round(3).tolist(),
                        "extras": {"tipo": "punto_de_vista", "objeto": o["id"]}})
        elif cls == "bed":
            pts.append({"name": f"Acostarse_{o['id']}", "position": [x, round(y + h * 0.8, 3), z], "normal": [0, 1, 0],
                        "extras": {"tipo": "cama", "objeto": o["id"]}})
        elif cls == "lamp":
            pts.append({"name": f"Interruptor_{o['id']}", "position": [x, round(y + min(h, 1.0), 3), z],
                        "normal": [0, 0, 0], "extras": {"tipo": "luz", "objeto": o["id"]}})
    return pts


def export(arch: dict, geo: dict, textures: dict | None, objects: list, out_dir: Path, meta: dict) -> dict:
    import trimesh
    from PIL import Image
    out_dir.mkdir(parents=True, exist_ok=True)
    extras: dict[str, dict] = {}
    scene = trimesh.Scene()
    arch_scene = trimesh.Scene()
    vis_scene = trimesh.Scene()
    col_scene = trimesh.Scene()
    g = scene.graph

    def group(sc, name, parent="world"):
        sc.graph.update(frame_from=parent, frame_to=name, matrix=np.eye(4))

    for sc in (scene, vis_scene):
        group(sc, "Habitacion")
        group(sc, "Arquitectura", "Habitacion")
        group(sc, "Muebles", "Habitacion")
    group(scene, "Colisiones", "Habitacion")
    group(scene, "Navegacion", "Habitacion")
    group(scene, "Interaccion", "Habitacion")
    group(scene, "Aberturas", "Arquitectura")

    walls = {w["id"].replace("pared", "Pared"): w for w in arch["walls"]}
    tex_info = (textures or {}).get("surfaces", {})
    poly = np.array(arch["polygon"])
    fl_bounds = ((float(poly[:, 0].min()), float(poly[:, 1].min())), (float(poly[:, 0].max()), float(poly[:, 1].max())))
    for name, part in geo["parts"].items():
        kind = "Suelo" if name == "Suelo" else "Techo" if name == "Techo" else "Pared" if name in walls else name
        ti = tex_info.get(name)
        if ti is not None:
            uv = geometry.planar_uv(part, name if kind in ("Suelo", "Techo") else "Pared",
                                    walls.get(name), fl_bounds)
            img = Image.fromarray(ti["_img"][:, :, ::-1])
            mat = _pbr(f"mat_{name}", (255, 255, 255), rough=0.85, tex=img)
            mesh = _with_material(part, mat, uv)
        else:
            col = (205, 205, 200) if kind != "Suelo" else (150, 120, 90)
            if name.startswith("columna"):
                col = (215, 215, 210)
            mesh = _with_material(part, _pbr(f"mat_{name}", col, rough=0.9))
        node = name if not name.startswith("columna") else name.capitalize()
        scene.add_geometry(mesh, node_name=node, geom_name=node, parent_node_name="Arquitectura")
        vis_scene.add_geometry(mesh, node_name=node, geom_name=node, parent_node_name="Arquitectura")
        plain = _with_material(part, _pbr(f"plain_{name}", (200, 200, 200)))
        arch_scene.add_geometry(plain, node_name=node, geom_name=node)
        ex = {"parte": kind}
        if name in walls:
            w = walls[name]
            ex.update({"estado": w["status"], "cobertura_observada": w["coverage"], "largo_m": w["length_m"],
                       "alto_m": w["height_m"], "residuo_plano_m": w.get("plane_residual_m")})
        elif name == "Suelo":
            ex.update({"estado": arch["floor"]["status"], "area_m2": arch["area_m2"]})
        elif name == "Techo":
            ex.update({"estado": arch["ceiling"]["status"], "alto_m": arch["height_m"]})
        if ti is not None:
            ex["cobertura_textura"] = ti["coverage"]
        extras[node] = ex
    for o in arch.get("openings", []):
        nm = f"{o['id'].capitalize()}_{o['kind']}"
        T = np.eye(4); T[:3, 3] = o["center"]
        scene.graph.update(frame_from="Aberturas", frame_to=nm, matrix=T)
        extras[nm] = {"tipo": o["kind"], "pared": o["wall"], "ancho_m": o["width_m"], "alto_m": o["height_m"],
                      "antepecho_m": o["sill_m"], "confianza": o["confidence"], "estado": o.get("status", "medida"),
                      "metodo": o.get("method", "")}

    # colisión de la arquitectura: el sólido cerrado entero
    solid = _with_material(geo["solid"], _pbr("colision", (255, 0, 255)))
    scene.add_geometry(solid, node_name="Arquitectura-colonly", geom_name="Arquitectura-colonly",
                       parent_node_name="Colisiones")
    col_scene.add_geometry(solid, node_name="Arquitectura-colonly", geom_name="Arquitectura-colonly")

    placed, obstacles = 0, []
    for o in objects:
        if not o.get("position_m") or not o.get("size_m"):
            continue
        w, h, d = o["size_m"]
        model_name, parts, generic = furniture_library.build(o["class"], w, h, d)
        T = _object_transform(o)
        node = f"{o['id']}_{o['class'].replace(' ', '_')}"
        for sc in (scene, vis_scene):
            sc.graph.update(frame_from="Muebles", frame_to=node, matrix=T)
        by_mat: dict[str, list] = {}
        for m, mk in parts:
            by_mat.setdefault(mk, []).append(m)
        for mk, ms in by_mat.items():
            mesh = trimesh.util.concatenate(ms)
            mesh = _with_material(mesh, furniture_library.material(mk, o.get("color_rgb")))
            gname = f"{node}_{mk}"
            for sc in (scene, vis_scene):
                sc.add_geometry(mesh, node_name=gname, geom_name=gname, parent_node_name=node)
        cbox = trimesh.creation.box(extents=[w, h, d])
        cbox.apply_translation([0, h / 2, 0])
        cbox.apply_transform(T)
        cbox = _with_material(cbox, _pbr("colision", (255, 0, 255)))
        scene.add_geometry(cbox, node_name=f"{o['id']}-colonly", geom_name=f"{o['id']}-colonly", parent_node_name="Colisiones")
        col_scene.add_geometry(cbox, node_name=f"{o['id']}-colonly", geom_name=f"{o['id']}-colonly")
        extras[node] = {"clase": o["class"], "etiqueta": o.get("label"), "modelo": model_name,
                        "modelo_generico": generic, "confianza": o.get("confidence"),
                        "medidas_m": o["size_m"], "origen_medidas": o.get("size_source"),
                        "orientacion": o.get("orientation"), "fotos": o.get("views")}
        if o["class"] in ("couch", "chair", "bench", "bed", "dining table", "desk", "cabinet", "wardrobe",
                          "refrigerator", "potted plant", "lamp", "coffee table", "oven", "toilet"):
            obstacles.append(_footprint(o))
        placed += 1

    nav, nav_area = geometry.navmesh(arch, obstacles)
    if nav is not None:
        nav = _with_material(nav, _pbr("navegacion", (60, 200, 120)))
        scene.add_geometry(nav, node_name="Suelo_transitable-navmesh", geom_name="Suelo_transitable-navmesh",
                           parent_node_name="Navegacion")
        extras["Suelo_transitable-navmesh"] = {"area_m2": round(nav_area, 2), "radio_personaje_m": 0.25}
    ipts = interaction_points(arch, objects)
    for p in ipts:
        T = np.eye(4); T[:3, 3] = p["position"]
        scene.graph.update(frame_from="Interaccion", frame_to=p["name"], matrix=T)
        extras[p["name"]] = {**p["extras"], "normal": p["normal"]}

    scene_ex = {"generador": "Home Intelligence", "version": meta.get("version"), "unidades": "metros",
                "arriba": "Y", "escala": meta.get("scale_note"), "habitacion": meta.get("room_name")}
    files = {}
    for fname, sc in (("escena_juego.glb", scene), ("room_visual.glb", vis_scene),
                      ("room_collision.glb", col_scene), ("architecture.glb", arch_scene)):
        data = sc.export(file_type="glb")
        data = patch_extras(data, extras, scene_ex)
        (out_dir / fname).write_bytes(data)
        files[fname] = len(data)
    return {"ok": True, "objects_placed": placed, "room_shell": True, "units": "metros", "up_axis": "Y",
            "visual": "room_visual.glb", "collision": "room_collision.glb", "game": "escena_juego.glb",
            "architecture": "architecture.glb", "files_bytes": files,
            "navmesh_area_m2": round(nav_area, 2) if nav is not None else None,
            "interaction_points": len(ipts),
            "hierarchy": ["Habitacion/Arquitectura", "Habitacion/Muebles", "Habitacion/Colisiones",
                          "Habitacion/Navegacion", "Habitacion/Interaccion"]}
