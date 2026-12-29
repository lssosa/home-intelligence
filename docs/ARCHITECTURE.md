# Arquitectura

> La 0.3 suma el escaneo en vivo dentro del teléfono (ARCore + motor Kotlin `android/livecore` +
> visor OpenGL ES 3 + EXPLORE). Su diseño está en [LIVE_0.3.md](LIVE_0.3.md). Lo que sigue describe el
> modo de fotos + motor en la PC, que no cambió.

```
 Teléfono Android (Kotlin + Compose)                    PC Windows (Python 3.12 / 3.14)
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

### Módulos nuevos de la 0.2

| Módulo | Implementación | Qué produce |
|--------|----------------|-------------|
| `frame.py` | marco de la habitación dextrógiro (Y arriba, X e Z alineados con las paredes) | `room_from_colmap`, poses de cámara en metros |
| `fusion.py` | fotos filtradas por consistencia con sus vecinas + fusión TSDF (Open3D `VoxelBlockGrid`, vóxel 2 cm) | malla fusionada, nube de estructura (sin muebles) y nube completa; fotos descartadas |
| `architecture.py` | picos de planos por eje (mundo de Manhattan), planta por celdas y espacio libre según los rayos de las cámaras, profundidad cruda para paredes poco vistas | piso, techo, paredes con estado `medida` o `estimada`, esquinas, aberturas (puerta / ventana / abertura), columnas |
| `geometry.py` | manifold3d (booleanas) + Shapely | un sólido cerrado: paredes de 12 cm, losa y techo de 10 cm, huecos reales; superficie transitable |
| `multiview.py` (`associate_v2`) | puntos COLMAP compartidos, ORB, solapamiento 3D y homografía | grupos de detecciones del mismo objeto |
| `objects3d.py` | puntos de la máscara sin bordes de profundidad, huella orientada (minAreaRect), fusión 3D por familia de clase | posición, medidas, giro, frente, apoyo en el piso |
| `furniture_library.py` | 17 modelos procedurales paramétricos (origen en la base, +Z = frente) | sofá, silla, mesa, escritorio, cama, armario, televisor, lámpara, planta y otros |
| `texturing.py` | proyección de la mejor foto por celda con prueba de oclusión, compensación de exposición | texturas por superficie (con luz y "planas"), marcos de puerta |
| `game_export.py` | GLB con jerarquía y `extras` (metadatos de Godot 4.3+) | `escena_juego.glb`, colisiones `-colonly`, navegación `-navmesh`, puntos de interacción |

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
7. Marco de la habitación: la profundidad monocular de cada foto se ajusta (escala y desplazamiento en
   1/z, con RANSAC) a los puntos que COLMAP trianguló en esa foto; se calcula "arriba", la dirección de
   las paredes y una escala preliminar.
8. Fusión: cada foto se compara con sus vecinas; se descartan los píxeles que no coinciden y las fotos
   que casi no coinciden (mal ubicadas). Lo que queda se fusiona en un volumen TSDF.
9. Objetos 3D: asociación entre fotos, puntos de cada objeto, huella orientada, fusión de duplicados.
10. Arquitectura: piso, techo, paredes, planta, aberturas, columnas; la escala final sale de la planta
    reconstruida contra las medidas cargadas.
11. Texturas y muebles: modelos de la biblioteca ubicados y orientados; texturas proyectadas.
12. Exportar: sólido de la habitación, escena para Godot, nubes, malla fusionada, JSON e imágenes.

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

COLMAP reconstruye sin escala. El motor compara las medidas que cargó el usuario con la planta y el
alto reconstruidos (0.2) o, si no hay arquitectura, con distancias entre planos. Sin medidas cargadas
supone el teléfono a 1,40 m del piso y marca la escala con confianza baja.

### Medido o estimado

Cada pared, abertura y mueble lleva su estado. `medida` significa que las fotos la vieron; `estimada`
que se completó con las medidas cargadas o con la forma de la habitación. Las estimadas se ven en
naranja en el visor y llevan `"estado": "estimada"` en `architecture.json` y en los `extras` del GLB.
Nunca se informa una medida estimada como medida.

## Modelos 3D de muebles

`modules/furniture_library.py` (0.2) arma cada mueble con sus partes (patas, asiento, respaldo, cajones,
pantalla) a partir de clase, ancho, alto y profundidad, con materiales PBR y el color medido. Si la clase
no tiene modelo se usa una caja marcada como genérica. Se puede sumar un modelo nuevo registrando una
función en `LIBRARY` sin tocar el resto.

## Escena para Godot 4 (`escena_juego.glb`)

```
Habitacion
├─ Arquitectura      Suelo, Techo, Pared_NN, columna_NN (texturas de las fotos), Aberturas (vacíos)
├─ Muebles           un nodo por mueble, con giro y metadatos (clase, confianza, medido/estimado)
├─ Colisiones        Arquitectura-colonly (sólido), <mueble>-colonly (cajas orientadas)
├─ Navegacion        Suelo_transitable-navmesh
└─ Interaccion       puntos para sentarse, mirar la TV, abrir puertas, prender lámparas
```

Unidades en metros, Y arriba. Al importar, Godot 4 convierte `-colonly` en colisión y `-navmesh` en
navegación; los `extras` se leen como metadatos desde Godot 4.3.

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
reconstruction/<room>/escena_juego.glb      escena completa para Godot 4 (0.2)
reconstruction/<room>/architecture.glb      sólido de la habitación sin muebles (0.2)
reconstruction/<room>/architecture.json     paredes, aberturas, columnas, esquinas, estado medido/estimado (0.2)
reconstruction/<room>/malla_fotogrametrica.glb  malla fusionada de las fotos (sólo visual) (0.2)
reconstruction/<room>/texturas/             texturas por superficie (0.2)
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
