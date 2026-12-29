# Home Intelligence 0.2.0

Prototipo para fotografiar una vivienda habitación por habitación con el teléfono y procesar las fotos
con inteligencia artificial open source en una PC de la misma red Wi-Fi.

- **App Android** (`android/`): Kotlin, Jetpack Compose, CameraX. Crea viviendas y habitaciones
  (medidas, puertas, ventanas, conexiones), guía la captura con los sensores del teléfono, controla
  nitidez e iluminación de cada foto, envía las fotos al motor y muestra los resultados.
- **Motor** (`engine/`): Python + FastAPI. Reconoce objetos (YOLOX), segmenta (GrabCut), estima
  profundidad (Depth Anything V2 Small), reconstruye la habitación (COLMAP + Open3D), asocia objetos
  entre fotos y exporta resultados (JSON, mapas, nubes de puntos y GLB para Godot 4).

La 0.2 suma un motor de reconstrucción arquitectónica: paredes sólidas con grosor, piso, techo,
aberturas, muebles ubicados y orientados, texturas de las fotos y una escena GLB lista para Godot 4
(colisiones, navegación, puntos de interacción). El visor del navegador (`http://<PC>:8765/viewer`)
tiene cuatro modos: A Fotografías y nube, B Reconstrucción geométrica, C Arquitectura y objetos,
D Escenario completo.

Todo corre en tu teléfono y tu PC. No hay servicios pagos ni servidores externos.

## Instalación en Windows

### 1. Motor en la PC

1. Necesitás **Python 3.12, 3.13 o 3.14** (probado con 3.12 y 3.14). Si ya tenés uno, no hace falta
   instalar otro. Si no, instalalo desde <https://www.python.org/downloads/> marcando "Add python.exe to PATH".
2. Abrí la carpeta `engine` y ejecutá **`install.bat`**. Crea un entorno aislado (`engine\.venv`),
   instala las dependencias y descarga los modelos (unos 190 MB; se verifica el SHA-256 de cada uno).
3. Ejecutá **`Iniciar motor.bat`**. La ventana muestra la dirección para el teléfono, por ejemplo
   `http://192.168.0.23:8765`.
4. Si Windows pregunta por el Firewall, permití el acceso en **Redes privadas**.

Al iniciar, el motor abre el **visor de resultados** en el navegador de la PC
(`http://localhost:8765/viewer`): vista 3D girable (nube de puntos, muebles, paredes), tabla de objetos,
fotos anotadas, profundidad, informe y descargas. Funciona sin internet.

La documentación interactiva de la API queda en `http://localhost:8765/docs`.

### 2. App en el teléfono

1. Copiá `HomeIntelligence-0.1.0-debug.apk` al teléfono e instalalo (Android pide permitir
   "instalar apps desconocidas" para el explorador de archivos que uses).
2. Abrí la app → engranaje → escribí la dirección de la PC → **Guardar y probar conexión**.
3. **Crear nueva vivienda** → **Agregar habitación** (nombre, tipo, medidas aproximadas, puertas,
   ventanas y conexiones).
4. **Capturar**: seguí la guía de la pantalla. El anillo de arriba a la derecha muestra qué ángulos
   ya tienen fotos y hacia dónde falta apuntar.
5. **Revisar** las fotos (borrar o repetir las marcadas) → **Confirmar**.
6. **Enviar y procesar**: la pantalla muestra el progreso real de cada etapa en la PC.
7. **Resultados**: objetos, fotos anotadas, profundidad, vista 3D e informe.
8. **Exportar resultados (ZIP)**: se guarda en `Descargas/HomeIntelligence` del teléfono.

### Consejos de captura

- Recorré la habitación junto a las paredes, apuntando al lado opuesto, con un paso (≈50 cm) entre fotos.
- Mantené siempre una parte de la foto anterior en cuadro y evitá girar más de 35° entre fotos.
- Sumá una foto mostrando el piso y otra mostrando el techo: ayudan a estimar la escala.
- Cargá ancho, largo y alto de la habitación: sin medidas, los tamaños no se informan en metros.

## Estructura

```
android/   Proyecto de Android Studio (abrí esta carpeta en Android Studio)
engine/    Motor Python (hie/), install.bat, Iniciar motor.bat, pruebas
docs/      Arquitectura, licencias, privacidad, pruebas y limitaciones
.github/   Compilación del APK y pruebas automáticas (GitHub Actions)
```

## Compilar el APK

En Android Studio: abrir `android/` → Build → Build APK(s). Por línea de comandos:
`cd android && gradlew.bat assembleDebug` → `android/app/build/outputs/apk/debug/app-debug.apk`.

## Documentación

- [Arquitectura](docs/ARCHITECTURE.md)
- [Licencias de herramientas y modelos](docs/LICENSES.md)
- [Privacidad y datos guardados](docs/PRIVACY.md)
- [Resultados de pruebas](docs/TESTS.md)
- [Auditoría de la reconstrucción 0.1](docs/AUDITORIA_0.1.md)
- [Evaluación 0.2 contra 0.1](docs/EVALUACION_0.2.md)
- [Limitaciones conocidas](docs/LIMITATIONS.md)
