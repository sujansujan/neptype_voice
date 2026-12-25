#include "cadence_punct.h"

#include "ggml.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"

#include <android/log.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>
#include <vector>

namespace neptype {

namespace {

constexpr const char * kTag = "NepTypeCadence";

// GGUF v3 value type constants
constexpr uint32_t kGgufTypeUint8   = 0;
constexpr uint32_t kGgufTypeInt8    = 1;
constexpr uint32_t kGgufTypeUint16  = 2;
constexpr uint32_t kGgufTypeInt16   = 3;
constexpr uint32_t kGgufTypeUint32  = 4;
constexpr uint32_t kGgufTypeInt32   = 5;
constexpr uint32_t kGgufTypeFloat32 = 6;
constexpr uint32_t kGgufTypeBool    = 7;
constexpr uint32_t kGgufTypeString  = 8;
constexpr uint32_t kGgufTypeArray   = 9;
constexpr uint32_t kGgufTypeUint64  = 10;
constexpr uint32_t kGgufTypeInt64   = 11;
constexpr uint32_t kGgufTypeFloat64 = 12;

struct VocabLookupEntry {
    std::string_view piece;
    int32_t          id;
};

struct MergeEntry {
    uint64_t pair;
    int32_t  rank;
    int32_t  merged_id;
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

inline size_t align_up(size_t v, size_t a) {
    return (a > 1) ? ((v + a - 1) / a) * a : v;
}

int utf8_char_len(unsigned char c) {
    if ((c & 0x80u) == 0) return 1;
    if ((c & 0xE0u) == 0xC0u) return 2;
    if ((c & 0xF0u) == 0xE0u) return 3;
    if ((c & 0xF8u) == 0xF0u) return 4;
    return 1;
}

bool parse_byte_token(std::string_view s, uint8_t & out_byte) {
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
    // Replace Devanagari danda (।), double danda (॥), Ol Chiki (᱾), Urdu stop (۔), or '|' with '.'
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

// Lightweight bounds-checked reader over mmap'd GGUF bytes (zero copies!).
struct MemReader {
    const uint8_t * data = nullptr;
    size_t          size = 0;
    size_t          pos  = 0;

    bool has(size_t n) const { return n <= size && pos <= size - n; }

    template <typename T>
    bool read(T & out) {
        if (!has(sizeof(T))) return false;
        std::memcpy(&out, data + pos, sizeof(T));
        pos += sizeof(T);
        return true;
    }

    bool read_sv(std::string_view & out) {
        uint64_t len = 0;
        if (!read(len)) return false;
        if (!has(static_cast<size_t>(len))) return false;
        out = std::string_view(reinterpret_cast<const char *>(data + pos), static_cast<size_t>(len));
        pos += static_cast<size_t>(len);
        return true;
    }

    bool skip_value(uint32_t vtype) {
        switch (vtype) {
            case kGgufTypeUint8:
            case kGgufTypeInt8:
            case kGgufTypeBool:
                if (!has(1)) return false;
                pos += 1;
                return true;
            case kGgufTypeUint16:
            case kGgufTypeInt16:
                if (!has(2)) return false;
                pos += 2;
                return true;
            case kGgufTypeUint32:
            case kGgufTypeInt32:
            case kGgufTypeFloat32:
                if (!has(4)) return false;
                pos += 4;
                return true;
            case kGgufTypeUint64:
            case kGgufTypeInt64:
            case kGgufTypeFloat64:
                if (!has(8)) return false;
                pos += 8;
                return true;
            case kGgufTypeString: {
                std::string_view sv;
                return read_sv(sv);
            }
            case kGgufTypeArray: {
                uint32_t elem_type = 0;
                uint64_t count = 0;
                if (!read(elem_type) || !read(count)) return false;
                if (elem_type == kGgufTypeString) {
                    for (uint64_t i = 0; i < count; ++i) {
                        std::string_view sv;
                        if (!read_sv(sv)) return false;
                    }
                    return true;
                }
                size_t esz = 0;
                switch (elem_type) {
                    case kGgufTypeUint8:
                    case kGgufTypeInt8:
                    case kGgufTypeBool:    esz = 1; break;
                    case kGgufTypeUint16:
                    case kGgufTypeInt16:   esz = 2; break;
                    case kGgufTypeUint32:
                    case kGgufTypeInt32:
                    case kGgufTypeFloat32: esz = 4; break;
                    case kGgufTypeUint64:
                    case kGgufTypeInt64:
                    case kGgufTypeFloat64: esz = 8; break;
                    default: return false;
                }
                if (count > size / esz) return false;
                size_t total = static_cast<size_t>(count) * esz;
                if (!has(total)) return false;
                pos += total;
                return true;
            }
            default:
                return false;
        }
    }
};

ggml_backend_buffer_type_t find_cpu_kleidiai_buft() {
    ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (dev == nullptr) return nullptr;
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(dev);
    if (reg == nullptr) return nullptr;
    using get_extra_bufts_fn = ggml_backend_buffer_type_t * (*)(ggml_backend_dev_t);
    auto fn = reinterpret_cast<get_extra_bufts_fn>(
        ggml_backend_reg_get_proc_address(reg, "ggml_backend_dev_get_extra_bufts"));
    if (fn == nullptr) return nullptr;
    ggml_backend_buffer_type_t * bufts = fn(dev);
    if (bufts == nullptr) return nullptr;
    for (size_t i = 0; bufts[i] != nullptr; ++i) {
        const char * name = ggml_backend_buft_name(bufts[i]);
        if (name != nullptr && std::strcmp(name, "CPU_KLEIDIAI") == 0) {
            return bufts[i];
        }
    }
    return nullptr;
}

}  // namespace

struct CadencePunctuator {
    std::mutex mutex;

    int             fd         = -1;
    void *          mmap_raw   = nullptr;  // page-aligned pointer passed to munmap
    size_t          mmap_len   = 0;
    const uint8_t * gguf_base  = nullptr;  // logical start of GGUF within mmap_raw
    size_t          gguf_size  = 0;

    ggml_context *        weights_ctx = nullptr;
    ggml_backend_t        backend     = nullptr;
    ggml_backend_buffer_t repack_buf  = nullptr;
    ggml_gallocr_t        allocr      = nullptr;
    std::vector<uint8_t>  graph_buf;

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

    // Weight tensors (embed_tokens & 1D norms point into mmap; 2D layer matrices repacked into CPU_KLEIDIAI)
    ggml_tensor *             embed_tokens = nullptr;
    ggml_tensor *             final_norm   = nullptr;
    ggml_tensor *             lm_head_w    = nullptr;
    ggml_tensor *             lm_head_b    = nullptr;
    std::vector<LayerTensors> layers;

    // Compact zero-copy tokenizer backed directly by mmap pages (~60 MB less RAM than unordered_map!)
    std::vector<std::string_view> vocab;
    std::vector<VocabLookupEntry> piece_sorted;
    std::vector<MergeEntry>       merges_sorted;
    std::vector<std::string>      labels;
    int32_t                       byte_token_ids[256];

    int32_t find_piece_id(std::string_view piece) const {
        auto it = std::lower_bound(
            piece_sorted.begin(),
            piece_sorted.end(),
            piece,
            [](const VocabLookupEntry & e, std::string_view key) { return e.piece < key; });
        if (it != piece_sorted.end() && it->piece == piece) {
            return it->id;
        }
        return -1;
    }

    const MergeEntry * find_merge(uint64_t pair) const {
        auto it = std::lower_bound(
            merges_sorted.begin(),
            merges_sorted.end(),
            pair,
            [](const MergeEntry & e, uint64_t key) { return e.pair < key; });
        if (it != merges_sorted.end() && it->pair == pair) {
            return &(*it);
        }
        return nullptr;
    }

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
            std::string_view cp(norm.data() + pos, static_cast<size_t>(len));
            int32_t pid = find_piece_id(cp);
            if (pid >= 0) {
                syms.push_back(pid);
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
                const MergeEntry * m = find_merge(pack_pair(syms[i], syms[i + 1]));
                if (m != nullptr && m->rank < best_rank) {
                    best_rank   = m->rank;
                    best_merged = m->merged_id;
                    best_idx    = i;
                }
            }
            if (best_idx == std::string::npos) {
                break;
            }
            syms[best_idx] = best_merged;
            syms.erase(syms.begin() + static_cast<std::ptrdiff_t>(best_idx + 1));
        }

        // 4. Prepend <bos>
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
                std::string_view piece = vocab[static_cast<size_t>(tid)];
                uint8_t b = 0;
                if (parse_byte_token(piece, b)) {
                    raw.push_back(static_cast<char>(b));
                } else {
                    raw.append(piece.data(), piece.size());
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

ggml_tensor * require_tensor(ggml_context * ctx, const std::string & name, std::string & err) {
    ggml_tensor * t = ggml_get_tensor(ctx, name.c_str());
    if (t == nullptr) {
        err = "Missing Cadence tensor: " + name;
    }
    return t;
}

struct ParsedTensorDesc {
    std::string_view name;
    int              n_dims = 0;
    int64_t          ne[4]  = {1, 1, 1, 1};
    ggml_type        type   = GGML_TYPE_F32;
    uint64_t         offset = 0;
};

CadencePunctuator * cadence_load_mapped(
    int             owned_fd,
    void *          mmap_raw,
    size_t          mmap_len,
    const uint8_t * gguf_base,
    size_t          gguf_size,
    int             n_threads,
    std::string &   out_error) {

    auto t0 = std::chrono::steady_clock::now();

    auto * p      = new CadencePunctuator();
    p->fd         = owned_fd;
    p->mmap_raw   = mmap_raw;
    p->mmap_len   = mmap_len;
    p->gguf_base  = gguf_base;
    p->gguf_size  = gguf_size;
    p->n_threads  = n_threads > 0 ? n_threads : 4;
    std::fill(std::begin(p->byte_token_ids), std::end(p->byte_token_ids), -1);

    MemReader mr{gguf_base, gguf_size, 0};

    uint8_t magic[4] = {};
    uint32_t version = 0;
    uint64_t n_tensors = 0;
    uint64_t n_kv = 0;
    if (!mr.read(magic) || std::memcmp(magic, "GGUF", 4) != 0 ||
        !mr.read(version) || version < 2 || version > 3 ||
        !mr.read(n_tensors) || !mr.read(n_kv)) {
        out_error = "Invalid Cadence GGUF header";
        cadence_free(p);
        return nullptr;
    }

    size_t alignment = 32;
    std::vector<int32_t> is_global_kv;
    const int32_t * merges_ptr = nullptr;
    size_t merges_count = 0;

    for (uint64_t i = 0; i < n_kv; ++i) {
        std::string_view key;
        uint32_t vtype = 0;
        if (!mr.read_sv(key) || !mr.read(vtype)) {
            out_error = "Truncated GGUF KV section";
            cadence_free(p);
            return nullptr;
        }

        if (key == "general.alignment" && vtype == kGgufTypeUint32) {
            uint32_t v = 32;
            if (!mr.read(v)) { out_error = "Bad alignment KV"; cadence_free(p); return nullptr; }
            if (v >= 1 && (v & (v - 1)) == 0) alignment = v;
        } else if (key == "cadence.vocab_size" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->vocab_size = static_cast<int>(v);
        } else if (key == "cadence.hidden_size" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->hidden_size = static_cast<int>(v);
        } else if (key == "cadence.intermediate_size" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->intermediate_size = static_cast<int>(v);
        } else if (key == "cadence.num_hidden_layers" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->n_layers = static_cast<int>(v);
        } else if (key == "cadence.num_attention_heads" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->n_heads = static_cast<int>(v);
        } else if (key == "cadence.num_key_value_heads" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->n_kv_heads = static_cast<int>(v);
        } else if (key == "cadence.head_dim" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->head_dim = static_cast<int>(v);
        } else if (key == "cadence.num_labels" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->num_labels = static_cast<int>(v);
        } else if (key == "cadence.bos_token_id" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->bos_token_id = static_cast<int>(v);
        } else if (key == "cadence.eos_token_id" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->eos_token_id = static_cast<int>(v);
        } else if (key == "cadence.pad_token_id" && vtype == kGgufTypeUint32) {
            uint32_t v = 0; mr.read(v); p->pad_token_id = static_cast<int>(v);
        } else if (key == "cadence.rms_norm_eps" && vtype == kGgufTypeFloat32) {
            mr.read(p->rms_norm_eps);
        } else if (key == "cadence.rope_local_theta" && vtype == kGgufTypeFloat32) {
            mr.read(p->rope_local_theta);
        } else if (key == "cadence.rope_global_theta" && vtype == kGgufTypeFloat32) {
            mr.read(p->rope_global_theta);
        } else if (key == "cadence.query_pre_attn_scalar" && vtype == kGgufTypeFloat32) {
            mr.read(p->query_pre_attn_scalar);
        } else if (key == "cadence.labels" && vtype == kGgufTypeArray) {
            uint32_t et = 0; uint64_t cnt = 0;
            if (!mr.read(et) || !mr.read(cnt) || et != kGgufTypeString) {
                out_error = "Bad cadence.labels"; cadence_free(p); return nullptr;
            }
            p->labels.reserve(static_cast<size_t>(cnt));
            for (uint64_t k = 0; k < cnt; ++k) {
                std::string_view s;
                if (!mr.read_sv(s)) { out_error = "Bad label string"; cadence_free(p); return nullptr; }
                p->labels.emplace_back(s.data(), s.size());
            }
        } else if (key == "cadence.vocab" && vtype == kGgufTypeArray) {
            uint32_t et = 0; uint64_t cnt = 0;
            if (!mr.read(et) || !mr.read(cnt) || et != kGgufTypeString) {
                out_error = "Bad cadence.vocab"; cadence_free(p); return nullptr;
            }
            p->vocab.resize(static_cast<size_t>(cnt));
            p->piece_sorted.reserve(static_cast<size_t>(cnt));
            for (uint64_t k = 0; k < cnt; ++k) {
                std::string_view s;
                if (!mr.read_sv(s)) { out_error = "Bad vocab string"; cadence_free(p); return nullptr; }
                p->vocab[static_cast<size_t>(k)] = s;
                if (!s.empty()) {
                    p->piece_sorted.push_back(VocabLookupEntry{s, static_cast<int32_t>(k)});
                    uint8_t b = 0;
                    if (parse_byte_token(s, b)) {
                        p->byte_token_ids[b] = static_cast<int32_t>(k);
                    }
                }
            }
        } else if (key == "cadence.merge_triples" && vtype == kGgufTypeArray) {
            uint32_t et = 0; uint64_t cnt = 0;
            if (!mr.read(et) || !mr.read(cnt) || et != kGgufTypeInt32) {
                out_error = "Bad cadence.merge_triples"; cadence_free(p); return nullptr;
            }
            const size_t nbytes = static_cast<size_t>(cnt) * sizeof(int32_t);
            if (!mr.has(nbytes)) { out_error = "Truncated merge_triples"; cadence_free(p); return nullptr; }
            merges_ptr = reinterpret_cast<const int32_t *>(mr.data + mr.pos);
            merges_count = static_cast<size_t>(cnt) / 3;
            mr.pos += nbytes;
        } else if (key == "cadence.layer_is_global" && vtype == kGgufTypeArray) {
            uint32_t et = 0; uint64_t cnt = 0;
            if (!mr.read(et) || !mr.read(cnt) || et != kGgufTypeInt32) {
                out_error = "Bad cadence.layer_is_global"; cadence_free(p); return nullptr;
            }
            const size_t nbytes = static_cast<size_t>(cnt) * sizeof(int32_t);
            if (!mr.has(nbytes)) { out_error = "Truncated layer_is_global"; cadence_free(p); return nullptr; }
            is_global_kv.resize(static_cast<size_t>(cnt));
            std::memcpy(is_global_kv.data(), mr.data + mr.pos, nbytes);
            mr.pos += nbytes;
        } else {
            if (!mr.skip_value(vtype)) {
                out_error = "Failed skipping GGUF KV";
                cadence_free(p);
                return nullptr;
            }
        }
    }

    if (p->labels.empty() || p->vocab.empty()) {
        out_error = "Missing cadence.labels or cadence.vocab";
        cadence_free(p);
        return nullptr;
    }

    // Parse tensor descriptors
    std::vector<ParsedTensorDesc> descs;
    descs.reserve(static_cast<size_t>(n_tensors));
    for (uint64_t i = 0; i < n_tensors; ++i) {
        ParsedTensorDesc d;
        uint32_t nd = 0;
        uint32_t ttype = 0;
        if (!mr.read_sv(d.name) || !mr.read(nd) || nd == 0 || nd > 4) {
            out_error = "Bad tensor header";
            cadence_free(p);
            return nullptr;
        }
        d.n_dims = static_cast<int>(nd);
        for (uint32_t k = 0; k < nd; ++k) {
            uint64_t dim = 0;
            if (!mr.read(dim)) { out_error = "Bad tensor dim"; cadence_free(p); return nullptr; }
            d.ne[k] = static_cast<int64_t>(dim);
        }
        if (!mr.read(ttype) || !mr.read(d.offset)) {
            out_error = "Bad tensor type/offset";
            cadence_free(p);
            return nullptr;
        }
        d.type = static_cast<ggml_type>(ttype);
        descs.push_back(d);
    }

    const size_t data_offset = align_up(mr.pos, alignment);
    if (data_offset > gguf_size) {
        out_error = "GGUF data offset exceeds file size";
        cadence_free(p);
        return nullptr;
    }

    // Build compact sorted tokenizer tables in parallel (vocab lookup + BPE merge table)
    std::thread vocab_sort_thread([&]() {
        std::sort(
            p->piece_sorted.begin(),
            p->piece_sorted.end(),
            [](const VocabLookupEntry & a, const VocabLookupEntry & b) {
                return a.piece < b.piece;
            });
    });

    if (merges_ptr != nullptr && merges_count > 0) {
        p->merges_sorted.resize(merges_count);
        for (size_t i = 0; i < merges_count; ++i) {
            int32_t lid = merges_ptr[i * 3 + 0];
            int32_t rid = merges_ptr[i * 3 + 1];
            int32_t mid = merges_ptr[i * 3 + 2];
            p->merges_sorted[i] = MergeEntry{pack_pair(lid, rid), static_cast<int32_t>(i), mid};
        }
        std::sort(
            p->merges_sorted.begin(),
            p->merges_sorted.end(),
            [](const MergeEntry & a, const MergeEntry & b) {
                if (a.pair != b.pair) return a.pair < b.pair;
                return a.rank < b.rank;
            });
        // Keep lowest-rank entry if duplicate pair exists
        auto new_end = std::unique(
            p->merges_sorted.begin(),
            p->merges_sorted.end(),
            [](const MergeEntry & a, const MergeEntry & b) { return a.pair == b.pair; });
        p->merges_sorted.erase(new_end, p->merges_sorted.end());
    }

    // Create lightweight ggml tensor metadata context (no_alloc = true)
    const size_t wctx_mem = ggml_tensor_overhead() * (descs.size() + 32);
    ggml_init_params wparams{wctx_mem, nullptr, /*no_alloc=*/true};
    p->weights_ctx = ggml_init(wparams);
    if (p->weights_ctx == nullptr) {
        vocab_sort_thread.join();
        out_error = "ggml_init failed for Cadence weights";
        cadence_free(p);
        return nullptr;
    }

    struct RepackJob {
        ggml_tensor *   tensor;
        const uint8_t * src_ptr;
        size_t          nbytes;
    };
    std::vector<RepackJob> repack_jobs;
    ggml_backend_buffer_type_t kleidiai_buft = find_cpu_kleidiai_buft();
    const size_t repack_align = kleidiai_buft ? std::max<size_t>(ggml_backend_buft_get_alignment(kleidiai_buft), 64) : 64;
    size_t repack_total = 0;

    for (const auto & d : descs) {
        ggml_tensor * t = ggml_new_tensor(p->weights_ctx, d.type, d.n_dims, d.ne);
        if (t == nullptr) {
            vocab_sort_thread.join();
            out_error = "ggml_new_tensor failed";
            cadence_free(p);
            return nullptr;
        }
        std::string name_str(d.name.data(), d.name.size());
        ggml_set_name(t, name_str.c_str());

        const size_t nbytes = ggml_nbytes(t);
        const size_t abs_off = data_offset + static_cast<size_t>(d.offset);
        if (abs_off + nbytes > gguf_size) {
            vocab_sort_thread.join();
            out_error = "Tensor data past EOF: " + name_str;
            cadence_free(p);
            return nullptr;
        }
        const uint8_t * src_ptr = gguf_base + abs_off;

        // Repack 2-D transformer layer Q8_0 / Q4_0 matmul matrices into ARM CPU_KLEIDIAI (I8MM)
        // while keeping embed_tokens (168 MB) and 1D norms zero-copy mmap'd!
        const bool is_repack_candidate =
            kleidiai_buft != nullptr &&
            d.n_dims == 2 &&
            d.ne[0] >= 256 &&
            d.ne[1] >= 256 &&
            (d.type == GGML_TYPE_Q8_0 || d.type == GGML_TYPE_Q4_0) &&
            d.name.find("embed") == std::string_view::npos &&
            d.name.find("lm_head") == std::string_view::npos;

        if (is_repack_candidate) {
            const size_t alloc_sz = ggml_backend_buft_get_alloc_size(kleidiai_buft, t);
            if (alloc_sz > 0) {
                repack_total = align_up(repack_total, repack_align) + alloc_sz;
                repack_jobs.push_back(RepackJob{t, src_ptr, nbytes});
                continue;
            }
        }
        t->data = const_cast<uint8_t *>(src_ptr);
    }

    // Allocate & parallel-repack eligible layer weights into CPU_KLEIDIAI (~2-3x faster punctuation!)
    bool used_kleidiai = false;
    if (kleidiai_buft != nullptr && !repack_jobs.empty() && repack_total > 0) {
        ggml_backend_buffer_t rbuf = ggml_backend_buft_alloc_buffer(kleidiai_buft, repack_total);
        if (rbuf != nullptr) {
            ggml_backend_buffer_set_usage(rbuf, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
            auto * rbase = static_cast<uint8_t *>(ggml_backend_buffer_get_base(rbuf));
            size_t roff = 0;
            std::vector<RepackJob> allocated;
            allocated.reserve(repack_jobs.size());
            for (auto & job : repack_jobs) {
                roff = align_up(roff, repack_align);
                const size_t alloc_sz = ggml_backend_buft_get_alloc_size(kleidiai_buft, job.tensor);
                if (ggml_backend_tensor_alloc(rbuf, job.tensor, rbase + roff) == GGML_STATUS_SUCCESS) {
                    allocated.push_back(job);
                } else {
                    job.tensor->data = const_cast<uint8_t *>(job.src_ptr);
                }
                roff += alloc_sz;
            }
            p->repack_buf = rbuf;
            used_kleidiai = !allocated.empty();

            std::atomic<size_t> next_job{0};
            const unsigned n_workers = std::min<unsigned>(4u, static_cast<unsigned>(std::max(1, p->n_threads)));
            std::vector<std::thread> workers;
            workers.reserve(n_workers);
            for (unsigned w = 0; w < n_workers; ++w) {
                workers.emplace_back([&]() {
                    while (true) {
                        size_t idx = next_job.fetch_add(1, std::memory_order_relaxed);
                        if (idx >= allocated.size()) break;
                        const auto & j = allocated[idx];
                        ggml_backend_tensor_set(j.tensor, j.src_ptr, 0, j.nbytes);
                    }
                });
            }
            for (auto & th : workers) th.join();
        } else {
            for (auto & job : repack_jobs) {
                job.tensor->data = const_cast<uint8_t *>(job.src_ptr);
            }
        }
    }

    vocab_sort_thread.join();

    // Resolve weight tensors
    p->embed_tokens = require_tensor(p->weights_ctx, "model.embed_tokens.weight", out_error);
    p->final_norm   = require_tensor(p->weights_ctx, "model.norm.weight", out_error);
    p->lm_head_w    = require_tensor(p->weights_ctx, "lm_head.1.weight", out_error);
    p->lm_head_b    = require_tensor(p->weights_ctx, "lm_head.1.bias", out_error);
    if (!out_error.empty()) {
        cadence_free(p);
        return nullptr;
    }

    p->layers.resize(static_cast<size_t>(p->n_layers));
    for (int l = 0; l < p->n_layers; ++l) {
        std::string pfx = "model.layers." + std::to_string(l) + ".";
        auto & L = p->layers[static_cast<size_t>(l)];
        L.is_global    = (static_cast<size_t>(l) < is_global_kv.size() && is_global_kv[static_cast<size_t>(l)] != 0);
        L.input_norm   = require_tensor(p->weights_ctx, pfx + "input_layernorm.weight", out_error);
        L.q_proj       = require_tensor(p->weights_ctx, pfx + "self_attn.q_proj.weight", out_error);
        L.k_proj       = require_tensor(p->weights_ctx, pfx + "self_attn.k_proj.weight", out_error);
        L.v_proj       = require_tensor(p->weights_ctx, pfx + "self_attn.v_proj.weight", out_error);
        L.q_norm       = require_tensor(p->weights_ctx, pfx + "self_attn.q_norm.weight", out_error);
        L.k_norm       = require_tensor(p->weights_ctx, pfx + "self_attn.k_norm.weight", out_error);
        L.o_proj       = require_tensor(p->weights_ctx, pfx + "self_attn.o_proj.weight", out_error);
        L.post_attn_ln = require_tensor(p->weights_ctx, pfx + "post_attention_layernorm.weight", out_error);
        L.pre_ffn_ln   = require_tensor(p->weights_ctx, pfx + "pre_feedforward_layernorm.weight", out_error);
        L.gate_proj    = require_tensor(p->weights_ctx, pfx + "mlp.gate_proj.weight", out_error);
        L.up_proj      = require_tensor(p->weights_ctx, pfx + "mlp.up_proj.weight", out_error);
        L.down_proj    = require_tensor(p->weights_ctx, pfx + "mlp.down_proj.weight", out_error);
        L.post_ffn_ln  = require_tensor(p->weights_ctx, pfx + "post_feedforward_layernorm.weight", out_error);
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

    const size_t graph_mem = ggml_tensor_overhead() * 2048 + ggml_graph_overhead_custom(4096, false);
    p->graph_buf.resize(graph_mem);

    auto t1 = std::chrono::steady_clock::now();
    float ms = std::chrono::duration<float, std::milli>(t1 - t0).count();
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Loaded Cadence-Fast (%d layers, %zu vocab, %zu merges, %d threads, kleidiai=%d [%.1f MiB]) in %.1f ms",
        p->n_layers,
        p->vocab.size(),
        p->merges_sorted.size(),
        p->n_threads,
        used_kleidiai ? 1 : 0,
        repack_total / (1024.0 * 1024.0),
        static_cast<double>(ms));

    return p;
}

}  // namespace

CadencePunctuator * cadence_load_file(const char * path, int n_threads, std::string & out_error) {
    if (path == nullptr || path[0] == '\0') {
        out_error = "Punctuator path is empty";
        return nullptr;
    }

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

    const size_t fsize = static_cast<size_t>(st.st_size);
    void * base = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    if (base == MAP_FAILED) {
        close(fd);
        out_error = "mmap failed for punctuator GGUF";
        return nullptr;
    }

    return cadence_load_mapped(fd, base, fsize, static_cast<const uint8_t *>(base), fsize, n_threads, out_error);
}

CadencePunctuator * cadence_load_fd(
    int           fd,
    int64_t       offset,
    int64_t       length,
    int           n_threads,
    std::string & out_error) {

    if (fd < 0 || offset < 0 || length <= 0) {
        out_error = "Invalid APK asset fd/offset/length";
        return nullptr;
    }

    int owned_fd = dup(fd);
    if (owned_fd < 0) {
        out_error = "dup() failed on punctuator fd";
        return nullptr;
    }

    const long page_sz = sysconf(_SC_PAGESIZE);
    const int64_t page = (page_sz > 0) ? static_cast<int64_t>(page_sz) : 4096;
    const int64_t aligned_off = (offset / page) * page;
    const size_t delta = static_cast<size_t>(offset - aligned_off);
    const size_t map_len = static_cast<size_t>(length) + delta;

    void * raw = mmap(nullptr, map_len, PROT_READ, MAP_PRIVATE, owned_fd, static_cast<off_t>(aligned_off));
    if (raw == MAP_FAILED) {
        close(owned_fd);
        out_error = "mmap failed for APK asset punctuator";
        return nullptr;
    }

    const auto * gguf_base = static_cast<const uint8_t *>(raw) + delta;
    return cadence_load_mapped(owned_fd, raw, map_len, gguf_base, static_cast<size_t>(length), n_threads, out_error);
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
        if (p->repack_buf != nullptr) {
            ggml_backend_buffer_free(p->repack_buf);
            p->repack_buf = nullptr;
        }
        if (p->weights_ctx != nullptr) {
            ggml_free(p->weights_ctx);
            p->weights_ctx = nullptr;
        }
        if (p->mmap_raw != nullptr && p->mmap_raw != MAP_FAILED) {
            munmap(p->mmap_raw, p->mmap_len);
            p->mmap_raw = nullptr;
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

    if (token_ids.size() > 512) {
        token_ids.resize(512);
    }
    const int n_tok = static_cast<int>(token_ids.size());

    // Reuse pre-allocated graph_buf (zero per-sentence heap allocation!)
    ggml_init_params cparams{
        /*mem_size=*/p->graph_buf.size(),
        /*mem_buffer=*/p->graph_buf.data(),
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

        // Bidirectional GQA attention
        ggml_tensor * Qp = ggml_permute(ctx, Q, 0, 2, 1, 3);
        ggml_tensor * Kp = ggml_permute(ctx, K, 0, 2, 1, 3);
        ggml_tensor * scores = ggml_mul_mat(ctx, Kp, Qp);
        ggml_tensor * probs  = ggml_soft_max_ext(ctx, scores, nullptr, attn_scale, 0.0f);

        ggml_tensor * Vt = ggml_cont(ctx, ggml_permute(ctx, V, 1, 2, 0, 3));
        ggml_tensor * attn_out = ggml_mul_mat(ctx, Vt, probs);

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

    ggml_tensor * logits = ggml_mul_mat(ctx, p->lm_head_w, x);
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

    // Core speech punctuation ids only (never boost stray brackets, quotes, or hyphens!)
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

    const float punct_boost = (sensitivity == 1) ? 0.65f : (sensitivity >= 2 ? 1.15f : 0.0f);
    const float q_boost     = (sensitivity >= 2) ? 0.55f : 0.0f;

    auto starts_with_metaspace = [&](int32_t tid) -> bool {
        if (tid < 0 || tid >= static_cast<int32_t>(p->vocab.size())) return false;
        std::string_view s = p->vocab[static_cast<size_t>(tid)];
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
