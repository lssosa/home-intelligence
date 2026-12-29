# Evaluación de la 0.2 contra la 0.1

Misma prueba para las dos versiones: living de prueba (Augmented ICL-NUIM *livingroom1*, 63 fotos,
medidas cargadas 4,94 × 4,98 × 2,50 m), medido contra el modelo exacto de la habitación con
`engine/tests/benchmark/bench_livingroom.py`. Detalle de cómo se mide en `docs/AUDITORIA_0.1.md`.

No se declara éxito por generar un GLB: cada número compara la reconstrucción con la referencia.

![Planta 0.1 contra 0.2](img/planta_0.1_vs_0.2.png)

*Verde: habitación y muebles reales. Blanco: paredes reconstruidas. Colores: muebles reconstruidos.
Las dos reconstrucciones se alinearon con la referencia usando las cámaras.*

## Estructura

| Medida | 0.1 | 0.2 |
|--------|-----|-----|
| Habitación espejada | **sí** | no |
| Superficies encontradas (piso, techo, 4 paredes) | 3 de 6 | **6 de 6** |
| Error medio de las superficies (en metros reales) | 20 cm | **3,9 cm** |
| Superficie real cubierta por la geometría (a menos de 10 cm) | 31 % | **99,7 %** |
| Geometría lejos de cualquier superficie real (más de 15 cm) | 44 % | **0,7 %** |
| Superficie cerrada, sin agujeros | sí (caja) | sí (sólido único) |
| Piezas flotantes | 0 | 0 |
| Grosor de pared, techo y esquinas conectadas | no | sí |
| Aberturas encontradas (referencia: 1 ventana, 1 puerta cerrada) | 0 | 1 (la ventana, más chica que la real) |
| Error de escala | −1,2 % | +1,5 % |

Error de cada superficie en la 0.2: piso 0,9 cm, techo 1,7 cm, paredes 6,6 / 2,7 / 9,5 / 2,2 cm.

Repitiendo la misma corrida tres veces, el error medio de las superficies quedó entre 2,8 y 4,1 cm y
el de escala entre +0,6 % y +2,5 %: hay pasos con azar (RANSAC, hilos en paralelo) y COLMAP. La
ventana apareció siempre, entre 0,75 y 0,80 m de ancho.

## Nube de puntos

| Medida | 0.1 | 0.2 |
|--------|-----|-----|
| Puntos flotantes (a más de 10 cm de una superficie real) | 18 % | **8 %** |
| Malla fusionada (TSDF): puntos flotantes | no existía | 5 % |
| Superficie estructural cubierta por la nube | **87 %** | 48 % |

La nube de la 0.2 es más limpia pero cubre menos: descarta lo que no coincide entre fotos y lo que se
vio en menos de 3 fotos. La geometría de la habitación ya no depende de esa nube (usa también la
profundidad de cada foto), por eso igual cubre el 99,7 %.

## Muebles

| Medida | 0.1 | 0.2 |
|--------|-----|-----|
| Encontrados (de los detectables y visibles) | 8 de 8 | 8 de 8 |
| Duplicados | 2 | **1** (un bowl) |
| Falsos | 5 | **1** (un florero sobre el aparador; puede ser real, no está anotado) |
| Flotando o hundidos | 7 | **0** |
| Error medio de posición | 24 cm | 21 cm |
| Orientación | siempre 0° | medida y alineada con las paredes |
| No detectables con el modelo actual | aparador, 2 lámparas, cortinas | igual |

Error de posición por mueble en la 0.2 (en metros reales): mesa ratona 1 cm, silla 1 cm, bowl 3 cm,
televisor 11 cm, sofá 17 cm, sofá de 3 cuerpos 32 cm, otra silla 47 cm, planta 54 cm.
Error de tamaño del sofá: 11 cm de largo, 3 cm de alto, 17 cm de profundidad (0.1: 34, 46 y 91 cm).

## Cámaras

COLMAP ubicó 56 de 63 fotos; 55 con 3 cm de error mediano. Una quedó mal ubicada (75 cm): la 0.2 la
detectó porque casi no coincidía con sus vecinas y la dejó afuera de la reconstrucción.

## Qué falta

- Encontrar la puerta cerrada y la ventana completa (ver `docs/LIMITATIONS.md`).
- Detectar lámparas, aparadores, armarios y escritorios (el detector actual no tiene esas clases).
- Probar con fotos reales sacadas con el teléfono (este living es sintético).
- Abrir `escena_juego.glb` en Godot 4 y revisar colisiones y navegación.
