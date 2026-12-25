// JNI bridge between LlamaEngine.kt and llama.cpp.
//
// Text crosses the border as UTF-8 byte arrays, because JNI strings cannot carry emoji safely.
// Every function runs on the engine's own thread, except stop(), which only sets a flag.

#include <sys/resource.h>

#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <climits>
#include <cstdint>
#include <fstream>
#include <map>
#include <memory>
#include <mutex>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>

#include <nlohmann/json.hpp>

#include "chat.h"
#include "common.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "gguf.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"
#include "sampling.h"

using json = nlohmann::ordered_json;

namespace {

constexpr const char * TAG = "localmind-llama";
constexpr int64_t UPDATE_INTERVAL_US = 200'000;

std::mutex  g_error_mutex;
std::string g_last_error;

void on_log(ggml_log_level level, const char * text, void *) {
    static thread_local ggml_log_level previous = GGML_LOG_LEVEL_INFO;
    if (level == GGML_LOG_LEVEL_CONT) level = previous;
    previous = level;
    if (level == GGML_LOG_LEVEL_ERROR) {
        std::lock_guard<std::mutex> lock(g_error_mutex);
        g_last_error += text;
    }
    if (level >= GGML_LOG_LEVEL_WARN) {
        __android_log_write(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, TAG, text);
    }
}

void clear_error() {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    g_last_error.clear();
}

// The first thing llama.cpp logged as an error, which is the cause of the others, or the fallback.
std::string error_or(const std::string & fallback) {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    const std::string line = g_last_error.substr(0, g_last_error.find('\n'));
    return line.empty() ? fallback : line;
}

std::string to_string(JNIEnv * env, jbyteArray array) {
    std::string text(env->GetArrayLength(array), '\0');
    env->GetByteArrayRegion(array, 0, (jsize) text.size(), reinterpret_cast<jbyte *>(text.data()));
    return text;
}

jbyteArray to_bytes(JNIEnv * env, const std::string & text) {
    jbyteArray array = env->NewByteArray((jsize) text.size());
    if (array) env->SetByteArrayRegion(array, 0, (jsize) text.size(), reinterpret_cast<const jbyte *>(text.data()));
    return array;
}

// Runs body and turns C++ exceptions into a Java EngineException.
template <typename T, typename F>
T guarded(JNIEnv * env, T on_error, F && body) {
    try {
        return body();
    } catch (const std::exception & e) {
        if (!env->ExceptionCheck()) {
            jclass type = env->FindClass("com/localmind/engine/llamacpp/NativeException");
            jmethodID init = env->GetMethodID(type, "<init>", "([B)V");
            env->Throw((jthrowable) env->NewObject(type, init, to_bytes(env, e.what())));
        }
        return on_error;
    }
}

struct java_exception_pending : std::runtime_error {
    java_exception_pending() : std::runtime_error("Java exception") {}
};

// An image or a piece of sound inside a prompt. It takes `positions` places there, but may need more memory than that.
struct media_piece {
    size_t                   start;
    size_t                   positions;
    size_t                   tokens;
    const mtmd_input_chunk * chunk;
};

// How a model can be told how much to think.
struct thinking_support {
    std::vector<std::string> levels;  // for the app: off, minimal, low, medium, high, max
    std::vector<std::string> efforts; // what the chat template knows itself
    bool can_be_none    = false;      // the template has an effort for not thinking
    bool can_be_limited = false;      // there are no efforts, but thinking can be cut short
};

// Some models, such as Qwen3.5, keep a running state that cannot go back to an earlier place. A copy of it can.
struct snapshot {
    size_t               tokens = 0;
    std::vector<uint8_t> state;
};

struct engine {
    llama_model *             model = nullptr;
    llama_context *           ctx   = nullptr;
    mtmd_context *            media = nullptr; // set when the model came with a vision or audio part
    common_chat_templates_ptr templates;
    thinking_support          thinking;
    ggml_threadpool_t         pool  = nullptr;
    ggml_threadpool_t         batch_pool = nullptr;
    decltype(&ggml_threadpool_free) pool_free = nullptr;
    // What the context has already processed, one entry per position. Media have made-up negative numbers.
    llama_tokens              in_memory;
    std::vector<media_piece>  media_in_memory; // without their chunks, which belong to the prompt
    bool                      goes_back = true; // the memory can forget what came last
    bool                      half_done = false; // the last work was broken off, so the memory may hold more than in_memory says
    std::string               backend = "CPU";
    std::vector<snapshot>     snapshots; // the oldest first; only when it cannot go back
    bool                      guess_ahead = false; // allowed, and the memory of this model can go back
    std::atomic<bool>         stop{false};

    ~engine() {
        if (ctx) llama_detach_threadpool(ctx);
        if (pool) pool_free(pool);
        if (batch_pool) pool_free(batch_pool);
        templates.reset();
        mtmd_free(media);
        llama_free(ctx);
        llama_model_free(model);
    }
};

size_t memory_used(size_t positions, const std::vector<media_piece> & media) {
    for (const auto & m : media) positions += m.tokens - std::min(m.tokens, m.positions);
    return positions;
}

size_t memory_used(const engine & e) { return memory_used(e.in_memory.size(), e.media_in_memory); }

engine & from_handle(jlong handle) { return *reinterpret_cast<engine *>(handle); }

// Without pools of its own, ggml would start and end its threads for every single token.
void attach_threadpools(engine & e, int threads, int batch_threads) {
    ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!cpu) return;
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(cpu);
    auto create = (decltype(&ggml_threadpool_new)) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new");
    e.pool_free = (decltype(&ggml_threadpool_free)) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free");
    if (!create || !e.pool_free) return;
    ggml_threadpool_params params = ggml_threadpool_params_default(threads);
    e.pool = create(&params);
    if (batch_threads != threads) {
        ggml_threadpool_params batch_params = ggml_threadpool_params_default(batch_threads);
        batch_params.paused = true; // llama.cpp wakes the pool it needs
        e.batch_pool = create(&batch_params);
    }
    if (e.pool) llama_attach_threadpool(e.ctx, e.pool, e.batch_pool);
}

// ---- Prompt ----

struct prompt_input {
    llama_tokens             cells; // one entry per position, like engine::in_memory
    std::vector<media_piece> media;
    mtmd::input_chunks_ptr   chunks; // owns what `media` points to

    size_t memory() const { return memory_used(cells.size(), media); }
};

// Stands for one position of a media file in the list of tokens, so that prompts can be compared.
llama_token media_cell(const std::string & id, size_t chunk, size_t position) {
    const size_t hash = std::hash<std::string>{}(id + '#' + std::to_string(chunk) + '#' + std::to_string(position));
    return -2 - (llama_token) (hash % 1'000'000'000);
}

using bitmap_cache = std::map<std::string, mtmd::bitmap>;

const mtmd_bitmap * load_bitmap(const engine & e, bitmap_cache & cache, const std::string & path) {
    auto found = cache.find(path);
    if (found == cache.end()) {
        auto loaded = mtmd_helper_bitmap_init_from_file(e.media, path.c_str(), false, mtmd_helper_init_opt_default());
        if (loaded.video_ctx) mtmd_helper_video_free(loaded.video_ctx);
        if (!loaded.bitmap) throw std::runtime_error("An attached file could not be read");
        mtmd_bitmap_set_id(loaded.bitmap, path.c_str());
        found = cache.emplace(path, mtmd::bitmap(loaded.bitmap)).first;
    }
    return found->second.ptr.get();
}

prompt_input tokenize(const engine & e, const common_chat_prompt & prompt, const std::string & marker,
                      const std::vector<std::string> & files, bitmap_cache & bitmaps) {
    const llama_vocab * vocab = llama_model_get_vocab(e.model);
    prompt_input result;
    if (files.empty()) {
        if (llama_vocab_get_add_bos(vocab)) result.cells.push_back(llama_vocab_bos(vocab));
        for (const auto & part : prompt.parts) {
            // Control tokens typed by the user stay plain text.
            const auto piece = common_tokenize(vocab, part.text, false, !part.is_input());
            result.cells.insert(result.cells.end(), piece.begin(), piece.end());
        }
        return result;
    }

    // Cut the prompt at the places where the files belong.
    struct segment { std::string text; bool typed; bool media; };
    std::vector<segment> segments;
    for (const auto & part : prompt.parts) {
        size_t start = 0;
        for (size_t at; (at = part.text.find(marker, start)) != std::string::npos; start = at + marker.size()) {
            if (at > start) segments.push_back({part.text.substr(start, at - start), part.is_input(), false});
            segments.push_back({"", false, true});
        }
        if (start < part.text.size()) segments.push_back({part.text.substr(start), part.is_input(), false});
    }
    if ((size_t) std::count_if(segments.begin(), segments.end(), [](const auto & x) { return x.media; }) != files.size()) {
        throw std::runtime_error("The chat template of this model does not take attachments");
    }
    std::vector<mtmd_input_text> texts(segments.size());
    std::vector<mtmd_input_part> parts(segments.size());
    std::vector<const mtmd_input_part *> pointers(segments.size());
    size_t next_file = 0;
    for (size_t i = 0; i < segments.size(); i++) {
        if (segments[i].media) {
            parts[i] = {nullptr, load_bitmap(e, bitmaps, files[next_file++])};
        } else {
            texts[i] = {segments[i].text.data(), segments[i].text.size(), false, !segments[i].typed};
            parts[i] = {&texts[i], nullptr};
        }
        pointers[i] = &parts[i];
    }
    result.chunks.reset(mtmd_input_chunks_init());
    clear_error();
    if (mtmd_tokenize_from_parts(e.media, result.chunks.get(), pointers.data(), pointers.size(), true) != 0) {
        throw std::runtime_error(error_or("An attached file could not be prepared for the model"));
    }

    for (size_t i = 0; i < mtmd_input_chunks_size(result.chunks.get()); i++) {
        const mtmd_input_chunk * chunk = mtmd_input_chunks_get(result.chunks.get(), i);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t count = 0;
            const llama_token * tokens = mtmd_input_chunk_get_tokens_text(chunk, &count);
            result.cells.insert(result.cells.end(), tokens, tokens + count);
        } else {
            const auto positions = (size_t) mtmd_input_chunk_get_n_pos(chunk);
            const char * id = mtmd_input_chunk_get_id(chunk);
            result.media.push_back({result.cells.size(), positions, mtmd_input_chunk_get_n_tokens(chunk), chunk});
            for (size_t p = 0; p < positions; p++) result.cells.push_back(media_cell(id ? id : "", i, p));
        }
    }
    return result;
}

bool ends_inside_character(const std::string & text) {
    const size_t size = text.size();
    for (size_t back = 1; back <= std::min<size_t>(4, size); back++) {
        const auto byte = (unsigned char) text[size - back];
        if ((byte & 0xC0) == 0x80) continue; // continuation byte, look further back
        const size_t length = byte >= 0xF0 ? 4 : byte >= 0xE0 ? 3 : byte >= 0xC0 ? 2 : 1;
        return length > back;
    }
    return false;
}

// Whether the text ends with the beginning of a stop string, so that the next token may complete it.
bool may_become_stop(const std::string & text, const std::vector<std::string> & stops) {
    for (const auto & stop : stops) {
        for (size_t n = std::min(stop.size() - 1, text.size()); n > 0; n--) {
            if (text.compare(text.size() - n, n, stop, 0, n) == 0) return true;
        }
    }
    return false;
}

// Same order as StopReason in GenerationTypes.kt.
enum stop_reason { STOP_END = 0, STOP_LENGTH = 1, STOP_CONTEXT_FULL = 2, STOP_USER = 3 };

struct progress {
    int     prompt_tokens  = 0;
    int     cached_tokens  = 0;
    int     prompt_done    = 0;
    int64_t prompt_us      = 0;
    int     reply_tokens   = 0;
    int64_t reply_us       = 0;
    int64_t first_token_us = 0;
    int     dropped        = 0;
    int     guessed_tokens = 0; // right guesses, see guesser
};

class listener {
  public:
    listener(JNIEnv * env, jobject target, const engine & e) : env(env), target(target), e(e) {
        method = env->GetMethodID(env->GetObjectClass(target), "onUpdate", "([B[B[B[J)V");
        if (!method) throw java_exception_pending();
    }

    void send(const common_chat_msg & msg, const progress & p) {
        const jlong numbers[] = {
            p.prompt_tokens, p.cached_tokens, p.prompt_done, p.prompt_us, p.reply_tokens, p.reply_us,
            p.first_token_us, (jlong) memory_used(e), p.dropped, p.guessed_tokens,
        };
        constexpr jsize count = sizeof(numbers) / sizeof(numbers[0]);
        jbyteArray content  = to_bytes(env, msg.content);
        jbyteArray thinking = to_bytes(env, msg.reasoning_content);
        json calls = json::array();
        for (const auto & call : msg.tool_calls) calls.push_back({{"id", call.id}, {"name", call.name}, {"arguments", call.arguments}});
        jbyteArray tools    = to_bytes(env, calls.empty() ? "" : calls.dump(-1, ' ', false, json::error_handler_t::replace));
        jlongArray stats    = env->NewLongArray(count);
        if (stats) {
            env->SetLongArrayRegion(stats, 0, count, numbers);
            env->CallVoidMethod(target, method, content, thinking, tools, stats);
        }
        if (env->ExceptionCheck()) throw java_exception_pending();
        env->DeleteLocalRef(content);
        env->DeleteLocalRef(thinking);
        env->DeleteLocalRef(tools);
        env->DeleteLocalRef(stats);
    }

  private:
    JNIEnv *       env;
    jobject        target;
    const engine & e;
    jmethodID      method;
};

// Decodes tokens and remembers them. Returns false when the user stopped it.
bool decode(engine & e, const llama_token * tokens, int count, bool all_outputs = false) {
    common_batch batch(e.ctx);
    for (int i = 0; i < count; i++) {
        batch.add(tokens[i], (llama_pos) e.in_memory.size() + i, 0, all_outputs || i == count - 1);
    }
    clear_error();
    const int result = llama_process(e.ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
    if (result != 0) e.half_done = true;
    if (result == 2 || (result != 0 && e.stop)) return false;
    if (result != 0) throw std::runtime_error(error_or("The model could not process the text (code " + std::to_string(result) + ")"));
    e.in_memory.insert(e.in_memory.end(), tokens, tokens + count);
    return true;
}

// Looks at an image or listens to a piece of sound. Returns false when the user stopped it.
bool decode(engine & e, const media_piece & piece, const llama_tokens & cells) {
    clear_error();
    llama_pos end = 0;
    const int result = mtmd_helper_eval_chunk_single(
        e.media, e.ctx, piece.chunk, (llama_pos) e.in_memory.size(), 0, (int) llama_n_batch(e.ctx), false, &end);
    if (e.stop || result != 0) e.half_done = true;
    if (e.stop) return false;
    if (result != 0) throw std::runtime_error(error_or("The model could not process an attached file (code " + std::to_string(result) + ")"));
    e.in_memory.insert(e.in_memory.end(), cells.begin() + piece.start, cells.begin() + piece.start + piece.positions);
    e.media_in_memory.push_back({piece.start, piece.positions, piece.tokens, nullptr});
    return true;
}

// ---- Thinking ----

bool contains(const std::vector<std::string> & list, const std::string & value) {
    return std::find(list.begin(), list.end(), value) != list.end();
}

thinking_support find_thinking_support(const common_chat_templates * templates) {
    common_chat_templates_inputs inputs;
    common_chat_msg msg;
    msg.role    = "user";
    msg.content = "test";
    inputs.messages         = {msg};
    inputs.enable_thinking  = true;
    inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;

    thinking_support support;
    const auto on = common_chat_templates_apply(templates, inputs);
    if (!on.supports_thinking) return support;

    support.efforts = common_chat_templates_get_caps(templates)["reasoning_effort_levels"].get<std::vector<std::string>>();
    if (!support.efforts.empty()) {
        // Some templates, such as that of gpt-oss, pass on any word. Those models are trained on three levels.
        inputs.chat_template_kwargs["reasoning_effort"] = json("unheardof").dump();
        try {
            if (common_chat_templates_apply(templates, inputs).prompt.str().find("unheardof") != std::string::npos) {
                support.efforts = {"low", "medium", "high"};
            }
        } catch (const std::exception &) {
            // This template checks the word.
        }
        inputs.chat_template_kwargs.clear();
    }

    support.can_be_none = contains(support.efforts, "none");
    bool can_be_off = support.can_be_none;
    if (!can_be_off) {
        inputs.enable_thinking = false;
        try {
            can_be_off = common_chat_templates_apply(templates, inputs).prompt.str() != on.prompt.str();
        } catch (const std::exception &) {
            // The template insists on thinking.
        }
    }
    if (can_be_off) support.levels.push_back("off");

    support.efforts.erase(std::remove(support.efforts.begin(), support.efforts.end(), "none"), support.efforts.end());
    if (support.efforts.empty()) {
        support.can_be_limited = !on.thinking_start_tag.empty() && !on.thinking_end_tags.empty();
        if (support.can_be_limited) {
            for (const char * level : {"minimal", "low", "medium", "high"}) support.levels.push_back(level);
        }
        support.levels.push_back("max");
    } else {
        for (const char * level : {"minimal", "low", "medium", "high"}) {
            if (contains(support.efforts, level)) support.levels.push_back(level);
        }
        if (contains(support.efforts, "max") || contains(support.efforts, "xhigh")) support.levels.push_back("max");
    }
    return support;
}

void ask_for_thinking(common_chat_templates_inputs & inputs, const thinking_support & support, const std::string & level) {
    inputs.enable_thinking = level != "off";
    std::string effort;
    if (level == "off") {
        if (support.can_be_none) effort = "none";
    } else if (!level.empty() && !support.efforts.empty()) {
        effort = level == "max" && !contains(support.efforts, "max") ? "xhigh" : level;
    }
    if (!effort.empty()) inputs.chat_template_kwargs["reasoning_effort"] = json(effort).dump();
}

// For models without efforts of their own: after some tokens, the model is made to come to its answer.
void limit_thinking(common_params_sampling & sampling, const common_chat_session & session, const llama_vocab * vocab,
                    const thinking_support & support, const std::string & level, int most, int room) {
    static const std::map<std::string, int> limits = {{"minimal", 100}, {"low", 400}, {"medium", 1000}, {"high", 2500}};
    const auto found = limits.find(level);
    int limit = found == limits.end() ? 0 : found->second;
    if (most > 0 && level != "off") limit = limit == 0 ? most : std::min(limit, most);
    if (limit == 0 || !support.can_be_limited || session.thinking_end_tags().empty()) return;

    sampling.reasoning_budget_tokens = std::min(limit, std::max(1, room / 2)); // the answer needs room too
    sampling.reasoning_budget_start  = common_tokenize(vocab, session.thinking_start_tag(), false, true);
    for (const auto & tag : session.thinking_end_tags()) {
        sampling.reasoning_budget_end.push_back(common_tokenize(vocab, tag, false, true));
    }
    // The words that the makers of Qwen3 use for this.
    sampling.reasoning_budget_forced = common_tokenize(vocab,
        "\n\nConsidering the limited time by the user, I have to give the solution based on the thinking directly now.\n" +
        session.thinking_end_tags().front(), false, true);
}

// Follows a reply to tell its thoughts from its answer.
class thought_tracker {
  public:
    explicit thought_tracker(const common_chat_session & session) : start(session.thinking_start_tag()), ends(session.thinking_end_tags()) {
        add(session.generation_prompt()); // some prompts already open the thoughts
    }

    bool thinking() const { return inside; }

    // Returns how much of the end of the text belongs to the answer: all of it, unless the thoughts end in it.
    size_t add(const std::string & text) {
        recent += text;
        while (!start.empty() && !ends.empty()) {
            size_t at = std::string::npos;
            size_t length = 0;
            if (inside) {
                for (const auto & tag : ends) {
                    const size_t found = tag.empty() ? std::string::npos : recent.find(tag);
                    if (found < at) { at = found; length = tag.size(); }
                }
            } else {
                at = recent.find(start);
                length = start.size();
            }
            if (at == std::string::npos) break;
            recent.erase(0, at + length);
            inside = !inside;
        }
        const size_t answer = inside ? 0 : recent.size();
        if (recent.size() > KEEP) recent.erase(0, recent.size() - KEEP); // enough for a tag that is not complete yet
        return answer;
    }

  private:
    static constexpr size_t KEEP = 256;
    const std::string start;
    const std::vector<std::string> ends;
    std::string recent;
    bool inside = false;
};

common_params_sampling sampling_from(const json & r) {
    common_params_sampling s;
    s.seed           = r.at("seed").get<int64_t>() < 0 ? LLAMA_DEFAULT_SEED : (uint32_t) r.at("seed").get<int64_t>();
    s.temp           = r.at("temperature");
    s.top_k          = r.at("topK");
    s.top_p          = r.at("topP");
    s.min_p          = r.at("minP");
    s.penalty_repeat = r.at("repeatPenalty");
    s.penalty_freq    = r.at("frequencyPenalty");
    s.penalty_present = r.at("presencePenalty");
    s.mirostat        = std::clamp(r.at("mirostat").get<int>(), 0, 2);
    s.mirostat_tau    = r.at("mirostatTau");
    s.mirostat_eta    = r.at("mirostatEta");
    return s;
}

// Guesses the next words without a second model: what the model is about to write often stands in the chat already, such as names, code
// or a text that it changes. Looks for the last place with the same few tokens, and takes what came after them. The model then checks the
// whole guess at once, which often costs less than one token after the other. Only what it would have written anyway is kept.
// How much less depends on the processor and the model, and for small models it can be more. So it is timed, and rests when it does not pay.
class guesser {
  public:
    llama_tokens guess(const llama_tokens & seen, llama_token next, int most) {
        if (pause > 0) { pause--; return {}; }
        most = std::min(most, length);
        const size_t n = seen.size();
        if (most < 1 || n < MATCH) return {};
        // The end of what was seen, together with the next token, is the pattern.
        for (size_t end = n - 1; end + 1 >= MATCH; end--) {
            if (seen[end] == next && std::equal(seen.end() - (MATCH - 1), seen.end(), seen.begin() + (end - (MATCH - 1)))) {
                llama_tokens found;
                for (size_t i = end + 1; i < n && (int) found.size() < most && seen[i] >= 0; i++) found.push_back(seen[i]); // no media
                if (!found.empty()) return found;
            }
            if (end == 0) break;
        }
        return {};
    }

    // What it took to process one token without a guess.
    void single(int64_t us) { one = one == 0 ? us : one + (us - one) / 8; }

    // Longer guesses after good ones, and none for a while after bad or slow ones.
    void learn(size_t guessed, size_t right, int64_t us) {
        spent  += us;
        gained += (int64_t) right + 1;
        if (++rounds >= 3) {
            const bool slow = one > 0 && spent * 10 > gained * one * 9;
            rounds = 0;
            spent  = gained = 0;
            if (slow) {
                rest   = std::min(rest * 2, 512);
                pause  = rest;
                length = LEAST;
                return;
            }
            rest = 32;
        }
        if (right == guessed) {
            length = std::min(length * 2, MOST);
            misses = 0;
        } else if (right * 2 < guessed) {
            length = LEAST;
            misses = std::min(misses + 1, 6);
            pause  = (1 << misses) - 2;
        }
    }

  private:
    static constexpr size_t MATCH = 4;
    static constexpr int LEAST = 4, MOST = 24;
    int length = LEAST, misses = 0, pause = 8; // the first tokens tell what one costs
    int rounds = 0, rest = 32;
    int64_t one = 0, spent = 0, gained = 0;
};

void take_snapshot(engine & e) {
    const size_t size = llama_state_seq_get_size_ext(e.ctx, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
    snapshot taken{e.in_memory.size(), std::vector<uint8_t>(size)};
    if (size == 0 || llama_state_seq_get_data_ext(e.ctx, taken.state.data(), size, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) != size) return;
    if (e.snapshots.size() >= 3) e.snapshots.erase(e.snapshots.begin());
    e.snapshots.push_back(std::move(taken));
}

// Makes the memory forget everything after the first tokens. Returns how many of them it still knows.
size_t go_back(engine & e, size_t keep) {
    llama_memory_t memory = llama_get_memory(e.ctx);
    auto & all = e.snapshots;
    const bool clean = !e.half_done;
    e.half_done = false;
    if (e.goes_back && llama_memory_seq_rm(memory, 0, (llama_pos) keep, -1)) return keep;
    if (clean && keep > 0 && keep == e.in_memory.size()) return keep; // it only goes on
    while (!all.empty()) {
        const snapshot & last = all.back();
        if (last.tokens <= keep &&
            llama_state_seq_set_data_ext(e.ctx, last.state.data(), last.state.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == last.state.size() &&
            llama_memory_seq_rm(memory, 0, (llama_pos) last.tokens, -1)) return last.tokens;
        all.pop_back();
    }
    llama_memory_clear(memory, true);
    return 0;
}

// Where the last message of the user begins in the prompt. The next prompt surely is the same up to there; templates change what follows.
size_t before_question(const llama_vocab * vocab, const std::string & text, const std::string & question, const llama_tokens & prompt) {
    const size_t at = question.empty() ? std::string::npos : text.rfind(question);
    if (at == std::string::npos) return 0;
    const llama_tokens before = common_tokenize(vocab, text.substr(0, at), true, true);
    size_t same = 0;
    while (same < before.size() && same < prompt.size() && before[same] == prompt[same]) same++;
    return same;
}

int generate(engine & e, const json & request, listener & out) {
    const llama_vocab * vocab = llama_model_get_vocab(e.model);
    const int context_size    = (int) llama_n_ctx(e.ctx);
    const int max_tokens      = request.at("maxTokens"); // 0 means no limit
    const int batch_size      = (int) llama_n_batch(e.ctx);
    const int64_t started     = ggml_time_us();

    common_chat_templates_inputs inputs;
    const std::string thinking = request.at("thinking"); // a level, or empty to leave it to the model
    ask_for_thinking(inputs, e.thinking, thinking);
    inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
    const std::string marker = "<__media_" + std::to_string(std::random_device{}()) + "__>"; // new each time, so nobody can type it
    std::vector<std::vector<std::string>> files; // of each message
    for (const auto & m : request.at("messages")) {
        common_chat_msg msg;
        msg.role              = m.at("role");
        msg.reasoning_content = m.at("thinking");
        msg.tool_name         = m.at("toolName");
        msg.tool_call_id      = m.at("toolCallId");
        for (const auto & call : m.at("toolCalls")) msg.tool_calls.push_back({call.at("name"), call.at("arguments"), call.at("id")});
        files.push_back(e.media ? m.at("media").get<std::vector<std::string>>() : std::vector<std::string>());
        if (files.back().empty()) {
            msg.content = m.at("content");
        } else {
            for (size_t i = 0; i < files.back().size(); i++) msg.content_parts.push_back({"media_marker", marker, ""});
            msg.content_parts.push_back({"text", m.at("content"), ""});
        }
        inputs.messages.push_back(std::move(msg));
    }
    for (const auto & t : request.at("tools")) inputs.tools.push_back({t.at("name"), t.at("description"), t.at("parameters")});
    if (!inputs.tools.empty()) {
        // The grammar that comes with this lets the model call only tools that exist, with arguments that fit them.
        inputs.tool_choice         = request.at("mustCallTool") ? COMMON_CHAT_TOOL_CHOICE_REQUIRED : COMMON_CHAT_TOOL_CHOICE_AUTO;
        inputs.parallel_tool_calls = true;
    }
    bitmap_cache bitmaps;

    // Leave out the oldest messages when the conversation has outgrown the context.
    progress p;
    const int room_for_reply = std::min(512, context_size / 4);
    std::unique_ptr<common_chat_session> session;
    prompt_input input;
    while (true) {
        std::vector<std::string> all_files;
        for (const auto & f : files) all_files.insert(all_files.end(), f.begin(), f.end());
        session = std::make_unique<common_chat_session>(e.templates.get(), vocab, inputs);
        input   = tokenize(e, session->prompt(), marker, all_files, bitmaps);
        if ((int) input.memory() + room_for_reply <= context_size) break;

        auto & messages = inputs.messages;
        const auto first = std::find_if(messages.begin(), messages.end(), [](const auto & m) { return m.role != "system"; });
        auto next = first == messages.end() ? first : first + 1;
        while (next != messages.end() && next->role != "user") ++next; // templates expect a user message first
        if (next == messages.end()) {
            throw std::runtime_error("The message is too long: it needs " + std::to_string(input.memory()) +
                                     " tokens and the context has room for " + std::to_string(context_size - room_for_reply));
        }
        p.dropped += (int) (next - first);
        files.erase(files.begin() + (first - messages.begin()), files.begin() + (next - messages.begin()));
        messages.erase(first, next);
    }
    const llama_tokens & prompt = input.cells;
    if (prompt.empty()) throw std::runtime_error("The prompt is empty");

    // Keep the part of the context that this prompt has in common with the previous one.
    size_t keep = 0;
    while (keep < e.in_memory.size() && keep + 1 < prompt.size() && e.in_memory[keep] == prompt[keep]) keep++;
    for (const auto & m : input.media) {
        if (keep > m.start && keep < m.start + m.positions) keep = m.start; // media are processed as a whole
    }
    keep = go_back(e, keep);
    e.in_memory.resize(keep);
    auto & known = e.media_in_memory;
    known.erase(std::remove_if(known.begin(), known.end(), [&](const auto & m) { return m.start >= keep; }), known.end());

    p.prompt_tokens = (int) prompt.size();
    p.cached_tokens = (int) keep;
    out.send(session->msg(), p);

    size_t mark = 0; // where to take a snapshot; 0 means nowhere
    if (!e.goes_back) {
        const auto asked = std::find_if(inputs.messages.rbegin(), inputs.messages.rend(), [](const auto & m) { return m.role == "user"; });
        if (asked != inputs.messages.rend()) mark = before_question(vocab, session->prompt().str(), asked->content, prompt);
    }

    const int64_t prompt_started = ggml_time_us();
    auto next_media = std::find_if(input.media.begin(), input.media.end(), [&](const auto & m) { return m.start >= keep; });
    for (size_t pos = keep; pos < prompt.size();) {
        if (e.stop) return STOP_USER;
        if (mark > 0 && pos == mark && (e.snapshots.empty() || e.snapshots.back().tokens != mark)) take_snapshot(e);
        if (next_media != input.media.end() && next_media->start == pos) {
            if (!decode(e, *next_media, prompt)) return STOP_USER;
            pos += next_media->positions;
            ++next_media;
        } else {
            size_t end = next_media != input.media.end() ? next_media->start : prompt.size();
            if (mark > pos) end = std::min(end, mark);
            const int count = (int) std::min<size_t>(batch_size, end - pos);
            if (!decode(e, prompt.data() + pos, count)) return STOP_USER;
            pos += count;
        }
        p.prompt_done = (int) (pos - keep);
        p.prompt_us   = ggml_time_us() - prompt_started;
        out.send(session->msg(), p);
    }

    common_params_sampling sampling = sampling_from(request);
    session->apply_sampling(sampling);
    limit_thinking(sampling, *session, vocab, e.thinking, thinking, request.at("thoughtTokens"), context_size - (int) input.memory());
    if (!request.at("mayCallTool")) {
        for (const char * start : {"<tool_call>", "<|tool_call>", "<|tool_call|>", "<|python_tag|>", "[TOOL_CALLS]", "<function"}) {
            const llama_tokens opening = common_tokenize(vocab, start, false, true);
            if (opening.size() == 1) sampling.logit_bias.push_back({opening[0], -INFINITY});
        }
    }
    clear_error();
    common_sampler_ptr sampler(common_sampler_init(e.model, sampling));
    if (!sampler) throw std::runtime_error(error_or("The sampling settings are not valid"));

    std::vector<std::string> stops = session->additional_stops();
    std::vector<std::string> answer_stops = request.at("stop"); // from the user: not meant for the thoughts
    answer_stops.erase(std::remove(answer_stops.begin(), answer_stops.end(), ""), answer_stops.end());
    thought_tracker thoughts(*session);
    size_t answer_from = 0; // where the answer starts in the pending text
    stops.erase(std::remove(stops.begin(), stops.end(), ""), stops.end());

    common_chat_input pending; // generated text that has not been shown yet
    const int64_t reply_started = ggml_time_us();
    int64_t last_update = 0;
    int reason = STOP_END;
    guesser guesses;
    llama_tokens guess;  // stands in the memory after the last token, not checked yet
    size_t checked = 0;  // of the guess
    int64_t guess_us = 0; // what processing it took
    size_t before  = 0;  // where the guess starts in the memory

    // Takes what is left of a guess out of the memory again.
    const auto end_guess = [&] {
        if (guess.empty()) return;
        guesses.learn(guess.size(), checked, guess_us);
        if (checked < guess.size()) {
            if (!llama_memory_seq_rm(llama_get_memory(e.ctx), 0, (llama_pos) (before + checked), -1)) throw std::runtime_error("The context cannot go back");
            e.in_memory.resize(before + checked);
        }
        guess.clear();
        checked = 0;
    };

    while (true) {
        if (e.stop) { reason = STOP_USER; break; }
        const llama_token token = common_sampler_sample(sampler.get(), e.ctx, guess.empty() ? -1 : (int) checked);
        common_sampler_accept(sampler.get(), token, true);
        const int64_t now = ggml_time_us();
        if (p.reply_tokens == 0) p.first_token_us = now - started;
        if (llama_vocab_is_eog(vocab, token)) break;

        p.reply_tokens++;
        p.reply_us = now - reply_started;
        const std::string piece = common_token_to_piece(e.ctx, token, sampling.preserved_tokens.count(token) > 0);
        pending.append(piece, token);
        const bool was_thinking = thoughts.thinking();
        const size_t answer = thoughts.add(piece);
        if (was_thinking && !thoughts.thinking()) answer_from = pending.text.size() - std::min(answer, pending.text.size());

        size_t cut = std::string::npos;
        for (const auto & stop : stops) cut = std::min(cut, pending.text.find(stop));
        const bool calling = !session->msg().tool_calls.empty(); // stop texts are not meant for arguments either
        if (!thoughts.thinking() && !calling) {
            for (const auto & stop : answer_stops) cut = std::min(cut, pending.text.find(stop, answer_from));
        }
        if (cut != std::string::npos) { pending.truncate(cut); break; }

        if (now - last_update >= UPDATE_INTERVAL_US && !ends_inside_character(pending.text) && !may_become_stop(pending.text, stops) &&
            (thoughts.thinking() || calling || !may_become_stop(pending.text, answer_stops))) {
            out.send(session->feed(pending), p);
            pending = {};
            answer_from = 0;
            last_update = now;
        }

        if (max_tokens > 0 && p.reply_tokens >= max_tokens) { reason = STOP_LENGTH; break; }
        if (checked < guess.size() && guess[checked] == token) { checked++; p.guessed_tokens++; continue; } // it is in the memory already
        end_guess();
        const int room = context_size - (int) memory_used(e);
        if (room <= 1) { reason = STOP_CONTEXT_FULL; break; }
        if (e.guess_ahead) guess = guesses.guess(e.in_memory, token, std::min({room - 2, batch_size - 1, max_tokens > 0 ? max_tokens - p.reply_tokens - 1 : INT_MAX}));
        before = e.in_memory.size() + 1;
        llama_tokens now_decoded = {token};
        now_decoded.insert(now_decoded.end(), guess.begin(), guess.end());
        if (!decode(e, now_decoded.data(), (int) now_decoded.size(), true)) { guess.clear(); reason = STOP_USER; break; }
        const int64_t took = ggml_time_us() - now;
        if (guess.empty()) guesses.single(took); else guess_us = took;
    }
    end_guess();

    // A reply that was cut off does not parse as a complete one.
    out.send(reason == STOP_END ? session->finish(pending) : session->feed(pending), p);
    return reason;
}

// ---- GGUF header ----

json read_metadata(const std::string & path) {
    ggml_context * tensors = nullptr;
    std::unique_ptr<gguf_context, decltype(&gguf_free)> gguf(gguf_init_from_file(path.c_str(), {true, &tensors}), gguf_free);
    std::unique_ptr<ggml_context, decltype(&ggml_free)> tensor_owner(tensors, ggml_free);
    if (!gguf) throw std::runtime_error("This is not a valid GGUF file, or it is damaged");

    const auto text = [&](const std::string & key) -> std::string {
        const int64_t id = gguf_find_key(gguf.get(), key.c_str());
        return id >= 0 && gguf_get_kv_type(gguf.get(), id) == GGUF_TYPE_STRING ? gguf_get_val_str(gguf.get(), id) : "";
    };
    // Some models store one number per layer; the largest is the safe one for a memory estimate.
    const auto number = [&](const std::string & key) -> int64_t {
        const int64_t id = gguf_find_key(gguf.get(), key.c_str());
        if (id < 0) return 0;
        switch (gguf_get_kv_type(gguf.get(), id)) {
            case GGUF_TYPE_UINT32: return gguf_get_val_u32(gguf.get(), id);
            case GGUF_TYPE_INT32:  return gguf_get_val_i32(gguf.get(), id);
            case GGUF_TYPE_UINT64: return (int64_t) gguf_get_val_u64(gguf.get(), id);
            case GGUF_TYPE_ARRAY: {
                const auto type = gguf_get_arr_type(gguf.get(), id);
                if (type != GGUF_TYPE_INT32 && type != GGUF_TYPE_UINT32) return 0;
                const auto * data = static_cast<const int32_t *>(gguf_get_arr_data(gguf.get(), id));
                const size_t n = gguf_get_arr_n(gguf.get(), id);
                return n == 0 ? 0 : *std::max_element(data, data + n);
            }
            default: return 0;
        }
    };

    int64_t parameters = 0;
    for (ggml_tensor * t = ggml_get_first_tensor(tensors); t; t = ggml_get_next_tensor(tensors, t)) parameters += ggml_nelements(t);

    uint64_t expected = gguf_get_data_offset(gguf.get());
    uint64_t end = expected;
    for (int64_t i = 0; i < gguf_get_n_tensors(gguf.get()); i++) {
        end = std::max<uint64_t>(end, expected + gguf_get_tensor_offset(gguf.get(), i) + gguf_get_tensor_size(gguf.get(), i));
    }
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    if ((uint64_t) file.tellg() < end) throw std::runtime_error("The file is incomplete");

    const std::string arch = text("general.architecture");
    const std::string chat_template = text("tokenizer.chat_template");
    json thinking = nullptr;
    try {
        const auto templates = common_chat_templates_init(nullptr, chat_template.empty() ? "chatml" : chat_template);
        thinking = find_thinking_support(templates.get()).levels;
    } catch (const std::exception &) {
        // A template that llama.cpp cannot run without its model; loading the model will tell.
    }
    const int64_t file_type = number("general.file_type");
    const int64_t heads     = number(arch + ".attention.head_count");
    const int64_t embedding = number(arch + ".embedding_length");
    const int64_t kv_heads  = number(arch + ".attention.head_count_kv");
    const int64_t key_size  = number(arch + ".attention.key_length");

    return {
        {"architecture",   arch},
        {"name",           text("general.name")},
        {"type",           arch == "clip" ? "mmproj" : text("general.type")}, // older files do not state their type
        {"quantization",   gguf_find_key(gguf.get(), "general.file_type") < 0 ? "" : llama_ftype_name((llama_ftype) file_type)},
        {"parameters",     parameters},
        {"contextLength",  number(arch + ".context_length")},
        {"layers",         number(arch + ".block_count")},
        // Size of one token's keys (or values) in one layer.
        {"kvWidth",        (key_size > 0 ? key_size : heads > 0 ? embedding / heads : 0) * (kv_heads > 0 ? kv_heads : heads)},
        {"chatTemplate",   !chat_template.empty()},
        {"thinking",       thinking},
        {"toolCalling",    chat_template.find("tool") != std::string::npos},
    };
}

} // namespace

#define NATIVE(type, name) extern "C" JNIEXPORT type JNICALL Java_com_localmind_engine_llamacpp_LlamaNative_##name

// The threads that are started from here get the same. Android lets apps lower it again.
NATIVE(void, setNice)(JNIEnv *, jobject, jint nice) { setpriority(PRIO_PROCESS, 0, nice); }

NATIVE(void, init)(JNIEnv * env, jobject, jbyteArray library_dir) {
    guarded(env, 0, [&] {
        llama_log_set(on_log, nullptr);
        mtmd_log_set(on_log, nullptr);
        mtmd_helper_log_set(on_log, nullptr);
        ggml_backend_load_all_from_path(to_string(env, library_dir).c_str());
        if (!ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) throw std::runtime_error("No llama.cpp build fits this processor");
        llama_backend_init();
        return 0;
    });
}

NATIVE(jbyteArray, readMetadata)(JNIEnv * env, jobject, jbyteArray path) {
    return guarded(env, (jbyteArray) nullptr, [&] {
        return to_bytes(env, read_metadata(to_string(env, path)).dump(-1, ' ', false, json::error_handler_t::replace));
    });
}

// Which kinds of files a vision or audio part can take.
NATIVE(jbyteArray, readProjector)(JNIEnv * env, jobject, jbyteArray path) {
    return guarded(env, (jbyteArray) nullptr, [&] {
        const std::string file = to_string(env, path);
        if (read_metadata(file).at("type") != "mmproj") throw std::runtime_error("This is not the vision or audio part of a model");
        const mtmd_caps caps = mtmd_get_cap_from_file(file.c_str());
        return to_bytes(env, json{{"vision", caps.inp_vision}, {"audio", caps.inp_audio}}.dump());
    });
}

NATIVE(jlong, load)(JNIEnv * env, jobject, jbyteArray path, jbyteArray config_json, jobject callback) {
    return guarded(env, (jlong) 0, [&] {
        const json config         = json::parse(to_string(env, config_json));
        const int context_size    = config.at("contextSize");
        const int batch_size      = config.at("batchSize");
        const int threads         = config.at("threads");
        const int batch_threads   = config.at("batchThreads");
        const std::string projector = config.at("projector");
        const std::string load_mode = config.at("loadMode");
        const std::string flash     = config.at("flashAttention");
        const std::string rope      = config.at("ropeScaling");
        struct callback_data { JNIEnv * env; jobject target; jmethodID method; };
        callback_data data{env, callback, env->GetMethodID(env->GetObjectClass(callback), "onProgress", "(F)Z")};
        if (!data.method) throw java_exception_pending();

        auto e = std::make_unique<engine>();
        llama_model_params model_params = llama_model_default_params();
        if (load_mode == "MAPPED") model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
        if (load_mode == "COPIED") model_params.load_mode = LLAMA_LOAD_MODE_NONE;
        if (load_mode == "LOCKED") model_params.load_mode = LLAMA_LOAD_MODE_MMAP_MLOCK;
        model_params.progress_callback_user_data = &data;
        model_params.progress_callback = [](float value, void * user) {
            auto * d = static_cast<callback_data *>(user);
            return d->env->CallBooleanMethod(d->target, d->method, value) == JNI_TRUE && !d->env->ExceptionCheck();
        };
        // Only on request: a graphics chip that is faster on paper may be slower, or calculate wrong.
        ggml_backend_dev_t devices[] = {nullptr, nullptr};
        if (config.at("gpu")) {
            devices[0] = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_GPU);
            if (!devices[0]) devices[0] = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_IGPU);
            if (devices[0]) e->backend = ggml_backend_dev_description(devices[0]); // or else it stays on the processor, as in builds without Vulkan
        }
        model_params.devices      = devices;
        model_params.n_gpu_layers = devices[0] ? 999 : 0;
        clear_error();
        e->model = llama_model_load_from_file(to_string(env, path).c_str(), model_params);
        if (env->ExceptionCheck()) throw java_exception_pending();
        if (!e->model) throw std::runtime_error(error_or("The model could not be loaded"));
        if (!llama_model_has_decoder(e->model) || llama_model_has_encoder(e->model)) {
            throw std::runtime_error("This kind of model cannot be used for chat");
        }

        const int trained = llama_model_n_ctx_train(e->model);
        llama_context_params context_params = llama_context_default_params();
        e->guess_ahead = config.at("guessAhead");
        const bool stretched = rope == "LINEAR" || rope == "YARN"; // only then can the context outgrow the training
        context_params.n_ctx           = trained > 0 && !stretched ? std::min(context_size, trained) : context_size;
        if (rope == "NONE") context_params.rope_scaling_type = LLAMA_ROPE_SCALING_TYPE_NONE;
        if (stretched) {
            float factor = config.at("ropeFactor");
            if (factor <= 0) factor = trained > 0 ? std::max(1.0f, (float) context_size / (float) trained) : 1.0f;
            context_params.rope_scaling_type = rope == "YARN" ? LLAMA_ROPE_SCALING_TYPE_YARN : LLAMA_ROPE_SCALING_TYPE_LINEAR;
            context_params.rope_freq_scale   = 1.0f / factor;
            if (rope == "YARN" && trained > 0) context_params.yarn_orig_ctx = trained;
        }
        context_params.rope_freq_base  = config.at("ropeBase");
        context_params.flash_attn_type = flash == "ON" ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                       : flash == "OFF" ? LLAMA_FLASH_ATTN_TYPE_DISABLED : LLAMA_FLASH_ATTN_TYPE_AUTO;
        context_params.n_batch         = batch_size;
        context_params.n_ubatch        = batch_size;
        context_params.n_threads       = threads;
        context_params.n_threads_batch = batch_threads;
        context_params.type_k          = config.at("compressContext") ? GGML_TYPE_Q8_0 : GGML_TYPE_F16;
        context_params.type_v          = flash == "OFF" ? GGML_TYPE_F16 : context_params.type_k; // values need flash attention for it
        context_params.swa_full        = true; // lets the next message reuse the context on sliding-window models
        context_params.abort_callback_data = e.get();
        context_params.abort_callback  = [](void * user) { return static_cast<engine *>(user)->stop.load(); };
        clear_error();
        e->ctx = llama_init_from_model(e->model, context_params);
        if (!e->ctx) throw std::runtime_error(error_or("There is not enough memory for this context length"));
        e->goes_back   = common_context_can_seq_rm(e->ctx) == COMMON_CONTEXT_SEQ_RM_TYPE_PART;
        e->guess_ahead = e->guess_ahead && e->goes_back;

        attach_threadpools(*e, threads, batch_threads);
        if (!projector.empty()) {
            mtmd_context_params media_params = mtmd_context_params_default();
            media_params.use_gpu       = false;
            media_params.print_timings = false;
            media_params.warmup        = false;
            media_params.n_threads     = batch_threads;
            // Large images take minutes on a phone, and some models need the whole image in one batch.
            const int largest = mtmd_get_memory_usage(projector.c_str(), media_params).image_max_tokens;
            if (largest > batch_size) media_params.image_max_tokens = batch_size;
            clear_error();
            e->media = mtmd_init_from_file(projector.c_str(), e->model, media_params);
            if (!e->media) throw std::runtime_error(error_or("The vision or audio part does not fit this model"));
        }
        e->templates = common_chat_templates_init(e->model, "");
        e->thinking  = find_thinking_support(e->templates.get());
        return reinterpret_cast<jlong>(e.release());
    });
}

NATIVE(jbyteArray, info)(JNIEnv * env, jobject, jlong handle) {
    return guarded(env, (jbyteArray) nullptr, [&] {
        const engine & e = from_handle(handle);
        char description[128];
        llama_model_desc(e.model, description, sizeof(description));
        const auto recommended = [&](llama_model_meta_key key) -> json {
            char value[32];
            const char * name = llama_model_meta_key_str(key);
            if (!name || llama_model_meta_val_str(e.model, name, value, sizeof(value)) < 0) return nullptr;
            return std::strtod(value, nullptr);
        };
        const json info = {
            {"description",  description},
            {"backend",      e.backend},
            {"contextSize",  llama_n_ctx(e.ctx)},
            {"threads",      llama_n_threads(e.ctx)},
            {"thinking",     e.thinking.levels},
            {"chatTemplate", common_chat_templates_was_explicit(e.templates.get())},
            {"vision",       e.media && mtmd_support_vision(e.media)},
            {"audio",        e.media && mtmd_support_audio(e.media)},
            {"temperature",  recommended(LLAMA_MODEL_META_KEY_SAMPLING_TEMP)},
            {"topK",         recommended(LLAMA_MODEL_META_KEY_SAMPLING_TOP_K)},
            {"topP",         recommended(LLAMA_MODEL_META_KEY_SAMPLING_TOP_P)},
            {"minP",         recommended(LLAMA_MODEL_META_KEY_SAMPLING_MIN_P)},
            {"repeatPenalty", recommended(LLAMA_MODEL_META_KEY_SAMPLING_PENALTY_REPEAT)},
            {"cpuFeatures",  llama_print_system_info()},
        };
        return to_bytes(env, info.dump(-1, ' ', false, json::error_handler_t::replace));
    });
}

NATIVE(jint, generate)(JNIEnv * env, jobject, jlong handle, jbyteArray request, jobject callback) {
    return guarded(env, (jint) STOP_END, [&] {
        engine & e = from_handle(handle);
        listener out(env, callback, e);
        return (jint) generate(e, json::parse(to_string(env, request)), out);
    });
}

// A model that turns texts into vectors, for the search. It has nothing to do with the one that writes.
struct embedder {
    llama_model *   model = nullptr;
    llama_context * ctx   = nullptr;

    ~embedder() {
        llama_free(ctx);
        llama_model_free(model);
    }
};

NATIVE(jlong, loadEmbedder)(JNIEnv * env, jobject, jbyteArray path, jint threads) {
    return guarded(env, (jlong) 0, [&] {
        auto e = std::make_unique<embedder>();
        ggml_backend_dev_t no_devices[] = {nullptr};
        llama_model_params model_params = llama_model_default_params();
        model_params.devices      = no_devices;
        model_params.n_gpu_layers = 0;
        clear_error();
        e->model = llama_model_load_from_file(to_string(env, path).c_str(), model_params);
        if (!e->model) throw std::runtime_error(error_or("The model could not be loaded"));
        const int trained = llama_model_n_ctx_train(e->model);
        const int longest = trained > 0 ? std::min(trained, 512) : 512;
        llama_context_params params = llama_context_default_params();
        params.embeddings      = true;
        params.n_ctx           = longest;
        params.n_batch         = longest; // such models need the whole text at once
        params.n_ubatch        = longest;
        params.n_threads       = threads;
        params.n_threads_batch = threads;
        e->ctx = llama_init_from_model(e->model, params);
        if (!e->ctx) throw std::runtime_error(error_or("There is not enough memory for this model"));
        const auto pooling = llama_pooling_type(e->ctx);
        if (pooling != LLAMA_POOLING_TYPE_MEAN && pooling != LLAMA_POOLING_TYPE_CLS && pooling != LLAMA_POOLING_TYPE_LAST) {
            throw std::runtime_error("This model was not made for searching");
        }
        return reinterpret_cast<jlong>(e.release());
    });
}

// A vector of length 1. What does not fit into the model is left out.
NATIVE(jfloatArray, embed)(JNIEnv * env, jobject, jlong handle, jbyteArray text) {
    return guarded(env, (jfloatArray) nullptr, [&] {
        embedder & e = *reinterpret_cast<embedder *>(handle);
        llama_tokens tokens = common_tokenize(llama_model_get_vocab(e.model), to_string(env, text), true, false);
        const size_t longest = llama_n_ctx(e.ctx);
        if (tokens.size() > longest) {
            tokens[longest - 1] = tokens.back(); // the mark of the end
            tokens.resize(longest);
        }
        if (tokens.empty()) throw std::runtime_error("There is no text");
        if (llama_memory_t memory = llama_get_memory(e.ctx)) llama_memory_clear(memory, true);
        llama_batch batch = llama_batch_init((int) tokens.size(), 0, 1);
        batch.n_tokens = (int32_t) tokens.size();
        for (int32_t i = 0; i < batch.n_tokens; i++) {
            batch.token[i]     = tokens[i];
            batch.pos[i]       = i;
            batch.n_seq_id[i]  = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i]    = true;
        }
        const int result = llama_decode(e.ctx, batch);
        llama_batch_free(batch);
        const float * values = result == 0 ? llama_get_embeddings_seq(e.ctx, 0) : nullptr;
        if (!values) throw std::runtime_error("The text could not be turned into a vector");
        const int size = llama_model_n_embd_out(e.model);
        std::vector<float> vector(size);
        common_embd_normalize(values, vector.data(), size, 2);
        jfloatArray array = env->NewFloatArray(size);
        if (!array) throw java_exception_pending();
        env->SetFloatArrayRegion(array, 0, size, vector.data());
        return array;
    });
}

NATIVE(void, freeEmbedder)(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<embedder *>(handle);
}

NATIVE(jint, countText)(JNIEnv * env, jobject, jlong handle, jbyteArray text) {
    return guarded(env, (jint) 0, [&] {
        const engine & e = from_handle(handle);
        return (jint) common_tokenize(llama_model_get_vocab(e.model), to_string(env, text), false, false).size();
    });
}

// What a picture or a sound takes of the context. It is only cut into pieces, which is quick; the model does not look at it.
NATIVE(jint, countMedia)(JNIEnv * env, jobject, jlong handle, jbyteArray path) {
    return guarded(env, (jint) -1, [&] {
        const engine & e = from_handle(handle);
        if (!e.media) return (jint) -1;
        bitmap_cache bitmaps;
        const std::string marker = "<file>";
        const prompt_input input = tokenize(e, common_chat_prompt(marker), marker, {to_string(env, path)}, bitmaps);
        return (jint) input.memory();
    });
}

NATIVE(void, setStopped)(JNIEnv *, jobject, jlong handle, jboolean stopped) {
    from_handle(handle).stop = stopped == JNI_TRUE;
}

NATIVE(void, free)(JNIEnv *, jobject, jlong handle) {
    delete &from_handle(handle);
}
