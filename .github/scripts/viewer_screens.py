"""Abre el visor local en Chromium (Playwright) y guarda una captura por pestaña. Uso: python viewer_screens.py URL SALIDA"""
import json
import sys
import urllib.request
from pathlib import Path

from playwright.sync_api import sync_playwright

base, out = sys.argv[1], Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
projects = json.load(urllib.request.urlopen(f"{base}/projects"))
room_id = json.load(urllib.request.urlopen(f"{base}/projects/{projects[-1]['id']}"))["rooms"][0]["id"]
logs = []
with sync_playwright() as p:
    b = p.chromium.launch(args=["--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist"])
    page = b.new_page(viewport={"width": 1440, "height": 900})
    page.on("console", lambda m: logs.append(f"{m.type}: {m.text}"))
    page.on("pageerror", lambda e: logs.append(f"pageerror: {e}"))
    page.goto(f"{base}/viewer#{room_id}")
    page.wait_for_selector("#view3d canvas", timeout=60_000)
    page.wait_for_timeout(8000)
    page.screenshot(path=str(out / "01-visor-3d.png"), timeout=120_000)
    page.click("text=Cajas")
    page.click("text=Muebles")
    page.wait_for_timeout(2000)
    page.screenshot(path=str(out / "02-visor-3d-nube-y-cajas.png"), timeout=120_000)
    for i, (tab, name) in enumerate([("Objetos", "03-visor-objetos"), ("Fotos", "04-visor-fotos"),
                                     ("Profundidad", "05-visor-profundidad"), ("Informe", "06-visor-informe")]):
        page.click(f"nav.tabs button:has-text('{tab}')")
        page.wait_for_timeout(3000)
        page.screenshot(path=str(out / f"{name}.png"), timeout=120_000)
    b.close()
(out / "console.txt").write_text("\n".join(logs), encoding="utf-8")
print("\n".join(logs))
