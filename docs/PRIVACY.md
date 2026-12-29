# Privacidad y datos guardados

Las fotos de una vivienda son información privada. En la versión 0.1:

- El procesamiento es **local**: el teléfono sólo se comunica con la PC cuya dirección configura el usuario.
- No se suben fotos ni resultados a servicios externos, no se usan servicios comerciales y no se
  publica nada automáticamente.
- La única descarga de internet es la de los modelos durante `install.bat` (desde GitHub, con
  verificación SHA-256). Después el motor funciona sin internet.
- La app no tiene analíticas, publicidad ni reportes de errores a terceros.
- Las copias de seguridad en la nube de Android están desactivadas para la app.

## Escaneo en vivo (0.3)

- Corre entero en el teléfono. No usa la red: no envía nada a la PC ni a internet.
- **No guarda fotos ni video.** Las imágenes de la cámara se usan en memoria para reconocer muebles y
  dar color a la superficie, y se descartan.
- Guarda, por reconstrucción, en `files/scans/scan_<id>/`: medidas y nombre, arquitectura, muebles,
  recorrido de la cámara (posición y orientación), malla con colores y la escena GLB.
- ARCore es de Google (Servicios de Google Play para RA). La app no activa funciones de ARCore en la
  nube (anclas en la nube, Geospatial), así que ARCore procesa la cámara en el teléfono.
  Google describe en su política de ARCore qué datos de uso recoge el propio servicio.
- Borrar: **Mis reconstrucciones** → tocar una → Borrar. Desinstalar la app borra todo.
- Exportar: el ZIP se arma en la memoria de la app y se comparte sólo si elegís a dónde mandarlo.

## Qué se guarda y dónde (modo fotos + PC)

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
