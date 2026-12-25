#pragma once

#include <cstdint>
#include <functional>
#include <string>

namespace neptype {

/**
 * Streams a GGUF v3 Q8_0 model file on-device and quantizes eligible 2-D matmul weight
 * matrices (skipping embeddings, positional tables, convs, and output heads) to GGML Q4_0
 * for ARMv9 KleidiAI acceleration (~45-50% smaller storage & RAM, ~1.5x faster).
 *
 * Preserves ALL GGUF KV metadata verbatim (languages, Mix/Pure/Rom/EN modes, tokenizer).
 * Writes atomically via a .tmp file before renaming to [dst_path].
 */
bool optimize_gguf_q8_to_q4_0(
    const std::string &                       src_path,
    const std::string &                       dst_path,
    int                                       n_threads,
    const std::function<void(int64_t, int64_t)> & on_progress,
    std::string &                             out_error);

}  // namespace neptype
