#pragma once

#include <array>
#include <cstdint>
#include <xxhash.h>

namespace GxDisplayListScanCache {
// Pack semantic fields only. VtxAttrFmt can have padding that differs between
// otherwise identical layouts. This key lives only in the in-memory scan cache.
template <typename Desc, typename Format>
uint64_t LayoutKey(const Desc (&desc)[26], const Format (&formats)[8][26]) {
    std::array<uint32_t, 26 + 8 * 26 * 3> words;
    auto* out = words.data();
    for (auto value : desc) *out++ = static_cast<uint32_t>(value);
    for (const auto& row : formats) {
        for (const auto& attr : row) {
            *out++ = static_cast<uint32_t>(attr.cnt);
            *out++ = static_cast<uint32_t>(attr.type);
            *out++ = static_cast<uint32_t>(attr.frac);
        }
    }
    return XXH3_64bits(words.data(), words.size() * sizeof(uint32_t));
}
} // namespace GxDisplayListScanCache
