"""Cola de trabajos en segundo plano (un trabajo a la vez, para no saturar la PC)."""
from __future__ import annotations

import queue
import threading

from . import storage
from .pipeline import STAGES, safe_process
from .schemas import Job, JobStage, ProcessOptions

_queue: "queue.Queue[tuple[str, ProcessOptions]]" = queue.Queue()
_started = False
_lock = threading.Lock()


def _worker():
    while True:
        job_id, options = _queue.get()
        try:
            _run(job_id, options)
        finally:
            _queue.task_done()


def _run(job_id: str, options: ProcessOptions):
    job = storage.get_job(job_id)
    job.status = "running"
    storage.save_job(job)

    def report(key, status, detail, progress):
        j = storage.get_job(job_id)
        for s in j.stages:
            if s.key == key:
                if s.status == "pending" or status != "running":
                    if status == "running" and not s.started_at:
                        s.started_at = storage.now_iso()
                    if status != "running":
                        s.finished_at = storage.now_iso()
                s.status = status
                s.detail = detail
        j.progress = round(min(0.99, progress), 3)
        storage.save_job(j)

    result, error = safe_process(job.room_id, options, report)
    j = storage.get_job(job_id)
    j.finished_at = storage.now_iso()
    if error:
        j.status = "failed"
        j.error = error
        for s in j.stages:
            if s.status == "running":
                s.status = "failed"
                s.detail = error
    else:
        j.status = "done"
        j.progress = 1.0
    storage.save_job(j)


def submit(room_id: str, options: ProcessOptions) -> Job:
    global _started
    with _lock:
        if not _started:
            threading.Thread(target=_worker, daemon=True, name="hie-worker").start()
            _started = True
    job = Job(id=storage.new_id("job"), room_id=room_id, created_at=storage.now_iso(),
              stages=[JobStage(key=k, title=t) for k, t in STAGES])
    storage.save_job(job)
    _queue.put((job.id, options))
    return job


def recover_interrupted():
    """Al arrancar, marca como fallidos los trabajos que quedaron a medias (por ejemplo si se cerró la PC)."""
    for f in storage.jobs_dir().glob("*.json"):
        try:
            j = storage.get_job(f.stem)
        except Exception:  # noqa: BLE001
            continue
        if j.status in ("queued", "running"):
            j.status = "failed"
            j.error = "El motor se cerró antes de terminar. Reintentá el procesamiento."
            storage.save_job(j)
