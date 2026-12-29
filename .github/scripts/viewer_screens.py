"""Abre el visor local en Chromium (Playwright) y guarda capturas de cada modo y pestaña.
Uso: python viewer_screens.py URL SALIDA"""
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


def shot(page, name):
    page.wait_for_timeout(2500)
    page.screenshot(path=str(out / f"{name}.png"), timeout=120_000)


with sync_playwright() as p:
    b = p.chromium.launch(args=["--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist"])
    page = b.new_page(viewport={"width": 1440, "height": 900})
    page.on("console", lambda m: logs.append(f"{m.type}: {m.text}"))
    page.on("pageerror", lambda e: logs.append(f"pageerror: {e}"))
    page.goto(f"{base}/viewer#{room_id}")
    page.wait_for_selector("#view3d canvas", timeout=60_000)
    page.wait_for_timeout(10000)
    shot(page, "01-modo-D-escenario-completo")
    if page.locator(".modes button[data-m='C']").count():
        page.click(".modes button[data-m='C']")
        shot(page, "02-modo-C-arquitectura-y-objetos")
        page.mouse.click(720, 520)   # inspector: lo que esté en el centro
        shot(page, "03-inspector")
        page.click(".layers button[data-a='top']")
        shot(page, "04-planta-desde-arriba")
        page.click(".modes button[data-m='B']")
        page.click(".layers button[data-a='reset']")
        shot(page, "05-modo-B-reconstruccion")
        page.click(".modes button[data-m='A']")
        shot(page, "06-modo-A-fotos-y-nube")
        page.click(".modes button[data-m='D']")
        page.click(".layers button[data-k='nav']")
        page.click(".layers button[data-k='interact']")
        shot(page, "07-transitable-e-interaccion")
    for tab, name in [("Objetos", "08-objetos"), ("Fotos", "09-fotos"), ("Informe", "10-informe")]:
        page.click(f"nav.tabs button:has-text('{tab}')")
        shot(page, name)
    b.close()
(out / "console.txt").write_text("\n".join(logs), encoding="utf-8")
print("\n".join(logs))
