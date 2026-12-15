// Motor de Navi: puente JNI entre la app y llama.cpp.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <mutex>
#include <string>
#include <vector>
#include <algorithm>
#include "llama.h"
#include "ggml-backend.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "Navi", __VA_ARGS__)

static llama_model *       g_model = nullptr;
static llama_context *     g_ctx   = nullptr;
static const llama_vocab * g_vocab = nullptr;
static llama_batch_ext *   g_batch = nullptr;
static std::vector<llama_token> g_past;   // tokens que ya están en la memoria del modelo
static std::atomic<bool>   g_stop{false};
static std::mutex          g_mx;

static bool abortar(void *) { return g_stop.load(); }

static void liberar_todo() {
    if (g_batch) { llama_batch_ext_free(g_batch); g_batch = nullptr; }
    if (g_ctx)   { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_vocab = nullptr;
    g_past.clear();
}

// Evalúa tokens a partir de la posición pos0, en trozos de n_batch.
static bool evaluar(const llama_token * t, int n, int pos0) {
    const int nb = (int) llama_n_batch(g_ctx);
    for (int i = 0; i < n; i += nb) {
        const int m = std::min(nb, n - i);
        llama_batch_ext_clear(g_batch);
        for (int j = 0; j < m; j++) {
            const int idx = llama_batch_ext_add_token(g_batch, 0, t[i + j]);
            const llama_pos pos = pos0 + i + j;
            llama_batch_ext_set_pos(g_batch, idx, &pos);
        }
        if (i + m == n) llama_batch_ext_set_output_logits(g_batch, m - 1, true);
        if (llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, g_batch) != 0) return false;
    }
    return true;
}

// Longitud del prefijo UTF-8 completo (para no cortar letras a la mitad).
static size_t utf8_completo(const std::string & s) {
    size_t i = s.size();
    int k = 0;
    while (i > 0 && k < 4) {
        unsigned char c = (unsigned char) s[i - 1];
        if ((c & 0xC0) == 0x80) { i--; k++; continue; }
        int len = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : 4;
        return (k + 1 >= len) ? s.size() : i - 1;
    }
    return s.size();
}

// Genera tokens desde el estado actual y los manda a oyente.trozo(byte[]).
static int producir(JNIEnv * env, jobject oyente, int maxTokens) {
    jclass cls = env->GetObjectClass(oyente);
    jmethodID trozo = env->GetMethodID(cls, "trozo", "([B)V");
    const int n_ctx = (int) llama_n_ctx(g_ctx);
    maxTokens = std::min<int>(maxTokens, n_ctx - (int) g_past.size() - 1);

    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(g_vocab), 64, 1.05f, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string pendiente;
    int generados = 0;
    while (generados < maxTokens && !g_stop) {
        llama_token t = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, t)) break;
        char buf[256];
        int k = llama_token_to_piece(g_vocab, t, buf, sizeof(buf), 0, false);
        if (k > 0) pendiente.append(buf, k);
        size_t listo = utf8_completo(pendiente);
        if (listo > 0) {
            jbyteArray arr = env->NewByteArray((jsize) listo);
            env->SetByteArrayRegion(arr, 0, (jsize) listo, (const jbyte *) pendiente.data());
            env->CallVoidMethod(oyente, trozo, arr);
            env->DeleteLocalRef(arr);
            pendiente.erase(0, listo);
        }
        if (!evaluar(&t, 1, (int) g_past.size())) break;
        g_past.push_back(t);
        generados++;
    }
    llama_sampler_free(smpl);
    return generados;
}

extern "C" {

JNIEXPORT void JNICALL
Java_com_navi_hada_Motor_iniciar(JNIEnv * env, jclass, jstring libDir) {
    const char * dir = env->GetStringUTFChars(libDir, nullptr);
    ggml_backend_load_all_from_path(dir);
    env->ReleaseStringUTFChars(libDir, dir);
    llama_backend_init();
}

JNIEXPORT jboolean JNICALL
Java_com_navi_hada_Motor_cargar(JNIEnv * env, jclass, jstring ruta, jint nCtx, jint nHilos) {
    std::lock_guard<std::mutex> lk(g_mx);
    liberar_todo();
    const char * p = env->GetStringUTFChars(ruta, nullptr);
    llama_model_params mp = llama_model_default_params();
    g_model = llama_model_load_from_file(p, mp);
    env->ReleaseStringUTFChars(ruta, p);
    if (!g_model) { LOG("no se pudo cargar el modelo"); return JNI_FALSE; }
    g_vocab = llama_model_get_vocab(g_model);

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = nCtx;
    cp.n_batch = 256;
    cp.n_threads = nHilos;
    cp.n_threads_batch = nHilos;
    cp.abort_callback = abortar;
    cp.abort_callback_data = nullptr;
    g_ctx = llama_init_from_model(g_model, cp);
    if (!g_ctx) { LOG("no se pudo crear el contexto"); liberar_todo(); return JNI_FALSE; }
    g_batch = llama_batch_ext_init(g_ctx);
    return JNI_TRUE;
}

// Genera la respuesta a un prompt ChatML completo. Llama a oyente.trozo(byte[]) con cada pedazo de texto.
JNIEXPORT jint JNICALL
Java_com_navi_hada_Motor_generar(JNIEnv * env, jclass, jstring jprompt, jint maxTokens, jobject oyente) {
    std::lock_guard<std::mutex> lk(g_mx);
    if (!g_ctx) return -1;
    g_stop = false;

    const char * cs = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt(cs);
    env->ReleaseStringUTFChars(jprompt, cs);

    int n = -llama_tokenize(g_vocab, prompt.c_str(), (int) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> toks(n);
    llama_tokenize(g_vocab, prompt.c_str(), (int) prompt.size(), toks.data(), n, true, true);

    const int n_ctx = (int) llama_n_ctx(g_ctx);
    if (n + 64 >= n_ctx) return -2;

    // Reutiliza lo que el modelo ya tiene en memoria de la charla anterior.
    size_t comun = 0;
    while (comun < g_past.size() && comun < toks.size() && g_past[comun] == toks[comun]) comun++;
    if (comun == toks.size()) comun--;  // hace falta evaluar al menos un token
    llama_memory_t mem = llama_get_memory(g_ctx);
    if (comun < g_past.size() && !llama_memory_seq_rm(mem, 0, (llama_pos) comun, -1)) {
        llama_memory_clear(mem, true);
        comun = 0;
    }
    g_past.assign(toks.begin(), toks.begin() + comun);

    if (!evaluar(toks.data() + comun, (int) (toks.size() - comun), (int) comun)) {
        llama_memory_clear(mem, true);
        g_past.clear();
        return g_stop ? 0 : -3;
    }
    g_past = toks;

    return producir(env, oyente, maxTokens);
}


// Continúa la charla: solo evalúa el texto nuevo (fin de la respuesta anterior + mensaje del usuario).
JNIEXPORT jint JNICALL
Java_com_navi_hada_Motor_continuar(JNIEnv * env, jclass, jstring jdelta, jint maxTokens, jobject oyente) {
    std::lock_guard<std::mutex> lk(g_mx);
    if (!g_ctx || g_past.empty()) return -4;
    g_stop = false;
    const char * cs = env->GetStringUTFChars(jdelta, nullptr);
    std::string delta(cs);
    env->ReleaseStringUTFChars(jdelta, cs);

    int n = -llama_tokenize(g_vocab, delta.c_str(), (int) delta.size(), nullptr, 0, false, true);
    std::vector<llama_token> toks(n);
    llama_tokenize(g_vocab, delta.c_str(), (int) delta.size(), toks.data(), n, false, true);
    if ((int) g_past.size() + n + 64 >= (int) llama_n_ctx(g_ctx)) return -2;  // no cabe: hay que resumir

    if (!evaluar(toks.data(), n, (int) g_past.size())) {
        llama_memory_clear(llama_get_memory(g_ctx), true);
        g_past.clear();
        return g_stop ? -4 : -3;
    }
    g_past.insert(g_past.end(), toks.begin(), toks.end());
    return producir(env, oyente, maxTokens);
}

JNIEXPORT void JNICALL
Java_com_navi_hada_Motor_parar(JNIEnv *, jclass) { g_stop = true; }

JNIEXPORT void JNICALL
Java_com_navi_hada_Motor_liberar(JNIEnv *, jclass) {
    g_stop = true;
    std::lock_guard<std::mutex> lk(g_mx);
    liberar_todo();
}

}
