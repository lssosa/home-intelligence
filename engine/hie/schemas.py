"""Modelos de datos de la API (validados con Pydantic)."""
from __future__ import annotations

from typing import Any, Literal, Optional

from pydantic import BaseModel, Field, field_validator

ROOM_TYPES = [
    "living", "bedroom", "kitchen", "bathroom", "dining", "office",
    "hallway", "laundry", "garage", "balcony", "other",
]


class Opening(BaseModel):
    kind: Literal["door", "window"]
    wall: str = Field("", max_length=40, description="Pared (por ejemplo norte, sur o 'frente a la entrada').")
    width_m: Optional[float] = Field(None, gt=0, le=20)
    height_m: Optional[float] = Field(None, gt=0, le=10)
    note: str = Field("", max_length=200)


class Connection(BaseModel):
    to_room_id: Optional[str] = Field(None, max_length=64)
    to_room_name: str = Field("", max_length=80)
    via: Literal["door", "opening", "stairs", "other"] = "door"


class ProjectCreate(BaseModel):
    name: str = Field(..., min_length=1, max_length=120)
    client_id: Optional[str] = Field(None, max_length=64, description="Id del proyecto en el teléfono.")
    notes: str = Field("", max_length=2000)


class Project(ProjectCreate):
    id: str
    created_at: str
    room_ids: list[str] = []


class RoomCreate(BaseModel):
    project_id: str = Field(..., min_length=1, max_length=64)
    name: str = Field(..., min_length=1, max_length=80)
    type: str = Field("other", max_length=32)
    client_id: Optional[str] = Field(None, max_length=64)
    width_m: Optional[float] = Field(None, gt=0, le=100)
    length_m: Optional[float] = Field(None, gt=0, le=100)
    height_m: Optional[float] = Field(None, gt=0, le=20)
    openings: list[Opening] = []
    connections: list[Connection] = []

    @field_validator("type")
    @classmethod
    def _type(cls, v: str) -> str:
        v = v.strip().lower()
        return v if v in ROOM_TYPES else "other"


class Room(RoomCreate):
    id: str
    created_at: str
    image_ids: list[str] = []


class ImageMeta(BaseModel):
    """Metadatos opcionales que manda el teléfono junto con cada foto."""
    captured_at: Optional[str] = None
    sequence: Optional[int] = None
    guidance_step: Optional[str] = Field(None, max_length=80)
    focal_length_px: Optional[float] = Field(None, gt=0)
    sensor_width_mm: Optional[float] = Field(None, gt=0)
    focal_length_mm: Optional[float] = Field(None, gt=0)
    yaw_deg: Optional[float] = None
    pitch_deg: Optional[float] = None
    roll_deg: Optional[float] = None
    device_sharpness: Optional[float] = None
    device_brightness: Optional[float] = None
    device_model: Optional[str] = Field(None, max_length=80)


class ImageRecord(BaseModel):
    id: str
    room_id: str
    filename: str
    width: int
    height: int
    uploaded_at: str
    meta: ImageMeta = ImageMeta()
    quality: dict[str, Any] = {}


class JobStage(BaseModel):
    key: str
    title: str
    status: Literal["pending", "running", "done", "skipped", "failed"] = "pending"
    detail: str = ""
    started_at: Optional[str] = None
    finished_at: Optional[str] = None


class Job(BaseModel):
    id: str
    room_id: str
    status: Literal["queued", "running", "done", "failed"] = "queued"
    progress: float = 0.0
    stages: list[JobStage] = []
    error: Optional[str] = None
    created_at: str
    finished_at: Optional[str] = None


class ProcessOptions(BaseModel):
    run_segmentation: bool = True
    run_depth: bool = True
    run_reconstruction: bool = True
