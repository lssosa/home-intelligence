"""Pruebas rápidas de la API (sin modelos pesados para la parte de validación)."""
import io
import os
import tempfile

import numpy as np
from PIL import Image

os.environ.setdefault("HIE_DATA_DIR", tempfile.mkdtemp())

from fastapi.testclient import TestClient  # noqa: E402

from hie.app import app  # noqa: E402

c = TestClient(app)


def _jpeg(color=(120, 120, 120), noise=True):
    arr = np.full((480, 640, 3), color, np.uint8)
    if noise:
        arr = (arr + np.random.default_rng(0).integers(0, 60, arr.shape)).clip(0, 255).astype(np.uint8)
    b = io.BytesIO()
    Image.fromarray(arr).save(b, "JPEG")
    return b.getvalue()


def test_health():
    r = c.get("/health")
    assert r.status_code == 200 and r.json()["status"] == "ok"


def test_project_room_image_flow():
    p = c.post("/projects", json={"name": "Casa"}).json()
    r = c.post("/rooms", json={"project_id": p["id"], "name": "Living", "type": "living", "width_m": 4})
    assert r.status_code == 201
    room = r.json()
    up = c.post(f"/rooms/{room['id']}/images", files={"file": ("a.jpg", _jpeg(), "image/jpeg")},
                data={"meta": '{"yaw_deg": 10}'})
    assert up.status_code == 201
    assert "sharpness" in up.json()["quality"]
    dark = c.post(f"/rooms/{room['id']}/images", files={"file": ("b.jpg", _jpeg((5, 5, 5), False), "image/jpeg")})
    assert "oscura" in dark.json()["quality"]["issues"]
    assert c.delete(f"/rooms/{room['id']}/images/{dark.json()['id']}").status_code == 204
    assert len(c.get(f"/rooms/{room['id']}/images").json()) == 1
    assert c.delete(f"/projects/{p['id']}").status_code == 204


def test_validation_errors():
    assert c.post("/rooms", json={"project_id": "nope", "name": "x"}).status_code == 404
    assert c.post("/projects", json={"name": ""}).status_code == 422
    p = c.post("/projects", json={"name": "Casa"}).json()
    room = c.post("/rooms", json={"project_id": p["id"], "name": "B"}).json()
    bad = c.post(f"/rooms/{room['id']}/images", files={"file": ("x.jpg", b"no soy una imagen", "image/jpeg")})
    assert bad.status_code == 415
    assert c.post(f"/rooms/{room['id']}/process").status_code == 409
    assert c.get("/rooms/../../etc/files/passwd").status_code == 404


def test_concurrent_job_reads_and_writes():
    """Reproduce el error de Windows: el teléfono lee el progreso mientras el motor lo guarda."""
    import threading
    from hie import storage
    from hie.schemas import Job, JobStage

    job = Job(id=storage.new_id("job"), room_id="room_x", created_at=storage.now_iso(),
              stages=[JobStage(key="a", title="A")])
    storage.save_job(job)
    errors = []

    def writer():
        try:
            for i in range(300):
                job.progress = i / 300
                storage.save_job(job)
        except Exception as e:  # noqa: BLE001
            errors.append(e)

    def reader():
        try:
            for _ in range(300):
                storage.get_job(job.id)
                r = c.get(f"/jobs/{job.id}")
                assert r.status_code == 200
        except Exception as e:  # noqa: BLE001
            errors.append(e)

    ts = [threading.Thread(target=writer)] + [threading.Thread(target=reader) for _ in range(3)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    assert not errors, errors
