# Licencias de herramientas y modelos

Se verificaron por separado la licencia del código y la de los pesos. Sólo se integró lo que permite
uso comercial.

## Modelos integrados

| Modelo | Código | Pesos | Archivo / origen | Estado |
|--------|--------|-------|------------------|--------|
| YOLOX-M (y YOLOX-S) | Apache-2.0 (Megvii-BaseDetection/YOLOX) | Apache-2.0, release oficial 0.1.1rc0 del mismo repo | `yolox_m.onnx`, SHA-256 `21ff6cfd…15b3f` | integrado, probado |
| Depth Anything V2 **Small** | Apache-2.0 (DepthAnything/Depth-Anything-V2) | Apache-2.0 sólo para Small | `depth_anything_v2_vits.onnx` (exportación ONNX de fabio-sim/Depth-Anything-ONNX, Apache-2.0), SHA-256 `d2b11a11…62be` | integrado, probado |

Los pesos se descargan desde las releases oficiales en GitHub y se verifica el SHA-256 (`hie/models_catalog.py`).
Los modelos se entrenaron con COCO (YOLOX) y con datos sintéticos y reales (Depth Anything V2); no se
entrenó nada desde cero.

## Evaluados y no integrados (o integrados como opcionales)

| Herramienta | Código | Pesos | Decisión |
|-------------|--------|-------|----------|
| Ultralytics YOLO (v8/11) | AGPL-3.0 | AGPL-3.0 | **Descartado**: AGPL obliga a publicar el código del producto; para uso comercial cerrado requiere licencia paga. Se usa YOLOX (Apache-2.0). |
| RT-DETR (lyuwenyu/RT-DETR) | Apache-2.0 | Apache-2.0 (releases en GitHub) | Compatible. No integrado en v0.1 porque no publica ONNX listo; queda como segundo detector (exportar a ONNX y registrarlo). |
| SAM 2 / 2.1 (facebookresearch/sam2) | Apache-2.0 | Apache-2.0 | Compatible. Adaptador incluido (`segmentation.py`) pero **no probado**: el servidor de descarga de los pesos no era accesible desde el entorno de desarrollo. Por defecto se usa GrabCut. |
| Depth Anything V2 Base / Large / Giant | Apache-2.0 | **CC-BY-NC-4.0** | **Descartado**: los pesos no permiten uso comercial. |
| COLMAP / pycolmap | BSD-3-Clause | — | Integrado (pycolmap 4.2.1, incluye COLMAP). |
| OpenCV | Apache-2.0 | — | Integrado. |
| Open3D | MIT | — | Integrado. |
| onnxruntime | MIT | — | Integrado. |
| FastAPI / Uvicorn / Pydantic | MIT / BSD-3 / MIT | — | Integrado. |
| trimesh | MIT | — | Integrado. |
| manifold3d (0.2) | Apache-2.0 | — | Integrado: operaciones booleanas que garantizan sólidos cerrados (paredes con huecos). |
| Shapely (0.2) | BSD-3-Clause | — | Integrado: planta, huellas de muebles, superficie transitable. |
| mapbox-earcut (0.2) | ISC | — | Integrado: triangulación de polígonos (lo usa trimesh). |
| three.js (visor) | MIT | — | Incluido en `engine/hie/static/vendor/three` (sin internet). |
| NumPy / SciPy / Pillow | BSD-3 / BSD-3 / MIT-CMU (HPND) | — | Integrado. |

## Modelos 3D de muebles (0.2)

Los 17 modelos de la biblioteca (`hie/modules/furniture_library.py`) son procedurales y están escritos
en este proyecto: no se descargó ningún modelo de terceros, así que no hay licencias externas que
cumplir. Si más adelante se suman modelos libres (por ejemplo CC0), van aparte y con su licencia.

## App Android

| Biblioteca | Licencia |
|------------|----------|
| AndroidX (Compose, CameraX, Navigation, Lifecycle, ExifInterface) | Apache-2.0 |
| Kotlin, kotlinx.serialization, kotlinx.coroutines | Apache-2.0 |
| OkHttp | Apache-2.0 |
| Coil | Apache-2.0 |

## Datos de prueba (no se distribuyen con el producto)

Las pruebas automáticas descargan cuadros del dataset sintético *Augmented ICL-NUIM "livingroom1"*
(Choi, Zhou, Koltun, 2015; publicado por Open3D en GitHub) para tener fotos de un living con
profundidad de referencia. Se usan sólo para medir el motor; no forman parte de la app ni del motor.
