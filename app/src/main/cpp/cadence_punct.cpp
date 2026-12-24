#include "cadence_punct.h"

#include "ggml.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "gguf.h"

#include <android/log.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace neptype {

namespace {

constexpr const char * kTag = "NepTypeCadence";

struct MergeInfo {
    int32_t rank;
    int32_t merged_id;
};

struct LayerTensors {
    ggml_tensor * input_norm   = nullptr;
    ggml_tensor * q_proj       = nullptr;
    ggml_tensor * k_proj       = nullptr;
    ggml_tensor * v_proj       = nullptr;
    ggml_tensor * q_norm       = nullptr;
    ggml_tensor * k_norm       = nullptr;
    ggml_tensor * o_proj       = nullptr;
    ggml_tensor * post_attn_ln = nullptr;
    ggml_tensor * pre_ffn_ln   = nullptr;
    ggml_tensor * gate_proj    = nullptr;
    ggml_tensor * up_proj      = nullptr;
    ggml_tensor * down_proj    = nullptr;
    ggml_tensor * post_ffn_ln  = nullptr;
    bool          is_global    = false;
};

inline uint64_t pack_pair(int32_t a, int32_t b) {
    return (static_cast<uint64_t>(static_cast<uint32_t>(a)) << 32) | static_cast<uint32_t>(b);
}

int utf8_char_len(unsigned char c) {
    if ((c & 0x80u) == 0) return 1;
    if ((c & 0xE0u) == 0xC0u) return 2;
    if ((c & 0xF0u) == 0xE0u) return 3;
    if ((c & 0xF8u) == 0xF0u) return 4;
    return 1;
}

std::string format_byte_token(uint8_t b) {
    static constexpr char kHex[] = "0123456789ABCDEF";
    char buf[7] = {'<', '0', 'x', kHex[b >> 4], kHex[b & 0x0F], '>', '\0'};
    return std::string(buf, 6);
}

bool parse_byte_token(const std::string & s, uint8_t & out_byte) {
    if (s.size() != 6 || s[0] != '<' || s[1] != '0' || s[2] != 'x' || s[5] != '>') {
        return false;
    }
    auto hex_val = [](char c) -> int {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return 10 + (c - 'A');
        if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
        return -1;
    };
    int hi = hex_val(s[3]);
    int lo = hex_val(s[4]);
    if (hi < 0 || lo < 0) return false;
    out_byte = static_cast<uint8_t>((hi << 4) | lo);
    return true;
}

std::string normalize_label_for_latin(const std::string & label) {
    // Replace any Devanagari danda (। = E0 A5 A4), double danda (॥ = E0 A5 A5),
    // Ol Chiki stop (᱾ = E1 B1 BE), Urdu full stop (۔ = DB 94), or ASCII pipe '|' with '.'
    std::string out;
    out.reserve(label.size());
    for (size_t i = 0; i < label.size();) {
        const auto c0 = static_cast<unsigned char>(label[i]);
        if (c0 == '|') {
            out.push_back('.');
            ++i;
        } else if (i + 2 < label.size() && c0 == 0xE0 &&
                   static_cast<unsigned char>(label[i + 1]) == 0xA5 &&
                   (static_cast<unsigned char>(label[i + 2]) == 0xA4 || static_cast<unsigned char>(label[i + 2]) == 0xA5)) {
            out.push_back('.');
            i += 3;
        } else if (i + 2 < label.size() && c0 == 0xE1 &&
                   static_cast<unsigned char>(label[i + 1]) == 0xB1 &&
                   static_cast<unsigned char>(label[i + 2]) == 0xBE) {
            out.push_back('.');
            i += 3;
        } else if (i + 1 < label.size() && c0 == 0xDB &&
                   static_cast<unsigned char>(label[i + 1]) == 0x94) {
            out.push_back('.');
            i += 2;
        } else {
            out.push_back(label[i]);
            ++i;
        }
    }
    // Collapse accidental ".." from multi-char labels like "᱾।" -> "." (keep "..." ellipsis)
    if (out == "..") {
        return ".";
    }
    return out;
}

std::string trim_and_tidy(const std::string & s) {
    size_t start = 0;
    while (start < s.size() && (s[start] == ' ' || s[start] == '\t' || s[start] == '\r' || s[start] == '\n')) {
        ++start;
    }
    size_t end = s.size();
    while (end > start && (s[end - 1] == ' ' || s[end - 1] == '\t' || s[end - 1] == '\r' || s[end - 1] == '\n')) {
        --end;
    }
    return s.substr(start, end - start);
}

}  // namespace

struct CadencePunctuator {
    std::mutex mutex;

    int    fd        = -1;
    void * mmap_base = nullptr;
    size_t mmap_size = 0;

    gguf_context *  gguf_ctx    = nullptr;
    ggml_context *  weights_ctx = nullptr;
    ggml_backend_t  backend     = nullptr;
    ggml_gallocr_t  allocr      = nullptr;

    // Hyperparameters
    int   vocab_size            = 262144;
    int   hidden_size           = 640;
    int   intermediate_size     = 2048;
    int   n_layers              = 18;
    int   n_heads               = 4;
    int   n_kv_heads            = 1;
    int   head_dim              = 256;
    int   num_labels            = 31;
    int   bos_token_id          = 2;
    int   eos_token_id          = 1;
    int   pad_token_id          = 0;
    int   unk_token_id          = 3;
    float rms_norm_eps          = 1e-6f;
    float rope_local_theta      = 10000.0f;
    float rope_global_theta     = 1000000.0f;
    float query_pre_attn_scalar = 256.0f;
    int   n_threads             = 4;

    // Weight tensors (pointing directly into mmap_base)
    ggml_tensor *             embed_tokens = nullptr;
    ggml_tensor *             final_norm   = nullptr;
    ggml_tensor *             lm_head_w    = nullptr;
    ggml_tensor *             lm_head_b    = nullptr;
    std::vector<LayerTensors> layers;

    // Embedded BPE tokenizer + labels
    std::vector<std::string>                     vocab;
    std::unordered_map<std::string, int32_t>     piece_to_id;
    std::unordered_map<uint64_t, MergeInfo>      merges;
    std::vector<std::string>                     labels;
    int32_t                                      byte_token_ids[256];

    std::vector<int32_t> tokenize(const std::string & input) const {
        // 1. Normalizer: replace ASCII space ' ' with Metaspace '▁' (U+2581)
        std::string norm;
        norm.reserve(input.size() + 32);
        for (char c : input) {
            if (c == ' ') {
                norm += "\xe2\x96\x81";
            } else {
                norm.push_back(c);
            }
        }

        // 2. Split into initial UTF-8 codepoint symbols (with <0xXX> byte fallback)
        std::vector<int32_t> syms;
        syms.reserve(norm.size());
        size_t pos = 0;
        while (pos < norm.size()) {
            int len = utf8_char_len(static_cast<unsigned char>(norm[pos]));
            if (pos + static_cast<size_t>(len) > norm.size()) {
                len = 1;
            }
            std::string cp = norm.substr(pos, static_cast<size_t>(len));
            auto it = piece_to_id.find(cp);
            if (it != piece_to_id.end()) {
                syms.push_back(it->second);
            } else {
                for (int b = 0; b < len; ++b) {
                    uint8_t byte_val = static_cast<uint8_t>(norm[pos + static_cast<size_t>(b)]);
                    int32_t bid = byte_token_ids[byte_val];
                    syms.push_back(bid >= 0 ? bid : unk_token_id);
                }
            }
            pos += static_cast<size_t>(len);
        }

        // 3. Greedy BPE merge by lowest merge rank
        while (syms.size() >= 2) {
            int32_t best_rank   = std::numeric_limits<int32_t>::max();
            int32_t best_merged = -1;
            size_t  best_idx    = std::string::npos;

            for (size_t i = 0; i + 1 < syms.size(); ++i) {
                auto it = merges.find(pack_pair(syms[i], syms[i + 1]));
                if (it != merges.end() && it->second.rank < best_rank) {
                    best_rank   = it->second.rank;
                    best_merged = it->second.merged_id;
                    best_idx    = i;
                }
            }
            if (best_idx == std::string::npos) {
                break;
            }
            syms[best_idx] = best_merged;
            syms.erase(syms.begin() + static_cast<std::ptrdiff_t>(best_idx + 1));
        }

        // 4. Prepend <bos> (matching HuggingFace post_processor TemplateProcessing)
        std::vector<int32_t> out;
        out.reserve(syms.size() + 1);
        out.push_back(bos_token_id);
        out.insert(out.end(), syms.begin(), syms.end());
        return out;
    }

    std::string decode_with_predictions(
        const std::vector<int32_t> & token_ids,
        const std::vector<int32_t> & pred_labels,
        bool                         latin_only) const {

        std::string raw;
        raw.reserve(token_ids.size() * 8);

        for (size_t i = 0; i < token_ids.size(); ++i) {
            int32_t tid = token_ids[i];
            if (tid == bos_token_id || tid == eos_token_id || tid == pad_token_id) {
                continue;
            }
            if (tid >= 0 && tid < static_cast<int32_t>(vocab.size())) {
                const std::string & piece = vocab[static_cast<size_t>(tid)];
                uint8_t b = 0;
                if (parse_byte_token(piece, b)) {
                    raw.push_back(static_cast<char>(b));
                } else {
                    raw += piece;
                }
            }
            if (i < pred_labels.size()) {
                int32_t lid = pred_labels[i];
                if (lid > 0 && lid < static_cast<int32_t>(labels.size())) {
                    const std::string & lbl = labels[static_cast<size_t>(lid)];
                    if (lbl != "O") {
                        raw += latin_only ? normalize_label_for_latin(lbl) : lbl;
                    }
                }
            }
        }

        // Replace Metaspace '▁' (U+2581 = E2 96 81) back with ASCII space
        std::string out;
        out.reserve(raw.size());
        for (size_t i = 0; i < raw.size();) {
            if (i + 2 < raw.size() &&
                static_cast<unsigned char>(raw[i]) == 0xE2 &&
                static_cast<unsigned char>(raw[i + 1]) == 0x96 &&
                static_cast<unsigned char>(raw[i + 2]) == 0x81) {
                out.push_back(' ');
                i += 3;
            } else {
                out.push_back(raw[i]);
                ++i;
            }
        }
        return trim_and_tidy(out);
    }
};

namespace {

bool read_u32_kv(const gguf_context * ctx, const char * key, int & out) {
    int64_t id = gguf_find_key(ctx, key);
    if (id < 0) return false;
    out = static_cast<int>(gguf_get_val_u32(ctx, id));
    return true;
}

bool read_f32_kv(const gguf_context * ctx, const char * key, float & out) {
    int64_t id = gguf_find_key(ctx, key);
    if (id < 0) return false;
    out = gguf_get_val_f32(ctx, id);
    return true;
}

ggml_tensor * require_tensor(ggml_context * ctx, const std::string & name, std::string & err) {
    ggml_tensor * t = ggml_get_tensor(ctx, name.c_str());
    if (t == nullptr) {
        err = "Missing Cadence tensor: " + name;
    }
    return t;
}

}  // namespace

CadencePunctuator * cadence_load_file(const char * path, int n_threads, std::string & out_error) {
    if (path == nullptr || path[0] == '\0') {
        out_error = "Punctuator path is empty";
        return nullptr;
    }

    auto t0 = std::chrono::steady_clock::now();

    int fd = open(path, O_RDONLY);
    if (fd < 0) {
        out_error = std::string("Cannot open punctuator file: ") + path;
        return nullptr;
    }

    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        out_error = "Invalid punctuator file size";
        return nullptr;
    }

    void * base = mmap(nullptr, static_cast<size_t>(st.st_size), PROT_READ, MAP_PRIVATE, fd, 0);
    if (base == MAP_FAILED) {
        close(fd);
        out_error = "mmap failed for punctuator GGUF";
        return nullptr;
    }

    ggml_context * weights_ctx = nullptr;
    gguf_init_params gparams{
        /*no_alloc=*/true,
        /*ctx=*/&weights_ctx,
    };
    gguf_context * gguf = gguf_init_from_file(path, gparams);
    if (gguf == nullptr || weights_ctx == nullptr) {
        if (gguf != nullptr) gguf_free(gguf);
        if (weights_ctx != nullptr) ggml_free(weights_ctx);
        munmap(base, static_cast<size_t>(st.st_size));
        close(fd);
        out_error = "gguf_init_from_file failed (invalid Cadence GGUF)";
        return nullptr;
    }

    auto * p = new CadencePunctuator();
    p->fd          = fd;
    p->mmap_base   = base;
    p->mmap_size   = static_cast<size_t>(st.st_size);
    p->gguf_ctx    = gguf;
    p->weights_ctx = weights_ctx;
    p->n_threads   = n_threads > 0 ? n_threads : 4;
    std::fill(std::begin(p->byte_token_ids), std::end(p->byte_token_ids), -1);

    // Bind every ggml_tensor's data pointer straight into read-only mmap pages (zero-copy!)
    const size_t data_offset = gguf_get_data_offset(gguf);
    const int64_t n_tensors  = gguf_get_n_tensors(gguf);
    auto * bytes_base        = static_cast<uint8_t *>(base);
    for (int64_t i = 0; i < n_tensors; ++i) {
        const char * name = gguf_get_tensor_name(gguf, i);
        ggml_tensor * t   = ggml_get_tensor(weights_ctx, name);
        if (t != nullptr) {
            size_t off = data_offset + gguf_get_tensor_offset(gguf, i);
            t->data    = bytes_base + off;
        }
    }

    // Read hyperparameters
    read_u32_kv(gguf, "cadence.vocab_size", p->vocab_size);
    read_u32_kv(gguf, "cadence.hidden_size", p->hidden_size);
    read_u32_kv(gguf, "cadence.intermediate_size", p->intermediate_size);
    read_u32_kv(gguf, "cadence.num_hidden_layers", p->n_layers);
    read_u32_kv(gguf, "cadence.num_attention_heads", p->n_heads);
    read_u32_kv(gguf, "cadence.num_key_value_heads", p->n_kv_heads);
    read_u32_kv(gguf, "cadence.head_dim", p->head_dim);
    read_u32_kv(gguf, "cadence.num_labels", p->num_labels);
    read_u32_kv(gguf, "cadence.bos_token_id", p->bos_token_id);
    read_u32_kv(gguf, "cadence.eos_token_id", p->eos_token_id);
    read_u32_kv(gguf, "cadence.pad_token_id", p->pad_token_id);
    read_f32_kv(gguf, "cadence.rms_norm_eps", p->rms_norm_eps);
    read_f32_kv(gguf, "cadence.rope_local_theta", p->rope_local_theta);
    read_f32_kv(gguf, "cadence.rope_global_theta", p->rope_global_theta);
    read_f32_kv(gguf, "cadence.query_pre_attn_scalar", p->query_pre_attn_scalar);

    // Labels
    int64_t labels_key = gguf_find_key(gguf, "cadence.labels");
    if (labels_key < 0) {
        out_error = "Missing cadence.labels in GGUF";
        cadence_free(p);
        return nullptr;
    }
    size_t n_lbl = gguf_get_arr_n(gguf, labels_key);
    p->labels.reserve(n_lbl);
    for (size_t i = 0; i < n_lbl; ++i) {
        const char * s = gguf_get_arr_str(gguf, labels_key, i);
        p->labels.emplace_back(s ? s : "O");
    }

    // Vocab
    int64_t vocab_key = gguf_find_key(gguf, "cadence.vocab");
    if (vocab_key < 0) {
        out_error = "Missing cadence.vocab in GGUF";
        cadence_free(p);
        return nullptr;
    }
    size_t n_vocab = gguf_get_arr_n(gguf, vocab_key);
    p->vocab.resize(n_vocab);
    p->piece_to_id.reserve(n_vocab);
    for (size_t i = 0; i < n_vocab; ++i) {
        const char * s = gguf_get_arr_str(gguf, vocab_key, i);
        std::string piece(s ? s : "");
        p->vocab[i] = piece;
        if (!piece.empty()) {
            p->piece_to_id.emplace(piece, static_cast<int32_t>(i));
            uint8_t b = 0;
            if (parse_byte_token(piece, b)) {
                p->byte_token_ids[b] = static_cast<int32_t>(i);
            }
        }
    }

    // Pre-indexed BPE merge triples [left_id, right_id, merged_id]
    int64_t merges_key = gguf_find_key(gguf, "cadence.merge_triples");
    if (merges_key >= 0) {
        size_t n_vals = gguf_get_arr_n(gguf, merges_key);
        size_t n_triples = n_vals / 3;
        const auto * data = static_cast<const int32_t *>(gguf_get_arr_data(gguf, merges_key));
        p->merges.reserve(n_triples);
        for (size_t i = 0; i < n_triples; ++i) {
            int32_t lid = data[i * 3 + 0];
            int32_t rid = data[i * 3 + 1];
            int32_t mid = data[i * 3 + 2];
            p->merges.emplace(pack_pair(lid, rid), MergeInfo{static_cast<int32_t>(i), mid});
        }
    }

    // Layer types
    std::vector<int32_t> is_global(static_cast<size_t>(p->n_layers), 0);
    int64_t lt_key = gguf_find_key(gguf, "cadence.layer_is_global");
    if (lt_key >= 0) {
        size_t n_lt = std::min(static_cast<size_t>(p->n_layers), gguf_get_arr_n(gguf, lt_key));
        const auto * lt_data = static_cast<const int32_t *>(gguf_get_arr_data(gguf, lt_key));
        for (size_t i = 0; i < n_lt; ++i) {
            is_global[i] = lt_data[i];
        }
    }

    // Resolve weight tensors
    p->embed_tokens = require_tensor(weights_ctx, "model.embed_tokens.weight", out_error);
    p->final_norm   = require_tensor(weights_ctx, "model.norm.weight", out_error);
    p->lm_head_w    = require_tensor(weights_ctx, "lm_head.1.weight", out_error);
    p->lm_head_b    = require_tensor(weights_ctx, "lm_head.1.bias", out_error);
    if (!out_error.empty()) {
        cadence_free(p);
        return nullptr;
    }

    p->layers.resize(static_cast<size_t>(p->n_layers));
    for (int l = 0; l < p->n_layers; ++l) {
        std::string pfx = "model.layers." + std::to_string(l) + ".";
        auto & L = p->layers[static_cast<size_t>(l)];
        L.is_global    = (is_global[static_cast<size_t>(l)] != 0);
        L.input_norm   = require_tensor(weights_ctx, pfx + "input_layernorm.weight", out_error);
        L.q_proj       = require_tensor(weights_ctx, pfx + "self_attn.q_proj.weight", out_error);
        L.k_proj       = require_tensor(weights_ctx, pfx + "self_attn.k_proj.weight", out_error);
        L.v_proj       = require_tensor(weights_ctx, pfx + "self_attn.v_proj.weight", out_error);
        L.q_norm       = require_tensor(weights_ctx, pfx + "self_attn.q_norm.weight", out_error);
        L.k_norm       = require_tensor(weights_ctx, pfx + "self_attn.k_norm.weight", out_error);
        L.o_proj       = require_tensor(weights_ctx, pfx + "self_attn.o_proj.weight", out_error);
        L.post_attn_ln = require_tensor(weights_ctx, pfx + "post_attention_layernorm.weight", out_error);
        L.pre_ffn_ln   = require_tensor(weights_ctx, pfx + "pre_feedforward_layernorm.weight", out_error);
        L.gate_proj    = require_tensor(weights_ctx, pfx + "mlp.gate_proj.weight", out_error);
        L.up_proj      = require_tensor(weights_ctx, pfx + "mlp.up_proj.weight", out_error);
        L.down_proj    = require_tensor(weights_ctx, pfx + "mlp.down_proj.weight", out_error);
        L.post_ffn_ln  = require_tensor(weights_ctx, pfx + "post_feedforward_layernorm.weight", out_error);
        if (!out_error.empty()) {
            cadence_free(p);
            return nullptr;
        }
    }

    p->backend = ggml_backend_cpu_init();
    if (p->backend == nullptr) {
        out_error = "ggml_backend_cpu_init failed";
        cadence_free(p);
        return nullptr;
    }
    ggml_backend_cpu_set_n_threads(p->backend, p->n_threads);
    p->allocr = ggml_gallocr_new(ggml_backend_get_default_buffer_type(p->backend));

    auto t1 = std::chrono::steady_clock::now();
    float ms = std::chrono::duration<float, std::milli>(t1 - t0).count();
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Loaded Cadence-Fast GGUF (%d layers, %zu vocab, %zu merges, %d threads) in %.1f ms",
        p->n_layers,
        p->vocab.size(),
        p->merges.size(),
        p->n_threads,
        static_cast<double>(ms));

    return p;
}

void cadence_free(CadencePunctuator * p) {
    if (p == nullptr) return;
    {
        std::lock_guard<std::mutex> lock(p->mutex);
        if (p->allocr != nullptr) {
            ggml_gallocr_free(p->allocr);
            p->allocr = nullptr;
        }
        if (p->backend != nullptr) {
            ggml_backend_free(p->backend);
            p->backend = nullptr;
        }
        if (p->weights_ctx != nullptr) {
            ggml_free(p->weights_ctx);
            p->weights_ctx = nullptr;
        }
        if (p->gguf_ctx != nullptr) {
            gguf_free(p->gguf_ctx);
            p->gguf_ctx = nullptr;
        }
        if (p->mmap_base != nullptr && p->mmap_base != MAP_FAILED) {
            munmap(p->mmap_base, p->mmap_size);
            p->mmap_base = nullptr;
        }
        if (p->fd >= 0) {
            close(p->fd);
            p->fd = -1;
        }
    }
    delete p;
    __android_log_print(ANDROID_LOG_INFO, kTag, "Cadence-Fast unloaded");
}

bool cadence_punctuate(
    CadencePunctuator * p,
    const std::string & input_utf8,
    bool                latin_only,
    int                 sensitivity,
    std::string &       out_utf8,
    float &             out_ms,
    std::string &       out_error) {

    out_ms = 0.0f;
    if (p == nullptr) {
        out_error = "Punctuator not loaded";
        return false;
    }
    if (input_utf8.empty()) {
        out_utf8.clear();
        return true;
    }

    std::lock_guard<std::mutex> lock(p->mutex);
    auto t0 = std::chrono::steady_clock::now();

    std::vector<int32_t> token_ids = p->tokenize(input_utf8);
    if (token_ids.size() <= 1) {
        out_utf8 = input_utf8;
        return true;
    }

    // Clamp overly long utterances to 512 tokens to bound compute memory
    if (token_ids.size() > 512) {
        token_ids.resize(512);
    }
    const int n_tok = static_cast<int>(token_ids.size());

    // Build ggml compute graph (no_alloc = true; gallocr allocates tensor buffers cleanly)
    const size_t graph_mem = ggml_tensor_overhead() * 2048 + ggml_graph_overhead_custom(4096, false);
    std::vector<uint8_t> graph_buf(graph_mem);
    ggml_init_params cparams{
        /*mem_size=*/graph_buf.size(),
        /*mem_buffer=*/graph_buf.data(),
        /*no_alloc=*/true,
    };
    ggml_context * ctx = ggml_init(cparams);
    if (ctx == nullptr) {
        out_error = "Failed to init ggml graph context";
        return false;
    }

    ggml_cgraph * gf = ggml_new_graph_custom(ctx, 4096, false);

    ggml_tensor * inp_tokens = ggml_new_tensor_1d(ctx, GGML_TYPE_I32, n_tok);
    ggml_set_input(inp_tokens);

    ggml_tensor * inp_pos = ggml_new_tensor_1d(ctx, GGML_TYPE_I32, n_tok);
    ggml_set_input(inp_pos);

    // 1. Embeddings scaled by sqrt(hidden_size) per Gemma-3
    ggml_tensor * x = ggml_get_rows(ctx, p->embed_tokens, inp_tokens);
    x = ggml_scale(ctx, x, std::sqrt(static_cast<float>(p->hidden_size)));

    const float attn_scale = 1.0f / std::sqrt(p->query_pre_attn_scalar);

    // 2. 18 bidirectional Gemma-3 layers
    for (int l = 0; l < p->n_layers; ++l) {
        const auto & L = p->layers[static_cast<size_t>(l)];

        ggml_tensor * residual = x;

        ggml_tensor * h = ggml_rms_norm(ctx, x, p->rms_norm_eps);
        h = ggml_mul(ctx, h, L.input_norm);

        ggml_tensor * Q = ggml_mul_mat(ctx, L.q_proj, h);
        ggml_tensor * K = ggml_mul_mat(ctx, L.k_proj, h);
        ggml_tensor * V = ggml_mul_mat(ctx, L.v_proj, h);

        Q = ggml_reshape_3d(ctx, Q, p->head_dim, p->n_heads, n_tok);
        K = ggml_reshape_3d(ctx, K, p->head_dim, p->n_kv_heads, n_tok);
        V = ggml_reshape_3d(ctx, V, p->head_dim, p->n_kv_heads, n_tok);

        // Gemma-3 QK RMSNorm before RoPE
        Q = ggml_rms_norm(ctx, Q, p->rms_norm_eps);
        Q = ggml_mul(ctx, Q, L.q_norm);
        K = ggml_rms_norm(ctx, K, p->rms_norm_eps);
        K = ggml_mul(ctx, K, L.k_norm);

        // NeoX split-half RoPE (local 10k vs global 1M every 6th layer)
        const float freq_base = L.is_global ? p->rope_global_theta : p->rope_local_theta;
        Q = ggml_rope_ext(ctx, Q, inp_pos, nullptr, p->head_dim, GGML_ROPE_TYPE_NEOX, 0, freq_base, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f);
        K = ggml_rope_ext(ctx, K, inp_pos, nullptr, p->head_dim, GGML_ROPE_TYPE_NEOX, 0, freq_base, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f);

        // Bidirectional GQA attention (no causal mask!)
        // Qp: [head_dim, n_tok, n_heads], Kp: [head_dim, n_tok, n_kv_heads]
        ggml_tensor * Qp = ggml_permute(ctx, Q, 0, 2, 1, 3);
        ggml_tensor * Kp = ggml_permute(ctx, K, 0, 2, 1, 3);
        ggml_tensor * scores = ggml_mul_mat(ctx, Kp, Qp);  // [n_tok_kv, n_tok_q, n_heads]
        ggml_tensor * probs  = ggml_soft_max_ext(ctx, scores, nullptr, attn_scale, 0.0f);

        // V_t: [n_tok_kv, head_dim, n_kv_heads]
        ggml_tensor * Vt = ggml_cont(ctx, ggml_permute(ctx, V, 1, 2, 0, 3));
        ggml_tensor * attn_out = ggml_mul_mat(ctx, Vt, probs);  // [head_dim, n_tok_q, n_heads]

        // Merge heads back to [head_dim * n_heads, n_tok]
        attn_out = ggml_cont(ctx, ggml_permute(ctx, attn_out, 0, 2, 1, 3));
        attn_out = ggml_reshape_2d(ctx, attn_out, p->head_dim * p->n_heads, n_tok);

        ggml_tensor * attn_proj = ggml_mul_mat(ctx, L.o_proj, attn_out);
        attn_proj = ggml_rms_norm(ctx, attn_proj, p->rms_norm_eps);
        attn_proj = ggml_mul(ctx, attn_proj, L.post_attn_ln);

        x = ggml_add(ctx, residual, attn_proj);

        // Feedforward block (pre-norm -> GeGLU -> post-norm -> residual)
        residual = x;
        ggml_tensor * f_in = ggml_rms_norm(ctx, x, p->rms_norm_eps);
        f_in = ggml_mul(ctx, f_in, L.pre_ffn_ln);

        ggml_tensor * gate = ggml_mul_mat(ctx, L.gate_proj, f_in);
        gate = ggml_gelu(ctx, gate);
        ggml_tensor * up   = ggml_mul_mat(ctx, L.up_proj, f_in);
        ggml_tensor * ffn  = ggml_mul(ctx, gate, up);
        ffn = ggml_mul_mat(ctx, L.down_proj, ffn);
        ffn = ggml_rms_norm(ctx, ffn, p->rms_norm_eps);
        ffn = ggml_mul(ctx, ffn, L.post_ffn_ln);

        x = ggml_add(ctx, residual, ffn);
    }

    // 3. Final RMSNorm + 31-class linear head
    x = ggml_rms_norm(ctx, x, p->rms_norm_eps);
    x = ggml_mul(ctx, x, p->final_norm);

    ggml_tensor * logits = ggml_mul_mat(ctx, p->lm_head_w, x);  // [num_labels, n_tok]
    logits = ggml_add(ctx, logits, p->lm_head_b);
    ggml_set_output(logits);

    ggml_build_forward_expand(gf, logits);

    if (!ggml_gallocr_alloc_graph(p->allocr, gf)) {
        ggml_free(ctx);
        out_error = "ggml_gallocr_alloc_graph failed";
        return false;
    }

    std::vector<int32_t> positions(static_cast<size_t>(n_tok));
    for (int i = 0; i < n_tok; ++i) {
        positions[static_cast<size_t>(i)] = i;
    }

    ggml_backend_tensor_set(inp_tokens, token_ids.data(), 0, static_cast<size_t>(n_tok) * sizeof(int32_t));
    ggml_backend_tensor_set(inp_pos, positions.data(), 0, static_cast<size_t>(n_tok) * sizeof(int32_t));

    ggml_status st = ggml_backend_graph_compute(p->backend, gf);
    if (st != GGML_STATUS_SUCCESS) {
        ggml_free(ctx);
        out_error = "Cadence graph compute failed";
        return false;
    }

    std::vector<float> logits_host(static_cast<size_t>(p->num_labels) * static_cast<size_t>(n_tok));
    ggml_backend_tensor_get(logits, logits_host.data(), 0, logits_host.size() * sizeof(float));
    ggml_free(ctx);

    // Resolve core speech punctuation label ids so sensitivity tuning ONLY boosts
    // natural speech punctuation (',', '.', '।', '?', '!') and NEVER stray brackets/quotes/hyphens.
    int q_id     = -1;
    int danda_id = -1;
    int dot_id   = -1;
    std::vector<uint8_t> is_core_punct(static_cast<size_t>(p->num_labels), 0);
    for (int j = 1; j < static_cast<int>(p->labels.size()); ++j) {
        const std::string & lbl = p->labels[static_cast<size_t>(j)];
        if (lbl == "?") {
            q_id = j;
            is_core_punct[static_cast<size_t>(j)] = 1;
        } else if (lbl == "\xe0\xa5\xa4") {
            danda_id = j;
            is_core_punct[static_cast<size_t>(j)] = 1;
        } else if (lbl == ".") {
            dot_id = j;
            is_core_punct[static_cast<size_t>(j)] = 1;
        } else if (lbl == "," || lbl == "!") {
            is_core_punct[static_cast<size_t>(j)] = 1;
        }
    }

    // Calibrated word-boundary sensitivity:
    // 0 = Conservative (raw argmax), 1 = Balanced (natural comma recovery, no false ?), 2 = Expressive
    const float punct_boost = (sensitivity == 1) ? 0.65f : (sensitivity >= 2 ? 1.15f : 0.0f);
    const float q_boost     = (sensitivity >= 2) ? 0.55f : 0.0f;

    auto starts_with_metaspace = [&](int32_t tid) -> bool {
        if (tid < 0 || tid >= static_cast<int32_t>(p->vocab.size())) return false;
        const std::string & s = p->vocab[static_cast<size_t>(tid)];
        return s.size() >= 3 &&
               static_cast<unsigned char>(s[0]) == 0xE2 &&
               static_cast<unsigned char>(s[1]) == 0x96 &&
               static_cast<unsigned char>(s[2]) == 0x81;
    };

    std::vector<int32_t> preds(static_cast<size_t>(n_tok), 0);
    for (int i = 0; i < n_tok; ++i) {
        const float * row = logits_host.data() + static_cast<size_t>(i) * static_cast<size_t>(p->num_labels);
        const bool is_word_end = (i == n_tok - 1) || starts_with_metaspace(token_ids[static_cast<size_t>(i + 1)]);

        int   best_j = 0;
        float best_v = row[0];
        for (int j = 1; j < p->num_labels; ++j) {
            float v = row[j];
            if (is_word_end && is_core_punct[static_cast<size_t>(j)]) {
                v += punct_boost;
            }
            if (is_word_end && i == n_tok - 1 && j == q_id && q_boost > 0.0f) {
                float stop_ref = -1e9f;
                if (danda_id >= 0) stop_ref = std::max(stop_ref, row[danda_id] + punct_boost);
                if (dot_id >= 0)   stop_ref = std::max(stop_ref, row[dot_id] + punct_boost);
                if (v + q_boost > stop_ref && v > (row[0] - 0.8f)) {
                    v += q_boost;
                }
            }
            if (v > best_v) {
                best_v = v;
                best_j = j;
            }
        }
        preds[static_cast<size_t>(i)] = best_j;
    }

    out_utf8 = p->decode_with_predictions(token_ids, preds, latin_only);

    auto t1 = std::chrono::steady_clock::now();
    out_ms = std::chrono::duration<float, std::milli>(t1 - t0).count();
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Punctuated %d tokens in %.1f ms -> %s",
        n_tok,
        static_cast<double>(out_ms),
        out_utf8.c_str());

    return true;
}

}  // namespace neptype
