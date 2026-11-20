#include <jni.h>

#ifdef KLIPPERNOTI_LLAMA
#include "llama.h"

#include <asm/hwcap.h>
#include <sys/auxv.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
constexpr int context_size = 1024;
constexpr int batch_size = 128;
constexpr size_t max_prefix_bytes = 64 * 1024 * 1024;

bool supported() {
    constexpr unsigned long required = HWCAP_ASIMDDP | HWCAP_ASIMDHP | HWCAP_FPHP
            | HWCAP_ATOMICS | HWCAP_ASIMDRDM | HWCAP_CRC32;
    return (getauxval(AT_HWCAP) & required) == required;
}

struct Engine {
    std::atomic<bool> cancelled{false};
    Clock::time_point deadline;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch{nullptr, llama_batch_ext_free};
    std::vector<llama_token> prefix_tokens;
    std::vector<uint8_t> prefix_state;

    bool stopped() const { return cancelled.load() || Clock::now() >= deadline; }

    bool load(const std::string & path) {
        if (context) return true;
        static std::once_flag backend;
        std::call_once(backend, [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
        });
        auto params = llama_model_default_params();
        params.n_gpu_layers = 0;
        params.load_mode = LLAMA_LOAD_MODE_MMAP;
        params.use_extra_bufts = false;
        params.progress_callback = [](float, void * data) { return !static_cast<Engine *>(data)->stopped(); };
        params.progress_callback_user_data = this;
        model.reset(llama_model_load_from_file(path.c_str(), params));
        if (!model || stopped()) {
            model.reset();
            return false;
        }

        auto config = llama_context_default_params();
        config.n_ctx = context_size;
        config.n_batch = batch_size;
        config.n_ubatch = 32;
        config.n_threads = 4;
        config.n_threads_batch = 4;
        config.abort_callback = [](void * data) { return static_cast<Engine *>(data)->stopped(); };
        config.abort_callback_data = this;
        context.reset(llama_init_from_model(model.get(), config));
        if (context) batch.reset(llama_batch_ext_init(context.get()));
        if (batch) return true;
        context.reset();
        model.reset();
        return false;
    }

    bool decode(const llama_token * tokens, int count, llama_pos position) {
        for (int offset = 0; offset < count && !stopped();) {
            const int length = std::min(batch_size, count - offset);
            llama_batch_ext_clear(batch.get());
            for (int i = 0; i < length; ++i) {
                const llama_pos current = position + offset + i;
                const int index = llama_batch_ext_add_token(batch.get(), 0, tokens[offset + i]);
                if (index < 0 || !llama_batch_ext_set_pos(batch.get(), index, &current)) return false;
            }
            llama_batch_ext_set_output_logits(batch.get(), length - 1, true);
            if (llama_process(context.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return false;
            offset += length;
        }
        return !stopped();
    }
};

std::string bytes(JNIEnv * env, jbyteArray value) {
    std::string result(env->GetArrayLength(value), '\0');
    env->GetByteArrayRegion(value, 0, result.size(), reinterpret_cast<jbyte *>(result.data()));
    return result;
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text) {
    std::vector<llama_token> tokens(text.size() + 8);
    const int count = llama_tokenize(vocab, text.data(), text.size(), tokens.data(), tokens.size(), false, true);
    if (count <= 0) return {};
    tokens.resize(count);
    return tokens;
}

bool starts_with(const std::vector<llama_token> & tokens, const std::vector<llama_token> & prefix) {
    return !prefix.empty() && prefix.size() < tokens.size()
            && std::equal(prefix.begin(), prefix.end(), tokens.begin());
}

bool prefill(Engine & engine, const llama_vocab * vocab, std::vector<llama_token> & tokens,
             const std::string & fixed_prompt, bool cache_prefix) {
    auto * ctx = engine.context.get();
    llama_memory_clear(llama_get_memory(ctx), false);
    int start = 0;
    if (cache_prefix && starts_with(tokens, engine.prefix_tokens)) {
        if (llama_state_seq_set_data(ctx, engine.prefix_state.data(), engine.prefix_state.size(), 0)
                == engine.prefix_state.size()) {
            start = engine.prefix_tokens.size();
        } else {
            llama_memory_clear(llama_get_memory(ctx), false);
        }
    }
    if (cache_prefix && engine.prefix_state.empty()) {
        auto prefix = tokenize(vocab, fixed_prompt);
        // The tokenizer can merge the final characters of the prefix with the message.
        while (!prefix.empty() && !starts_with(tokens, prefix)) prefix.pop_back();
        if (!prefix.empty()) {
            start = prefix.size();
            if (!engine.decode(tokens.data(), start, 0)) return false;
            size_t size = llama_state_seq_get_size(ctx, 0);
            if (size > 0 && size <= max_prefix_bytes) {
                engine.prefix_state.resize(size);
                if (llama_state_seq_get_data(ctx, engine.prefix_state.data(), size, 0) == size) {
                    engine.prefix_tokens = std::move(prefix);
                } else {
                    engine.prefix_state.clear();
                }
            }
        }
    }
    return engine.decode(tokens.data() + start, tokens.size() - start, start);
}

std::string generate(Engine & engine, const std::string & path, const std::string & prefix,
                     const std::string & suffix, const std::string & grammar, bool cache_prefix,
                     int max_tokens, long timeout_ms) {
    engine.deadline = Clock::now() + std::chrono::milliseconds(timeout_ms);
    if (engine.stopped() || !engine.load(path)) return {};
    const auto * vocab = llama_model_get_vocab(engine.model.get());
    auto tokens = tokenize(vocab, prefix + suffix);
    if (tokens.empty() || tokens.size() + max_tokens > context_size) return {};

    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!grammar.empty()) {
        auto * constraint = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (constraint == nullptr) return {};
        llama_sampler_chain_add(sampler.get(), constraint);
    }
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
    if (!prefill(engine, vocab, tokens, prefix, cache_prefix)) return {};

    std::string output;
    for (int i = 0; i <= max_tokens && !engine.stopped(); ++i) {
        auto * ctx = engine.context.get();
        llama_token token = llama_sampler_sample(sampler.get(), ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) return output;
        if (i == max_tokens) return grammar.empty() ? output + "…" : std::string{};
        char piece[128];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length <= 0) break;
        output.append(piece, length);
        if (!engine.decode(&token, 1, tokens.size() + i)) break;
    }
    return {};
}
}  // namespace
#endif

extern "C" JNIEXPORT jboolean JNICALL
Java_com_equationl_klippernoti_QqLlama_nativeSupported(JNIEnv *, jclass) {
#ifdef KLIPPERNOTI_LLAMA
    return supported();
#else
    return JNI_FALSE;
#endif
}

#ifdef KLIPPERNOTI_LLAMA
extern "C" JNIEXPORT jlong JNICALL
Java_com_equationl_klippernoti_QqLlama_nativeCreate(JNIEnv *, jclass) {
    return reinterpret_cast<jlong>(new (std::nothrow) Engine());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_equationl_klippernoti_QqLlama_nativeGenerate(JNIEnv * env, jclass, jlong handle,
        jbyteArray path, jbyteArray prefix, jbyteArray suffix, jbyteArray grammar,
        jboolean cache_prefix, jint max_tokens, jint timeout_ms) {
    try {
        auto output = generate(*reinterpret_cast<Engine *>(handle), bytes(env, path), bytes(env, prefix),
                bytes(env, suffix), bytes(env, grammar), cache_prefix, max_tokens, timeout_ms);
        if (output.empty()) return nullptr;
        jbyteArray result = env->NewByteArray(output.size());
        if (result != nullptr) env->SetByteArrayRegion(result, 0, output.size(),
                reinterpret_cast<const jbyte *>(output.data()));
        return result;
    } catch (const std::exception &) {
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_equationl_klippernoti_QqLlama_nativeCancel(JNIEnv *, jclass, jlong handle) {
    reinterpret_cast<Engine *>(handle)->cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_equationl_klippernoti_QqLlama_nativeDestroy(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}
#endif
