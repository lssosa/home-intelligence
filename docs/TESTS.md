# Resultados de pruebas

## 0.3.0: escaneo en vivo (29/12/2026)

Detalle de diseño y números en [LIVE_0.3.md](LIVE_0.3.md).

| # | Prueba del pedido | Resultado | Dónde |
|---|-------------------|-----------|-------|
| 1 | Compilar el APK | ✅ compila (Kotlin 2.0.21, AGP 8.7.3, ARCore 1.46.0, ONNX Runtime 1.20.0) | GitHub Actions |
| 2 | Instalar en un teléfono Android | ✅ emulador Android 14; ⛔ teléfono físico no disponible | `adb install` |
| 3 | Comprobar compatibilidad ARCore | ✅ la pantalla de nueva habitación consulta ARCore y muestra seguimiento, profundidad y planos; ⛔ sin teléfono físico | app |
| 4 | Iniciar un escaneo en vivo | ✅ | `LiveScanTest` |
| 5 | Mover la cámara y ver la reconstrucción crecer | ✅ con la grabación de referencia; ⛔ cámara real | `LiveScanTest`, `LiveReplayTest` |
| 6 | Paredes, piso y techo durante el movimiento | ✅ paredes 2/4 → 3/4 → 6/6 a los cuadros 27, 53 y 105 | `LiveReplayTest` |
| 7 | Muebles durante el movimiento | ✅ 10 objetos al final (sofá ×2, silla ×2, mesa, televisor, planta, florero, bowl; 1 falso: inodoro) | ídem |
| 8 | Precisión de la arquitectura | ✅ 6/6 superficies, error 0,0–2,0 cm paredes, 1,2 cm piso, 1,3 cm techo | ídem |
| 9 | Finalizar escaneo con progreso | ✅ 5 pasos reales | ambas |
| 10 | Guardar y volver a abrir | ✅ se guarda y EXPLORE lo lee del disco; la reapertura desde "Mis reconstrucciones" tras cerrar la app quedó a medio verificar (ver abajo) | ídem |
| 11 | EXPLORE con joystick | ✅ primera persona, orbital, superior, arquitectónico | `LiveScanTest` |
| 12 | Colisiones con paredes y muebles | ✅ 400 pasos sin salir de la habitación | `LiveReplayTest` |
| 13 | Sin internet ni PC | ✅ la prueba del emulador corre con Wi-Fi y datos apagados | `e2e_emulator.sh` |
| 14 | Exportar GLB / JSON | ✅ `escena_juego.glb` 5,8 MB + JSON en formato 0.2 | ambas |
| 15 | Compatibilidad con la 0.2 | ✅ la prueba de la 0.2 (fotos + motor en la PC) sigue pasando en el mismo emulador | `EndToEndTest` |
| 16 | Teléfono físico | ⛔ no hay un teléfono físico en el entorno de desarrollo | — |

Reapertura: en la corrida del 29/12 13:49 UTC la prueba pasó escaneo, finalizar, resumen y EXPLORE, y
falló al volver al inicio después de recrear la app (la prueba esperaba la pantalla de inicio y Android
conserva la pantalla abierta). La prueba ya se corrigió, pero la corrida siguiente no arrancó porque se
agotaron los minutos de GitHub Actions de la cuenta.

# Resultados de pruebas de la 0.2.0

Las pruebas corren en GitHub Actions (`.github/workflows/ci.yml`) en cada cambio. Ninguna usa
resultados simulados: los modelos se ejecutan de verdad sobre las fotos.

## Pruebas obligatorias del pedido

| # | Paso | Resultado | Dónde |
|---|------|-----------|-------|
| 1 | Compilar la app Android | ✅ APK debug (≈20 MB) | GitHub Actions, Ubuntu, Gradle 8.14.3, AGP 8.7.3 |
| 2 | Instalar el APK | ✅ en emulador Android 14 (API 34, Pixel 6) | `adb install` |
| 3 | Crear una vivienda | ✅ | prueba instrumentada `EndToEndTest` |
| 4 | Crear una habitación | ✅ con medidas y una puerta | ídem |
| 5 | Tomar fotografías con la cámara | ✅ 8 fotos con CameraX (cámara virtual del emulador) | ídem |
| 6 | Conectar con el servidor Python | ✅ prueba de conexión desde la app | ídem |
| 7 | Enviar fotografías | ✅ 8 fotos + metadatos por la API | ídem |
| 8 | Ejecutar un modelo real de reconocimiento | ✅ YOLOX-M + Depth Anything V2 Small + GrabCut | motor en el mismo runner |
| 9 | Recuperar resultados desde Android | ✅ pestañas Objetos, Fotos, Profundidad, 3D, Informe | capturas 10 a 13 |
| 10 | Exportar resultados | ✅ ZIP guardado en Descargas/HomeIntelligence del emulador | captura 14 |

### No probado (necesita hardware real)

- **Teléfono real** (Samsung A55 u otro): no hay acceso desde el entorno de desarrollo.
- **Cámara real**: en el emulador la cámara es una escena virtual fija; por eso COLMAP no pudo
  reconstruir (no hay desplazamiento entre fotos) y la app lo informó así.
- **Wi-Fi local real** entre teléfono y PC: en la prueba el emulador habla con la PC anfitriona por
  `10.0.2.2`. La conexión por IP de la red local es la misma API, pero no se probó en una red real.
- **Sensores reales** (rumbo e inclinación): el emulador los entrega fijos.
- **SAM 2**: los pesos no eran descargables desde el entorno de desarrollo.

## Motor 0.2 (29/12/2026)

Mismo living, ahora con las medidas interiores reales (4,94 × 4,98 × 2,50 m). Comparación contra el
modelo exacto en [EVALUACION_0.2.md](EVALUACION_0.2.md).

| Prueba | Resultado |
|--------|-----------|
| `engine/tests/test_v02.py` (habitación sintética de 4 × 5 × 2,5 m con ventana, 36 vistas): marco dextrógiro, fusión, arquitectura (4 paredes, alto, ventana), sólido cerrado con hueco, navegación por la puerta, nombres y metadatos del GLB, fusión de duplicados | 7/7 |
| Suite completa del motor en Linux | 12/12 |
| Windows, Python 3.12 y 3.14: `install.bat` + 63 fotos | ✅ arquitectura (4 paredes, piso, techo), 15 objetos (10 ubicados), GLB para Godot; ~340 s en 2 núcleos |
| Prueba de referencia en Linux (4 corridas desde cero) | 6 de 6 superficies, error medio 2,6-4,7 cm, escala −0,5 a +0,5 %, sólido cerrado; ventana-puerta al balcón encontrada en 2 de 4 |

La detección de aberturas depende de cuántos rayos atraviesan la pared y varía entre corridas.

## Prueba completa del motor con un living (63 fotos, v0.1)

Fotos: 63 cuadros del dataset sintético *Augmented ICL-NUIM livingroom1* (640×480, focal 525 px),
que además trae profundidad de referencia para medir el error de escala. Medidas cargadas:
5,4 × 8,9 × 3,0 m.

| Métrica | Linux (entorno de desarrollo) | Windows (GitHub Actions, Python 3.12) |
|---------|------------------------------|---------------------------------------|
| Instalación con `requirements.txt` + modelos | ✅ | ✅ |
| Fotos que pasan el control de calidad | 61/63 | 61/63 |
| Detecciones | 133 | 133 |
| Objetos tras asociar entre fotos | 23 | 20-23 |
| Fotos ubicadas por COLMAP | 55/63 | 55-56/63 |
| Escala estimada vs. real (profundidad de referencia) | +14,6% (confianza media) | dispersión mayor, confianza baja |
| GLB visual + colisión | ✅ 17 muebles + habitación | ✅ |
| Tiempo de procesamiento | ~100 s (4 núcleos) | ~300 s (2 núcleos) |

Ejemplos de objetos asociados entre fotos: sillón (32 fotos), silla (29), mesa ratona (20), bowl (9),
florero (5), televisor (4). Medidas estimadas del sillón principal ≈ 1,7-1,9 m de largo, de la mesa
ratona ≈ 1,25-1,4 × 1,0 m.

Errores típicos observados: almohadones detectados como otra clase, un banco o una cama donde hay
parte de un sillón, y objetos vistos en una sola foto sin posición 3D.

## Pruebas automáticas de la API

`engine/tests/test_api.py`: salud, crear proyecto, habitación y foto, detección de foto oscura,
borrar foto y proyecto, errores de validación (422/404/409/415) y protección de rutas. 3/3 en Linux y
Windows.

## Cómo repetirlas

- Motor con una carpeta de fotos propia: `engine\run_e2e_test.bat C:\ruta\fotos`.
- App en un teléfono conectado: `cd android && gradlew connectedDebugAndroidTest
  -Pandroid.testInstrumentationRunnerArguments.serverUrl=IP_DE_LA_PC:8765`.
