# Limitaciones conocidas

## Escaneo en vivo (0.3.0)

Ver la sección 7 de [LIVE_0.3.md](LIVE_0.3.md). Lo principal: no se probó en un teléfono físico; el
detector no reconoce lámparas, armarios ni escritorios; "Continuar escaneo" sólo retoma el escaneo
abierto en la misma sesión; sin Depth API sólo se reconstruyen superficies planas grandes.

# Limitaciones de la 0.2.0

## Captura (teléfono)

- **No se mide el desplazamiento del usuario.** Sin ARCore, el teléfono sabe hacia dónde apunta
  (rumbo e inclinación) pero no cuánto se movió. La guía lo pide con texto; el motor mide después el
  solapamiento real entre fotos.
- La **cobertura** se calcula por sectores de rumbo de 30° y supone que el usuario recorre la
  habitación; no es una medida de cobertura 3D.
- Los **umbrales** de nitidez e iluminación son aproximados, calibrados para interiores. El indicador en
  vivo usa la vista previa reducida; el veredicto que cuenta es el de la foto guardada y el del motor.
- La app está fijada en **vertical** para que todas las fotos tengan el mismo tamaño (COLMAP lo necesita).
- ARCore no está integrado (era opcional).

## Reconocimiento

- YOLOX reconoce las **80 clases de COCO**; de esas se usan ~35 que tienen sentido en una vivienda
  (sillas, sillón, cama, mesa, TV, heladera, horno, microondas, pileta, inodoro, plantas, etc.).
  No reconoce placares, puertas, ventanas, lámparas, alfombras, cuadros ni estantes.
- Hay confusiones típicas: almohadones detectados como otro objeto, un banco o una cama donde hay
  parte de un sillón. Se informan con su confianza; no se corrigen a mano.
- RT-DETR no está integrado todavía (ver licencias).

## Segmentación

- GrabCut separa el objeto del fondo dentro de la caja; funciona peor con objetos del mismo color que
  la pared o el piso. SAM 2 está preparado como opción pero no se pudo probar.

## Profundidad, posiciones y medidas

- Depth Anything V2 da **profundidad relativa**; nunca se informa como medida.
- Las posiciones 3D sólo existen si COLMAP ubicó la foto. Un objeto visto en una sola foto que COLMAP
  no ubicó queda sin posición.
- **Escala**: depende de las medidas cargadas y de que las fotos muestren paredes opuestas y piso y
  techo. En la prueba con datos de referencia el error de escala fue de alrededor de **+15%** en Linux; en la
  corrida de Windows la dispersión entre referencias fue mayor y el motor marcó la confianza como
  **baja**. Tomar las medidas de objetos como orientativas (±20-30%).
- Las medidas de cada objeto salen de percentiles 10-90 de sus puntos 3D: suelen subestimar objetos
  delgados y pueden mezclar objetos pegados (por ejemplo un sillón contra la pared).
- La orientación de cada mueble en el GLB se alinea con las paredes detectadas (no se estima el giro
  de cada mueble).

## Reconstrucción

- COLMAP necesita textura y movimiento: paredes lisas, poca luz o girar en el lugar hacen que falle
  o ubique pocas fotos. En ese caso el motor lo dice y entrega igual reconocimiento y profundidad.
- La nube densa de la 0.2 sale de la fusión TSDF: tiene muchos menos puntos flotantes (8 % contra 18 %)
  pero cubre menos superficie que la de la 0.1 (49-53 % contra 87 % de la superficie estructural vista),
  porque descarta lo que no coincide entre fotos y lo que se vio en menos de 3 fotos.
- Una foto que COLMAP ubica mal se detecta (casi no coincide con sus vecinas) y se deja afuera de la
  reconstrucción; se avisa en las notas.

## Arquitectura (0.2)

- Sólo paredes **perpendiculares entre sí** (habitaciones rectangulares, en L, en U, etc.). Paredes en
  ángulo, curvas, techos inclinados, escaleras y desniveles no se reconstruyen todavía.
- Una pared que casi no aparece en las fotos queda **estimada** (naranja en el visor). Si se cargaron
  ancho y largo, se ubica con esas medidas; si no, en el borde de lo observado.
- **Aberturas**: se detectan cuando las fotos ven a través de la pared (otro ambiente, el exterior).
  Una puerta **cerrada** al ras de la pared casi no se distingue: se busca su marco en la textura y,
  si aparece, se marca con confianza baja. En el living de prueba la puerta cerrada no se encontró y
  la puerta-ventana al balcón apareció en 2 de 4 corridas.
- Para no sumar a la planta lo que se ve por una ventana, una zona nueva de la habitación necesita techo
  visto. Un sector de la habitación cuyo techo no aparece en ninguna foto puede quedar afuera; las franjas
  de menos de 45 cm sin techo visto (huecos de ventana) se quitan.
- **Columnas**: sólo las que van del piso al techo y no están pegadas a una pared.
- Una pared de vidrio o un espejo pueden aparecer como abertura.
- La escala sigue dependiendo de las medidas cargadas (o, sin medidas, de suponer el teléfono a 1,40 m
  del piso, con confianza baja).

## Muebles (0.2)

- Los modelos son **procedurales** (sofá, silla, mesa, cama, armario, televisor, escritorio, lámpara y
  otros): tienen las medidas, la posición, el giro y el color estimados, pero no copian la forma real.
- El detector sigue siendo COCO: **armario, escritorio y lámpara** tienen modelo en la biblioteca, pero el
  detector todavía no los reconoce (no son clases de COCO). Para eso hace falta un detector con más
  clases (por ejemplo uno entrenado con Objects365) con licencia compatible.
- El frente de cada mueble se infiere (contrario a la pared más cercana o hacia el centro); puede quedar
  al revés en muebles en el medio de la habitación.
- Un objeto visto en una foto que COLMAP no ubicó queda sin posición y puede repetir otro de la lista.

## Texturas e iluminación (0.2)

- Las texturas de paredes, piso y techo salen de las fotos y **conservan la luz del momento**. La versión
  "plana" quita la luz de baja frecuencia de forma aproximada; no es una separación física.
- Lo que ninguna foto vio queda con el color medio de la superficie.
- Procesar ~60 fotos tarda ~2 minutos en una PC de escritorio y ~5 minutos en una máquina de 2 núcleos.
  Todo corre en CPU (sin GPU).

## Red y seguridad

- La conexión teléfono-PC es **HTTP sin cifrar** y la API **no tiene autenticación**: cualquiera en la
  misma red puede usarla. Pensado para la red de casa; para un producto comercial falta emparejamiento
  con código, HTTPS y tokens.
- El motor procesa un trabajo a la vez.

## Exportación

- `escena_juego.glb` está pensado para Godot 4: los sufijos `-colonly` y `-navmesh` y los `extras`
  (metadatos) se leen al importar en Godot 4.3 o posterior. No se probó todavía dentro de Godot.
- El ZIP no incluye las fotos originales salvo que se pida por API (`include_photos=true`); la app no
  ofrece esa opción todavía.
