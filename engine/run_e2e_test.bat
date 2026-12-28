@echo off
REM Prueba del motor sin telefono: procesa una carpeta de fotos y guarda los resultados en e2e_out\
cd /d "%~dp0"
set PYTHONUTF8=1
call .venv\Scripts\activate.bat
python tests\e2e_local.py --images %1 --out e2e_out
pause
