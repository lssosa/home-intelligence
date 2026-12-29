# Evaluación de la 0.2 contra la 0.1

Misma prueba para las dos versiones: living de prueba (Augmented ICL-NUIM *livingroom1*, 63 fotos,
medidas cargadas 4,94 × 4,98 × 2,50 m), medido contra el modelo exacto de la habitación con
`engine/tests/benchmark/bench_livingroom.py`. Detalle de cómo se mide en `docs/AUDITORIA_0.1.md`.

No se declara éxito por generar un GLB: cada número compara la reconstrucción con la referencia.
La 0.2 se corrió **4 veces desde cero** (COLMAP incluido), porque varios pasos tienen azar y una sola
corrida puede salir mejor o peor que lo normal. Se informa el rango de las 4.

![Planta 0.1 contra 0.2](img/planta_0.1_vs_0.2.png)

*Izquierda 0.1, derecha 0.2 (corrida 2). Verde: habitación y muebles reales. Blanco: paredes
reconstruidas. Colores: muebles reconstruidos. Las reconstrucciones se alinearon con la referencia
usando las cámaras.*

## Estructura

| Medida | 0.1 | 0.2 (4 corridas) |
|--------|-----|------------------|
| Habitación espejada | **sí** | no |
| Superficies encontradas (piso, techo, 4 paredes) | 3 de 6 | **6 de 6** |
| Error medio de las superficies | 20 cm | **2,6 a 4,7 cm** |
| Peor pared | más de 60 cm | 9 cm |
| Superficie real cubierta por la geometría (a menos de 10 cm) | 31 % | **97 a 100 %** |
| Geometría lejos de cualquier superficie real (más de 15 cm) | 44 % | **0,1 a 0,9 %** |
| Superficie cerrada, sin agujeros ni piezas flotando | caja sin aberturas | sí, en las 4 |
| Grosor de pared, techo y esquinas conectadas | no | sí |
| Ventana-puerta al balcón (2,16 × 2,18 m) | no | en 2 de 4 corridas: 1,35 × 2,19 m y 2,03 × 2,33 m |
| Puerta cerrada al ras de la pared | no | no |
| Error de escala | −1,2 % | −0,5 % a +0,5 % |

La ventana del living llega casi al piso (6 cm), así que el motor la clasifica como puerta: es una
puerta-ventana al balcón.

### Un error que apareció al repetir la prueba

En la primera evaluación la 0.2 se había corrido una sola vez y dio 3,9 cm. Al repetirla desde cero, en
3 de 4 corridas una pared quedó corrida 50 cm: el motor sumaba a la planta el pedazo de balcón que se ve
por la ventana y, como la pared de enfrente casi no aparece en las fotos, la ubicaba con la medida cargada
desde ese borde falso. Se corrigió exigiendo que una zona nueva de la planta tenga techo visto a la altura
de la habitación (por una ventana no se ve el techo de la habitación) y quitando franjas de menos de 45 cm
pegadas al borde sin techo. Los números de arriba son después de la corrección.

## Nube de puntos

| Medida | 0.1 | 0.2 |
|--------|-----|-----|
| Puntos flotantes (a más de 10 cm de una superficie real) | 18 % | **8 a 10 %** |
| Superficie estructural cubierta por la nube | **87 %** | 49 a 53 % |

La nube de la 0.2 es más limpia pero cubre menos: descarta lo que no coincide entre fotos y lo que se
vio en menos de 3 fotos. La geometría de la habitación ya no depende sólo de esa nube (usa también la
profundidad de cada foto), por eso igual cubre casi toda la superficie.

## Muebles

| Medida | 0.1 | 0.2 (4 corridas) |
|--------|-----|------------------|
| Encontrados (de los detectables y visibles) | 8 de 8 | 8 de 8 |
| Duplicados | 2 | **1** (un bowl) |
| Falsos | 5 | **1** (un florero sobre el aparador; puede ser real, no está anotado) |
| Flotando o hundidos | 7 | **0** |
| Error medio de posición | 24 cm | 21 a 22 cm |
| Orientación | siempre 0° | medida y alineada con las paredes |
| No detectables con el modelo actual | aparador, 2 lámparas, cortinas | igual |

Error de posición por mueble en la 0.2: mesa ratona 1 cm, silla 4 cm, bowl 3 a 5 cm, televisor 9 a 12 cm,
sofá 19 cm, sofá de 3 cuerpos 32 a 35 cm, otra silla 44 a 51 cm, planta 49 a 56 cm.
Error de tamaño del sofá: 13 cm de largo, 2 cm de alto, 23 cm de profundidad (0.1: 34, 46 y 91 cm).

## Cámaras

COLMAP ubica 55 o 56 de 63 fotos, con 1 a 3 cm de error mediano. Cuando una queda mal ubicada (pasó en una
corrida, a 75 cm), la 0.2 la detecta porque casi no coincide con sus vecinas y la deja afuera.

## Qué falta

- Encontrar la puerta cerrada y la ventana en todas las corridas (ver `docs/LIMITATIONS.md`).
- Detectar lámparas, aparadores, armarios y escritorios (el detector actual no tiene esas clases).
- Probar con fotos reales sacadas con el teléfono (este living es sintético).
- Abrir `escena_juego.glb` en Godot 4 y revisar colisiones y navegación.
