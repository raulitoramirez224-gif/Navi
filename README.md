# Navi  — asistente de voz con Qwen 3.5 2B

Navi escucha por el micrófono, piensa con **Qwen 3.5 2B** y responde en voz alta.
Todo funciona en tu ordenador, sin conexión.

| Parte | Herramienta |
|-------|-------------|
| Oído (voz → texto) | [faster-whisper](https://github.com/SYSTRAN/faster-whisper) |
| Mente (IA) | Qwen 3.5 2B en [Ollama](https://ollama.com) |
| Voz (texto → voz) | pyttsx3 (voces del sistema) |

## Instalación

1. Instala Ollama desde https://ollama.com y descarga el modelo:
   ```bash
   ollama pull qwen3.5:2b
   ```
   Para **Navi ultra** (más avanzada, PC con 8 GB de RAM o más): `ollama pull qwen3.5:4b`
2. Instala las dependencias de Python (3.9 o superior):
   ```bash
   cd navi   # la carpeta del repositorio
   pip install -r requirements.txt
   ```
   - **Linux:** además `sudo apt install espeak-ng libportaudio2`
   - **Windows / macOS:** no hace falta nada más.

## Uso

```bash
python navi.py              # habla con Navi por el micrófono
python navi.py --texto      # escribe en lugar de hablar
python navi.py --ultra      # Navi ultra (Qwen 3.5 4B)
python navi.py --sin-voz    # Navi responde solo en pantalla
python navi.py --whisper base   # Whisper más ligero (más rápido, menos preciso)
```

Di **"adiós"** o pulsa `Ctrl+C` para salir.

## Cómo funciona

1. Navi mide el ruido de la sala y espera a que hables.
2. Cuando te callas un segundo, Whisper transcribe lo que dijiste.
3. Qwen 3.5 2B genera la respuesta en streaming; cada frase se lee en voz alta
   en cuanto está lista, así Navi empieza a hablar antes de terminar de pensar.
4. Recuerda los últimos 20 mensajes de la conversación.

Para cambiar su personalidad edita `PERSONALIDAD` al principio de `navi.py`.
Si la etiqueta del modelo en Ollama es distinta, usa `--modelo <nombre>`.

## En el celular (Android)

`index.html` es Navi como hada para el navegador. Escucha y habla con la voz
de Chrome, y Qwen 3.5 corre dentro del teléfono (con WebGPU) gracias a transformers.js.

1. Abre la página en **Chrome** para Android.
2. Elige *Navi completa* (Qwen 3.5 2B) o *Navi ligera* (Qwen 3.5 0.8B) y toca **Despertar a Navi**.
3. Da permiso al micrófono y toca el botón verde para hablarle.

La mente se descarga solo la primera vez. Si el teléfono no puede con un modelo,
Navi prueba sola con uno más pequeño.

Para tenerla como app: en Chrome toca ⋮ → **Agregar a la pantalla principal**.
El hada aparece como icono, y Navi se abre a pantalla completa.

Página publicada: https://raulitoramirez224-gif.github.io/Navi/

## App para Android (APK)

`Navi.apk` es Navi como app nativa: todo pasa dentro del teléfono, sin abrir ninguna página web.

| Parte | Cómo lo hace la app |
|-------|---------------------|
| Oído | Reconocimiento de voz de Android |
| Voz | Texto a voz de Android |
| Mente | Qwen 3.5 (GGUF) con [llama.cpp](https://github.com/ggml-org/llama.cpp), en el propio celular |
| Hada | Interfaz guardada dentro de la app |

La primera vez descarga la mente: ligera (Qwen 3.5 0.8B), completa (2B) o **ultra** (4B, para
celulares de gama alta con 8 GB de RAM o más). Con el engrane de arriba puedes cambiar de mente cuando quieras, y la descarga se reanuda si se corta.
También puedes elegir un archivo `.gguf` que ya tengas. Después Navi piensa sin internet.

**Navi artista (dibujos):** es una IA aparte, solo para pintar (el modelo de imágenes Flux, por
[Pollinations](https://pollinations.ai): necesita internet, gratis y sin cuenta). Mientras pinta,
Navi sigue libre para platicar. Úsala de dos formas:
- Di o escribe "Navi, dibuja un gato astronauta" (también "hazme una imagen de…", "pinta…", "crea una foto de…").
- Toca el hada dorada junto al cuadro de texto: escribe qué quieres, elige un estilo (Realista, Anime,
  Acuarela, Pixel art, 3D, Cuento, Óleo) y una forma (cuadrada, vertical u horizontal), y toca *Pintar*.
  El estilo y la forma que elijas también se usan cuando le pides un dibujo con la voz.

Cada obra aparece en la charla con *Otra versión* y *Compartir*; tócala para verla en grande. Se
guarda en la galería, en la carpeta *Navi*. En la versión web, toca la imagen para abrirla y guardarla.

**Solo texto:** en el engrane, activa *Solo texto* y Navi contesta solo por escrito, sin hablar.

**Manos libres (como Jarvis):** toca *Manos libres* y Navi sigue escuchando aunque apagues la
pantalla o uses otras apps (verás una notificación "Navi te escucha"). Di "Navi" y tu pregunta,
por ejemplo "Navi, ¿qué hora es?". Si solo dices "Navi", contesta "Dime" y espera. Después de
responder puedes seguir la charla sin repetir su nombre. Con audífonos con micrófono, el botón del
cable la pone a escucharte o la calla. Mientras habla, la música baja. "Duérmete" apaga el modo.

**Modo conversación:** toca el botón *Modo conversación* y platica sin tocar la pantalla:
tú hablas, Navi contesta y vuelve a escucharte. Si no oye nada tres veces seguidas, se pausa
hasta que la toques. Tocar a Navi mientras piensa o habla la detiene.

Descarga directa: https://raulitoramirez224-gif.github.io/Navi/Navi.apk

Funciona en Android 9 a 15, incluido Android 14.

Requisitos: Android 9 o superior, procesador de 64 bits (arm64).

### Compilar la app

```bash
cd android
gradle assembleRelease            # descarga llama.cpp automáticamente
# o con una copia local:
gradle assembleRelease -PllamaSrc=/ruta/a/llama.cpp
```
Para firmar con la llave de Navi, agrega `-PnaviKeystore=/ruta/navi-firma.jks -PnaviPass=CONTRASEÑA`.
Necesita el SDK de Android (`ANDROID_HOME`) con el NDK 29.0.14206865 y CMake 3.31.6.
