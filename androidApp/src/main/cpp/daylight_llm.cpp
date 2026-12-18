// JNI bridge for the on-device Flash model (Daylight Local). Talks to llama.cpp's C API only.
// Strings cross as UTF-8 byte arrays: JNI's "modified UTF-8" would mangle emoji in prompts and replies.
// Nothing here logs prompts, grammars or replies; only sizes and timings.
#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

namespace {

constexpr const char *TAG = "DaylightLLM";

// Status codes shared with LlamaBridge.kt.
constexpr int ST_OK = 0;
constexpr int ST_LIMIT = 1;      // prompt too long for the window, or the reply ran out of room
constexpr int ST_GRAMMAR = 2;    // the grammar did not parse
constexpr int ST_FAILED = 3;     // tokenize / decode failed
constexpr int ST_CANCELLED = 4;  // the sink asked to stop, or abort was requested

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    int n_ctx = 0;
};

std::once_flag g_init;
std::atomic<bool> g_abort{false};

void log_to_logcat(ggml_log_level level, const char *text, void *) {
    // CONT continues the previous line (load-progress dots): not worth a logcat line of its own.
    if (level == GGML_LOG_LEVEL_CONT) return;
    if (level >= GGML_LOG_LEVEL_WARN)
        __android_log_write(level >= GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, TAG, text);
}

bool abort_requested(void *) { return g_abort.load(); }

std::string bytes(JNIEnv *env, jbyteArray array) {
    if (!array) return {};
    jsize n = env->GetArrayLength(array);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte *>(out.data()));
    return out;
}

int tokenize(const llama_vocab *vocab, const std::string &text, std::vector<llama_token> &out) {
    // add_special = false, parse_special = true: the rendered ChatML carries its own special tokens.
    int n = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), nullptr, 0, false, true);
    if (n == 0) { out.clear(); return 0; }
    if (n == INT32_MIN) return -1;
    if (n < 0) n = -n;
    out.resize(static_cast<size_t>(n));
    int m = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), out.data(), n, false, true);
    if (m < 0) return -1;
    out.resize(static_cast<size_t>(m));
    return m;
}

std::string piece(const llama_vocab *vocab, llama_token token) {
    std::string out(64, '\0');
    int n = llama_token_to_piece(vocab, token, out.data(), static_cast<int32_t>(out.size()), 0, true);
    if (n < 0) {
        out.resize(static_cast<size_t>(-n));
        n = llama_token_to_piece(vocab, token, out.data(), static_cast<int32_t>(out.size()), 0, true);
    }
    out.resize(n > 0 ? static_cast<size_t>(n) : 0);
    return out;
}

double seconds(std::chrono::steady_clock::time_point from, std::chrono::steady_clock::time_point to) {
    return std::chrono::duration<double>(to - from).count();
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_parvg_daylight_local_LlamaBridge_nativeInit(JNIEnv *env, jclass, jstring libDir) {
    const char *dir = env->GetStringUTFChars(libDir, nullptr);
    std::string path = dir ? dir : "";
    if (dir) env->ReleaseStringUTFChars(libDir, dir);
    std::call_once(g_init, [&] {
        llama_log_set(log_to_logcat, nullptr);
        // The CPU backend is a separate .so per feature level: ggml picks the best one for this CPU.
        ggml_backend_load_all_from_path(path.c_str());
        llama_backend_init();
        for (size_t i = 0; i < ggml_backend_dev_count(); i++)
            __android_log_print(ANDROID_LOG_INFO, TAG, "device %zu: %s", i, ggml_backend_dev_name(ggml_backend_dev_get(i)));
    });
}

JNIEXPORT jlong JNICALL
Java_com_parvg_daylight_local_LlamaBridge_nativeLoad(JNIEnv *env, jclass, jstring modelPath, jint nCtx, jint nThreads,
                                                     jboolean repack) {
    const char *p = env->GetStringUTFChars(modelPath, nullptr);
    std::string path = p ? p : "";
    if (p) env->ReleaseStringUTFChars(modelPath, p);
    auto t0 = std::chrono::steady_clock::now();

    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;   // CPU backend, as in the smoke test
    // Weights stay file-backed (mmap): clean pages the OS can drop under pressure. Repacking copies the weights
    // that have a faster CPU layout into anonymous memory, trading RAM for speed.
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    mp.use_extra_bufts = repack == JNI_TRUE;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return 0;

    auto cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx);
    cp.n_batch = static_cast<uint32_t>(nCtx);
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    cp.abort_callback = abort_requested;
    cp.abort_callback_data = nullptr;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }
    auto *engine = new Engine();
    engine->model = model;
    engine->ctx = ctx;
    engine->vocab = llama_model_get_vocab(model);
    engine->n_ctx = static_cast<int>(llama_n_ctx(ctx));
    __android_log_print(ANDROID_LOG_INFO, TAG, "loaded in %.2fs, n_ctx %d, threads %d, repack %d",
                        seconds(t0, std::chrono::steady_clock::now()), engine->n_ctx, nThreads, repack == JNI_TRUE);
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT void JNICALL
Java_com_parvg_daylight_local_LlamaBridge_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (!engine) return;
    if (engine->ctx) llama_free(engine->ctx);
    if (engine->model) llama_model_free(engine->model);
    delete engine;
}

JNIEXPORT void JNICALL
Java_com_parvg_daylight_local_LlamaBridge_nativeAbort(JNIEnv *, jclass) {
    g_abort.store(true);
}

JNIEXPORT jint JNICALL
Java_com_parvg_daylight_local_LlamaBridge_nativeCount(JNIEnv *env, jclass, jlong handle, jbyteArray prompt) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (!engine) return -1;
    std::vector<llama_token> ids;
    return tokenize(engine->vocab, bytes(env, prompt), ids);
}

JNIEXPORT jint JNICALL
Java_com_parvg_daylight_local_LlamaBridge_nativeGenerate(JNIEnv *env, jclass, jlong handle, jbyteArray promptBytes,
                                                         jbyteArray grammarBytes, jint nPredict, jobject sink) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (!engine) return ST_FAILED;
    g_abort.store(false);
    jclass sinkClass = env->GetObjectClass(sink);
    jmethodID onPiece = env->GetMethodID(sinkClass, "onPiece", "([B)Z");
    if (!onPiece) return ST_FAILED;

    const std::string prompt = bytes(env, promptBytes);
    const std::string grammar = bytes(env, grammarBytes);
    std::vector<llama_token> ids;
    int n = tokenize(engine->vocab, prompt, ids);
    if (n < 1) return ST_FAILED;
    if (n >= engine->n_ctx) return ST_LIMIT;
    int budget = engine->n_ctx - n;
    if (nPredict > 0 && nPredict < budget) budget = nPredict;

    llama_sampler *chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (!grammar.empty()) {
        llama_sampler *g = llama_sampler_init_grammar(engine->vocab, grammar.c_str(), "root");
        if (!g) {
            llama_sampler_free(chain);
            return ST_GRAMMAR;
        }
        llama_sampler_chain_add(chain, g);
    }
    llama_sampler_chain_add(chain, llama_sampler_init_greedy());  // temperature 0 / top_k 1

    // Every request starts from an empty window: no state carries over between requests.
    llama_memory_clear(llama_get_memory(engine->ctx), true);
    auto t0 = std::chrono::steady_clock::now();
    int status = ST_LIMIT;  // unless the model finishes before the budget runs out
    int generated = 0;
    if (llama_decode(engine->ctx, llama_batch_get_one(ids.data(), n)) != 0) {
        status = g_abort.load() ? ST_CANCELLED : ST_FAILED;
    } else {
        auto t1 = std::chrono::steady_clock::now();
        for (; generated < budget; generated++) {
            if (g_abort.load()) { status = ST_CANCELLED; break; }
            llama_token token = llama_sampler_sample(chain, engine->ctx, -1);
            if (llama_vocab_is_eog(engine->vocab, token)) { status = ST_OK; break; }
            std::string text = piece(engine->vocab, token);
            if (text == "<|im_end|>") { status = ST_OK; break; }
            if (!text.empty()) {
                jbyteArray out = env->NewByteArray(static_cast<jsize>(text.size()));
                env->SetByteArrayRegion(out, 0, static_cast<jsize>(text.size()),
                                        reinterpret_cast<const jbyte *>(text.data()));
                jboolean keepGoing = env->CallBooleanMethod(sink, onPiece, out);
                env->DeleteLocalRef(out);
                if (env->ExceptionCheck() || !keepGoing) { status = ST_CANCELLED; break; }
            }
            if (llama_decode(engine->ctx, llama_batch_get_one(&token, 1)) != 0) {
                status = g_abort.load() ? ST_CANCELLED : ST_FAILED;
                break;
            }
        }
        auto t2 = std::chrono::steady_clock::now();
        double pre = seconds(t0, t1), dec = seconds(t1, t2);
        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "prompt %d tok in %.2fs (%.0f tok/s), reply %d tok in %.2fs (%.1f tok/s), status %d",
                            n, pre, pre > 0 ? n / pre : 0.0, generated, dec, dec > 0 ? generated / dec : 0.0, status);
    }
    llama_sampler_free(chain);
    env->DeleteLocalRef(sinkClass);
    return status;
}

}  // extern "C"
