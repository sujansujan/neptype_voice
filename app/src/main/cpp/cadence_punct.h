#pragma once

#include <cstdint>
#include <string>

namespace neptype {

struct CadencePunctuator;

CadencePunctuator * cadence_load_file(const char * path, int n_threads, std::string & out_error);

/**
 * Zero-copy load directly from an open file descriptor + byte range (e.g. uncompressed
 * asset inside Android APK via AssetFileDescriptor), eliminating 282 MB disk duplication.
 */
CadencePunctuator * cadence_load_fd(
    int           fd,
    int64_t       offset,
    int64_t       length,
    int           n_threads,
    std::string & out_error);

void cadence_free(CadencePunctuator * p);

/**
 * Restore punctuation on unpunctuated UTF-8 text (Nepali Devanagari, Mixed, English, or Romanized).
 * If latin_only is true, Devanagari dandas (।, ॥) are normalized to Latin periods (.).
 * sensitivity: 0 = Conservative (raw argmax), 1 = Balanced (word-boundary comma boost), 2 = Expressive.
 */
bool cadence_punctuate(
    CadencePunctuator * p,
    const std::string & input_utf8,
    bool                latin_only,
    int                 sensitivity,
    std::string &       out_utf8,
    float &             out_ms,
    std::string &       out_error);

}  // namespace neptype
