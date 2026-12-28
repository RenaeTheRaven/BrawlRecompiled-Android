// guest_code_patch.cpp - routes translated functions whose guest code a mod changed at run time to the interpreter.
// See include/guest_code_patch.h.

#include "guest_code_patch.h"

#include "abi_bridge.h"
#include "guest_flat_memory.h"
#if defined(__linux__) && !defined(__ANDROID__)
#include "hle/gecko.h"
#endif
#include "memory.h"
#include "ppc_interpreter.h"
#include "recomp_mod_loader.h"
#include "runtime_log.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>
#if defined(__ANDROID__)
#include <sys/system_properties.h>
#endif

// Generated with the translation (guest_code_guard table): every translated function's start, ascending, and its
// "patched" byte.
extern "C" const uint32_t g_mkwGuardedFunctionStarts[];
extern "C" const uint32_t g_mkwGuardedFunctionCount;
// (leaf, caller) pairs of guard indices, by leaf: callers that hold an inlined copy of a small leaf function.
extern "C" const uint32_t g_mkwInlinedLeaves[];
extern "C" const uint32_t g_mkwInlinedLeafCount;

namespace GuestFlat {
void SetExecutablePagesOpen(const std::vector<uint32_t>& pages, bool open);  // guest_flat_memory.cpp
}

namespace {

constexpr uint32_t kPage = 4096;

std::atomic<bool> g_active{false};
std::atomic<bool> g_anyDirty{false};                                            // g_dirty is not empty
std::mutex g_mutex;
std::vector<std::pair<uint32_t, uint32_t>> g_ranges;                              // guarded code, [start, end)
std::unordered_map<uint32_t, std::unique_ptr<std::array<uint8_t, kPage>>> g_pristine;  // by page address
// Each page's bytes as SyncPages last compared them: a page that has not changed since (an edge page whose data a
// mod's code keeps writing is compared after every patched call, hundreds of times a frame in REX) needs nothing new.
// Dropped with the pristine copy and when patched flags are cleared, so the next Sync looks at the page again.
std::unordered_map<uint32_t, std::unique_ptr<std::array<uint8_t, kPage>>> g_synced;
// The code handler's window. Hooked at a function the game calls ~190 times a second (REX: hooktype 7, the audio
// frame), the handler rewrites its codes' words in the game's code on every run, mostly with what they already hold.
// Each of those pages trapped on the first store of every run, and was compared and guarded again after it: with
// sora_melee guarded too, ~150000 traps a second, and the game crawled. A page the handler writes in kHandlerHotRuns
// runs is opened for the handler's runs only (one mprotect per run of adjacent pages), and compared and guarded again
// after each: any other code's store there still traps at once. Game thread only (the handler runs there).
constexpr uint32_t kHandlerHotRuns = 4;
uint32_t g_handlerDepth = 0;
std::unordered_set<uint32_t> g_handlerWritten;          // pages that trapped during this handler run
std::unordered_map<uint32_t, uint32_t> g_handlerRuns;   // page: handler runs it trapped in
std::vector<uint32_t> g_handlerPages;                   // hot pages, sorted
std::unordered_set<uint32_t> g_dirty;                                              // page addresses written since Sync
std::unordered_map<uint32_t, uint32_t> g_sites;  // every word a mod patched, and what it wrote there (guest order)
std::unordered_set<uint32_t> g_reported;                                           // functions logged as patched
std::unordered_set<uint32_t> g_loggedWords;                                        // BRAWL_PATCH_LOG words logged
std::vector<uint32_t> g_forced;                                                    // BRAWL_INTERPRET guard indices

// RedirectModule's home ranges, read without the lock by every patched call (start 0: a free slot).
struct Redirect {
    std::atomic<uint32_t> start{0}, end{0}, target{0};
};
Redirect g_redirects[16];

// The cached (0x8/0x9) view: the trap also fires for the uncached alias of guarded code.
uint32_t Cached(uint32_t address) { return (address & 0xE0000000u) == 0xC0000000u ? address - 0x40000000u : address; }

bool IsGuardedLocked(uint32_t address) {
    return std::any_of(g_ranges.begin(), g_ranges.end(),
                       [&](const auto& range) { return address >= range.first && address < range.second; });
}

// A page holding some guarded code. An edge page (code and data, e.g. a module's first code page after its header)
// is guarded too: REX hooks sora_menu_sel_stage's constructor there, and unguarded the translated original ran.
bool IsGuardedPageLocked(uint32_t page) {
    return std::any_of(g_ranges.begin(), g_ranges.end(),
                       [&](const auto& range) { return page < range.second && page + kPage > range.first; });
}

bool IsEdgePageLocked(uint32_t page) {
    return IsGuardedPageLocked(page) &&
           std::none_of(g_ranges.begin(), g_ranges.end(),
                        [&](const auto& range) { return page >= range.first && page + kPage <= range.second; });
}

// The translated function holding `address`: the last start at or below it.
int64_t FunctionIndex(uint32_t address) {
    const uint32_t* begin = g_mkwGuardedFunctionStarts;
    const uint32_t* end = begin + g_mkwGuardedFunctionCount;
    const uint32_t* it = std::upper_bound(begin, end, address);
    return it == begin ? -1 : (it - begin) - 1;
}

// The callers a patched leaf was inlined into run their copy of the old code: they go to the interpreter too.
void MarkInliningCallers(uint32_t leaf) {
    const auto* pairs = reinterpret_cast<const std::array<uint32_t, 2>*>(g_mkwInlinedLeaves);
    const auto* end = pairs + g_mkwInlinedLeafCount;
    for (auto* it = std::lower_bound(pairs, end, leaf, [](const auto& pair, uint32_t value) { return pair[0] < value; });
         it != end && (*it)[0] == leaf; ++it) {
        const uint32_t caller = (*it)[1];
        if (g_mkwGuestCodePatched[caller]) continue;
        g_mkwGuestCodePatched[caller] = 1;
        RT_LOGF(RT_TAG_MOD, "[mods] function 0x%08X inlined 0x%08X: it now runs in the interpreter too\n",
                g_mkwGuardedFunctionStarts[caller], g_mkwGuardedFunctionStarts[leaf]);
    }
}

void SnapshotLocked(uint32_t start, uint32_t end) {
    for (uint32_t page = start & ~(kPage - 1); page < end; page += kPage) {
        auto& slot = g_pristine[page];
        if (!slot) slot = std::make_unique<std::array<uint8_t, kPage>>();
        g_synced.erase(page);
        g_handlerRuns.erase(page);
        g_handlerPages.erase(std::remove(g_handlerPages.begin(), g_handlerPages.end(), page), g_handlerPages.end());
        if (Memory::Contains(page, kPage)) std::memcpy(slot->data(), Memory::GetPointer(page, kPage), kPage);
    }
}

} // namespace

namespace GuestCodePatch {

bool Active() { return g_active.load(std::memory_order_acquire); }

// Every translated function starting in [start, end) runs in the interpreter from now on, through module relinks.
uint32_t InterpretRangeLocked(uint32_t start, uint32_t end) {
    uint32_t count = 0;
    for (uint32_t i = 0; i < g_mkwGuardedFunctionCount; ++i) {
        const uint32_t function = g_mkwGuardedFunctionStarts[i];
        if (function < start || function >= end) continue;
        // A veneer is the translator's own stand-in for a far call; nothing executable sits at its address.
        const auto* info = TranslatedFunctionRegistry::FindByAddressPtr(function);
        if (info != nullptr && info->name != nullptr && std::strstr(info->name, "_veneer_") != nullptr) continue;
        g_mkwGuestCodePatched[i] = 1;
        g_forced.push_back(i);
        MarkInliningCallers(i);
        ++count;
    }
    return count;
}

void InterpretFromEnvironment() {
    const char* text = std::getenv("BRAWL_INTERPRET");
#if defined(__ANDROID__)
    // Android apps get no environment of their own: `setprop debug.brawl.interpret <start>-<end>` before starting.
    static char property[PROP_VALUE_MAX] = {};
    if (text == nullptr && __system_property_get("debug.brawl.interpret", property) > 0) text = property;
#endif
#if defined(__linux__) && !defined(__ANDROID__)
    if (text == nullptr && Gecko::NeedsUniverseCompatibility()) {
        RT_LOGF(RT_TAG_MOD, "[mods] Smash Universe movement compatibility enabled\n");
        text = "8070A940-80760000";
    }
#endif
    if (text == nullptr) return;
    char* dash = nullptr;
    const uint32_t start = static_cast<uint32_t>(std::strtoul(text, &dash, 16));
    const uint32_t end = *dash == '-' ? static_cast<uint32_t>(std::strtoul(dash + 1, nullptr, 16)) : 0;
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t count = InterpretRangeLocked(start, end);
    RT_LOGF(RT_TAG_MOD, "[mods] BRAWL_INTERPRET: %u translated function(s) in 0x%08X-0x%08X run in the interpreter\n",
            count, start, end);
}

void InterpretReplacedModule(uint32_t start, uint32_t end, const char* name) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t count = InterpretRangeLocked(start, end);
    RT_LOGF(RT_TAG_MOD, "[mods] module %s replaced by a mod at 0x%08X-0x%08X: its %u translated function(s) now run "
            "the mod's code in the interpreter\n", name, start, end, count);
}

namespace {
void SyncPages(bool frame);
}  // namespace

// ResetPristine with the disc's bytes for [start, end) as the pristine copy instead of what memory holds: for a
// module a mod changed before it was linked (REX patches sora_melee as it loads), so that only the functions whose
// code differs from the disc's (and their inlining callers) run in the interpreter, not the whole module. Memory
// keeps the mod's code; the next Sync, run here, finds every changed word.
void ResetPristineTo(uint32_t start, uint32_t end, const uint8_t* disc) {
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        SnapshotLocked(start, end);
        for (uint32_t page = start & ~(kPage - 1); page < end; page += kPage) {
            const uint32_t from = std::max(start, page), to = std::min(end, page + kPage);
            std::memcpy(g_pristine[page]->data() + (from - page), disc + (from - start), to - from);
            g_dirty.insert(page);
        }
        g_anyDirty.store(true, std::memory_order_release);
        for (int64_t index = FunctionIndex(start); index >= 0 && index < static_cast<int64_t>(g_mkwGuardedFunctionCount); ++index) {
            const uint32_t function = g_mkwGuardedFunctionStarts[index];
            if (function >= end) break;
            if (function >= start) {
                g_mkwGuestCodePatched[index] = 0;
                g_reported.erase(function);
            }
        }
        for (const uint32_t index : g_forced) {
            const uint32_t function = g_mkwGuardedFunctionStarts[index];
            if (function >= start && function < end) g_mkwGuestCodePatched[index] = 1;
        }
    }
    SyncPages(false);
}

void Protect(uint32_t start, uint32_t end, const char* name) {
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (std::find(g_ranges.begin(), g_ranges.end(), std::make_pair(start, end)) != g_ranges.end()) return;
        g_ranges.emplace_back(start, end);
        SnapshotLocked(start, end);
        g_active.store(true, std::memory_order_release);
    }
    RecompMod::RegisterExecutableRange(start, end, name);
}

bool NoteWrite(uint32_t address) {
    if (!Active()) return false;
    address = Cached(address);
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!IsGuardedPageLocked(address & ~(kPage - 1))) return false;
    g_dirty.insert(address & ~(kPage - 1));
    if (g_handlerDepth != 0) g_handlerWritten.insert(address & ~(kPage - 1));
    g_anyDirty.store(true, std::memory_order_release);
    return true;
}

namespace {

// An edge page's data stores would trap again after every Sync (and Sync follows every patched call): it stays open,
// compared at each Sync, until the frame's SyncFrame guards it again.
void SyncPages(bool frame) {
    if (!g_anyDirty.load(std::memory_order_acquire)) return;
    std::vector<uint32_t> pages;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_dirty.empty()) return;
        pages.assign(g_dirty.begin(), g_dirty.end());
        g_dirty.clear();
        for (const uint32_t page : pages) {
            if (!frame && IsEdgePageLocked(page)) g_dirty.insert(page);
        }
        g_anyDirty.store(!g_dirty.empty(), std::memory_order_release);
        for (const uint32_t page : pages) {
            const auto found = g_pristine.find(page);
            if (found == g_pristine.end() || !Memory::Contains(page, kPage)) continue;
            const uint8_t* now = Memory::GetPointer(page, kPage);
            const uint8_t* was = found->second->data();
            auto& synced = g_synced[page];
            if (synced && std::memcmp(now, synced->data(), kPage) == 0) continue;
            if (!synced) synced = std::make_unique<std::array<uint8_t, kPage>>();
            std::memcpy(synced->data(), now, kPage);
            for (uint32_t offset = 0; offset < kPage; offset += 4) {
                if (std::memcmp(now + offset, was + offset, 4) == 0) continue;
                const uint32_t address = page + offset;
                if (!IsGuardedLocked(address)) continue;
                std::memcpy(&g_sites[address], now + offset, 4);
                // BRAWL_PATCH_LOG: every changed word, once (the pristine copy stays the disc's code).
                static const bool logWords = std::getenv("BRAWL_PATCH_LOG") != nullptr;
                if (logWords && g_loggedWords.insert(address).second) {
                    uint32_t before = 0, after = 0;
                    std::memcpy(&before, was + offset, 4);
                    std::memcpy(&after, now + offset, 4);
                    RT_LOGF(RT_TAG_MOD, "[mods] word 0x%08X: %08X -> %08X\n", address, __builtin_bswap32(before),
                            __builtin_bswap32(after));
                }
                const int64_t index = FunctionIndex(address);
                if (index < 0 || g_mkwGuestCodePatched[index]) continue;
                g_mkwGuestCodePatched[index] = 1;
                const uint32_t function = g_mkwGuardedFunctionStarts[index];
                if (g_reported.insert(function).second) {
                    RT_LOGF(RT_TAG_MOD, "[mods] code at 0x%08X changed: function 0x%08X now runs in the interpreter\n",
                            address, function);
                }
                MarkInliningCallers(static_cast<uint32_t>(index));
            }
        }
        if (!frame) {
            pages.erase(std::remove_if(pages.begin(), pages.end(), [](uint32_t page) { return IsEdgePageLocked(page); }),
                        pages.end());
        }
    }
    std::sort(pages.begin(), pages.end());
    GuestFlat::SetExecutablePagesOpen(pages, false);
}

} // namespace

void Sync() { SyncPages(false); }

void BeginCodeHandler() {
    std::vector<uint32_t> pages;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_handlerDepth++ != 0) return;
        g_handlerWritten.clear();
        pages = g_handlerPages;
    }
    GuestFlat::SetExecutablePagesOpen(pages, true);
}

void EndCodeHandler() {
    std::vector<uint32_t> pages;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_handlerDepth == 0 || --g_handlerDepth != 0) return;
        const size_t before = g_handlerPages.size();
        for (const uint32_t page : g_handlerWritten) {
            if (++g_handlerRuns[page] == kHandlerHotRuns) {
                g_handlerPages.insert(std::lower_bound(g_handlerPages.begin(), g_handlerPages.end(), page), page);
            }
        }
        g_handlerWritten.clear();
        if (g_handlerPages.size() / 64 != before / 64 || (before == 0 && !g_handlerPages.empty())) {
            RT_LOGF(RT_TAG_MOD, "[mods] the code handler rewrites %zu guarded page(s) on every run: opened for its "
                    "runs only\n", g_handlerPages.size());
        }
        // Compared now, as a trap would have had them compared (SyncPages skips a page unchanged since last time).
        for (const uint32_t page : g_handlerPages) g_dirty.insert(page);
        if (!g_handlerPages.empty()) g_anyDirty.store(true, std::memory_order_release);
        pages = g_handlerPages;
    }
    SyncPages(false);
    GuestFlat::SetExecutablePagesOpen(pages, false);  // SyncPages guards one page at a time; these in runs
}

void SyncFrame() { SyncPages(true); }

void ResetPristine(uint32_t start, uint32_t end) {
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        SnapshotLocked(start, end);
        for (int64_t index = FunctionIndex(start); index >= 0 && index < static_cast<int64_t>(g_mkwGuardedFunctionCount); ++index) {
            const uint32_t function = g_mkwGuardedFunctionStarts[index];
            if (function >= end) break;
            if (function >= start) {
                g_mkwGuestCodePatched[index] = 0;
                g_reported.erase(function);  // a patch of the reloaded code is news again
            }
        }
        for (const uint32_t index : g_forced) {  // the interpreter check outlives a module's relink
            const uint32_t function = g_mkwGuardedFunctionStarts[index];
            if (function >= start && function < end) g_mkwGuestCodePatched[index] = 1;
        }
        for (uint32_t page = start & ~(kPage - 1); page < end; page += kPage) g_dirty.erase(page);
        for (auto it = g_loggedWords.begin(); it != g_loggedWords.end();) {
            it = *it >= start && *it < end ? g_loggedWords.erase(it) : std::next(it);
        }
    }
    // Loading the module opened its pages for good: guard them again, or a Gecko hook the code handler writes into
    // the fresh code later (Project+'s stock icon loader in the character select module) goes unnoticed and the
    // translated original runs instead.
    for (uint32_t page = start & ~(kPage - 1); page < end; page += kPage) GuestFlat::ReprotectExecutablePage(page);
}

void RecordPatch(uint32_t address, uint32_t value) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_sites[address] = value;
}

void Reapply(uint32_t start, uint32_t end) {
    std::vector<std::pair<uint32_t, uint32_t>> writes;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        for (const auto& [address, value] : g_sites) {
            if (address >= start && address < end) writes.emplace_back(address, value);
        }    }
    if (writes.empty()) return;
    for (const auto& [address, value] : writes) {  // through the write trap, as the code handler's own stores go
        std::memcpy(Memory::GetPointer(address, 4), &value, 4);
        NoteWrite(address);
    }
    Sync();
}

void RedirectModule(uint32_t homeStart, uint32_t homeEnd, uint32_t target, const char* name) {
    std::lock_guard<std::mutex> lock(g_mutex);
    Redirect* slot = nullptr;
    for (Redirect& r : g_redirects) {
        const uint32_t start = r.start.load(std::memory_order_relaxed);
        if (start == homeStart || (slot == nullptr && start == 0)) slot = &r;
    }
    if (slot == nullptr) {
        RT_LOGF(RT_TAG_MOD, "[mods] module %s: no free redirect slot, its home code keeps running\n", name);
        return;
    }
    // Disabled while it changes, so a call never pairs the old target with the new range.
    slot->start.store(0, std::memory_order_release);
    slot->end.store(homeEnd, std::memory_order_relaxed);
    slot->target.store(target, std::memory_order_relaxed);
    slot->start.store(homeStart, std::memory_order_release);
    uint32_t count = 0;
    for (int64_t index = std::max<int64_t>(FunctionIndex(homeStart), 0);
         index < static_cast<int64_t>(g_mkwGuardedFunctionCount); ++index) {
        const uint32_t function = g_mkwGuardedFunctionStarts[index];
        if (function >= homeEnd) break;
        if (function < homeStart || g_mkwGuestCodePatched[index]) continue;
        g_mkwGuestCodePatched[index] = 1;
        MarkInliningCallers(static_cast<uint32_t>(index));
        ++count;
    }
    RT_LOGF(RT_TAG_MOD, "[mods] module %s linked at 0x%08X: calls into its home 0x%08X-0x%08X (%u function(s)) run it "
            "there\n", name, target, homeStart, homeEnd, count);
}

void ClearRedirect(uint32_t homeStart) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_synced.clear();  // patched flags go back to 0 below: the next Sync finds the mod's words again
    for (Redirect& r : g_redirects) {
        if (r.start.load(std::memory_order_relaxed) != homeStart) continue;
        const uint32_t end = r.end.load(std::memory_order_relaxed);
        r.start.store(0, std::memory_order_release);
        for (int64_t index = std::max<int64_t>(FunctionIndex(homeStart), 0);
             index < static_cast<int64_t>(g_mkwGuardedFunctionCount); ++index) {
            const uint32_t function = g_mkwGuardedFunctionStarts[index];
            if (function >= end) break;
            if (function >= homeStart) g_mkwGuestCodePatched[index] = 0;
        }
        for (const uint32_t index : g_forced) {
            const uint32_t function = g_mkwGuardedFunctionStarts[index];
            if (function >= homeStart && function < end) g_mkwGuestCodePatched[index] = 1;
        }
    }
}

// Native stand-ins for unpatched game functions (a hot DSP loop the translation runs slowly). The function's guard
// flag sends it here; the stand-in checks the guest code is still the game's and returns false to have the
// interpreter run it instead (a mod changed it, or its state looks wrong).
namespace {
struct NativeStandIn {
    uint32_t address;
    bool (*run)(CpuContext*);
};
std::array<NativeStandIn, 4> g_standIns{};
std::atomic<uint32_t> g_standInCount{0};
} // namespace

void RegisterNativeStandIn(uint32_t address, bool (*run)(CpuContext*)) {
    const int64_t index = FunctionIndex(address);
    const uint32_t n = g_standInCount.load(std::memory_order_relaxed);
    if (index < 0 || g_mkwGuardedFunctionStarts[index] != address || n >= g_standIns.size()) return;
    g_standIns[n] = {address, run};
    g_standInCount.store(n + 1, std::memory_order_release);
    g_mkwGuestCodePatched[index] = 1;
}

} // namespace GuestCodePatch
bool AXFXReverbHiExpCallback_Native(CpuContext* ctx);  // hle/audio/ax_effects.cpp
namespace GuestCodePatch {
namespace {
const bool g_reverbStandIn = [] {
    RegisterNativeStandIn(0x80202A58u, &AXFXReverbHiExpCallback_Native);
    return true;
}();
} // namespace

void RunPatched(uint32_t address, CpuContext* ctx) {
    for (uint32_t i = 0, n = g_standInCount.load(std::memory_order_acquire); i < n; ++i) {
        if (g_standIns[i].address == address && g_standIns[i].run(ctx)) return;
    }
    for (const Redirect& r : g_redirects) {
        const uint32_t start = r.start.load(std::memory_order_acquire);
        if (start != 0 && address >= start && address < r.end.load(std::memory_order_relaxed)) {
            address = address - start + r.target.load(std::memory_order_relaxed);
            break;
        }
    }
    PpcInterpreter::Run(ctx, address);
    // A patched function is usually a mod hook, and what it called may have patched more code (a Gecko hook runs
    // the code handler): that takes effect now, as the handler's isync makes it on a Wii.
    Sync();
}

} // namespace GuestCodePatch
