// In-process llama.cpp bridge for AstrLocal.
//
// The whole engine lives in the app process (no helper binary, no local socket), so the
// JVM only pays for one native library that it loads itself. Each loaded model is an
// opaque handle; a single global mutex serialises decoding because a llama_context is
// not re-entrant.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#define LOG_TAG "AstrlLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::atomic<float> g_load_progress{-1.0f};
std::once_flag g_backend_once;

bool on_load_progress(float progress, void * /*user_data*/) {
    g_load_progress.store(progress, std::memory_order_relaxed);
    return true;
}

void on_log(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    if (text == nullptr) return;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: LOGE("%s", text); break;
        case GGML_LOG_LEVEL_WARN:  LOGW("%s", text); break;
        case GGML_LOG_LEVEL_DEBUG: break;
        default:                   LOGI("%s", text); break;
    }
}

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::string tmpl;
    /** Tokens currently materialised in the KV cache, in order (seq 0). */
    std::vector<llama_token> kv;
    std::mutex mu;
    std::atomic<bool> stop{false};
    int n_ctx = 0;
    int n_batch = 256;
};

std::string to_std(JNIEnv * env, jstring value) {
    if (value == nullptr) return {};
    const char * chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars != nullptr ? std::string(chars) : std::string();
    if (chars != nullptr) env->ReleaseStringUTFChars(value, chars);
    return out;
}

/** Length of the prefix of `s` that ends on a UTF-8 code point boundary. */
size_t utf8_complete_prefix(const std::string & s) {
    const size_t n = s.size();
    size_t i = n;
    while (i > 0 && (static_cast<unsigned char>(s[i - 1]) & 0xC0) == 0x80) --i;
    if (i == 0) return n;                       // only continuation bytes: leave it alone
    const auto lead = static_cast<unsigned char>(s[i - 1]);
    size_t need = 1;
    if ((lead & 0xE0) == 0xC0)      need = 2;
    else if ((lead & 0xF0) == 0xE0) need = 3;
    else if ((lead & 0xF8) == 0xF0) need = 4;
    else return n;                              // invalid lead byte, pass through
    return (n - (i - 1) >= need) ? n : i - 1;
}

/** UTF-8 -> Java string with proper surrogate pairs (NewStringUTF only takes modified UTF-8). */
jstring utf8_to_jstring(JNIEnv * env, const char * data, size_t len) {
    std::vector<jchar> out;
    out.reserve(len);
    size_t i = 0;
    while (i < len) {
        const auto c = static_cast<unsigned char>(data[i]);
        uint32_t cp = 0;
        size_t extra = 0;
        if (c < 0x80) { cp = c; }
        else if ((c & 0xE0) == 0xC0) { cp = c & 0x1Fu; extra = 1; }
        else if ((c & 0xF0) == 0xE0) { cp = c & 0x0Fu; extra = 2; }
        else if ((c & 0xF8) == 0xF0) { cp = c & 0x07u; extra = 3; }
        else { ++i; continue; }

        if (i + extra >= len) break;             // truncated tail, caller keeps the remainder
        bool ok = true;
        for (size_t k = 1; k <= extra; ++k) {
            const unsigned char cc = static_cast<unsigned char>(data[i + k]);
            if ((cc & 0xC0) != 0x80) { ok = false; break; }
            cp = (cp << 6) | (cc & 0x3Fu);
        }
        i += extra + 1;
        if (!ok || cp > 0x10FFFF) {
            out.push_back(static_cast<jchar>(0xFFFD));
            continue;
        }
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            out.push_back(static_cast<jchar>(cp));
        }
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

int32_t render_template(const std::string & tmpl,
                        const std::vector<std::string> & roles,
                        const std::vector<std::string> & contents,
                        bool add_assistant,
                        std::string & out) {
    std::vector<llama_chat_message> msgs;
    msgs.reserve(roles.size());
    for (size_t i = 0; i < roles.size(); ++i) {
        const char * content = i < contents.size() ? contents[i].c_str() : "";
        msgs.push_back(llama_chat_message{roles[i].c_str(), content});
    }

    const int32_t needed = llama_chat_apply_template(
            tmpl.c_str(), msgs.data(), msgs.size(), add_assistant, nullptr, 0);
    if (needed <= 0) return needed;

    out.resize(static_cast<size_t>(needed));
    const int32_t written = llama_chat_apply_template(
            tmpl.c_str(), msgs.data(), msgs.size(), add_assistant, out.data(),
            static_cast<int32_t>(out.size()));
    if (written <= 0) return written;
    out.resize(static_cast<size_t>(std::min<int32_t>(written, needed)));
    return written;
}

/** ChatML as a last resort when the GGUF carries no usable template. */
void render_chatml(const std::vector<std::string> & roles,
                   const std::vector<std::string> & contents,
                   std::string & out) {
    out.clear();
    for (size_t i = 0; i < roles.size(); ++i) {
        out += "<|im_start|>" + roles[i] + "\n";
        out += (i < contents.size() ? contents[i] : std::string());
        out += "<|im_end|>\n";
    }
    out += "<|im_start|>assistant\n";
}

bool tokenize_prompt(const llama_vocab * vocab,
                     const std::string & text,
                     bool add_special,
                     std::vector<llama_token> & out) {
    if (text.empty()) return false;
    const int32_t query = llama_tokenize(vocab, text.c_str(),
                                         static_cast<int32_t>(text.size()),
                                         nullptr, 0, add_special, true);
    if (query == 0) return false;
    const int32_t needed = query < 0 ? -query : query;
    out.resize(static_cast<size_t>(needed));
    const int32_t got = llama_tokenize(vocab, text.c_str(),
                                       static_cast<int32_t>(text.size()),
                                       out.data(), static_cast<int32_t>(out.size()),
                                       add_special, true);
    if (got < 0) { out.clear(); return false; }
    out.resize(static_cast<size_t>(got));
    return !out.empty();
}

Engine * as_engine(jlong handle) {
    return reinterpret_cast<Engine *>(static_cast<intptr_t>(handle));
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeVersion(JNIEnv * env, jobject /*thiz*/) {
    std::call_once(g_backend_once, []() {
        llama_log_set(on_log, nullptr);
        llama_backend_init();
    });
    return env->NewStringUTF(llama_version());
}

JNIEXPORT jint JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeGgmlCpuCount(JNIEnv * /*env*/, jobject /*thiz*/) {
    const size_t count = ggml_backend_dev_count();
    jint cpus = 0;
    for (size_t i = 0; i < count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev != nullptr && ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_CPU) ++cpus;
    }
    return cpus > 0 ? cpus : 1;
}

JNIEXPORT jfloat JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeLoadProgress(JNIEnv * /*env*/, jobject /*thiz*/) {
    return g_load_progress.load(std::memory_order_relaxed);
}

JNIEXPORT jlong JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeLoadModel(JNIEnv * env, jobject /*thiz*/,
                                                       jstring path, jint n_ctx, jint n_threads,
                                                       jint n_batch) {
    std::call_once(g_backend_once, []() {
        llama_log_set(on_log, nullptr);
        llama_backend_init();
    });

    const std::string file = to_std(env, path);
    if (file.empty()) return 0;

    g_load_progress.store(0.0f, std::memory_order_relaxed);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;  // CPU only: no GPU backend is linked into this build
    // Map the weights instead of private-copying them: on a phone the kernel can then
    // reclaim clean pages under pressure instead of LMK-killing the whole app.
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.progress_callback = on_load_progress;
    mparams.progress_callback_user_data = nullptr;

    const auto started = std::chrono::steady_clock::now();
    llama_model * model = llama_model_load_from_file(file.c_str(), mparams);
    g_load_progress.store(1.0f, std::memory_order_relaxed);

    if (model == nullptr) {
        LOGE("failed to load model: %s", file.c_str());
        return 0;
    }
    const auto load_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();
    LOGI("model loaded in %lld ms: %s", static_cast<long long>(load_ms), file.c_str());

    const uint32_t batch = static_cast<uint32_t>(n_batch > 0 ? n_batch : 256);
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(n_ctx > 0 ? n_ctx : 2048);
    cparams.n_batch = batch;
    cparams.n_ubatch = std::min<uint32_t>(batch, 512);
    cparams.n_seq_max = 1;
    cparams.n_threads = n_threads > 0 ? n_threads : 4;
    cparams.n_threads_batch = n_threads > 0 ? n_threads : 4;
    cparams.no_perf = false;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        LOGE("failed to create context (n_ctx=%u)", cparams.n_ctx);
        llama_model_free(model);
        return 0;
    }

    auto * engine = new Engine();
    engine->model = model;
    engine->ctx = ctx;
    engine->vocab = llama_model_get_vocab(model);
    engine->n_ctx = static_cast<int>(llama_n_ctx(ctx));
    engine->n_batch = static_cast<int>(batch);

    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl != nullptr) engine->tmpl = tmpl;

    LOGI("context ready: n_ctx=%d n_batch=%d threads=%d template=%s",
         engine->n_ctx, engine->n_batch, cparams.n_threads,
         engine->tmpl.empty() ? "<builtin chatml>" : "from gguf");

    return static_cast<jlong>(reinterpret_cast<intptr_t>(engine));
}

JNIEXPORT void JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeFreeModel(JNIEnv * /*env*/, jobject /*thiz*/,
                                                        jlong handle) {
    Engine * engine = as_engine(handle);
    if (engine == nullptr) return;
    {
        std::lock_guard<std::mutex> lock(engine->mu);
        engine->stop.store(true, std::memory_order_relaxed);
        engine->kv.clear();
        if (engine->ctx != nullptr) llama_free(engine->ctx);
        if (engine->model != nullptr) llama_model_free(engine->model);
        engine->ctx = nullptr;
        engine->model = nullptr;
    }
    delete engine;
}

JNIEXPORT void JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeStop(JNIEnv * /*env*/, jobject /*thiz*/,
                                                   jlong handle) {
    Engine * engine = as_engine(handle);
    if (engine != nullptr) engine->stop.store(true, std::memory_order_relaxed);
}

JNIEXPORT jstring JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeInfo(JNIEnv * env, jobject /*thiz*/,
                                                   jlong handle) {
    Engine * engine = as_engine(handle);
    if (engine == nullptr || engine->ctx == nullptr) return env->NewStringUTF("0|0|");

    char desc[512];
    desc[0] = '\0';
    if (engine->model != nullptr) llama_model_desc(engine->model, desc, sizeof(desc));

    const std::string info = std::to_string(llama_n_ctx(engine->ctx)) + "|" +
                             std::to_string(llama_vocab_n_tokens(engine->vocab)) + "|" + desc;
    return env->NewStringUTF(info.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_astrlocal_ai_core_engine_Llama_nativeGenerate(JNIEnv * env, jobject /*thiz*/,
                                                       jlong handle, jobjectArray roles,
                                                       jobjectArray contents, jint max_tokens,
                                                       jfloat temperature, jfloat top_p,
                                                       jint top_k, jfloat repeat_penalty,
                                                       jint seed, jobject callback) {
    Engine * engine = as_engine(handle);
    if (engine == nullptr || engine->ctx == nullptr || engine->vocab == nullptr) {
        return env->NewStringUTF("");
    }

    std::vector<std::string> roles_v;
    std::vector<std::string> contents_v;
    const jsize n_msgs = roles != nullptr ? env->GetArrayLength(roles) : 0;
    roles_v.reserve(static_cast<size_t>(n_msgs));
    contents_v.reserve(static_cast<size_t>(n_msgs));
    for (jsize i = 0; i < n_msgs; ++i) {
        auto jr = static_cast<jstring>(env->GetObjectArrayElement(roles, i));
        auto jc = static_cast<jstring>(contents != nullptr ? env->GetObjectArrayElement(contents, i) : nullptr);
        roles_v.push_back(to_std(env, jr));
        contents_v.push_back(to_std(env, jc));
        if (jr != nullptr) env->DeleteLocalRef(jr);
        if (jc != nullptr) env->DeleteLocalRef(jc);
    }

    jclass cb_class = callback != nullptr ? env->GetObjectClass(callback) : nullptr;
    jmethodID cb_method = cb_class != nullptr
            ? env->GetMethodID(cb_class, "onToken", "(Ljava/lang/String;)Z")
            : nullptr;

    std::lock_guard<std::mutex> lock(engine->mu);
    engine->stop.store(false, std::memory_order_relaxed);

    // 1. prompt text ---------------------------------------------------------
    std::string prompt;
    if (engine->tmpl.empty() ||
        render_template(engine->tmpl, roles_v, contents_v, true, prompt) <= 0) {
        render_chatml(roles_v, contents_v, prompt);
    }

    std::vector<llama_token> tokens;
    if (!tokenize_prompt(engine->vocab, prompt, true, tokens)) {
        LOGE("tokenize failed (%zu chars)", prompt.size());
        return env->NewStringUTF("");
    }

    // 2. keep the prompt inside the context window ---------------------------
    const int n_ctx = engine->n_ctx > 0
            ? engine->n_ctx
            : static_cast<int>(llama_n_ctx(engine->ctx));
    int reserve = std::max<int>(64, max_tokens);
    int budget = n_ctx - reserve;
    if (budget < n_ctx / 2) budget = n_ctx / 2;
    if (static_cast<int>(tokens.size()) > budget && budget > 0) {
        const size_t drop = tokens.size() - static_cast<size_t>(budget);
        tokens.erase(tokens.begin(), tokens.begin() + static_cast<long>(drop));
        engine->kv.clear();
        llama_memory_clear(llama_get_memory(engine->ctx), true);
        LOGW("prompt trimmed by %zu tokens to fit ctx %d", drop, n_ctx);
    }

    // 3. reuse the KV prefix from the previous turn --------------------------
    size_t common = 0;
    while (common < engine->kv.size() && common < tokens.size() &&
           engine->kv[common] == tokens[common]) {
        ++common;
    }
    // The last token has to go through llama_decode() so we get fresh logits.
    if (common >= tokens.size() && common > 0) --common;

    if (common > 0) {
        llama_memory_seq_rm(llama_get_memory(engine->ctx), 0,
                            static_cast<llama_pos>(common), -1);
        engine->kv.resize(common);
    } else {
        llama_memory_clear(llama_get_memory(engine->ctx), true);
        engine->kv.clear();
    }

    const int batch = engine->n_batch > 0 ? engine->n_batch : 256;
    for (size_t i = common; i < tokens.size(); i += static_cast<size_t>(batch)) {
        const int n = static_cast<int>(
                std::min(static_cast<size_t>(batch), tokens.size() - i));
        llama_batch b = llama_batch_get_one(tokens.data() + i, n);
        if (llama_decode(engine->ctx, b) != 0) {
            LOGE("llama_decode failed while ingesting prompt (offset %zu, n=%d)", i, n);
            return env->NewStringUTF("");
        }
    }
    engine->kv = tokens;

    // 4. sampler chain -------------------------------------------------------
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    llama_sampler * smpl = llama_sampler_chain_init(sparams);

    const int n_vocab = llama_vocab_n_tokens(engine->vocab);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
            n_vocab, 64, repeat_penalty > 0.0f ? repeat_penalty : 1.0f, 0.0f, 0.0f));
    if (top_k > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(top_k));
    if (top_p > 0.0f && top_p < 1.0f) llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    if (temperature > 0.0f) llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(static_cast<uint32_t>(seed)));

    // 5. decode loop ---------------------------------------------------------
    std::string streamed;   // everything already handed to Kotlin
    std::string pending;    // bytes not yet a complete UTF-8 sequence
    int produced = 0;
    bool aborted = false;

    for (int i = 0; i < max_tokens; ++i) {
        if (engine->stop.load(std::memory_order_relaxed)) { aborted = true; break; }
        if (static_cast<int>(engine->kv.size()) >= n_ctx - 1) {
            LOGW("context exhausted at %zu tokens", engine->kv.size());
            break;
        }

        llama_token id = llama_sampler_sample(smpl, engine->ctx, -1);
        if (id < 0) break;
        if (llama_vocab_is_eog(engine->vocab, id)) break;

        char piece[512];
        const int piece_len = llama_token_to_piece(engine->vocab, id, piece,
                                                   sizeof(piece), 0, false);
        if (piece_len > 0) {
            pending.append(piece, static_cast<size_t>(piece_len));
            const size_t safe = utf8_complete_prefix(pending);
            if (safe > 0) {
                const std::string chunk = pending.substr(0, safe);
                pending.erase(0, safe);

                jstring decoded = utf8_to_jstring(env, chunk.data(), chunk.size());
                streamed += chunk;

                bool keep_going = true;
                if (callback != nullptr && cb_method != nullptr) {
                    const jboolean result = env->CallBooleanMethod(callback, cb_method, decoded);
                    if (env->ExceptionCheck()) {
                        env->ExceptionDescribe();
                        env->ExceptionClear();
                    } else {
                        keep_going = result != JNI_FALSE;
                    }
                }
                env->DeleteLocalRef(decoded);
                if (!keep_going) { aborted = true; break; }
            }
        }

        llama_batch b = llama_batch_get_one(&id, 1);
        if (llama_decode(engine->ctx, b) != 0) {
            LOGE("llama_decode failed while generating (token %d)", produced);
            break;
        }
        engine->kv.push_back(id);
        ++produced;
    }

    llama_sampler_free(smpl);

    if (!pending.empty()) {
        // Flush a dangling partial sequence so nothing silently disappears.
        if (cb_method != nullptr) {
            jstring decoded = utf8_to_jstring(env, pending.data(), pending.size());
            env->CallBooleanMethod(callback, cb_method, decoded);
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(decoded);
        }
        streamed += pending;
    }

    LOGI("generated %d tokens (aborted=%d, %.1f chars)", produced, aborted ? 1 : 0,
         static_cast<double>(streamed.size()));

    return utf8_to_jstring(env, streamed.data(), streamed.size());
}

}  // extern "C"
