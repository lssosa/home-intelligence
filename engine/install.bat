@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set PYTHONUTF8=1
echo.
echo === Home Intelligence Engine: instalacion ===
echo.
where py >nul 2>nul
if errorlevel 1 goto nopython
py -3.12 -c "import sys; print(sys.version)" >nul 2>nul
if errorlevel 1 goto nopython

if not exist .venv (
  echo Creando entorno de Python 3.12 en .venv ...
  py -3.12 -m venv .venv || goto fail
)
call .venv\Scripts\activate.bat || goto fail
python -m pip install --upgrade pip || goto fail
echo Instalando dependencias (puede tardar unos minutos)...
python -m pip install -r requirements.txt || goto fail
echo Descargando modelos (unos 190 MB, se verifica cada archivo)...
python -m hie.models_catalog || goto fail
echo.
echo Instalacion completa. Abri "Iniciar motor.bat" para arrancar el motor.
pause
exit /b 0

:nopython
echo No se encontro Python 3.12.
echo Instalalo desde https://www.python.org/downloads/ (version 3.12, marcando "Add python.exe to PATH")
echo o con este comando en una terminal:  winget install Python.Python.3.12
echo y despues volve a abrir install.bat.
pause
exit /b 1

:fail
echo.
echo La instalacion fallo. Revisa el mensaje de arriba.
pause
exit /b 1
