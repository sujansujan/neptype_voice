#include "gguf_quantize_q4.h"

#include "ggml.h"

#include <android/log.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <string_view>
#include <thread>
#include <vector>

namespace neptype {

namespace {

constexpr const char * kTag = "NepTypeQuantQ4";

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

inline size_t align_up(size_t v, size_t a) {
    return (a > 1) ? ((v + a - 1) / a) * a : v;
}

struct Reader {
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

    bool skip_val(uint32_t vt) {
        switch (vt) {
            case kGgufTypeUint8:
            case kGgufTypeInt8:
            case kGgufTypeBool:    if (!has(1)) return false; pos += 1; return true;
            case kGgufTypeUint16:
            case kGgufTypeInt16:   if (!has(2)) return false; pos += 2; return true;
            case kGgufTypeUint32:
            case kGgufTypeInt32:
            case kGgufTypeFloat32: if (!has(4)) return false; pos += 4; return true;
            case kGgufTypeUint64:
            case kGgufTypeInt64:
            case kGgufTypeFloat64: if (!has(8)) return false; pos += 8; return true;
            case kGgufTypeString: {
                std::string_view sv;
                return read_sv(sv);
            }
            case kGgufTypeArray: {
                uint32_t et = 0;
                uint64_t cnt = 0;
                if (!read(et) || !read(cnt)) return false;
                if (et == kGgufTypeString) {
                    for (uint64_t i = 0; i < cnt; ++i) {
                        std::string_view sv;
                        if (!read_sv(sv)) return false;
                    }
                    return true;
                }
                size_t esz = 0;
                switch (et) {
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
                if (cnt > size / esz) return false;
                size_t total = static_cast<size_t>(cnt) * esz;
                if (!has(total)) return false;
                pos += total;
                return true;
            }
            default:
                return false;
        }
    }
};

struct TensorPlan {
    std::string_view name;
    uint32_t         n_dims     = 0;
    uint64_t         dims[4]    = {1, 1, 1, 1};
    ggml_type        src_type   = GGML_TYPE_F32;
    ggml_type        dst_type   = GGML_TYPE_F32;
    uint64_t         src_offset = 0;
    uint64_t         dst_offset = 0;
    size_t           src_nbytes = 0;
    size_t           dst_nbytes = 0;
    bool             convert_q4 = false;
};

bool should_quantize_to_q4_0(const TensorPlan & t) {
    if (t.src_type != GGML_TYPE_Q8_0) return false;
    if (t.n_dims != 2) return false;
    if (t.dims[0] < 256 || t.dims[1] < 256) return false;
    if ((t.dims[0] % 32) != 0) return false;
    // Keep embeddings, positional tables, convs, and final classifier head in Q8_0 for peak accuracy
    if (t.name.find("emb") != std::string_view::npos ||
        t.name.find("pos") != std::string_view::npos ||
        t.name.find("conv") != std::string_view::npos ||
        t.name.find("lm_head") != std::string_view::npos ||
        t.name.find("log_softmax") != std::string_view::npos ||
        t.name.find("token_classifier") != std::string_view::npos ||
        t.name.find("decoder.proj") != std::string_view::npos) {
        return false;
    }
    return true;
}

bool write_all(int fd, const void * buf, size_t len) {
    const auto * p = static_cast<const uint8_t *>(buf);
    size_t written = 0;
    while (written < len) {
        ssize_t n = write(fd, p + written, len - written);
        if (n <= 0) return false;
        written += static_cast<size_t>(n);
    }
    return true;
}

// Fast exact Q8_0 -> F32 row dequantization (block_q8_0 = fp16 d + 32 int8 qs = 34 bytes)
void dequant_q8_0_row(const uint8_t * src_row, float * dst_f32, int64_t n_per_row) {
    const int64_t n_blocks = n_per_row / 32;
    for (int64_t b = 0; b < n_blocks; ++b) {
        const uint8_t * blk = src_row + b * 34;
        ggml_fp16_t d16 = 0;
        std::memcpy(&d16, blk, 2);
        const float d = ggml_fp16_to_fp32(d16);
        const auto * qs = reinterpret_cast<const int8_t *>(blk + 2);
        float * out = dst_f32 + b * 32;
        for (int j = 0; j < 32; ++j) {
            out[j] = d * static_cast<float>(qs[j]);
        }
    }
}

}  // namespace

bool optimize_gguf_q8_to_q4_0(
    const std::string &                           src_path,
    const std::string &                           dst_path,
    int                                           n_threads,
    const std::function<void(int64_t, int64_t)> & on_progress,
    std::string &                                 out_error) {

    auto t0 = std::chrono::steady_clock::now();

    int src_fd = open(src_path.c_str(), O_RDONLY);
    if (src_fd < 0) {
        out_error = "Cannot open source GGUF: " + src_path;
        return false;
    }

    struct stat st {};
    if (fstat(src_fd, &st) != 0 || st.st_size <= 0) {
        close(src_fd);
        out_error = "Invalid source GGUF file size";
        return false;
    }

    const size_t src_size = static_cast<size_t>(st.st_size);
    void * mapped = mmap(nullptr, src_size, PROT_READ, MAP_PRIVATE, src_fd, 0);
    if (mapped == MAP_FAILED) {
        close(src_fd);
        out_error = "mmap failed on source GGUF";
        return false;
    }

    auto cleanup_src = [&]() {
        munmap(mapped, src_size);
        close(src_fd);
    };

    const auto * src_bytes = static_cast<const uint8_t *>(mapped);
    Reader r{src_bytes, src_size, 0};

    uint8_t magic[4] = {};
    uint32_t version = 0;
    uint64_t n_tensors = 0;
    uint64_t n_kv = 0;
    if (!r.read(magic) || std::memcmp(magic, "GGUF", 4) != 0 ||
        !r.read(version) || version < 2 || version > 3 ||
        !r.read(n_tensors) || !r.read(n_kv)) {
        cleanup_src();
        out_error = "Invalid GGUF header";
        return false;
    }

    size_t alignment = 32;
    for (uint64_t i = 0; i < n_kv; ++i) {
        std::string_view key;
        uint32_t vt = 0;
        if (!r.read_sv(key) || !r.read(vt)) {
            cleanup_src();
            out_error = "Corrupt GGUF KV section";
            return false;
        }
        if (key == "general.alignment" && vt == kGgufTypeUint32) {
            uint32_t a = 32;
            if (!r.read(a)) { cleanup_src(); out_error = "Bad alignment KV"; return false; }
            if (a >= 1 && (a & (a - 1)) == 0) alignment = a;
        } else {
            if (!r.skip_val(vt)) {
                cleanup_src();
                out_error = "Failed parsing GGUF KV value";
                return false;
            }
        }
    }

    // Everything in [0 .. kv_end_pos) is copied verbatim so ALL metadata/modes stay 100% intact!
    const size_t kv_end_pos = r.pos;

    std::vector<TensorPlan> plans;
    plans.reserve(static_cast<size_t>(n_tensors));
    size_t dst_cur_off = 0;
    size_t n_converted = 0;
    int64_t total_work_bytes = 0;

    for (uint64_t i = 0; i < n_tensors; ++i) {
        TensorPlan p;
        uint32_t ttype = 0;
        if (!r.read_sv(p.name) || !r.read(p.n_dims) || p.n_dims == 0 || p.n_dims > 4) {
            cleanup_src();
            out_error = "Corrupt tensor descriptor";
            return false;
        }
        int64_t nrows = 1;
        for (uint32_t d = 0; d < p.n_dims; ++d) {
            if (!r.read(p.dims[d])) { cleanup_src(); out_error = "Corrupt tensor dim"; return false; }
            if (d > 0) nrows *= static_cast<int64_t>(p.dims[d]);
        }
        if (!r.read(ttype) || !r.read(p.src_offset)) {
            cleanup_src();
            out_error = "Corrupt tensor type/offset";
            return false;
        }
        p.src_type   = static_cast<ggml_type>(ttype);
        p.src_nbytes = ggml_row_size(p.src_type, static_cast<int64_t>(p.dims[0])) * static_cast<size_t>(nrows);
        p.convert_q4 = should_quantize_to_q4_0(p);
        p.dst_type   = p.convert_q4 ? GGML_TYPE_Q4_0 : p.src_type;
        p.dst_nbytes = ggml_row_size(p.dst_type, static_cast<int64_t>(p.dims[0])) * static_cast<size_t>(nrows);
        dst_cur_off  = align_up(dst_cur_off, alignment);
        p.dst_offset = dst_cur_off;
        dst_cur_off += p.dst_nbytes;
        total_work_bytes += static_cast<int64_t>(p.src_nbytes);
        if (p.convert_q4) ++n_converted;
        plans.push_back(p);
    }

    if (n_converted == 0) {
        cleanup_src();
        out_error = "Model is already optimized (no Q8_0 matmul layers found)";
        return false;
    }

    const size_t src_data_start = align_up(r.pos, alignment);

    const std::string tmp_path = dst_path + ".optimizing.tmp";
    int dst_fd = open(tmp_path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (dst_fd < 0) {
        cleanup_src();
        out_error = "Cannot create output GGUF file";
        return false;
    }

    auto fail_dst = [&](const std::string & msg) {
        close(dst_fd);
        unlink(tmp_path.c_str());
        cleanup_src();
        out_error = msg;
        return false;
    };

    // 1. Write verbatim header + KV section
    if (!write_all(dst_fd, src_bytes, kv_end_pos)) {
        return fail_dst("Failed writing GGUF header (check free storage)");
    }

    // 2. Write updated tensor descriptor table
    std::vector<uint8_t> table_buf;
    table_buf.reserve(r.pos - kv_end_pos + 64);
    auto append_raw = [&](const void * ptr, size_t n) {
        const auto * b = static_cast<const uint8_t *>(ptr);
        table_buf.insert(table_buf.end(), b, b + n);
    };
    for (const auto & p : plans) {
        uint64_t nlen = p.name.size();
        append_raw(&nlen, sizeof(nlen));
        append_raw(p.name.data(), p.name.size());
        append_raw(&p.n_dims, sizeof(p.n_dims));
        for (uint32_t d = 0; d < p.n_dims; ++d) {
            append_raw(&p.dims[d], sizeof(uint64_t));
        }
        uint32_t dt = static_cast<uint32_t>(p.dst_type);
        append_raw(&dt, sizeof(dt));
        append_raw(&p.dst_offset, sizeof(p.dst_offset));
    }
    const size_t dst_header_end = kv_end_pos + table_buf.size();
    const size_t dst_data_start = align_up(dst_header_end, alignment);
    if (dst_data_start > dst_header_end) {
        table_buf.resize(table_buf.size() + (dst_data_start - dst_header_end), 0);
    }
    if (!write_all(dst_fd, table_buf.data(), table_buf.size())) {
        return fail_dst("Failed writing GGUF tensor table");
    }

    // 3. Stream tensor payloads, quantizing eligible Q8_0 matrices to Q4_0 across worker threads
    const unsigned workers = std::min<unsigned>(4u, static_cast<unsigned>(std::max(1, n_threads)));
    std::vector<uint8_t> q4_buf;
    std::vector<uint8_t> zero_pad(alignment, 0);
    size_t cur_data_written = 0;
    int64_t work_done = 0;
    int64_t last_reported = 0;

    // Warm up ggml quantization lookup table once on main thread
    {
        float dummy_in[32] = {};
        uint8_t dummy_out[32] = {};
        ggml_quantize_chunk(GGML_TYPE_Q4_0, dummy_in, dummy_out, 0, 1, 32, nullptr);
    }

    for (const auto & p : plans) {
        const size_t src_abs = src_data_start + static_cast<size_t>(p.src_offset);
        if (src_abs + p.src_nbytes > src_size) {
            return fail_dst("Source GGUF truncated");
        }

        if (p.dst_offset > cur_data_written) {
            size_t pad = static_cast<size_t>(p.dst_offset) - cur_data_written;
            if (pad > zero_pad.size()) zero_pad.assign(pad, 0);
            if (!write_all(dst_fd, zero_pad.data(), pad)) {
                return fail_dst("Failed writing alignment padding (storage full?)");
            }
            cur_data_written += pad;
        }

        const uint8_t * src_ptr = src_bytes + src_abs;
        if (!p.convert_q4) {
            if (!write_all(dst_fd, src_ptr, p.dst_nbytes)) {
                return fail_dst("Failed copying tensor data (storage full?)");
            }
        } else {
            const int64_t n_per_row = static_cast<int64_t>(p.dims[0]);
            const int64_t nrows     = static_cast<int64_t>(p.dims[1]);
            const size_t src_row_sz = ggml_row_size(GGML_TYPE_Q8_0, n_per_row);
            const size_t dst_row_sz = ggml_row_size(GGML_TYPE_Q4_0, n_per_row);
            q4_buf.resize(p.dst_nbytes);

            if (workers <= 1 || nrows < 64) {
                std::vector<float> row_f32(static_cast<size_t>(n_per_row));
                for (int64_t row = 0; row < nrows; ++row) {
                    dequant_q8_0_row(src_ptr + static_cast<size_t>(row) * src_row_sz, row_f32.data(), n_per_row);
                    ggml_quantize_chunk(
                        GGML_TYPE_Q4_0,
                        row_f32.data(),
                        q4_buf.data() + static_cast<size_t>(row) * dst_row_sz,
                        0,
                        1,
                        n_per_row,
                        nullptr);
                }
            } else {
                std::vector<std::thread> pool;
                pool.reserve(workers);
                const int64_t chunk = (nrows + workers - 1) / workers;
                for (unsigned w = 0; w < workers; ++w) {
                    const int64_t r0 = static_cast<int64_t>(w) * chunk;
                    const int64_t r1 = std::min(nrows, r0 + chunk);
                    if (r0 >= r1) break;
                    pool.emplace_back([&, r0, r1]() {
                        std::vector<float> row_f32(static_cast<size_t>(n_per_row));
                        for (int64_t row = r0; row < r1; ++row) {
                            dequant_q8_0_row(src_ptr + static_cast<size_t>(row) * src_row_sz, row_f32.data(), n_per_row);
                            ggml_quantize_chunk(
                                GGML_TYPE_Q4_0,
                                row_f32.data(),
                                q4_buf.data() + static_cast<size_t>(row) * dst_row_sz,
                                0,
                                1,
                                n_per_row,
                                nullptr);
                        }
                    });
                }
                for (auto & th : pool) th.join();
            }

            if (!write_all(dst_fd, q4_buf.data(), q4_buf.size())) {
                return fail_dst("Failed writing Q4_0 tensor (storage full?)");
            }
        }

        cur_data_written += p.dst_nbytes;
        work_done += static_cast<int64_t>(p.src_nbytes);
        if (on_progress && (work_done - last_reported >= 8LL * 1024 * 1024 || work_done >= total_work_bytes)) {
            last_reported = work_done;
            on_progress(work_done, total_work_bytes);
        }
    }

    fsync(dst_fd);
    close(dst_fd);
    cleanup_src();

    if (rename(tmp_path.c_str(), dst_path.c_str()) != 0) {
        unlink(tmp_path.c_str());
        out_error = "Failed finalizing optimized GGUF";
        return false;
    }

    auto t1 = std::chrono::steady_clock::now();
    float secs = std::chrono::duration<float>(t1 - t0).count();
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Optimized %zu Q8_0 tensors -> Q4_0 in %.2fs (%.1f MiB -> %.1f MiB)",
        n_converted,
        static_cast<double>(secs),
        src_size / (1024.0 * 1024.0),
        (dst_data_start + cur_data_written) / (1024.0 * 1024.0));

    return true;
}

}  // namespace neptype
