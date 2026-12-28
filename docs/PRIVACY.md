# Privacidad y datos guardados

Las fotos de una vivienda son información privada. En la versión 0.1:

- El procesamiento es **local**: el teléfono sólo se comunica con la PC cuya dirección configura el usuario.
- No se suben fotos ni resultados a servicios externos, no se usan servicios comerciales y no se
  publica nada automáticamente.
- La única descarga de internet es la de los modelos durante `install.bat` (desde GitHub, con
  verificación SHA-256). Después el motor funciona sin internet.
- La app no tiene analíticas, publicidad ni reportes de errores a terceros.
- Las copias de seguridad en la nube de Android están desactivadas para la app.

## Qué se guarda y dónde

### Teléfono (memoria privada de la app; se borra al desinstalar)

| Dato | Ruta |
|------|------|
| Configuración (dirección de la PC) | `files/settings.json` |
| Vivienda, habitaciones, medidas, aberturas, conexiones | `files/houses/<vivienda>/house.json` |
| Fotos | `files/houses/<vivienda>/rooms/<habitación>/photos/*.jpg` |
| Metadatos de cada foto (rumbo, inclinación, focal, calidad) | dentro de `house.json` |
| Resultados descargados | `files/houses/<vivienda>/rooms/<habitación>/results.json` |
| Exportaciones | `Descargas/HomeIntelligence/*.zip` (sólo cuando el usuario exporta) |

### PC (carpeta del motor)

| Dato | Ruta |
|------|------|
| Proyectos y habitaciones | `engine/data/projects/<proyecto>/...` |
| Fotos recibidas | `engine/data/projects/<proyecto>/rooms/<habitación>/images/` |
| Resultados (mapas, máscaras, nubes, GLB) | `.../rooms/<habitación>/results/` |
| Estado de los trabajos | `engine/data/jobs/*.json` |

La carpeta se puede cambiar con la variable de entorno `HIE_DATA_DIR`.

## Borrar datos

- **Una foto**: Revisar → tocar la foto → Eliminar (se borra en el teléfono y, si ya se envió, en la PC).
- **Una habitación**: Editar habitación → Borrar habitación (en el teléfono).
- **Una vivienda completa**: menú ⋮ de la vivienda → Borrar vivienda. Con la casilla marcada también se
  borra todo lo guardado en la PC (`DELETE /projects/{id}`).
- **Todo en la PC**: borrar la carpeta `engine/data`.

## Red

La conexión entre teléfono y PC es HTTP sin cifrar dentro de la red local. Es adecuada para una red
doméstica de confianza; no conviene usar el motor en redes Wi-Fi públicas. Ver limitaciones.
