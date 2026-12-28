"""Configuración del motor. Todo se guarda en disco local; nada sale de la PC."""
from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

ENGINE_ROOT = Path(__file__).resolve().parent.parent

VERSION = "0.1.0"


@dataclass
class Settings:
    data_dir: Path = field(default_factory=lambda: Path(os.environ.get("HIE_DATA_DIR", ENGINE_ROOT / "data")))
    models_dir: Path = field(default_factory=lambda: Path(os.environ.get("HIE_MODELS_DIR", ENGINE_ROOT / "models")))
    # Detector por defecto (ver hie/modules/recognition.py para la lista).
    detector: str = os.environ.get("HIE_DETECTOR", "yolox_m")
    detector_score_threshold: float = float(os.environ.get("HIE_SCORE_THRESHOLD", "0.35"))
    # Segmentación: "grabcut" (OpenCV, sin pesos) o "sam2" si está instalado.
    segmenter: str = os.environ.get("HIE_SEGMENTER", "auto")
    # Lado máximo de imagen para reconstrucción (COLMAP) y segmentación.
    sfm_max_side: int = int(os.environ.get("HIE_SFM_MAX_SIDE", "1600"))
    work_max_side: int = int(os.environ.get("HIE_WORK_MAX_SIDE", "1280"))
    max_upload_mb: int = int(os.environ.get("HIE_MAX_UPLOAD_MB", "40"))

    def ensure(self) -> "Settings":
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.models_dir.mkdir(parents=True, exist_ok=True)
        return self


settings = Settings().ensure()
