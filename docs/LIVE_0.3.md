# Home Intelligence 0.3: escaneo en vivo y EXPLORE

La 0.3 agrega un segundo modo, que vive entero en el teléfono: moverse por la habitación con la cámara
abierta y ver cómo la habitación se arma en 3D en la pantalla, sin sacar fotos. Al terminar, la misma
app permite recorrer la habitación reconstruida (EXPLORE). No hace falta la PC ni internet.

El modo de la 0.2 (fotos + motor en la PC) sigue igual y sigue disponible en la pantalla de inicio.

## 0.3.1: cambios después de la primera prueba en un teléfono real

Lucas la probó en su Samsung A55 y reportó muebles duplicados y mal ubicados, una habitación mal armada, un
aviso naranja que titilaba y "falta ver el techo" aunque el techo se veía. Cambios:

- **Muebles**: dentro de cada caja del detector se toma la capa de profundidad más cercana con masa suficiente
  (antes la mediana, que en una silla o una mesa caía en la pared de atrás) y se descartan los puntos sobre el
  piso, el techo o una pared medida. Cada mueble guarda la historia de sus centros (posición = mediana) y un mapa
  de vóxeles con cuántas veces se vio cada uno: las medidas salen de lo visto más de una vez. Dos objetos en el
  mismo volumen se resuelven a favor del de más evidencia (salvo sillas bajo una mesa y objetos sobre muebles).
  Un objeto cortado por el borde de la imagen pesa menos. Los cambios chicos no mueven el mueble en pantalla.
- **Habitación**: el giro de las paredes sale de la moda de las normales (antes el promedio, que con el ruido
  del teléfono no daba resultado y la habitación no se armaba) y se suaviza entre actualizaciones. La fusión
  usa una franja y un peso que dependen de la distancia (la profundidad del teléfono empeora lejos). Los planos
  que detecta ARCore (paredes, piso, techo) entran como muestras de superficie.
- **Techo**: detección más tolerante; un techo medido ya no se pierde en la actualización siguiente.
- **Avisos**: un corte de seguimiento de menos de 0,9 s no se muestra y un aviso queda al menos 3 s; los consejos
  cambian sólo si se repiten dos actualizaciones seguidas y ocupan un lugar fijo.
- **Prueba nueva** (`PhoneLikeTest`): el mismo living con error de escala por cuadro, ruido que crece con la
  distancia, huecos, pose con temblor y deriva, y cajas del detector que tiemblan. Resultado: paredes a 0,4–1,5 cm,
  0 muebles duplicados, 0 fuera de la habitación, techo visto desde el cuadro 12 y nunca perdido. Con el doble de
  ruido las paredes quedan a 3–7 cm y sigue sin duplicados. Antes de estos cambios, con el mismo ruido, la
  habitación no llegaba a armarse.

## 1. Auditoría de la 0.2 y qué se reutilizó

| Pieza de la 0.2 | Qué pasó en la 0.3 |
|-----------------|--------------------|
| App Compose (viviendas, habitaciones, captura por fotos, envío, resultados) | Sin cambios. La pantalla de inicio suma una tarjeta "Escaneo en vivo" arriba. |
| Motor Python (`engine/`) | Sin cambios de comportamiento. Las pruebas de Windows 3.12 y 3.14 siguen en CI. |
| Reglas de arquitectura de `engine/hie/architecture.py` (picos de piso y techo, giro de la habitación por 4θ, paredes por columnas altas, planta rectilínea por espacio libre, regla de techo, aberturas por rayos que pasan la pared) | Portadas a Kotlin (`livecore/Architecture.kt`) para correr dentro del teléfono, cada ~1 s. |
| 17 modelos procedurales de muebles (`engine/hie/furniture_models.py`) | Portados a Kotlin (`livecore/Furniture.kt`), mismas proporciones. Se colocan en vivo. |
| GLB para Godot 4 (nodos Arquitectura, Muebles, Colisiones `-colonly`, Navegacion `-navmesh`, Interaccion, `extras`) | Mismo esquema, escrito en Kotlin (`livecore/Glb.kt`). |
| `architecture.json` / `objects.json` | Mismos nombres de campo que la 0.2, así el ZIP exportado se lee igual. |
| YOLOX (Apache-2.0) | Mismo detector, versión Tiny en el teléfono por ONNX Runtime. |

## 2. Cómo funciona

```
ARCore (pose + profundidad + planos)
   │  cuadro cada ≥120 ms (≈8 por segundo como máximo; se descartan si el motor está ocupado)
   ▼
hilo "fusión"       TSDF por bloques de 8³ vóxeles de 4 cm  →  malla por bloque (Surface Nets) cada 3 cuadros
hilo "arquitectura" cada ~1 s: piso, techo, paredes, aberturas, estado medida/estimada
hilo "detección"    cada ~1,5 s: YOLOX-Tiny sobre la imagen → muebles con ID persistente
hilo de dibujo      OpenGL ES 3: imagen de la cámara + reconstrucción (pantalla grande o recuadro)
```

- **Seguimiento**: sólo ARCore (motion tracking). No se agregó un SLAM visual propio: ARCore ya
  entrega la pose fusionada con los sensores inerciales, y dos seguidores competirían por la cámara y la CPU.
- **Profundidad**: prioridad ARCore Depth API (raw depth con confianza si el teléfono la tiene, si no
  la profundidad automática). Si el teléfono no soporta la Depth API, se usa la profundidad que se
  deduce de los planos que detecta ARCore (piso, paredes, mesas). En ese caso la reconstrucción
  sólo ve superficies planas grandes y la pantalla lo avisa.
- **Reconstrucción incremental**: TSDF por bloques con hash; cada cuadro sólo toca los bloques que ve.
  La malla se rehace sólo en los bloques que cambiaron, así el costo no crece con el tamaño de la habitación.
- **Arquitectura en vivo**: paredes sólidas con 12 cm de grosor, piso y techo como losas, aberturas
  recortadas. Cada superficie tiene estado **medida** (vista por la cámara) o **estimada** (completada
  por la forma de la habitación o las medidas que cargaste). Lo estimado se dibuja en naranja y queda
  marcado así en el GLB (`extras.status`). No se inventa geometría que parezca medida.
- **Muebles**: cada detección se proyecta con la profundidad a puntos 3D, se asocia a un mueble ya
  existente (misma familia y huella superpuesta o centro cercano) o crea uno nuevo. Cada mueble tiene un
  ID que no cambia (`obj_001`…), un contador de observaciones, tamaño y orientación que se refinan.
  Al finalizar, se fusionan duplicados y se descartan los vistos una sola vez con poca confianza.
- **Finalizar escaneo**: pasos reales con progreso (fusionar lo pendiente, consolidar arquitectura,
  resolver duplicados, generar colisiones y superficie transitable, guardar).
- **EXPLORE**: oculta la cámara. Joystick a la izquierda para caminar, arrastre a la derecha para mirar,
  pellizco para zoom en orbital. Modos primera persona, orbital, superior y arquitectónico.
  Colisiones con paredes (salvo por las puertas) y con los muebles, por círculo de 22 cm con deslizamiento.
  Tocar un mueble muestra su nombre y estado. La primera vista arranca en un punto libre desde donde se
  ve la habitación de frente.

## 3. Visor 3D: por qué no Godot embebido

Se evaluó embeber Godot 4 (Godot como biblioteca de Android, `godot-lib`) contra un renderizador propio
en OpenGL ES 3 y contra Filament / SceneView.

| Opción | A favor | En contra |
|--------|---------|-----------|
| Godot 4 embebido (`godot-lib.aar`) | Mismo motor que el juego final; navegación y física listas | La malla cambia decenas de veces por segundo durante el escaneo y hay que pasarla de Kotlin a Godot por JNI; suma ~40 MB al APK; la cámara de ARCore y Godot compiten por el contexto GL; integración con Compose inmadura |
| Filament / SceneView | PBR, buen rendimiento | No está pensado para mallas que se rehacen por bloques en cada cuadro; otra dependencia grande |
| **OpenGL ES 3 propio** (elegido) | Sube sólo los bloques cambiados; comparte el contexto con la textura de la cámara de ARCore; ~350 líneas; sin dependencias | Sin sombras ni materiales PBR |

El resultado sigue siendo compatible con Godot 4: la reconstrucción se guarda como `escena_juego.glb`
con el mismo esquema de la 0.2 (colisiones, navegación, interacción), lista para importar en Godot.
Si más adelante el recorrido necesita física o iluminación de juego, el paso natural es abrir ese mismo
GLB en una actividad con Godot embebido, sin tocar el escaneo.

## 4. Archivos guardados por reconstrucción

En la memoria privada de la app, `files/scans/scan_<id>/`:

| Archivo | Contenido |
|---------|-----------|
| `scan.json` | nombre, tipo, medidas cargadas, fecha, resumen (paredes, objetos, área, pendientes) |
| `architecture.json` | piso, techo, planta, paredes y aberturas con estado medida/estimada (formato 0.2) |
| `objects.json` | muebles con ID, clase, tamaño, posición, orientación, observaciones (formato 0.2) |
| `trajectory.json` | recorrido de la cámara (sólo posiciones y orientación) |
| `escena_juego.glb` | escena para Godot 4 |
| `scene.bin` | escena para reabrir EXPLORE rápido |
| `fused.bin` | malla de la superficie con colores por vértice |

**No se guardan fotos ni video.** Las imágenes de la cámara se usan en memoria para el detector y para
dar color a la superficie, y se descartan. "Exportar" arma un ZIP (`reconstruction/`, `objects/`,
`metadata/`) con estos archivos, sin `scene.bin`.

## 5. Rendimiento

Medido en la PC de pruebas (4 núcleos, JVM) con la grabación de referencia, 156 cuadros de 160×120:

| Etapa | Tiempo medio por llamada | Frecuencia en el teléfono |
|-------|--------------------------|---------------------------|
| Integrar un cuadro en la TSDF | 2–4 ms | cada cuadro aceptado |
| Rehacer la malla de los bloques cambiados | 36–66 ms | cada 3 cuadros |
| Arquitectura | 39–79 ms | cada ~1 s |
| Detección YOLOX-Tiny + muebles | 100–260 ms | cada ~1,5 s |

En un teléfono de gama media se espera de 3 a 6 veces más lento. Por eso cada etapa corre en su propio
hilo, con política de "descartar si está ocupado": si el teléfono no da abasto, baja la frecuencia en vez
de trabarse, y el hilo principal sólo dibuja. Memoria: ~1.900 bloques para un living de 5×5 m
(≈30 MB de TSDF) y ~160.000 triángulos. **Estos números de teléfono son estimaciones: no se midieron en
un dispositivo físico.**

GPU/NPU: ONNX Runtime para Android puede usar NNAPI. No se activó porque en muchos teléfonos de gama
media NNAPI es más lento o falla con YOLOX; queda como opción a medir en el Samsung A55.

## 6. Qué se verificó y qué no

Verificado en CI (GitHub Actions):

- **Motor en vivo contra el modelo exacto del living** (Augmented ICL-NUIM, trayectoria real y
  profundidad con ruido de sensor, la misma geometría que se usó para evaluar la 0.2). Resultado:
  6/6 superficies, error 0,0–2,0 cm por pared, 1,2 cm piso, 1,3 cm techo. Las paredes aparecen
  mientras se mueve la cámara (2 de 4 a los 27 cuadros, 3 de 4 a los 53, todas a los 105).
  Guardado, relectura y recorrido de 400 pasos con colisiones sin salir de la habitación.
- **APK en emulador Android 14**: escaneo en vivo con la pantalla real (cámara/3D, estado, cobertura,
  avisos), finalizar con progreso, resumen, EXPLORE con joystick, los cuatro modos y colisiones
  (300 pasos sin meterse en un obstáculo), cerrar la app y volver a abrir la reconstrucción desde
  "Mis reconstrucciones". Todo con Wi-Fi y datos apagados.
  El emulador no tiene profundidad real ni se mueve: en esa prueba los cuadros vienen de la grabación
  de referencia (pose + profundidad + color) en lugar de ARCore. El resto es el código de la app.

**No verificado (no hay un teléfono físico en el entorno de desarrollo):**

- ARCore real: seguimiento, Depth API y planos en tu Samsung A55 (ARCore lo soporta según la lista de
  Google, incluida la Depth API).
- Rendimiento real en el teléfono, temperatura y batería.
- Calidad con iluminación real, paredes lisas sin textura, espejos y ventanas reales.
- Detección de muebles con la cámara del teléfono.

## 7. Límites conocidos

- El detector (COCO) reconoce sofás, sillas, mesas, camas, televisores, plantas, inodoros, heladeras y
  otros, pero **no** lámparas, armarios ni escritorios (no son clases de COCO). Los pesos que sí los
  tienen (Objects365) no tienen permiso claro de uso comercial y se descartaron.
- "Continuar escaneo" retoma un escaneo que quedó abierto en esta sesión de la app. Retomar uno ya
  finalizado y guardado no está implementado: ARCore no permite volver a ubicarse en un escaneo anterior
  sin anclas en la nube, y las anclas en la nube son un servicio de Google con clave. Se puede hacer un
  escaneo nuevo de la misma habitación.
- La ventana de referencia del living no se detectó como abertura en la prueba en vivo (sí la puerta
  abierta). En la 0.2 con fotos se detectó en 2 de 4 corridas.
- Sin teléfono con Depth API, sólo se reconstruyen superficies planas grandes.
- El refinamiento en segundo plano después de guardar no está implementado: todo el refinamiento
  ocurre al tocar "Finalizar escaneo".
