"""Prueba de punta a punta del motor, por HTTP real (uvicorn) o en proceso (TestClient).

Uso:
  python tests/e2e_local.py --images CARPETA [--focal-px 525 --ref-width 640] [--dims 5.4 8.9 3.0]
                            [--url http://127.0.0.1:8765] [--out salida/]
"""
from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", required=True)
    ap.add_argument("--url", default=None)
    ap.add_argument("--focal-px", type=float, default=None)
    ap.add_argument("--dims", type=float, nargs=3, default=None)
    ap.add_argument("--out", default="e2e_out")
    ap.add_argument("--name", default="Living de prueba")
    a = ap.parse_args()

    if a.url:
        import httpx
        c = httpx.Client(base_url=a.url, timeout=120)
    else:
        sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
        from fastapi.testclient import TestClient
        from hie.app import app
        c = TestClient(app)

    t0 = time.time()
    r = c.get("/health"); r.raise_for_status(); print("health:", r.json()["status"], r.json()["models"])
    p = c.post("/projects", json={"name": "Casa de prueba"}).json()
    body = {"project_id": p["id"], "name": a.name, "type": "living"}
    if a.dims:
        body.update(width_m=a.dims[0], length_m=a.dims[1], height_m=a.dims[2])
    room = c.post("/rooms", json=body).json()
    files = sorted(Path(a.images).glob("*.jpg")) + sorted(Path(a.images).glob("*.png"))
    for i, f in enumerate(files):
        meta = {"sequence": i}
        if a.focal_px:
            meta["focal_length_px"] = a.focal_px
        r = c.post(f"/rooms/{room['id']}/images", files={"file": (f.name, f.read_bytes(), "image/jpeg")},
                   data={"meta": json.dumps(meta)})
        r.raise_for_status()
    print(f"{len(files)} fotos subidas")
    job = c.post(f"/rooms/{room['id']}/process", json={}).json()
    last = None
    while True:
        j = c.get(f"/jobs/{job['id']}").json()
        cur = [(s["key"], s["status"]) for s in j["stages"] if s["status"] == "running"]
        if cur != last:
            print(f"  {j['progress']:.0%} {cur}")
            last = cur
        if j["status"] in ("done", "failed"):
            break
        time.sleep(0.5)
    print("trabajo:", j["status"], j.get("error"))
    for s in j["stages"]:
        print(f"   - {s['title']}: {s['status']} {s['detail']}")
    if j["status"] != "done":
        sys.exit(1)
    res = c.get(f"/rooms/{room['id']}/results").json()
    out = Path(a.out); out.mkdir(parents=True, exist_ok=True)
    (out / "results.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
    zr = c.get(f"/projects/{p['id']}/export"); zr.raise_for_status()
    (out / "export.zip").write_bytes(zr.content)
    for k in ("point_cloud/preview.png",):
        rr = c.get(f"/rooms/{room['id']}/files/{k}")
        if rr.status_code == 200:
            (out / k.replace("/", "_")).write_bytes(rr.content)
    for im in res["images"][:3]:
        rr = c.get(f"/rooms/{room['id']}/files/{im['files']['annotated']}")
        (out / f"annotated_{im['id']}.jpg").write_bytes(rr.content)
        if im["files"]["depth_preview"]:
            rr = c.get(f"/rooms/{room['id']}/files/{im['files']['depth_preview']}")
            (out / f"depth_{im['id']}.jpg").write_bytes(rr.content)
    print(json.dumps(res["summary"], ensure_ascii=False))
    for o in res["objects"]:
        print(f"   {o['id']} {o['label']:<14} {o['confidence']:.2f} vistas={o['views']} pos={o['position'] and o['position']['xyz']} medidas={o['size_m']} ({o['size_confidence']})")
    print("reconstrucción:", {k: res["reconstruction"][k] for k in ("ok", "registered", "total", "scale", "glb")})
    print(f"zip export: {len(zr.content)/1e6:.1f} MB; total {time.time()-t0:.0f} s")


if __name__ == "__main__":
    main()
