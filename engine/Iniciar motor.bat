@echo off
chcp 65001 >nul
cd /d "%~dp0"
set PYTHONUTF8=1
if not exist .venv\Scripts\activate.bat (
  echo Primero ejecuta install.bat
  pause
  exit /b 1
)
call .venv\Scripts\activate.bat
echo Si Windows pregunta por el Firewall, permiti el acceso en "Redes privadas" para que el telefono pueda conectarse.
python -m hie --host 0.0.0.0 --port 8765
pause
