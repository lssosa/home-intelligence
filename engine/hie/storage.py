"""Almacenamiento local en archivos JSON + imágenes.

Estructura:
  data/projects/<project_id>/project.json
  data/projects/<project_id>/rooms/<room_id>/room.json
  data/projects/<project_id>/rooms/<room_id>/images/<image_id>.jpg
  data/projects/<project_id>/rooms/<room_id>/images.json
  data/projects/<project_id>/rooms/<room_id>/results/...
  data/jobs/<job_id>.json
"""
from __future__ import annotations

import json
import os
import shutil
import threading
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Optional

from .config import settings
from .schemas import ImageRecord, Job, Project, ProjectCreate, Room, RoomCreate

_lock = threading.RLock()


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def new_id(prefix: str) -> str:
    return f"{prefix}_{uuid.uuid4().hex[:12]}"


def _retry(fn, attempts: int = 40, wait: float = 0.025):
    """En Windows un archivo abierto por otro hilo (o por el antivirus) no se puede reemplazar ni leer
    en ese instante y da PermissionError. Se reintenta unos instantes antes de fallar."""
    for i in range(attempts):
        try:
            return fn()
        except PermissionError:
            if i == attempts - 1:
                raise
            time.sleep(wait)


def _write_json(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(data, ensure_ascii=False, indent=2)
    with _lock:
        # nombre temporal único: dos escritores nunca comparten el mismo .tmp
        tmp = path.with_name(f"{path.name}.{threading.get_ident()}.tmp")
        tmp.write_text(text, encoding="utf-8")
        _retry(lambda: os.replace(tmp, path))


def _read_json(path: Path):
    with _lock:
        return json.loads(_retry(lambda: path.read_text(encoding="utf-8")))


def projects_dir() -> Path:
    return settings.data_dir / "projects"


def project_dir(project_id: str) -> Path:
    _check_id(project_id)
    return projects_dir() / project_id


def _check_id(value: str) -> None:
    if not value or any(c in value for c in "/\\.:") or len(value) > 64:
        raise KeyError(value)


# ---------- proyectos ----------

def create_project(data: ProjectCreate) -> Project:
    with _lock:
        p = Project(id=new_id("prj"), created_at=now_iso(), **data.model_dump())
        _write_json(project_dir(p.id) / "project.json", p.model_dump())
        return p


def get_project(project_id: str) -> Project:
    path = project_dir(project_id) / "project.json"
    if not path.exists():
        raise KeyError(project_id)
    return Project(**_read_json(path))


def list_projects() -> list[Project]:
    out = []
    if projects_dir().exists():
        for d in sorted(projects_dir().iterdir()):
            f = d / "project.json"
            if f.exists():
                out.append(Project(**_read_json(f)))
    return out


def save_project(p: Project) -> None:
    _write_json(project_dir(p.id) / "project.json", p.model_dump())


def delete_project(project_id: str) -> None:
    with _lock:
        d = project_dir(project_id)
        if not d.exists():
            raise KeyError(project_id)
        shutil.rmtree(d)


# ---------- habitaciones ----------

def room_dir(room_id: str) -> Path:
    _check_id(room_id)
    if projects_dir().exists():
        for d in projects_dir().glob(f"*/rooms/{room_id}"):
            return d
    raise KeyError(room_id)


def create_room(data: RoomCreate) -> Room:
    with _lock:
        p = get_project(data.project_id)
        r = Room(id=new_id("room"), created_at=now_iso(), **data.model_dump())
        d = project_dir(p.id) / "rooms" / r.id
        _write_json(d / "room.json", r.model_dump())
        p.room_ids.append(r.id)
        save_project(p)
        return r


def get_room(room_id: str) -> Room:
    return Room(**_read_json(room_dir(room_id) / "room.json"))


def save_room(r: Room) -> None:
    _write_json(room_dir(r.id) / "room.json", r.model_dump())


def list_rooms(project_id: str) -> list[Room]:
    p = get_project(project_id)
    rooms = []
    for rid in p.room_ids:
        try:
            rooms.append(get_room(rid))
        except KeyError:
            pass
    return rooms


# ---------- imágenes ----------

def images_dir(room_id: str) -> Path:
    return room_dir(room_id) / "images"


def list_images(room_id: str) -> list[ImageRecord]:
    f = room_dir(room_id) / "images.json"
    if not f.exists():
        return []
    return [ImageRecord(**x) for x in _read_json(f)]


def save_images(room_id: str, images: list[ImageRecord]) -> None:
    _write_json(room_dir(room_id) / "images.json", [i.model_dump() for i in images])


def add_image(record: ImageRecord) -> None:
    with _lock:
        imgs = list_images(record.room_id)
        imgs.append(record)
        save_images(record.room_id, imgs)
        r = get_room(record.room_id)
        r.image_ids.append(record.id)
        save_room(r)


def delete_image(room_id: str, image_id: str) -> None:
    with _lock:
        imgs = list_images(room_id)
        keep = [i for i in imgs if i.id != image_id]
        if len(keep) == len(imgs):
            raise KeyError(image_id)
        gone = [i for i in imgs if i.id == image_id][0]
        (images_dir(room_id) / gone.filename).unlink(missing_ok=True)
        save_images(room_id, keep)
        r = get_room(room_id)
        r.image_ids = [x for x in r.image_ids if x != image_id]
        save_room(r)


def results_dir(room_id: str) -> Path:
    d = room_dir(room_id) / "results"
    d.mkdir(parents=True, exist_ok=True)
    return d


# ---------- trabajos ----------

def jobs_dir() -> Path:
    d = settings.data_dir / "jobs"
    d.mkdir(parents=True, exist_ok=True)
    return d


def save_job(job: Job) -> None:
    with _lock:
        _write_json(jobs_dir() / f"{job.id}.json", job.model_dump())


def get_job(job_id: str) -> Job:
    _check_id(job_id)
    f = jobs_dir() / f"{job_id}.json"
    if not f.exists():
        raise KeyError(job_id)
    return Job(**_read_json(f))


def latest_job_for_room(room_id: str) -> Optional[Job]:
    jobs = []
    for f in jobs_dir().glob("*.json"):
        try:
            j = Job(**_read_json(f))
        except Exception:
            continue
        if j.room_id == room_id:
            jobs.append(j)
    jobs.sort(key=lambda j: j.created_at)
    return jobs[-1] if jobs else None


def read_json(path: Path):
    return _read_json(path)


def write_json(path: Path, data) -> None:
    _write_json(path, data)
