"""Marco de la habitación: pasa de las coordenadas de COLMAP (sin escala, orientación arbitraria)
a un marco útil para juegos: metros (estimados), Y arriba, X y Z alineados con las paredes,
piso en Y = 0 y origen en el centro de la planta.

El marco es SIEMPRE dextrógiro (det = +1). En la versión 0.1 el eje Z quedaba invertido y la
habitación salía espejada; ver docs/AUDITORIA_0.1.md.
"""
from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np


@dataclass
class RoomFrame:
    e1: np.ndarray          # eje X de la habitación, en coordenadas de COLMAP (unitario)
    up: np.ndarray          # eje Y (arriba)
    e2: np.ndarray          # eje Z = e1 x up
    origin: np.ndarray = field(default_factory=lambda: np.zeros(3))  # en coordenadas de la habitación SIN escala
    scale: float = 1.0      # metros por unidad de COLMAP (1.0 si no hay escala)
    metric: bool = False

    def __post_init__(self):
        self.e1 = np.asarray(self.e1, float) / np.linalg.norm(self.e1)
        self.up = np.asarray(self.up, float) / np.linalg.norm(self.up)
        e2 = np.cross(self.e1, self.up)
        self.e2 = e2 / np.linalg.norm(e2)
        # e1 exactamente perpendicular a up
        self.e1 = np.cross(self.up, self.e2)
        self.origin = np.asarray(self.origin, float)

    @property
    def R(self) -> np.ndarray:
        """Rotación habitación <- COLMAP (filas = ejes de la habitación)."""
        return np.stack([self.e1, self.up, self.e2])

    def matrix(self) -> np.ndarray:
        """Transformación 4x4 (similitud) habitación <- COLMAP."""
        M = np.eye(4)
        M[:3, :3] = self.scale * self.R
        M[:3, 3] = -self.scale * self.origin
        return M

    def to_room(self, P: np.ndarray) -> np.ndarray:
        P = np.asarray(P, float)
        return ((P @ self.R.T) - self.origin) * self.scale

    def dir_to_room(self, V: np.ndarray) -> np.ndarray:
        return np.asarray(V, float) @ self.R.T

    def camera_to_room(self, R_cw: np.ndarray, t_cw: np.ndarray):
        """Pose de cámara de COLMAP (cam <- mundo) al marco de la habitación.
        Devuelve (R_cam_from_room, t_cam_from_room, centro en la habitación)."""
        R_cw, t_cw = np.asarray(R_cw, float), np.asarray(t_cw, float)
        center_w = -R_cw.T @ t_cw
        c = self.to_room(center_w[None])[0]
        R_cr = R_cw @ self.R.T          # cam <- habitación (sin escala)
        t_cr = -R_cr @ c
        return R_cr, t_cr, c

    def shift(self, delta_room_m: np.ndarray):
        """Mueve el origen: delta en metros de la habitación (por ejemplo para centrar la planta)."""
        self.origin = self.origin + np.asarray(delta_room_m, float) / self.scale

    def rescale(self, new_scale: float, metric: bool = True):
        self.scale = float(new_scale)
        self.metric = metric

    def to_json(self) -> dict:
        return {
            "room_from_colmap": self.matrix().round(9).tolist(),
            "axes_in_colmap": {"x": self.e1.round(6).tolist(), "y_up": self.up.round(6).tolist(),
                               "z": self.e2.round(6).tolist()},
            "scale_m_per_unit": self.scale, "metric": self.metric,
            "handedness": "dextrógiro (det +1)",
            "convention": "Y arriba, metros, piso en Y = 0, origen en el centro de la planta (igual que Godot)",
        }
