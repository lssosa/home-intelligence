"""Pruebas de los módulos nuevos de la 0.2 con una habitación sintética (sin modelos de IA).

La habitación es una caja de 4 x 5 x 2,5 m con una ventana de 1,2 x 1,0 m en una pared. Las
"fotos" son mapas de profundidad calculados por trazado de rayos contra esa caja, así que se sabe
exactamente qué tiene que devolver el motor.
"""
import json
import math
import struct

import numpy as np
import pytest

from hie.modules import architecture, fusion, game_export, geometry, objects3d
from hie.modules.frame import RoomFrame

ROOM = dict(x0=-2.0, x1=2.0, z0=-2.5, z1=2.5, H=2.5)
WINDOW = dict(wall="z1", u=(-0.6, 0.6), y=(0.9, 1.9))   # en la pared z = 2.5


def _look_at(c, target):
    f = np.asarray(target, float) - c
    f /= np.linalg.norm(f)
    r = np.cross(f, [0, 1.0, 0]); r /= np.linalg.norm(r)   # derecha = adelante x arriba
    d = np.cross(f, r)                                       # abajo
    R = np.stack([r, d, f])          # filas: x (derecha), y (abajo), z (adelante) de la cámara
    return R, -R @ c


def _render(c, R, t, K, w=160, h=120):
    ys, xs = np.mgrid[0:h, 0:w]
    dirs_c = np.stack([(xs - K[0, 2]) / K[0, 0], (ys - K[1, 2]) / K[1, 1], np.ones_like(xs, float)], -1)
    dirs = dirs_c @ R                 # a la habitación
    best = np.full((h, w), np.inf)
    planes = [(0, ROOM["x0"]), (0, ROOM["x1"]), (1, 0.0), (1, ROOM["H"]), (2, ROOM["z0"]), (2, ROOM["z1"])]
    for ax, pos in planes:
        with np.errstate(divide="ignore", invalid="ignore"):
            s = (pos - c[ax]) / dirs[..., ax]
        P = c + dirs * s[..., None]
        ok = (s > 0) & (P[..., 0] >= ROOM["x0"] - 1e-6) & (P[..., 0] <= ROOM["x1"] + 1e-6) & \
             (P[..., 1] >= -1e-6) & (P[..., 1] <= ROOM["H"] + 1e-6) & \
             (P[..., 2] >= ROOM["z0"] - 1e-6) & (P[..., 2] <= ROOM["z1"] + 1e-6)
        if ax == 2 and pos == ROOM["z1"]:
            hole = (P[..., 0] > WINDOW["u"][0]) & (P[..., 0] < WINDOW["u"][1]) & \
                   (P[..., 1] > WINDOW["y"][0]) & (P[..., 1] < WINDOW["y"][1])
            ok &= ~hole
        best = np.where(ok & (s < best), s, best)
    # por la ventana se ve un muro exterior 3 m más allá
    with np.errstate(divide="ignore", invalid="ignore"):
        s = (ROOM["z1"] + 3.0 - c[2]) / dirs[..., 2]
    P = c + dirs * s[..., None]
    through = np.isinf(best) & (s > 0)
    best = np.where(through, s, best)
    z = best * dirs_c[..., 2]
    return np.where(np.isfinite(z), z, 0).astype(np.float32)


@pytest.fixture(scope="module")
def synthetic():
    K = np.array([[110.0, 0, 80], [0, 110.0, 60], [0, 0, 1]])
    views = []
    rng = np.random.default_rng(0)
    centers = []
    for k in range(36):
        a = 2 * math.pi * k / 36
        c = np.array([0.6 * math.cos(a), 1.4, 0.8 * math.sin(a)])
        target = np.array([3.0 * math.cos(a + 0.4), 1.1 + 0.2 * rng.standard_normal(), 3.0 * math.sin(a + 0.4)])
        R, t = _look_at(c, target)
        d = _render(c, R, t, K)
        img = np.full((120, 160, 3), 180, np.uint8)
        v = fusion.View(id=f"v{k}", index=k, img=img, depth=d.copy(), K=K, R=R, t=t, center=c,
                        obj_mask=np.zeros(d.shape, bool), depth_raw=d.copy())
        views.append(v)
        centers.append(c)
    fused = fusion.run(views, metric=True, extent=6.0)
    return views, fused, np.array(centers)


def test_frame_is_right_handed():
    f = RoomFrame(e1=[1, 0, 0], up=[0, 1, 0], e2=[0, 0, 1])
    assert np.linalg.det(f.R) == pytest.approx(1.0)
    assert np.allclose(np.cross(f.e1, f.up), f.e2)


def test_fusion_produces_mesh(synthetic):
    _, fused, _ = synthetic
    assert fused["stats"]["mesh_triangles"] > 1000
    assert len(fused["structure_cloud"].points) > 1000


def test_architecture_recovers_room(synthetic):
    views, fused, centers = synthetic
    P = np.asarray(fused["structure_cloud"].points)
    N = np.asarray(fused["structure_cloud"].normals)
    arch = architecture.reconstruct(P, N, views, centers, [], {})
    assert arch["floor"]["status"] == "medido" and abs(arch["floor"]["y"]) < 0.05
    assert abs(arch["height_m"] - ROOM["H"]) < 0.08
    assert len(arch["walls"]) == 4
    assert abs(arch["bbox_m"]["x"] - 4.0) < 0.12 and abs(arch["bbox_m"]["z"] - 5.0) < 0.12
    assert sum(w["status"] == "medida" for w in arch["walls"]) >= 3
    wins = [o for o in arch["openings"] if o["kind"] == "ventana"]
    assert wins, arch["openings"]
    w = max(wins, key=lambda o: o["width_m"] * o["height_m"])
    assert abs(w["center"][2] - ROOM["z1"]) < 0.15
    assert abs(w["width_m"] - 1.2) < 0.35 and abs(w["height_m"] - 1.0) < 0.35


def _toy_arch():
    from shapely.geometry import Point, Polygon
    P = [[-2.5, -2.5], [2.5, -2.5], [2.5, 1.0], [1.0, 1.0], [1.0, 2.5], [-2.5, 2.5]]
    poly = Polygon(P)
    arch = {"polygon": P, "height_m": 2.5, "walls": [], "openings": [], "columns": [],
            "floor": {"y": 0, "status": "medido"}, "ceiling": {"y": 2.5, "status": "medido"}, "area_m2": poly.area}
    for k in range(len(P)):
        a, b = np.array(P[k]), np.array(P[(k + 1) % len(P)])
        d = b - a
        axis = "x" if abs(d[0]) < abs(d[1]) else "z"
        n2 = np.array([-d[1], d[0]]) / np.linalg.norm(d)
        inw = n2 if poly.contains(Point(*((a + b) / 2 + 0.05 * n2))) else -n2
        arch["walls"].append({"id": f"pared_{k + 1:02d}", "axis": axis, "pos": float(a[0] if axis == "x" else a[1]),
                              "normal": [float(inw[0]), 0.0, float(inw[1])], "start": [a[0], 0, a[1]],
                              "end": [b[0], 0, b[1]], "u_range": sorted([a[1], b[1]] if axis == "x" else [a[0], b[0]]),
                              "height_m": 2.5, "length_m": float(np.linalg.norm(d)), "status": "medida",
                              "coverage": 0.5, "plane_residual_m": 0.01})
    arch["openings"] = [
        {"id": "abertura_01", "wall": "pared_01", "kind": "puerta", "u_range": [-1.0, 0.0], "y_range": [0.0, 2.1],
         "width_m": 1.0, "height_m": 2.1, "sill_m": 0.0, "center": [-0.5, 1.05, -2.5], "confidence": "media"},
        {"id": "abertura_02", "wall": "pared_06", "kind": "ventana", "u_range": [-1.0, 1.0], "y_range": [0.9, 2.0],
         "width_m": 2.0, "height_m": 1.1, "sill_m": 0.9, "center": [-2.5, 1.45, 0.0], "confidence": "media"}]
    arch["columns"] = [{"id": "columna_01", "center": [-1.0, 0.0, -1.0], "size_m": [0.3, 2.5, 0.3]}]
    return arch


def test_solid_geometry_is_closed_and_has_holes():
    arch = _toy_arch()
    g = geometry.build(arch)
    assert g["watertight"]
    assert {"Suelo", "Techo", "Exterior", "columna_01"} <= set(g["parts"])
    assert sum(1 for k in g["parts"] if k.startswith("Pared_")) == 6
    closed = dict(arch, openings=[])
    g2 = geometry.build(closed)
    # los huecos sacan material: puerta 1,0 x 2,1 x 0,12 + ventana 2,0 x 1,1 x 0,12
    assert g2["volume_m3"] - g["volume_m3"] == pytest.approx(1.0 * 2.1 * 0.12 + 2.0 * 1.1 * 0.12, rel=0.05)


def test_navmesh_avoids_furniture_and_crosses_door():
    from shapely.geometry import box
    arch = _toy_arch()
    nav, area = geometry.navmesh(arch, [box(-0.5, -0.5, 0.5, 0.5)])
    assert nav is not None and area > 5
    # el paso por la puerta sale de la planta
    assert nav.vertices[:, 2].min() < -2.5


def test_game_glb_structure(tmp_path):
    arch = _toy_arch()
    g = geometry.build(arch)
    objs = [{"id": "obj_001", "class": "couch", "label": "Sillón", "confidence": 0.9, "position_m": [0.0, 0.0, 0.0],
             "size_m": [2.0, 0.85, 0.9], "yaw_rad": math.pi / 2, "front": [1, 0, 0], "color_rgb": [200, 60, 60]},
            {"id": "obj_002", "class": "lamp", "label": "Lámpara", "confidence": 0.8, "position_m": [-2.0, 0.0, 2.0],
             "size_m": [0.4, 1.6, 0.4], "yaw_rad": 0.0, "color_rgb": [240, 240, 230]}]
    info = game_export.export(arch, g, None, objs, tmp_path, {"version": "test", "room_name": "prueba"})
    assert info["ok"] and info["objects_placed"] == 2 and info["interaction_points"] >= 4
    data = (tmp_path / "escena_juego.glb").read_bytes()
    n = struct.unpack("<I", data[12:16])[0]
    js = json.loads(data[20:20 + n])
    names = {nd.get("name") for nd in js["nodes"]}
    for required in ("Habitacion", "Arquitectura", "Muebles", "Colisiones", "Navegacion", "Interaccion",
                     "Suelo", "Techo", "Arquitectura-colonly", "Suelo_transitable-navmesh", "obj_001_couch",
                     "obj_001-colonly"):
        assert required in names, required
    extras = {nd["name"]: nd.get("extras") for nd in js["nodes"]}
    assert extras["Pared_01"]["estado"] == "medida"
    assert extras["obj_001_couch"]["modelo"] == "sofá"


def test_objects_same_family_overlap_merge():
    dets = [{"class": "couch", "confidence": 0.9, "image_index": 0},
            {"class": "chair", "confidence": 0.6, "image_index": 1},
            {"class": "tv", "confidence": 0.8, "image_index": 1}]
    rng = np.random.default_rng(1)
    sofa = rng.uniform([0, 0, 0], [2.0, 0.85, 0.9], (800, 3))
    end = rng.uniform([1.4, 0, 0], [2.0, 0.85, 0.9], (300, 3))        # el extremo del sofá visto como silla
    tv = rng.uniform([1.5, 0.3, 0.0], [2.5, 0.9, 0.1], (300, 3))
    objs = objects3d.fuse_groups([[0], [1], [2]], dets, [sofa, end, tv])
    classes = sorted(sorted({dets[k]["class"] for k in o["members"]}) for o in objs)
    assert classes == [["chair", "couch"], ["tv"]]
