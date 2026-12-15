package com.navi.hada;

/** Puente con llama.cpp (código nativo en src/main/cpp/navi.cpp). */
public final class Motor {
    static { System.loadLibrary("navi"); }

    public interface Oyente { void trozo(byte[] texto); }

    public static native void iniciar(String carpetaLibs);
    public static native boolean cargar(String rutaModelo, int nCtx, int nHilos);
    public static native int generar(String prompt, int maxTokens, Oyente oyente);
    /** Igual que generar, pero solo con el texto nuevo; devuelve un número negativo si hay que empezar de cero. */
    public static native int continuar(String textoNuevo, int maxTokens, Oyente oyente);
    public static native void parar();
    public static native void liberar();

    private Motor() {}
}
