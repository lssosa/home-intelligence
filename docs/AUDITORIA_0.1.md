# Auditoría de la reconstrucción 0.1

Fecha: 29/12/2026. Código auditado: `main` en 69660d0 (motor 0.1.0).

## Cómo se midió

Se usó la prueba de referencia `engine/tests/benchmark/bench_livingroom.py` con el living de
prueba (Augmented ICL-NUIM *livingroom1*, 63 fotos). Ese conjunto trae el **modelo exacto** de la
habitación, la **posición real** de la cámara en cada foto y la **profundidad real** de cada píxel,
así que cada error se puede medir en centímetros en vez de estimarlo a ojo.

- Las cámaras del motor se alinean con las reales con una similitud (Umeyama); la escala de esa
  alineación da el error de escala.
- Paredes, piso y techo de la referencia se midieron sobre el modelo exacto (planos dominantes) y
  los muebles se anotaron a mano como cajas (`tests/benchmark/livingroom1_gt.json`).
- Medidas de la habitación cargadas: 4,94 × 4,98 × 2,50 m (las interiores reales).

> En la prueba automática de la 0.1 se habían cargado 5,4 × 8,9 × 3,0 m: eran las medidas del
> modelo completo, balcón incluido, no las del living. Fue un error de la prueba, no del motor; con
> esas medidas la escala salía +15 %. Con las medidas reales la escala de la 0.1 sale −1,2 %.

## Resultados de la 0.1

| Qué | Resultado | Valor |
|-----|-----------|-------|
| Fotos ubicadas por COLMAP | bien | 55 de 63 |
| Posición de las cámaras (después de la escala) | bien | 2,5 cm de error medio |
| Intrínsecos | bien | focal 525,08 px; real 525 px |
| Dirección "arriba" | bien | 0,6° de error |
| Escala (con las medidas reales) | bien | −1,2 % |
| Profundidad monocular alineada, por foto | bien | 2,3 % de error relativo mediano (peor foto 15 %) |
| **Habitación espejada** | **mal** | toda la salida es la imagen en espejo de la habitación real |
| Nube densificada: puntos flotantes | mal | 18 % a más de 10 cm de cualquier superficie real |
| Superficies de la habitación encontradas | mal | 3 de 6 (sin techo; dos paredes a más de 60 cm) |
| Error medio de las superficies encontradas | mal | 20 cm |
| Superficie real cubierta por las paredes del GLB | mal | 31 % |
| Superficie del GLB lejos de cualquier superficie real | mal | 44 % |
| Aberturas (puertas, ventanas) | no existe | 0 de 2 |
| Objetos: encontrados / duplicados / falsos | regular | 8 / 2 / 5 |
| Objetos flotando o hundidos | mal | 7 |
| Orientación de los muebles | no existe | giro siempre 0° |
| Objetos sin posición 3D | regular | 6 de 21 |

## Problemas concretos y sus causas

### 1. La habitación sale espejada
`reconstruction.refine_frame()` y `horizontal_basis()` armaban el eje Z como `arriba × X`. Con
Y = arriba eso da un sistema de ejes izquierdo (determinante −1): todo lo exportado (PLY, GLB,
posiciones de los muebles) es la imagen en espejo de la habitación real. La prueba lo detectó al
alinear la nube de COLMAP con `sparse.ply`: la única transformación que coincide tiene
determinante −1.

### 2. Las paredes no salen de las fotos
`export.build_glb()` arma una caja con el ancho, el largo y el alto **cargados en el teléfono**,
centrada en la mediana de la nube de puntos. No usa ningún plano detectado. Por eso las paredes
no coinciden con las reales (dos quedaron a más de 60 cm), no hay techo, no hay aberturas y el
centro de la caja depende de dónde haya más puntos, no de dónde está la habitación. Los planos sí se
detectaban (`measure_planes`), pero sólo se usaban para calcular la escala.

### 3. La nube densa tiene superficies flotantes y dobles
Cada foto aporta su propia nube a partir de la profundidad monocular alineada, sin comprobar si
las fotos coinciden entre sí. En los bordes de los objetos la profundidad salta y genera "puntos
voladores"; pequeñas diferencias de escala entre fotos dejan superficies dobles. Resultado: 18 % de
los puntos lejos de cualquier superficie real.

### 4. Las cámaras, los intrínsecos y la profundidad por foto están bien
COLMAP ubica 55 de 63 fotos con 2,5 cm de error medio, refina la focal a 525,08 px (real 525) y la
dirección "arriba" sale con 0,6° de error. La profundidad monocular, una vez alineada con los
puntos de COLMAP, tiene 2,3 % de error relativo mediano. **El problema no es la medición sino cómo se
fusiona y cómo se convierte en geometría.**

### 5. Ningún módulo convierte planos en superficies
No había un paso que tomara los planos de la nube y construyera paredes con grosor, piso, techo y
esquinas conectadas. La única geometría "arquitectónica" era la caja del punto 2.

### 6. Objetos detectados que no se reconstruyen bien
- **Sin posición (6 de 21)**: detecciones en fotos que COLMAP no pudo ubicar o donde la profundidad
  no se pudo alinear.
- **Duplicados (2) y falsos (5)**: la asociación entre fotos usaba puntos ORB y cercanía del centro
  3D, pero no unía, por ejemplo, el extremo de un sofá detectado como "silla" con el sofá.
- **Flotando o hundidos (7)**: la base del mueble se calculaba con percentiles de la máscara
  (incluyen el fondo) y nunca se apoyaba en el piso.
- **Sin orientación**: el giro era siempre 0°; las cajas de colisión quedaban alineadas a los ejes.
- **No detectables**: lámparas, aparador y cortinas no son clases del detector (COCO).

### 7. Escala, orientación y alineación
La escala depende de las medidas cargadas y es buena si esas medidas son las interiores reales.
La orientación de las paredes (normales de la nube) es correcta, pero el punto 1 invierte el eje Z.

## Qué se cambió en la 0.2
Ver `docs/EVALUACION_0.2.md` para los números de la 0.2 con la misma prueba.
