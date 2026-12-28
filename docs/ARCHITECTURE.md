# Arquitectura

```
 Teléfono Android (Kotlin + Compose)                    PC Windows (Python 3.12)
 ┌──────────────────────────────────┐   REST / Wi-Fi   ┌─────────────────────────────────────────┐
 │ Inicio · Conexión · Vivienda     │ ───────────────▶ │ FastAPI (hie/app.py)                    │
 │ Habitación (medidas, aberturas,  │   JSON + JPEG    │   storage.py  (archivos JSON + fotos)   │
 │   conexiones)                    │                  │   jobs.py     (cola, progreso real)     │
 │ Captura guiada (CameraX +        │ ◀─────────────── │   pipeline.py (orquestación)            │
 │   sensores + calidad en vivo)    │   resultados,    │                                         │
 │ Revisión · Proceso · Resultados  │   imágenes, ZIP  │   modules/ (reemplazables)              │
 └──────────────────────────────────┘                  └─────────────────────────────────────────┘
```

## Módulos del motor (`engine/hie/modules/`)

| # | Módulo | Implementación v0.1 | Qué produce |
|---|--------|---------------------|-------------|
| 1 | Capture Validator | OpenCV: varianza del laplaciano, histograma, ORB + RANSAC entre fotos seguidas, cobertura por rumbo | calidad por foto, solapamiento por par, recomendaciones |
| 2 | Visual Recognition | YOLOX-M ONNX (onnxruntime) | cajas, clase COCO, etiqueta en español, categoría |
| 3 | Segmentation Engine | GrabCut (OpenCV) inicializado con la caja; SAM 2 opcional si está instalado | máscara por objeto |
| 4 | Depth Estimation | Depth Anything V2 Small ONNX | profundidad relativa por foto |
| 5 | Spatial Understanding | geometría de cámara + profundidad alineada | dirección, cercanía relativa, posición 3D, medidas (si hay escala) |
| 6 | Multi-View Association | ORB compartidos dentro de cajas + cercanía 3D | mismo objeto en varias fotos |
| 7 | Reconstruction Engine | COLMAP (pycolmap) + Open3D | poses, nube dispersa real, nube densificada aproximada, piso y paredes |
| 8 | Export Engine | trimesh + zip | JSON, mapas, PLY, GLB visual y GLB de colisión |

Cada detector, estimador de profundidad o segmentador se registra con `@register(tipo, nombre)`
(`modules/base.py`). Cambiar de modelo es registrar una clase nueva y elegirla con una variable de
entorno (`HIE_DETECTOR`, `HIE_SEGMENTER`), sin tocar la app ni el resto del motor.

## Etapas del procesamiento (`pipeline.py`)

1. Preparar: corrige la orientación EXIF y reduce a 1600 px de lado mayor.
2. Validar captura.
3. Reconocer objetos.
4. Segmentar.
5. Estimar profundidad.
6. Reconstruir con COLMAP (al menos 3 fotos del mismo tamaño).
7. Ubicar en 3D: la profundidad monocular de cada foto se ajusta (escala y desplazamiento en 1/z, con
   RANSAC) a los puntos que COLMAP trianguló en esa foto; con eso cada máscara se proyecta a 3D. El piso
   se detecta con RANSAC de planos y la orientación de las paredes con las normales de la nube.
8. Asociar objetos entre fotos.
9. Exportar.

### Niveles de certeza (no se mezclan)

| Dato | Fuente | Se informa como |
|------|--------|-----------------|
| Objeto reconocido | YOLOX | clase + confianza |
| Mismo objeto en varias fotos | ORB / 3D | `views`, `association` |
| Profundidad | Depth Anything | relativa, sin unidades |
| Posición | COLMAP | unidades de COLMAP o metros si hay escala |
| Medidas | escala desde medidas cargadas | metros + confianza (`baja` / `media`) o "no disponible" |
| Geometría | COLMAP / Open3D | nube dispersa (real) y densificada (aproximada) |

### Escala métrica

COLMAP reconstruye sin escala. El motor compara las medidas que cargó el usuario con distancias entre
planos detectados (paredes opuestas, piso y techo). Si no encuentra planos, usa la extensión de la nube
y marca confianza baja. Sin medidas cargadas no se informan metros.

## Modelos 3D procedurales

`modules/export.py` arma muebles simples (mesa con patas, silla con respaldo, sillón con brazos, cama,
cajas para el resto) con las medidas, la posición y el color estimados. La interfaz permite reemplazar
cada plantilla por modelos procedurales más detallados (por ejemplo los generadores del Content Studio)
sin cambiar el formato de `objects.json`.

## API

| Método | Ruta | Uso |
|--------|------|-----|
| GET | `/health` | estado, versión, IPs de la PC, modelos instalados |
| POST | `/projects` | crear vivienda |
| GET/DELETE | `/projects/{id}` | consultar / borrar todo en la PC |
| POST | `/rooms` | crear habitación (medidas, aberturas, conexiones) |
| PUT | `/rooms/{id}` | actualizar habitación |
| POST | `/rooms/{id}/images` | subir foto + metadatos del teléfono |
| GET | `/rooms/{id}/images` | listar fotos con su calidad |
| DELETE | `/rooms/{id}/images/{img}` | borrar foto |
| POST | `/rooms/{id}/process` | iniciar procesamiento (devuelve un trabajo) |
| GET | `/jobs/{id}` | progreso real por etapa |
| POST | `/jobs/{id}/retry` | reintentar |
| GET | `/rooms/{id}/results` | resultados |
| GET | `/rooms/{id}/files/{ruta}` | imágenes anotadas, mapas, nube, vista 3D |
| GET | `/projects/{id}/export` | ZIP de exportación |

Documentación automática: `http://<PC>:8765/docs`.

## Formato de exportación (ZIP)

```
project.json          vivienda
rooms.json            habitaciones con medidas, aberturas y conexiones
objects.json          objetos por habitación (observaciones, posición, medidas, confianza)
camera_data.json      intrínsecos, poses de COLMAP, sensores del teléfono, alineación de profundidad
report.json           resumen, calidad, reconstrucción, modelos y licencias, tiempos, notas
depth_maps/<room>/    PNG 16 bits (relativo) + vista previa
segmentation_masks/<room>/  PNG 8 bits (valor i = objeto i de esa foto)
annotated/<room>/     fotos con cajas y máscaras
point_cloud/<room>/   sparse.ply (COLMAP), dense.ply (aprox.), preview.png
reconstruction/<room>/room_visual.glb, room_collision.glb  (Y arriba, metros, Godot 4)
```

En `room_collision.glb` cada nodo termina en `-colonly`: Godot 4 lo importa como colisión sin malla.
Las fotos originales no se incluyen salvo que se pida (`?include_photos=true`).

## App Android

- `data/` modelos y almacenamiento local (JSON + fotos en la memoria privada de la app).
- `net/EngineApi.kt` cliente REST (OkHttp + kotlinx.serialization).
- `capture/` calidad real por foto y en vivo, orientación por sensor, guía de captura.
- `ui/` tema, componentes reutilizables y pantallas: Inicio, Conexión, Vivienda, Habitación, Captura,
  Revisión, Procesamiento, Resultados (Objetos, Fotos, Profundidad, 3D, Informe).
- ARCore no se usa en v0.1 (opcional, no obligatorio).
