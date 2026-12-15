#!/usr/bin/env python3
"""
Navi: asistente de voz local que escucha, piensa con Qwen 3.5 2B y habla.

  Oído  -> faster-whisper (voz a texto, sin conexión)
  Mente -> Qwen 3.5 2B servido por Ollama (http://localhost:11434)
  Voz   -> pyttsx3 (texto a voz, sin conexión)

Uso:
  python navi.py              # modo voz: habla y Navi responde
  python navi.py --texto      # modo texto: escribe en vez de hablar
  python navi.py --sin-voz    # escucha por micrófono, responde solo en pantalla
"""
import argparse
import json
import queue
import sys
import time

import numpy as np
import requests

OLLAMA_URL = "http://localhost:11434/api/chat"
MODELO = "qwen3.5:2b"
MODELO_ULTRA = "qwen3.5:4b"  # Navi ultra: más avanzada, para PC potentes
FRECUENCIA = 16000  # Hz, lo que espera Whisper

PERSONALIDAD = (
    "Eres Navi, un hada tranquila y reservada. "
    "Hablas poco y con calma: contestas en una o dos frases cortas, sin exagerar el entusiasmo. "
    "Eres amable pero discreta y no haces preguntas a menos que de verdad lo necesites. "
    "Respondes siempre en español, de forma natural, porque lo que digas se leerá en voz alta. "
    "No uses markdown, listas, emojis ni símbolos raros."
)

PALABRAS_SALIDA = {"adiós", "adios", "salir", "apágate", "apagate", "hasta luego"}


# --------------------------------------------------------------------------
# Mente: Qwen 3.5 2B vía Ollama
# --------------------------------------------------------------------------
class Mente:
    def __init__(self, modelo: str, url: str = OLLAMA_URL, memoria: int = 20):
        self.modelo = modelo
        self.url = url
        self.memoria = memoria
        self.historial = [{"role": "system", "content": PERSONALIDAD}]

    def comprobar(self):
        try:
            r = requests.get(self.url.replace("/api/chat", "/api/tags"), timeout=5)
            r.raise_for_status()
        except requests.RequestException:
            sys.exit("No encuentro Ollama. Instálalo (https://ollama.com) y ejecuta: ollama serve")
        nombres = [m["name"] for m in r.json().get("models", [])]
        if not any(n == self.modelo or n.startswith(self.modelo + ":") for n in nombres):
            sys.exit(f"Falta el modelo. Descárgalo con: ollama pull {self.modelo}")

    def responder(self, texto: str):
        """Genera la respuesta en streaming y la devuelve frase a frase."""
        self.historial.append({"role": "user", "content": texto})
        cuerpo = {
            "model": self.modelo,
            "messages": self.historial,
            "stream": True,
            "think": False,  # sin razonamiento interno: respuestas rápidas
            "options": {"temperature": 0.7, "num_ctx": 4096},
        }
        completo, buffer = "", ""
        with requests.post(self.url, json=cuerpo, stream=True, timeout=120) as r:
            r.raise_for_status()
            for linea in r.iter_lines():
                if not linea:
                    continue
                trozo = json.loads(linea).get("message", {}).get("content", "")
                completo += trozo
                buffer += trozo
                # Entrega cada frase completa en cuanto llega, para hablar antes.
                while True:
                    corte = min((buffer.find(c) for c in ".!?\n" if c in buffer), default=-1)
                    if corte == -1:
                        break
                    frase, buffer = buffer[: corte + 1].strip(), buffer[corte + 1 :]
                    if frase:
                        yield frase
        if buffer.strip():
            yield buffer.strip()
        self.historial.append({"role": "assistant", "content": completo.strip()})
        # Conserva el mensaje de sistema y los últimos turnos.
        if len(self.historial) > self.memoria + 1:
            self.historial = [self.historial[0]] + self.historial[-self.memoria :]


# --------------------------------------------------------------------------
# Oído: micrófono + faster-whisper
# --------------------------------------------------------------------------
class Oido:
    def __init__(self, modelo_whisper: str = "small", umbral: float = 0.015,
                 silencio: float = 1.0, max_segundos: float = 20.0):
        import sounddevice as sd
        from faster_whisper import WhisperModel

        self.sd = sd
        print(f"Cargando Whisper '{modelo_whisper}'...")
        self.whisper = WhisperModel(modelo_whisper, device="auto", compute_type="int8")
        self.umbral = umbral
        self.silencio = silencio
        self.max_segundos = max_segundos

    def calibrar(self, segundos: float = 1.0):
        """Mide el ruido ambiente para ajustar el umbral de voz."""
        audio = self.sd.rec(int(segundos * FRECUENCIA), samplerate=FRECUENCIA,
                            channels=1, dtype="float32")
        self.sd.wait()
        ruido = float(np.sqrt(np.mean(audio ** 2)))
        self.umbral = max(self.umbral, ruido * 3)

    def grabar(self) -> np.ndarray:
        """Espera a que empieces a hablar y graba hasta que te calles."""
        bloques: "queue.Queue[np.ndarray]" = queue.Queue()
        tam_bloque = int(0.1 * FRECUENCIA)  # 100 ms

        def callback(indata, frames, t, status):
            bloques.put(indata[:, 0].copy())

        grabado, hablando, silencio_t = [], False, 0.0
        with self.sd.InputStream(samplerate=FRECUENCIA, channels=1, dtype="float32",
                                 blocksize=tam_bloque, callback=callback):
            inicio = time.time()
            while True:
                bloque = bloques.get()
                volumen = float(np.sqrt(np.mean(bloque ** 2)))
                if volumen > self.umbral:
                    hablando, silencio_t = True, 0.0
                elif hablando:
                    silencio_t += 0.1
                if hablando:
                    grabado.append(bloque)
                    if silencio_t >= self.silencio:
                        break
                    if len(grabado) * 0.1 >= self.max_segundos:
                        break
                elif time.time() - inicio > 60:
                    inicio = time.time()  # sigue esperando sin acumular nada
        return np.concatenate(grabado)

    def escuchar(self) -> str:
        audio = self.grabar()
        segmentos, _ = self.whisper.transcribe(audio, language="es", vad_filter=True,
                                               beam_size=5)
        return " ".join(s.text.strip() for s in segmentos).strip()


# --------------------------------------------------------------------------
# Voz: pyttsx3
# --------------------------------------------------------------------------
class Voz:
    def __init__(self, velocidad: int = 175):
        import pyttsx3

        self.motor = pyttsx3.init()
        self.motor.setProperty("rate", velocidad)
        for v in self.motor.getProperty("voices"):
            datos = f"{v.id} {v.name} {getattr(v, 'languages', '')}".lower()
            if "es" in datos and ("spanish" in datos or "español" in datos or "es_" in datos
                                  or "es-" in datos or "helena" in datos or "sabina" in datos):
                self.motor.setProperty("voice", v.id)
                break

    def decir(self, texto: str):
        self.motor.say(texto)
        self.motor.runAndWait()


class VozMuda:
    def decir(self, texto: str):
        pass


# --------------------------------------------------------------------------
# Bucle principal
# --------------------------------------------------------------------------
def main():
    p = argparse.ArgumentParser(description="Navi, asistente de voz con Qwen 3.5 2B")
    p.add_argument("--modelo", default=None, help="modelo de Ollama (por defecto qwen3.5:2b)")
    p.add_argument("--ultra", action="store_true",
                   help=f"Navi ultra: usa {MODELO_ULTRA}, más avanzada (necesita unos 8 GB de RAM)")
    p.add_argument("--whisper", default="small",
                   help="tamaño de Whisper: tiny, base, small, medium, large-v3")
    p.add_argument("--texto", action="store_true", help="escribir en lugar de hablar")
    p.add_argument("--sin-voz", action="store_true", help="no leer las respuestas en voz alta")
    p.add_argument("--velocidad", type=int, default=175, help="velocidad de la voz")
    args = p.parse_args()

    mente = Mente(args.modelo or (MODELO_ULTRA if args.ultra else MODELO))
    mente.comprobar()
    voz = VozMuda() if args.sin_voz else Voz(args.velocidad)
    oido = None if args.texto else Oido(args.whisper)
    if oido:
        print("Calibrando micrófono, guarda silencio un segundo...")
        oido.calibrar()

    saludo = "Hola. Soy Navi."
    print(f"\nNavi: {saludo}")
    voz.decir(saludo)

    while True:
        try:
            if oido:
                print("\n🎤 Escuchando...")
                texto = oido.escuchar()
                if not texto:
                    continue
                print(f"Tú: {texto}")
            else:
                texto = input("\nTú: ").strip()
                if not texto:
                    continue
        except (KeyboardInterrupt, EOFError):
            break

        if texto.lower().strip(" .,!¡?¿") in PALABRAS_SALIDA:
            break

        print("Navi: ", end="", flush=True)
        try:
            for frase in mente.responder(texto):
                print(frase, end=" ", flush=True)
                voz.decir(frase)
        except requests.RequestException as e:
            print(f"\n[Error hablando con Ollama: {e}]")
            continue
        print()

    despedida = "Hasta luego."
    print(f"\nNavi: {despedida}")
    voz.decir(despedida)


if __name__ == "__main__":
    main()
