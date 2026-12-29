"""Arranque: python -m hie [--host 0.0.0.0] [--port 8765]"""
import argparse

import uvicorn

from .app import local_ips
from .config import VERSION


def main():
    ap = argparse.ArgumentParser(description="Home Intelligence Engine")
    ap.add_argument("--host", default="0.0.0.0", help="0.0.0.0 = aceptar conexiones de la red Wi-Fi local")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--no-browser", action="store_true", help="no abrir el visor en el navegador")
    a = ap.parse_args()
    print(f"\nHome Intelligence Engine {VERSION}")
    ips = local_ips()
    if ips:
        print("En la app del teléfono, usá una de estas direcciones:")
        for ip in ips:
            print(f"    http://{ip}:{a.port}")
    print(f"Visor de resultados en esta PC: http://localhost:{a.port}/viewer")
    print(f"Documentación de la API: http://localhost:{a.port}/docs\n")
    if not a.no_browser:
        import threading
        import webbrowser
        threading.Timer(2.0, lambda: webbrowser.open(f"http://localhost:{a.port}/viewer")).start()
    uvicorn.run("hie.app:app", host=a.host, port=a.port, log_level="info")


if __name__ == "__main__":
    main()
