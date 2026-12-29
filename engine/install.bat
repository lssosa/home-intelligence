@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set PYTHONUTF8=1
echo.
echo === Home Intelligence Engine: instalacion ===
echo.
REM Usa el Python que ya tengas: 3.14, 3.13 o 3.12 (no hace falta bajar de version).
set "PYV="
REM Opcional: forzar una version, por ejemplo  install.bat 3.12
if not "%~1"=="" py -%~1 -c "import sys" >nul 2>nul && set "PYV=%~1"
where py >nul 2>nul
if errorlevel 1 goto nopython
for %%v in (3.14 3.13 3.12) do (
  if not defined PYV (
    py -%%v -c "import sys" >nul 2>nul && set "PYV=%%v"
  )
)
if not defined PYV goto nopython
echo Usando Python %PYV%

if not exist .venv (
  echo Creando entorno de Python %PYV% en .venv ...
  py -%PYV% -m venv .venv || goto fail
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
echo No se encontro Python 3.12, 3.13 ni 3.14.
echo Instalalo desde https://www.python.org/downloads/ marcando "Add python.exe to PATH"
echo y despues volve a abrir install.bat.
pause
exit /b 1

:fail
echo.
echo La instalacion fallo. Revisa el mensaje de arriba.
pause
exit /b 1
