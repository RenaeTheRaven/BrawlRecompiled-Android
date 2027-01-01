#define XXH_INLINE_ALL
#include "hle/gx/gx_layout_key.h"
#include <cassert>
#include <chrono>
#include <cstdio>
#include <cstring>

struct Format { uint32_t cnt, type; uint8_t frac; };
struct Layout { uint32_t desc[26]; Format formats[8][26]; };

static uint64_t original(const Layout& l) {
    uint64_t h = 1469598103934665603ull;
    auto mix = [&](uint32_t v) { h = (h ^ v) * 1099511628211ull; };
    for (auto d : l.desc) mix(d);
    for (auto& row : l.formats) for (auto& a : row) {
        mix(a.cnt); mix(a.type); mix(a.frac);
    }
    return h;
}

static uint64_t fast(const Layout& l) {
    return GxDisplayListScanCache::LayoutKey(l.desc, l.formats);
}

int main() {
    Layout l{};
    auto baseline = fast(l);
    auto change = [&](auto& field) {
        field = 1;
        assert(fast(l) != baseline);
        field = 0;
        assert(fast(l) == baseline);
    };
    for (auto& d : l.desc) change(d);
    for (auto& row : l.formats) for (auto& a : row) {
        change(a.cnt); change(a.type); change(a.frac);
        std::memset(&a, 0xff, sizeof(a));
        a.cnt = a.type = a.frac = 0;
        assert(fast(l) == baseline);
    }
    for (auto fn : {original, fast}) {
        uint64_t sum = 0;
        auto start = std::chrono::steady_clock::now();
        for (uint32_t i = 0; i < 200000; ++i) {
            l.formats[i % 8][i % 26].type = i;
            sum ^= fn(l);
        }
        auto elapsed = std::chrono::steady_clock::now() - start;
        std::printf("%s %.1f ns/key checksum %llu\n", fn == fast ? "XXH3" : "original",
                    std::chrono::duration<double, std::nano>(elapsed).count() / 200000,
                    static_cast<unsigned long long>(sum));
    }
}
