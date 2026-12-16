package com.navi.hada;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Navi nativa: la interfaz del hada está dentro de la app (assets/index.html) y todo
 * lo demás lo hace Android: escuchar (SpeechRecognizer), hablar (TextToSpeech)
 * y pensar (Qwen 3.5 con llama.cpp, en el propio teléfono).
 */
public class MainActivity extends Activity {

    // Posibles orígenes de cada modelo GGUF; se prueba uno tras otro.
    private static final String[][] MODELOS_LIGERA = {
        {"https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf"},
        {"https://huggingface.co/lmstudio-community/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf"},
        {"https://huggingface.co/bartowski/Qwen_Qwen3.5-0.8B-GGUF/resolve/main/Qwen_Qwen3.5-0.8B-Q4_K_M.gguf"},
    };
    private static final String[][] MODELOS_COMPLETA = {
        {"https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf"},
        {"https://huggingface.co/lmstudio-community/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf"},
        {"https://huggingface.co/bartowski/Qwen_Qwen3.5-2B-GGUF/resolve/main/Qwen_Qwen3.5-2B-Q4_K_M.gguf"},
    };
    private static final String[][] MODELOS_ULTRA = {
        {"https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf"},
        {"https://huggingface.co/lmstudio-community/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf"},
        {"https://huggingface.co/bartowski/Qwen_Qwen3.5-4B-GGUF/resolve/main/Qwen_Qwen3.5-4B-Q4_K_M.gguf"},
    };
    // Espacio aproximado que necesita cada mente (MB), con margen.
    private static long mbNecesarios(String cual) {
        return "ultra".equals(cual) ? 3000 : "completa".equals(cual) ? 1500 : 700;
    }
    private static final String[] MENTES = {"ligera", "completa", "ultra"};
    private static final int PEDIR_MIC = 1, PEDIR_ARCHIVO = 2, PEDIR_VOZ = 3;

    private WebView web;
    private SharedPreferences prefs;
    private final ExecutorService hiloMente = Executors.newSingleThreadExecutor();
    private final ExecutorService hiloDescarga = Executors.newSingleThreadExecutor();
    private final ExecutorService hiloImagen = Executors.newSingleThreadExecutor();
    private volatile boolean mente_lista = false;

    private TextToSpeech tts;
    private boolean ttsListo = false;
    private SpeechRecognizer oido;
    private volatile boolean enSegundoPlano = false;
    private AudioManager audio;
    private AudioFocusRequest foco;
    private int frasesPendientes = 0;
    private final Object candadoVoz = new Object();
    private static final int PEDIR_MANOS_LIBRES = 4;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#1A0F2E"));
        getWindow().setNavigationBarColor(Color.parseColor("#1A0F2E"));
        prefs = getSharedPreferences("navi", MODE_PRIVATE);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#1A0F2E"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebChromeClient(new WebChromeClient());
        // Que el hada siga pensando aunque la app quede detrás de otras (modo manos libres).
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        web.addJavascriptInterface(new Puente(), "NaviNativo");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);

        audio = getSystemService(AudioManager.class);
        AudioAttributes atributosVoz = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        // Mientras Navi habla, la música de otras apps baja el volumen.
        foco = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(atributosVoz).build();

        NaviServicio.aviso = new NaviServicio.Aviso() {
            @Override public void boton() { evento("boton", null); }
            @Override public void detenido() { evento("manosLibres", obj("activo", false)); }
        };

        tts = new TextToSpeech(this, estado -> {
            if (estado != TextToSpeech.SUCCESS) return;
            tts.setAudioAttributes(atributosVoz);
            Locale[] idiomas = {new Locale("es", "MX"), new Locale("es", "US"), new Locale("es", "ES"), new Locale("es")};
            for (Locale l : idiomas) {
                int r = tts.setLanguage(l);
                if (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED) break;
            }
            tts.setPitch(1.15f);
            tts.setSpeechRate(0.95f);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { evento("hablaInicio", null); }
                @Override public void onDone(String id) { fraseTermino(); evento("hablaFin", null); }
                @Override public void onError(String id) { fraseTermino(); evento("hablaFin", null); }
                @Override public void onStop(String id, boolean interrumpido) { fraseTermino(); }
            });
            ttsListo = true;
        });

        hiloMente.execute(() -> {
            // La mente piensa con menos prioridad que la pantalla, para que el hada no se trabe.
            // Los hilos de cálculo de llama.cpp se crean desde aquí y heredan esta prioridad.
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            Motor.iniciar(getApplicationInfo().nativeLibraryDir);
        });
    }

    private void fraseTermino() {
        synchronized (candadoVoz) {
            if (frasesPendientes > 0) frasesPendientes--;
            if (frasesPendientes == 0) audio.abandonAudioFocusRequest(foco);
        }
    }

    // ---------------------------------------------------------------- imágenes
    // Las imágenes se crean en internet con Pollinations (gratis, sin cuenta) y se guardan en la galería.
    private void crearImagen(String pedidoJson) {
        final String id, descripcion;
        final int ancho, alto;
        try {
            JSONObject p = new JSONObject(pedidoJson);
            id = p.getString("id");
            descripcion = p.getString("prompt");
            ancho = p.optInt("w", 1024);
            alto = p.optInt("h", 1024);
        } catch (Exception e) {
            return;
        }
        hiloImagen.execute(() -> {
            String ultimo = "";
            for (int intento = 0; intento < 3; intento++) {
                try {
                    String url = "https://image.pollinations.ai/prompt/"
                        + java.net.URLEncoder.encode(descripcion, "UTF-8").replace("+", "%20")
                        + "?width=" + ancho + "&height=" + alto + "&nologo=true&enhance=true&model=flux&seed=" + (int) (Math.random() * 1e9);
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(120000);
                    c.setRequestProperty("User-Agent", "Navi-Android");
                    int codigo = c.getResponseCode();
                    if (codigo == 429) { c.disconnect(); ultimo = "muchas imágenes seguidas"; Thread.sleep(16000); continue; }
                    String tipo = c.getContentType();
                    if (codigo != 200 || tipo == null || !tipo.startsWith("image/")) {
                        c.disconnect(); ultimo = "HTTP " + codigo; Thread.sleep(3000); continue;
                    }
                    java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                    try (InputStream in = c.getInputStream()) {
                        byte[] b = new byte[1 << 15]; int n;
                        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                    }
                    byte[] datos = buf.toByteArray();
                    Uri guardada = guardarEnGaleria(datos, tipo);
                    String b64 = android.util.Base64.encodeToString(datos, android.util.Base64.NO_WRAP);
                    evento("imagen", obj("id", id, "src", "data:" + tipo + ";base64," + b64,
                        "guardada", guardada != null, "uri", guardada == null ? "" : guardada.toString()));
                    return;
                } catch (java.net.UnknownHostException e) {
                    evento("imagenError", obj("id", id, "msg", "Para pintar necesito internet."));
                    return;
                } catch (Exception e) {
                    ultimo = e.getMessage() == null ? e.toString() : e.getMessage();
                }
            }
            evento("imagenError", obj("id", id, "msg", "No pude pintarlo ahora. Inténtalo en un momento.", "detalle", ultimo));
        });
    }

    /** Guarda en Imágenes/Navi. Devuelve su dirección para compartirla, o null. */
    private Uri guardarEnGaleria(byte[] datos, String tipo) {
        String ext = tipo.contains("png") ? ".png" : tipo.contains("webp") ? ".webp" : ".jpg";
        String nombre = "navi-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date()) + ext;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, nombre);
                v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, tipo);
                v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Navi");
                Uri u = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (u == null) return null;
                try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(datos); }
                return u;
            }
            return null; // Android 9: sin galería compartida
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- manos libres
    private void manosLibres(boolean si) {
        if (!si) { NaviServicio.detener(this); return; }
        java.util.List<String> faltan = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            faltan.add(Manifest.permission.RECORD_AUDIO);
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            faltan.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!faltan.isEmpty()) { requestPermissions(faltan.toArray(new String[0]), PEDIR_MANOS_LIBRES); return; }
        try {
            NaviServicio.iniciar(this);
            evento("manosLibres", obj("activo", true));
        } catch (Exception e) {
            evento("manosLibres", obj("activo", false, "msg", "Android no dejó activar el modo manos libres."));
        }
    }

    @Override protected void onStart() { super.onStart(); enSegundoPlano = false; }
    @Override protected void onStop() { super.onStop(); enSegundoPlano = true; }
    @Override public void onBackPressed() { moveTaskToBack(true); } // atrás no cierra a Navi

    // ---------------------------------------------------------------- eventos hacia el hada
    private void evento(String tipo, JSONObject datos) {
        try {
            JSONObject o = datos != null ? datos : new JSONObject();
            o.put("tipo", tipo);
            final String js = "window.naviEvento && window.naviEvento(" + o + ")";
            runOnUiThread(() -> web.evaluateJavascript(js, null));
        } catch (Exception ignored) {}
    }

    private static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]); } catch (Exception ignored) {}
        return o;
    }

    // ---------------------------------------------------------------- mente
    private void cargarMente(File f) {
        Motor.parar();
        mente_lista = false;
        hiloMente.execute(() -> {
            evento("cargando", null);
            int nucleos = Runtime.getRuntime().availableProcessors();
            int hilos = nucleos >= 8 ? 4 : Math.max(2, nucleos / 2);
            mente_lista = Motor.cargar(f.getAbsolutePath(), 4096, hilos);
            if (mente_lista) {
                prefs.edit().putString("modelo", f.getAbsolutePath()).apply();
                evento("lista", obj("modelo", f.getName()));
            } else {
                evento("error", obj("msg", "No pude abrir la mente de Navi. Puede que al teléfono le falte memoria; prueba con una mente más pequeña."));
            }
        });
    }

    private void descargar(String cual) {
        final String[][] urls = "ultra".equals(cual) ? MODELOS_ULTRA : "completa".equals(cual) ? MODELOS_COMPLETA : MODELOS_LIGERA;
        final File destino = new File(getFilesDir(), "navi-" + cual + ".gguf");
        if (destino.exists() && esGguf(destino)) { cargarMente(destino); return; }
        long libreMb = getFilesDir().getUsableSpace() / (1024 * 1024);
        if (libreMb < mbNecesarios(cual)) {
            evento("error", obj("msg", "No hay espacio suficiente. Esta mente necesita unos " + mbNecesarios(cual)
                + " MB libres y tu celular tiene " + libreMb + " MB."));
            return;
        }
        runOnUiThread(() -> getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
        hiloDescarga.execute(() -> {
            String ultimoError = "";
            for (String[] u : urls) {
                File parcial = new File(getFilesDir(), "navi-" + cual + "-" + Integer.toHexString(u[0].hashCode()) + ".part");
                try {
                    int r = bajar(u[0], parcial);
                    if (r == 404 || r == 401 || r == 403) { ultimoError = "HTTP " + r; continue; }
                    if (!esGguf(parcial)) { parcial.delete(); ultimoError = "archivo no válido"; continue; }
                    if (destino.exists()) destino.delete();
                    if (!parcial.renameTo(destino)) throw new Exception("no se pudo guardar");
                    runOnUiThread(() -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
                    cargarMente(destino);
                    return;
                } catch (Exception e) {
                    ultimoError = e.getMessage() == null ? e.toString() : e.getMessage();
                    runOnUiThread(() -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
                    evento("error", obj("msg", "Se cortó la descarga. Toca otra vez para continuar donde se quedó.", "detalle", ultimoError));
                    return;
                }
            }
            runOnUiThread(() -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            evento("error", obj("msg", "No encontré la mente de Navi para descargar. Puedes elegir un archivo .gguf que ya tengas.", "detalle", ultimoError));
        });
    }

    /** Descarga con reanudación. Devuelve el código HTTP si no se encontró, o 200 si terminó. */
    private int bajar(String url, File parcial) throws Exception {
        long ya = parcial.exists() ? parcial.length() : 0;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "Navi-Android");
        if (ya > 0) c.setRequestProperty("Range", "bytes=" + ya + "-");
        int codigo = c.getResponseCode();
        if (codigo == 404 || codigo == 401 || codigo == 403) { c.disconnect(); return codigo; }
        if (codigo == 416) { c.disconnect(); return 200; } // ya estaba completo
        boolean anexar = codigo == 206;
        if (!anexar) ya = 0;
        if (codigo != 200 && codigo != 206) throw new Exception("HTTP " + codigo);
        long total = c.getContentLengthLong();
        if (total > 0) total += ya;
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(parcial, anexar)) {
            byte[] buf = new byte[1 << 16];
            long hecho = ya, ultimo = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                hecho += n;
                long ahora = System.currentTimeMillis();
                if (ahora - ultimo > 300) {
                    ultimo = ahora;
                    evento("progreso", obj("hecho", hecho, "total", total));
                }
            }
        } finally {
            c.disconnect();
        }
        return 200;
    }

    private static boolean esGguf(File f) {
        if (f.length() < 1024) return false;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] m = new byte[4];
            return in.read(m) == 4 && m[0] == 'G' && m[1] == 'G' && m[2] == 'U' && m[3] == 'F';
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PEDIR_VOZ) {
            ArrayList<String> l = (res == RESULT_OK && data != null) ? data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) : null;
            if (l != null && !l.isEmpty() && !l.get(0).isEmpty()) evento("oido", obj("texto", l.get(0)));
            else evento("oidoError", obj("silencio", res == RESULT_OK, "codigo", -1, "msg", ""));
            return;
        }
        if (req != PEDIR_ARCHIVO) return;
        if (res != RESULT_OK || data == null || data.getData() == null) { evento("error", obj("msg", "No elegiste ningún archivo.")); return; }
        final Uri uri = data.getData();
        final File destino = new File(getFilesDir(), "navi-propia.gguf");
        hiloDescarga.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(destino)) {
                byte[] buf = new byte[1 << 16];
                long hecho = 0, ultimo = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    hecho += n;
                    if (System.currentTimeMillis() - ultimo > 300) {
                        ultimo = System.currentTimeMillis();
                        evento("progreso", obj("hecho", hecho, "total", -1));
                    }
                }
            } catch (Exception e) {
                evento("error", obj("msg", "No pude copiar ese archivo."));
                return;
            }
            if (!esGguf(destino)) { destino.delete(); evento("error", obj("msg", "Ese archivo no es un modelo .gguf.")); return; }
            cargarMente(destino);
        });
    }

    // ---------------------------------------------------------------- oído
    // Primero intenta escuchar dentro de la app. Si el reconocedor del teléfono
    // falla (no hay paquete de idioma, servicio ocupado o roto), usa la ventanita
    // de voz de Google, que funciona en casi todos los Android.
    private boolean usarVentana = false;
    private boolean reintentado = false;
    private volatile boolean escuchaCancelada = false;

    private Intent intentoVoz() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-MX");
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra("android.speech.extra.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 1500L);
        i.putExtra("android.speech.extra.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 1500L);
        i.putExtra("android.speech.extra.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", 2000L);
        return i;
    }

    private void tirarOido() {
        if (oido != null) { try { oido.cancel(); oido.destroy(); } catch (Exception ignored) {} oido = null; }
    }

    private void abrirVentanaVoz() {
        if (enSegundoPlano) {
            // Android no deja abrir ventanas desde segundo plano: se reintenta con el reconocedor.
            usarVentana = false;
            evento("oidoError", obj("silencio", false, "codigo", -2, "msg", ""));
            return;
        }
        Intent i = intentoVoz();
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Háblale a Navi");
        try {
            startActivityForResult(i, PEDIR_VOZ);
            evento("escuchando", null);
        } catch (Exception e) {
            evento("oidoError", obj("msg", "No encontré reconocimiento de voz. Instala o actualiza la app de Google y vuelve a intentar."));
        }
    }

    private static String mensajeError(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "Necesito permiso para usar el micrófono.";
            case SpeechRecognizer.ERROR_AUDIO: return "No pude usar el micrófono. ¿Otra app lo está usando?";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Para entenderte necesito internet. Revisa tu conexión.";
            default: return "No pude escucharte (error " + e + "). Toca a Navi para intentar otra vez.";
        }
    }

    private void escuchar() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, PEDIR_MIC);
            return;
        }
        if (tts != null) tts.stop();
        escuchaCancelada = false;
        if (usarVentana || !SpeechRecognizer.isRecognitionAvailable(this)) { abrirVentanaVoz(); return; }
        if (oido == null) {
            oido = SpeechRecognizer.createSpeechRecognizer(this);
            oido.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) { evento("escuchando", null); }
                @Override public void onBeginningOfSpeech() { evento("teOigo", null); }
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int t, Bundle p) {}
                @Override public void onError(int e) {
                    if (escuchaCancelada) return;
                    boolean silencio = e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
                    if (silencio) { reintentado = false; evento("oidoError", obj("silencio", true, "codigo", e, "msg", "")); return; }
                    // Cualquier otro error deja al reconocedor en mal estado: se crea uno nuevo.
                    tirarOido();
                    if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || e == SpeechRecognizer.ERROR_AUDIO
                            || e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                        evento("oidoError", obj("silencio", false, "codigo", e, "msg", mensajeError(e)));
                        return;
                    }
                    if (!reintentado) {
                        // Ocupado o fallo pasajero: un intento más con un reconocedor nuevo.
                        reintentado = true;
                        web.postDelayed(MainActivity.this::escuchar, 400);
                        return;
                    }
                    // Sigue fallando (sin idioma, servicio roto...): usa la ventana de Google.
                    reintentado = false;
                    usarVentana = true;
                    abrirVentanaVoz();
                }
                @Override public void onPartialResults(Bundle r) {
                    ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (l != null && !l.isEmpty() && !l.get(0).isEmpty()) evento("parcial", obj("texto", l.get(0)));
                }
                @Override public void onResults(Bundle r) {
                    reintentado = false;
                    if (escuchaCancelada) return;
                    ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    evento("oido", obj("texto", l != null && !l.isEmpty() ? l.get(0) : ""));
                }
            });
        }
        Intent i = intentoVoz();
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        try {
            oido.cancel();
            oido.startListening(i);
        } catch (Exception ex) {
            tirarOido();
            usarVentana = true;
            abrirVentanaVoz();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req == PEDIR_MANOS_LIBRES) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) manosLibres(true);
            else evento("manosLibres", obj("activo", false, "msg", "Necesito permiso para usar el micrófono."));
            return;
        }
        if (req != PEDIR_MIC) return;
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) escuchar();
        else evento("oidoError", obj("msg", "Necesito permiso para usar el micrófono."));
    }

    // ---------------------------------------------------------------- puente con el JavaScript del hada
    private class Puente {
        @JavascriptInterface public String estado() {
            String m = prefs.getString("modelo", null);
            boolean guardada = m != null && new File(m).exists();
            JSONObject o = obj("guardada", guardada, "lista", mente_lista,
                "actual", m == null ? "" : new File(m).getName().replace("navi-", "").replace(".gguf", ""));
            try {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
                o.put("ramGB", Math.round(mi.totalMem / 1e9));
                org.json.JSONArray d = new org.json.JSONArray();
                for (String c : MENTES) if (new File(getFilesDir(), "navi-" + c + ".gguf").exists()) d.put(c);
                o.put("descargadas", d);
            } catch (Exception ignored) {}
            return o.toString();
        }
        @JavascriptInterface public void despertarGuardada() {
            String m = prefs.getString("modelo", null);
            if (m != null && new File(m).exists()) cargarMente(new File(m));
        }
        @JavascriptInterface public void descargar(String cual) { MainActivity.this.descargar(cual); }
        @JavascriptInterface public void elegirArchivo() {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PEDIR_ARCHIVO);
        }
        @JavascriptInterface public void escuchar() { runOnUiThread(MainActivity.this::escuchar); }
        @JavascriptInterface public void dejarDeEscuchar() { runOnUiThread(() -> { if (oido != null) oido.stopListening(); }); }
        @JavascriptInterface public void decir(String texto) { decirCon(texto, 1.15f); }
        @JavascriptInterface public void decirComo(String texto, float tono) { decirCon(texto, tono); }
        private void decirCon(String texto, float tono) {
            if (!ttsListo) { evento("hablaFin", null); return; }
            tts.setPitch(tono);
            synchronized (candadoVoz) {
                if (frasesPendientes++ == 0) audio.requestAudioFocus(foco);
            }
            tts.speak(texto, TextToSpeech.QUEUE_ADD, null, "n" + System.nanoTime());
        }
        @JavascriptInterface public void callar() {
            if (tts != null) tts.stop();
            synchronized (candadoVoz) { frasesPendientes = 0; audio.abandonAudioFocusRequest(foco); }
        }
        @JavascriptInterface public void manosLibres(boolean si) { runOnUiThread(() -> MainActivity.this.manosLibres(si)); }
        @JavascriptInterface public boolean manosLibresActivo() { return NaviServicio.activo; }
        @JavascriptInterface public void preguntar(String prompt, boolean soloNuevo) {
            hiloMente.execute(() -> {
                Motor.Oyente o = texto -> evento("trozo", obj("t", new String(texto, StandardCharsets.UTF_8)));
                int r = soloNuevo ? Motor.continuar(prompt, 250, o) : Motor.generar(prompt, 250, o);
                evento("fin", r < 0 ? obj("error", r) : null);
            });
        }
        @JavascriptInterface public void parar() { Motor.parar(); }
        @JavascriptInterface public void crearImagen(String pedido) { MainActivity.this.crearImagen(pedido); }
        @JavascriptInterface public void compartir(String uri) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND).setType("image/*")
                        .putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Compartir dibujo"));
                } catch (Exception ignored) {}
            });
        }
        @JavascriptInterface public void cancelarEscucha() {
            escuchaCancelada = true;
            runOnUiThread(() -> { if (oido != null) oido.cancel(); });
        }
    }

    @Override
    protected void onDestroy() {
        NaviServicio.aviso = null;
        NaviServicio.detener(this);
        Motor.parar();
        tirarOido();
        if (tts != null) tts.shutdown();
        hiloMente.execute(Motor::liberar);
        hiloMente.shutdown();
        super.onDestroy();
    }
}
