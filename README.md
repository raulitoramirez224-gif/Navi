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

`Navi.apk` instala Navi como app en Android. La app abre la página de Navi
a pantalla completa usando Chrome, así que funcionan el micrófono, la voz y WebGPU.
Descarga directa: https://raulitoramirez224-gif.github.io/Navi/Navi.apk

El código de la app está en `android/`. Para compilarla:
`cd android && gradle assembleRelease` (necesita el SDK de Android en `ANDROID_HOME`).
