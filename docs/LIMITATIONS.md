# Limitaciones conocidas (v0.1.0)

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
- La nube densificada combina profundidad monocular alineada: es aproximada y puede tener "capas"
  duplicadas en paredes.
- Procesar ~60 fotos tarda ~2 minutos en una PC de escritorio y ~5 minutos en una máquina de 2 núcleos.
  Todo corre en CPU (sin GPU).

## Red y seguridad

- La conexión teléfono-PC es **HTTP sin cifrar** y la API **no tiene autenticación**: cualquiera en la
  misma red puede usarla. Pensado para la red de casa; para un producto comercial falta emparejamiento
  con código, HTTPS y tokens.
- El motor procesa un trabajo a la vez.

## Exportación

- El GLB usa muebles procedurales simples (no copia la forma real). Sin medidas cargadas no se genera.
- El ZIP no incluye las fotos originales salvo que se pida por API (`include_photos=true`); la app no
  ofrece esa opción todavía.
