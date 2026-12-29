"""API REST del Home Intelligence Engine (FastAPI). Documentación automática en /docs."""
from __future__ import annotations

import json
import socket
from pathlib import Path
from typing import Optional

import cv2
import numpy as np
from fastapi import FastAPI, File, Form, HTTPException, UploadFile
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import ValidationError

from . import jobs, models_catalog, storage
from .config import VERSION, settings
from .modules import base, capture_validator
from .modules import recognition  # noqa: F401
from .modules import depth  # noqa: F401
from .schemas import ImageMeta, ImageRecord, Job, ProcessOptions, Project, ProjectCreate, Room, RoomCreate

app = FastAPI(
    title="Home Intelligence Engine",
    version=VERSION,
    description="Motor local de inteligencia espacial. Procesa fotos de una vivienda en esta PC; "
                "no envía datos a servicios externos.",
)


STATIC_DIR = Path(__file__).resolve().parent / "static"
app.mount("/static", StaticFiles(directory=STATIC_DIR), name="static")


@app.get("/", include_in_schema=False)
def root():
    return RedirectResponse("/viewer")


@app.get("/viewer", include_in_schema=False)
def viewer():
    """Visor local de resultados (abrir en el navegador de la PC). three.js va incluido: no usa internet."""
    return FileResponse(STATIC_DIR / "viewer.html")


@app.on_event("startup")
def _startup():
    jobs.recover_interrupted()


def _404(what: str):
    raise HTTPException(status_code=404, detail=f"{what} no encontrado")


def local_ips() -> list[str]:
    ips = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))  # no envía paquetes; sólo elige la interfaz de la red local
        ips.add(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.add(info[4][0])
    except OSError:
        pass
    return sorted(i for i in ips if not i.startswith("127."))


@app.get("/health", tags=["sistema"])
def health():
    models = {k: models_catalog.is_available(k) for k in models_catalog.CATALOG}
    return {
        "status": "ok",
        "engine": "home-intelligence-engine",
        "version": VERSION,
        "hostname": socket.gethostname(),
        "lan_addresses": local_ips(),
        "models": models,
        "detector": settings.detector,
        "ready": models.get(settings.detector, False),
        "privacy": "Procesamiento local. Las fotos se guardan sólo en esta PC.",
    }


@app.get("/info/models", tags=["sistema"])
def models_info():
    return [{**m.__dict__, "available": models_catalog.is_available(k)} for k, m in models_catalog.CATALOG.items()] + [
        {"key": "detectores_registrados", "available": base.available("detector")}]


# ---------- proyectos ----------

@app.post("/projects", response_model=Project, status_code=201, tags=["proyectos"])
def create_project(data: ProjectCreate):
    return storage.create_project(data)


@app.get("/projects", response_model=list[Project], tags=["proyectos"])
def list_projects():
    return storage.list_projects()


@app.get("/projects/{project_id}", tags=["proyectos"])
def get_project(project_id: str):
    try:
        p = storage.get_project(project_id)
        return {**p.model_dump(), "rooms": [r.model_dump() for r in storage.list_rooms(project_id)]}
    except KeyError:
        _404("Proyecto")


@app.delete("/projects/{project_id}", status_code=204, tags=["proyectos"])
def delete_project(project_id: str):
    """Borra el proyecto con todas sus habitaciones, fotos y resultados de esta PC."""
    try:
        storage.delete_project(project_id)
    except KeyError:
        _404("Proyecto")
    return Response(status_code=204)


# ---------- habitaciones ----------

@app.post("/rooms", response_model=Room, status_code=201, tags=["habitaciones"])
def create_room(data: RoomCreate):
    try:
        return storage.create_room(data)
    except KeyError:
        _404("Proyecto")


@app.get("/rooms/{room_id}", response_model=Room, tags=["habitaciones"])
def get_room(room_id: str):
    try:
        return storage.get_room(room_id)
    except KeyError:
        _404("Habitación")


@app.put("/rooms/{room_id}", response_model=Room, tags=["habitaciones"])
def update_room(room_id: str, data: RoomCreate):
    try:
        r = storage.get_room(room_id)
    except KeyError:
        _404("Habitación")
    upd = Room(**{**r.model_dump(), **data.model_dump(), "id": r.id, "created_at": r.created_at,
                  "image_ids": r.image_ids, "project_id": r.project_id})
    storage.save_room(upd)
    return upd


@app.post("/rooms/{room_id}/images", response_model=ImageRecord, status_code=201, tags=["fotos"])
async def upload_image(room_id: str, file: UploadFile = File(...), meta: Optional[str] = Form(None)):
    """Sube una foto JPEG/PNG. `meta` es un JSON opcional con datos del teléfono (focal, orientación, etc.)."""
    try:
        storage.get_room(room_id)
    except KeyError:
        _404("Habitación")
    data = await file.read()
    if len(data) > settings.max_upload_mb * 1024 * 1024:
        raise HTTPException(413, f"La foto supera {settings.max_upload_mb} MB")
    arr = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
    if arr is None:
        raise HTTPException(415, "El archivo no es una imagen JPEG o PNG válida")
    try:
        m = ImageMeta(**json.loads(meta)) if meta else ImageMeta()
    except (ValueError, ValidationError) as e:
        raise HTTPException(422, f"meta inválido: {e}") from e
    img_id = storage.new_id("img")
    ext = ".png" if data[:8] == b"\x89PNG\r\n\x1a\n" else ".jpg"
    d = storage.images_dir(room_id)
    d.mkdir(parents=True, exist_ok=True)
    (d / f"{img_id}{ext}").write_bytes(data)
    rec = ImageRecord(id=img_id, room_id=room_id, filename=f"{img_id}{ext}", width=arr.shape[1], height=arr.shape[0],
                      uploaded_at=storage.now_iso(), meta=m, quality=capture_validator.assess_image(arr))
    storage.add_image(rec)
    return rec


@app.get("/rooms/{room_id}/images", response_model=list[ImageRecord], tags=["fotos"])
def list_images(room_id: str):
    try:
        return storage.list_images(room_id)
    except KeyError:
        _404("Habitación")


@app.get("/rooms/{room_id}/images/{image_id}/file", tags=["fotos"])
def image_file(room_id: str, image_id: str):
    try:
        for i in storage.list_images(room_id):
            if i.id == image_id:
                return FileResponse(storage.images_dir(room_id) / i.filename)
    except KeyError:
        pass
    _404("Foto")


@app.delete("/rooms/{room_id}/images/{image_id}", status_code=204, tags=["fotos"])
def delete_image(room_id: str, image_id: str):
    try:
        storage.delete_image(room_id, image_id)
    except KeyError:
        _404("Foto")
    return Response(status_code=204)


# ---------- procesamiento ----------

@app.post("/rooms/{room_id}/process", response_model=Job, status_code=202, tags=["procesamiento"])
def process(room_id: str, options: Optional[ProcessOptions] = None):
    try:
        imgs = storage.list_images(room_id)
    except KeyError:
        _404("Habitación")
    if not imgs:
        raise HTTPException(409, "La habitación no tiene fotos")
    if not models_catalog.is_available(settings.detector):
        raise HTTPException(503, f"Falta el modelo {settings.detector}. Ejecutá install.bat o "
                                 f"python -m hie.models_catalog")
    return jobs.submit(room_id, options or ProcessOptions())


@app.get("/jobs/{job_id}", response_model=Job, tags=["procesamiento"])
def get_job(job_id: str):
    try:
        return storage.get_job(job_id)
    except KeyError:
        _404("Trabajo")


@app.post("/jobs/{job_id}/retry", response_model=Job, status_code=202, tags=["procesamiento"])
def retry_job(job_id: str):
    try:
        j = storage.get_job(job_id)
    except KeyError:
        _404("Trabajo")
    return jobs.submit(j.room_id, ProcessOptions())


@app.get("/rooms/{room_id}/results", tags=["resultados"])
def results(room_id: str):
    try:
        f = storage.room_dir(room_id) / "results" / "results.json"
    except KeyError:
        _404("Habitación")
    if not f.exists():
        j = storage.latest_job_for_room(room_id)
        raise HTTPException(404, detail={"message": "Todavía no hay resultados", "job": j.model_dump() if j else None})
    data = storage.read_json(f)
    data["files_base"] = f"/rooms/{room_id}/files/"
    return data


@app.get("/rooms/{room_id}/files/{path:path}", tags=["resultados"])
def result_file(room_id: str, path: str):
    try:
        root = (storage.room_dir(room_id) / "results").resolve()
    except KeyError:
        _404("Habitación")
    target = (root / path).resolve()
    if root not in target.parents or not target.is_file():
        _404("Archivo")
    return FileResponse(target)


@app.get("/projects/{project_id}/export", tags=["resultados"])
def export_project(project_id: str, include_photos: bool = False):
    """ZIP con project.json, rooms.json, objects.json, camera_data.json, depth_maps/, segmentation_masks/,
    point_cloud/, reconstruction/ y report.json. Las fotos originales sólo se incluyen si se pide."""
    from .modules.export import dumps, zip_dir
    try:
        p = storage.get_project(project_id)
        rooms = storage.list_rooms(project_id)
    except KeyError:
        _404("Proyecto")
    entries: dict = {"project.json": dumps(p.model_dump()), "rooms.json": dumps([r.model_dump() for r in rooms])}
    objects, cameras, report = {}, {}, {"project_id": project_id, "engine_version": VERSION,
                                       "generated_at": storage.now_iso(), "rooms": {}}
    for r in rooms:
        res_dir = storage.room_dir(r.id) / "results"
        rf = res_dir / "results.json"
        if not rf.exists():
            report["rooms"][r.id] = {"name": r.name, "processed": False}
            continue
        res = storage.read_json(rf)
        objects[r.id] = res["objects"]
        cf = res_dir / "camera_data.json"
        if cf.exists():
            cameras[r.id] = storage.read_json(cf)
        report["rooms"][r.id] = {"name": r.name, "processed": True, "summary": res["summary"],
                                 "reconstruction": res["reconstruction"], "capture": res["capture"],
                                 "architecture": res.get("architecture"), "quality": res.get("quality"),
                                 "models": res["models"], "timings_s": res["timings_s"], "notes": res["notes"],
                                 "images": res["images"]}
        for sub in ("depth_maps", "segmentation_masks", "point_cloud", "reconstruction", "annotated"):
            src = res_dir / sub
            if src.exists():
                if sub == "reconstruction":
                    # sin la base de datos interna de COLMAP (pesada y sin utilidad fuera del motor)
                    for g in list(src.glob("*.glb")) + list(src.glob("*.json")):
                        entries[f"reconstruction/{r.id}/{g.name}"] = g
                    if (src / "texturas").exists():
                        entries[f"reconstruction/{r.id}/texturas"] = src / "texturas"
                else:
                    entries[f"{sub}/{r.id}"] = src
        if include_photos:
            entries[f"photos/{r.id}"] = storage.images_dir(r.id)
    entries["objects.json"] = dumps(objects)
    entries["camera_data.json"] = dumps(cameras)
    entries["report.json"] = dumps(report)
    data = zip_dir(Path("."), entries)
    name = f"home-intelligence-{project_id}.zip"
    return Response(content=data, media_type="application/zip",
                    headers={"Content-Disposition": f'attachment; filename="{name}"'})


@app.exception_handler(KeyError)
async def _keyerror(_, exc):
    return JSONResponse(status_code=404, content={"detail": f"No encontrado: {exc}"})
