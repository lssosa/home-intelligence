import os
import tempfile

os.environ.setdefault("HIE_DATA_DIR", tempfile.mkdtemp())

from fastapi.testclient import TestClient  # noqa: E402

from hie.app import app  # noqa: E402

c = TestClient(app)


def test_viewer_and_vendor_files():
    r = c.get("/viewer")
    assert r.status_code == 200 and "Home Intelligence" in r.text
    for f in ("build/three.module.js", "build/three.core.js", "examples/jsm/loaders/GLTFLoader.js",
              "examples/jsm/loaders/PLYLoader.js", "examples/jsm/controls/OrbitControls.js",
              "examples/jsm/utils/BufferGeometryUtils.js", "examples/jsm/utils/SkeletonUtils.js"):
        assert c.get(f"/static/vendor/three/{f}").status_code == 200, f
    assert c.get("/", follow_redirects=False).status_code in (307, 302)
