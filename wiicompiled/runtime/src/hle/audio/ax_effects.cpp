#include "abi_bridge.h"
#include "isa/big_endian.h"
#include "hle_stubs.h"
#include "memory.h"
#include "ppc_runtime.h"

#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>


static void func_801A6D30(CpuContext*) {}  // SPM has no AXFX standard reverb

#if defined(__clang__)
// PowerPC uses discrete fmuls/fadds; a fused multiply-add would change sample rounding.
#pragma clang fp contract(off)
#endif

namespace {
namespace ReverbStd {

constexpr uint32_t kSamplesPerFrame = 96;
constexpr uint32_t kChannels = 3;

// .sdata2 constants the guest function loads through r2.
constexpr uint32_t kOneConstantAddr = 0x805A3920u;   // 1.0f (NSMBW .sdata2, loaded by AXFXReverbStdExpCallback)
constexpr uint32_t kScaleConstantAddr = 0x805A3924u; // 0.6f send pre-scale (NSMBW)

// AXFX_REVERBSTD_EXP field offsets (byte offsets into the struct in r4).
constexpr uint32_t kFieldPreDelayCoef = 0x18;
constexpr uint32_t kFieldEarlyLength = 0x2C;
constexpr uint32_t kFieldComb1Coef = 0x64;
constexpr uint32_t kFieldComb2Coef = 0x68;
constexpr uint32_t kFieldAllpassCoef = 0x9C;
constexpr uint32_t kFieldLastAllpass = 0xA0; // + channel * 4
constexpr uint32_t kFieldDamping = 0xAC;
constexpr uint32_t kFieldFlags = 0xB0;
constexpr uint32_t kFieldDryPreScale = 0xD0;
constexpr uint32_t kFieldWetPreScale = 0xD4;
constexpr uint32_t kFieldAuxInputBuffers = 0xD8;
constexpr uint32_t kFieldAuxOutputBuffers = 0xDC;
constexpr uint32_t kFieldMainOutGain = 0xE0;
constexpr uint32_t kFieldAuxOutGain = 0xE4;
constexpr uint32_t kStateStructBytes = 0xE8;

enum RingId : uint32_t {
    kRingPreDelay = 0,
    kRingEarly,
    kRingComb1,
    kRingComb2,
    kRingAllpass1,
    kRingAllpass2,
    kRingCount,
};

struct RingLayout {
    uint32_t bufferField;   // Channel 0 buffer pointer.
    uint32_t channelStride; // Byte stride between channel buffer pointers.
    uint32_t indexField;
    uint32_t lengthField;
};

constexpr RingLayout kRingLayout[kRingCount] = {
    {0x00, 4, 0x0C, 0x10}, // Pre-delay comb.
    {0x1C, 4, 0x28, 0x2C}, // Early reflection tap (optional).
    {0x34, 8, 0x4C, 0x54}, // Comb 1 (per-channel pointers interleave with comb 2).
    {0x38, 8, 0x50, 0x58}, // Comb 2.
    {0x6C, 8, 0x84, 0x8C}, // Allpass 1 (interleaves with allpass 2).
    {0x70, 8, 0x88, 0x90}, // Allpass 2.
};

struct Frame {
    uint8_t* ring[kRingCount][kChannels]{};
    uint32_t ringIndex[kRingCount]{};
    uint32_t ringLength[kRingCount]{};
    uint8_t* main[kChannels]{};
    const uint8_t* auxIn[kChannels]{};
    uint8_t* auxOut[kChannels]{};
    float lastAllpass[kChannels]{};
    float preDelayCoef = 0.0f;
    float comb1Coef = 0.0f;
    float comb2Coef = 0.0f;
    float allpassCoef = 0.0f;
    float damping = 0.0f;
    float oneMinusDamping = 0.0f;
    float dryScale = 0.0f;
    float wetScale = 0.0f;
    float mainGain = 0.0f;
    float auxGain = 0.0f;
    bool hasEarly = false;
    bool hasAuxIn = false;
    bool hasAuxOut = false;
};

inline float LoadFloat(const uint8_t* host) {
    return BigEndian::ReadFloat32(host);
}

inline void StoreFloat(uint8_t* host, float value) {
    BigEndian::WriteFloat32(host, value);
}

inline int32_t LoadS32(const uint8_t* host) {
    return static_cast<int32_t>(BigEndian::Read32(host));
}

inline void StoreS32(uint8_t* host, int32_t value) {
    BigEndian::Write32(host, static_cast<uint32_t>(value));
}

// PowerPC fctiwz: round toward zero, saturating out-of-range and NaN exactly the
// way runtime/src/fpu_helpers.cpp does for the translated form.
inline int32_t ConvertToIntegerWord(float value) {
    const double wide = static_cast<double>(value);
    if (std::isnan(wide)) {
        return static_cast<int32_t>(0x80000000u);
    }
    if (wide >= 2147483647.0) {
        return 2147483647;
    }
    if (wide <= -2147483648.0) {
        return static_cast<int32_t>(0x80000000u);
    }
    return static_cast<int32_t>(wide);
}

// Guest-thread-only range resolver. Deliberately NOT the mix's MixResolveRange: this
// callback must materialize deferred GX reads through the page table, which the
// worker-safe resolver refuses to do by design.
uint8_t* ResolveGuestThreadRange(uint32_t addr, size_t bytes) {
    if (addr == 0 || bytes == 0) {
        return nullptr;
    }
    if (uint8_t* fast = MemoryInline::GetPointerFast(addr, bytes)) {
        return fast;
    }
    // A ring buffer may straddle the inline page granularity; the region lookup
    // still returns one contiguous host mapping for the whole range.
    try {
        return Memory::GetPointer(addr, bytes);
    } catch (const Memory::AccessViolation&) {
        return nullptr;
    }
}

// Collects everything the render loop needs. Returns false when the layout is
// not one this port can serve bit-exactly, in which case the caller must run the
// translated function instead.
bool BuildFrame(uint32_t buffersAddr, uint32_t stateAddr, Frame& frame) {
    if (buffersAddr == 0 || stateAddr == 0) {
        return false;
    }
    if (!Memory::Contains(stateAddr, kStateStructBytes)) {
        return false;
    }

    const uint32_t auxInputBuffers = Memory::Read32(stateAddr + kFieldAuxInputBuffers);
    const uint32_t auxOutputBuffers = Memory::Read32(stateAddr + kFieldAuxOutputBuffers);
    frame.hasAuxIn = auxInputBuffers != 0;
    frame.hasAuxOut = auxOutputBuffers != 0;

    constexpr size_t kFrameBytes = kSamplesPerFrame * sizeof(int32_t);
    for (uint32_t channel = 0; channel < kChannels; ++channel) {
        frame.main[channel] =
            ResolveGuestThreadRange(Memory::Read32(buffersAddr + channel * 4), kFrameBytes);
        if (!frame.main[channel]) {
            return false;
        }
        if (frame.hasAuxIn) {
            frame.auxIn[channel] =
                ResolveGuestThreadRange(Memory::Read32(auxInputBuffers + channel * 4), kFrameBytes);
            if (!frame.auxIn[channel]) {
                return false;
            }
        }
        if (frame.hasAuxOut) {
            frame.auxOut[channel] =
                ResolveGuestThreadRange(Memory::Read32(auxOutputBuffers + channel * 4), kFrameBytes);
            if (!frame.auxOut[channel]) {
                return false;
            }
        }
    }

    frame.hasEarly = Memory::Read32(stateAddr + kFieldEarlyLength) != 0;
    for (uint32_t ring = 0; ring < kRingCount; ++ring) {
        const RingLayout& layout = kRingLayout[ring];
        frame.ringLength[ring] = Memory::Read32(stateAddr + layout.lengthField);
        frame.ringIndex[ring] = Memory::Read32(stateAddr + layout.indexField);
        if (ring == kRingEarly && !frame.hasEarly) {
            continue;
        }
        // The guest maintains index < length; anything else means the struct is
        // not initialized the way this port assumes.
        if (frame.ringLength[ring] == 0 || frame.ringIndex[ring] >= frame.ringLength[ring]) {
            return false;
        }
        for (uint32_t channel = 0; channel < kChannels; ++channel) {
            frame.ring[ring][channel] = ResolveGuestThreadRange(
                Memory::Read32(stateAddr + layout.bufferField + channel * layout.channelStride),
                static_cast<size_t>(frame.ringLength[ring]) * sizeof(float));
            if (!frame.ring[ring][channel]) {
                return false;
            }
        }
    }

    const float sendScale = Memory::ReadFloat32(kScaleConstantAddr);
    const float one = Memory::ReadFloat32(kOneConstantAddr);
    frame.damping = Memory::ReadFloat32(stateAddr + kFieldDamping);
    frame.oneMinusDamping = one - frame.damping;
    frame.dryScale = sendScale * Memory::ReadFloat32(stateAddr + kFieldDryPreScale);
    frame.wetScale = sendScale * Memory::ReadFloat32(stateAddr + kFieldWetPreScale);
    frame.preDelayCoef = Memory::ReadFloat32(stateAddr + kFieldPreDelayCoef);
    frame.comb1Coef = Memory::ReadFloat32(stateAddr + kFieldComb1Coef);
    frame.comb2Coef = Memory::ReadFloat32(stateAddr + kFieldComb2Coef);
    frame.allpassCoef = Memory::ReadFloat32(stateAddr + kFieldAllpassCoef);
    frame.mainGain = Memory::ReadFloat32(stateAddr + kFieldMainOutGain);
    frame.auxGain = Memory::ReadFloat32(stateAddr + kFieldAuxOutGain);
    for (uint32_t channel = 0; channel < kChannels; ++channel) {
        frame.lastAllpass[channel] = Memory::ReadFloat32(stateAddr + kFieldLastAllpass + channel * 4);
    }
    return true;
}

void Render(uint32_t stateAddr, Frame& frame) {
    uint32_t index[kRingCount];
    for (uint32_t ring = 0; ring < kRingCount; ++ring) {
        index[ring] = frame.ringIndex[ring];
    }

    for (uint32_t sample = 0; sample < kSamplesPerFrame; ++sample) {
        const uint32_t preDelayOffset = index[kRingPreDelay] * 4u;
        const uint32_t earlyOffset = index[kRingEarly] * 4u;
        const uint32_t comb1Offset = index[kRingComb1] * 4u;
        const uint32_t comb2Offset = index[kRingComb2] * 4u;
        const uint32_t allpass1Offset = index[kRingAllpass1] * 4u;
        const uint32_t allpass2Offset = index[kRingAllpass2] * 4u;
        const uint32_t frameOffset = sample * 4u;

        for (uint32_t channel = 0; channel < kChannels; ++channel) {
            uint8_t* const mainSlot = frame.main[channel] + frameOffset;
            int32_t rawInput = LoadS32(mainSlot);
            if (frame.hasAuxIn) {
                rawInput = static_cast<int32_t>(
                    static_cast<uint32_t>(rawInput) +
                    static_cast<uint32_t>(LoadS32(frame.auxIn[channel] + frameOffset)));
            }
            const float input = static_cast<float>(rawInput);

            // Pre-delay comb: the tap that leaves the buffer also feeds the dry
            // (early) send. Every product is its own statement so the host
            // compiler cannot fuse a multiply into the following add.
            uint8_t* const preDelaySlot = frame.ring[kRingPreDelay][channel] + preDelayOffset;
            const float preDelayTap = LoadFloat(preDelaySlot);
            const float preDelayFeedback = preDelayTap * frame.preDelayCoef;
            StoreFloat(preDelaySlot, input + preDelayFeedback);

            float excite = input;
            if (frame.hasEarly) {
                uint8_t* const earlySlot = frame.ring[kRingEarly][channel] + earlyOffset;
                excite = LoadFloat(earlySlot);
                StoreFloat(earlySlot, input);
            }

            const float dry = preDelayTap * frame.dryScale;

            uint8_t* const comb1Slot = frame.ring[kRingComb1][channel] + comb1Offset;
            const float comb1Tap = LoadFloat(comb1Slot);
            const float comb1Feedback = comb1Tap * frame.comb1Coef;
            StoreFloat(comb1Slot, excite + comb1Feedback);

            uint8_t* const comb2Slot = frame.ring[kRingComb2][channel] + comb2Offset;
            const float comb2Tap = LoadFloat(comb2Slot);
            const float comb2Feedback = comb2Tap * frame.comb2Coef;
            const float combSum = comb1Tap + comb2Tap;
            StoreFloat(comb2Slot, excite + comb2Feedback);

            uint8_t* const allpass1Slot = frame.ring[kRingAllpass1][channel] + allpass1Offset;
            const float allpass1Tap = LoadFloat(allpass1Slot);
            const float allpass1Feedback = allpass1Tap * frame.allpassCoef;
            const float allpass1Store = combSum + allpass1Feedback;
            StoreFloat(allpass1Slot, allpass1Store);
            const float allpass1Feedforward = allpass1Store * frame.allpassCoef;
            const float allpass1Out = allpass1Tap - allpass1Feedforward;

            const float dampedNew = frame.oneMinusDamping * allpass1Out;
            const float dampedOld = frame.damping * frame.lastAllpass[channel];
            const float damped = dampedNew + dampedOld;
            frame.lastAllpass[channel] = damped;

            uint8_t* const allpass2Slot = frame.ring[kRingAllpass2][channel] + allpass2Offset;
            const float allpass2Tap = LoadFloat(allpass2Slot);
            const float allpass2Feedback = allpass2Tap * frame.allpassCoef;
            const float allpass2Store = damped + allpass2Feedback;
            StoreFloat(allpass2Slot, allpass2Store);
            const float allpass2Feedforward = allpass2Store * frame.allpassCoef;
            const float allpass2Out = allpass2Tap - allpass2Feedforward;

            const float wet = allpass2Out * frame.wetScale;
            const float mixed = dry + wet;
            const float mainSample = mixed * frame.mainGain;
            StoreS32(mainSlot, ConvertToIntegerWord(mainSample));
            if (frame.hasAuxOut) {
                const float auxSample = mixed * frame.auxGain;
                StoreS32(frame.auxOut[channel] + frameOffset, ConvertToIntegerWord(auxSample));
            }
        }

        for (uint32_t ring = 0; ring < kRingCount; ++ring) {
            if (ring == kRingEarly && !frame.hasEarly) {
                continue;
            }
            const uint32_t next = index[ring] + 1u;
            index[ring] = next < frame.ringLength[ring] ? next : 0u;
        }
    }

    // The guest writes these back every sample; nothing can observe the
    // intermediate values, so one store per field at the end is equivalent.
    for (uint32_t ring = 0; ring < kRingCount; ++ring) {
        if (ring == kRingEarly && !frame.hasEarly) {
            continue;
        }
        Memory::Write32(stateAddr + kRingLayout[ring].indexField, index[ring]);
    }
    for (uint32_t channel = 0; channel < kChannels; ++channel) {
        Memory::WriteFloat32(stateAddr + kFieldLastAllpass + channel * 4,
                             static_cast<double>(frame.lastAllpass[channel]));
    }
}

} // namespace ReverbStd
} // namespace

extern "C" void AXFXReverbStdExpCallback_8012b830(CpuContext* ctx) {
    if (!ctx) {
        return;
    }

    const uint32_t buffersAddr = ctx->gpr[3];
    const uint32_t stateAddr = ctx->gpr[4];

    uint32_t flags = 0;
    try {
        flags = Memory::Read32(stateAddr + ReverbStd::kFieldFlags);
    } catch (const Memory::AccessViolation&) {
        func_801A6D30(ctx);
        return;
    }
    if (flags != 0) {
        // Reset request: the guest clears the "in progress" bit and skips the
        // frame entirely.
        Memory::Write32(stateAddr + ReverbStd::kFieldFlags, flags & ~2u);
        return;
    }

    ReverbStd::Frame frame;
    bool built = false;
    try {
        built = ReverbStd::BuildFrame(buffersAddr, stateAddr, frame);
    } catch (const Memory::AccessViolation&) {
        built = false;
    }
    if (!built) {
        func_801A6D30(ctx);
        return;
    }

    ReverbStd::Render(stateAddr, frame);
}

#if 0  // SPM: AXFXReverbStdExpCallback: name not in SPM
#if 0  // BRAWL: no matching function in the Brawl dol
REGISTER_NATIVE_FUNCTION_AS(0x801A6D30, AXFXReverbStdExpCallback_8012b830,
                            "AXFXReverbStdExpCallback_8012b830");
#endif
#endif

// ---------------------------------------------------------------------------------------------------------------
// Brawl: AXFXReverbHiExpCallback (0x80202A58), the "Hi" reverb on the AX aux buses. The translation of its 96-sample
// loop runs ~5% of the game thread in a match (every float line access a byte-swapped guest load or store); this is
// the same loop on host pointers, written from the function's machine code so each fmuls/fadds/fsubs is one float
// operation in the guest's order (single-precision rounding of each step equals the Gekko's for these operands).
// It is reached through the function's guard flag (guest_code_patch.cpp, RegisterNativeStandIn): if the guest code
// is not the game's bytes, or the state is not what Init leaves, it returns false and the interpreter runs it.
//
// `setprop debug.brawl.reverb_check 1`: each call also runs the interpreter on the same state and compares every
// byte both wrote (logged every 2000 calls); the interpreter's result is kept.
// ---------------------------------------------------------------------------------------------------------------
#include "ppc_interpreter.h"
#include "runtime_log.h"

#include <vector>
#if defined(__ANDROID__)
#include <sys/system_properties.h>
#endif

#pragma float_control(precise, on, push)
namespace {
namespace ReverbHi {

constexpr uint32_t kAddress = 0x80202A58u;
constexpr uint32_t kCodeBytes = 0x518u;
constexpr uint64_t kCodeHash = 0xbb33f9bcd4f69698ull;  // FNV-1a of the RSBE01 rev 2 bytes
constexpr uint32_t kSamples = 96;
constexpr uint32_t kStructBytes = 0x148u;

inline uint32_t Ld32(const uint8_t* p) {
    uint32_t v;
    std::memcpy(&v, p, 4);
    return __builtin_bswap32(v);
}
inline void St32(uint8_t* p, uint32_t v) {
    v = __builtin_bswap32(v);
    std::memcpy(p, &v, 4);
}
inline float LdF(const uint8_t* p) {
    const uint32_t v = Ld32(p);
    float f;
    std::memcpy(&f, &v, 4);
    return f;
}
// The guest's single-precision steps, as the translation computes them: the double result flushed by FPSCR[NI]
// before rounding (PpcForceSingleValueInline), which a plain float operation would round first.
inline float Mul(float a, float c) { return static_cast<float>(PpcFmulsInline(a, c)); }
inline float Add(float a, float b) { return PpcForceSingleValueInline(static_cast<double>(a) + static_cast<double>(b)); }
inline float Sub(float a, float b) { return PpcForceSingleValueInline(static_cast<double>(a) - static_cast<double>(b)); }
inline void StF(uint8_t* p, float f) {
    uint32_t v;
    std::memcpy(&v, &f, 4);
    St32(p, v);
}
// fctiwz: truncate toward zero; out of range saturates, NaN gives 0x80000000 (as the Gekko).
inline uint32_t Fctiwz(float f) {
    if (f != f) return 0x80000000u;
    if (f >= 2147483648.0f) return 0x7FFFFFFFu;
    if (f < -2147483648.0f) return 0x80000000u;
    return static_cast<uint32_t>(static_cast<int32_t>(f));
}

bool CodeIsGames() {
    const uint8_t* code = nullptr;
    try {
        code = Memory::GetPointer(kAddress, kCodeBytes);
    } catch (const Memory::AccessViolation&) {
        return false;
    }
    if (!code) return false;
    uint64_t h = 0xcbf29ce484222325ull;
    for (uint32_t i = 0; i < kCodeBytes; ++i) h = (h ^ code[i]) * 0x100000001b3ull;
    return h == kCodeHash;
}

uint8_t* Resolve(uint32_t addr, uint32_t bytes) {
    if (addr == 0 || bytes == 0) return nullptr;
    try {
        return Memory::GetPointer(addr, bytes);
    } catch (const Memory::AccessViolation&) {
        return nullptr;
    }
}

struct Regions {  // every guest range the callback writes, for the check mode
    std::vector<std::pair<uint32_t, uint32_t>> list;
    void Add(uint32_t a, uint32_t n) { list.emplace_back(a, n); }
};

// Returns false (nothing written) when the state is not one the loop can run on host pointers.
bool Run(uint32_t updateAddr, uint32_t fxAddr, Regions* regions, bool collectOnly) {
    uint8_t* fx = Resolve(fxAddr, kStructBytes);
    const uint8_t* update = Resolve(updateAddr, 12);
    if (!fx || !update) return false;

    const uint32_t active = Ld32(fx + 0x10C);
    if (active != 0) {
        if (regions) regions->Add(fxAddr, kStructBytes);
        if (collectOnly) return true;
        St32(fx + 0x10C, active & ~2u);
        return true;
    }

    // Line lengths and positions; each position must be inside its line for the wrap to keep it there.
    const uint32_t earlyLen = Ld32(fx + 0x18);
    uint32_t earlyPos[3], combPos[3], combLen[3], apPos[2], apLen[2], lastPos[3], lastLen[3];
    for (int k = 0; k < 3; ++k) {
        earlyPos[k] = Ld32(fx + 0x0C + 4 * k);
        combPos[k] = Ld32(fx + 0x68 + 4 * k);
        combLen[k] = Ld32(fx + 0x74 + 4 * k);
        lastPos[k] = Ld32(fx + 0xD4 + 4 * k);
        lastLen[k] = Ld32(fx + 0xE0 + 4 * k);
        if (earlyPos[k] >= earlyLen || combPos[k] >= combLen[k] || lastPos[k] >= lastLen[k]) return false;
    }
    for (int k = 0; k < 2; ++k) {
        apPos[k] = Ld32(fx + 0xB0 + 4 * k);
        apLen[k] = Ld32(fx + 0xB8 + 4 * k);
        if (apPos[k] >= apLen[k]) return false;
    }
    uint32_t preLen = Ld32(fx + 0x3C), prePos = Ld32(fx + 0x38);
    if (preLen != 0 && prePos >= preLen) return false;

    // Host pointers to every line.
    uint8_t *early[3], *pre[3] = {}, *comb[3][3], *ap[3][2], *last[3];
    for (int c = 0; c < 3; ++c) {
        const uint32_t ea = Ld32(fx + 0x00 + 4 * c);
        if (!(early[c] = Resolve(ea, earlyLen * 4))) return false;
        if (preLen) {
            const uint32_t pa = Ld32(fx + 0x2C + 4 * c);
            if (!(pre[c] = Resolve(pa, preLen * 4))) return false;
            if (regions) regions->Add(pa, preLen * 4);
        }
        for (int k = 0; k < 3; ++k) {
            const uint32_t a = Ld32(fx + 0x44 + 12 * c + 4 * k);
            if (!(comb[c][k] = Resolve(a, combLen[k] * 4))) return false;
            if (regions) regions->Add(a, combLen[k] * 4);
        }
        for (int k = 0; k < 2; ++k) {
            const uint32_t a = Ld32(fx + 0x98 + 8 * c + 4 * k);
            if (!(ap[c][k] = Resolve(a, apLen[k] * 4))) return false;
            if (regions) regions->Add(a, apLen[k] * 4);
        }
        const uint32_t la = Ld32(fx + 0xC8 + 4 * c);
        if (!(last[c] = Resolve(la, lastLen[c] * 4))) return false;
        if (regions) regions->Add(la, lastLen[c] * 4);
    }

    // The sample buffers: the update's three channels (read, then overwritten with the output), the input bus
    // (added to them) and the output bus (the send).
    uint8_t *in[3], *busIn[3] = {}, *busOut[3] = {};
    for (int c = 0; c < 3; ++c) {
        const uint32_t a = Ld32(update + 4 * c);
        if (!(in[c] = Resolve(a, kSamples * 4))) return false;
        if (regions) regions->Add(a, kSamples * 4);
    }
    const uint32_t busInAddr = Ld32(fx + 0x138), busOutAddr = Ld32(fx + 0x13C);
    if (busInAddr) {
        const uint8_t* b = Resolve(busInAddr, 12);
        if (!b) return false;
        for (int c = 0; c < 3; ++c) {
            if (!(busIn[c] = Resolve(Ld32(b + 4 * c), kSamples * 4))) return false;
        }
    }
    if (busOutAddr) {
        const uint8_t* b = Resolve(busOutAddr, 12);
        if (!b) return false;
        for (int c = 0; c < 3; ++c) {
            const uint32_t a = Ld32(b + 4 * c);
            if (!(busOut[c] = Resolve(a, kSamples * 4))) return false;
            if (regions) regions->Add(a, kSamples * 4);
        }
    }
    if (regions) regions->Add(fxAddr, kStructBytes);
    if (collectOnly) return true;

    const float earlyCoef[3] = {LdF(fx + 0x20), LdF(fx + 0x24), LdF(fx + 0x28)};
    const float combCoef[3] = {LdF(fx + 0x8C), LdF(fx + 0x90), LdF(fx + 0x94)};
    const float apCoef = LdF(fx + 0xF8);
    float lastLpf[3] = {LdF(fx + 0xFC), LdF(fx + 0x100), LdF(fx + 0x104)};
    const float lpf = LdF(fx + 0x108);
    const float oneMinusLpf = Sub(1.0f, lpf);
    const float fused = Mul(0.6f, LdF(fx + 0x134));
    const float cross = Mul(0.5f, LdF(fx + 0x12C));
    const float outGain = LdF(fx + 0x140);
    const float sendGain = LdF(fx + 0x144);

    for (uint32_t i = 0; i < kSamples; ++i) {
        float mix[3];
        for (int c = 0; c < 3; ++c) {
            uint32_t s = Ld32(in[c] + 4 * i);
            if (busIn[0]) s += Ld32(busIn[c] + 4 * i);
            const float x = PpcForceSingleValueInline(static_cast<double>(static_cast<int32_t>(s)));

            const float e0 = Mul(earlyCoef[0], LdF(early[c] + 4 * earlyPos[0]));
            const float e1 = Mul(earlyCoef[1], LdF(early[c] + 4 * earlyPos[1]));
            const float e2 = Mul(earlyCoef[2], LdF(early[c] + 4 * earlyPos[2]));
            const float earlyOut = Add(e2, Add(e0, e1));

            float delayed = x;
            if (preLen) {
                uint8_t* p = pre[c] + 4 * prePos;
                delayed = LdF(p);
                StF(p, x);
            }

            float combSum = 0.0f;
            for (int k = 0; k < 3; ++k) {
                uint8_t* p = comb[c][k] + 4 * combPos[k];
                const float o = LdF(p);
                combSum = Add(combSum, o);
                StF(p, Add(delayed, Mul(o, combCoef[k])));
            }

            uint8_t* p0 = ap[c][0] + 4 * apPos[0];
            const float o0 = LdF(p0);
            const float n0 = Add(combSum, Mul(o0, apCoef));
            StF(p0, n0);
            const float out0 = Sub(o0, Mul(n0, apCoef));

            uint8_t* p1 = ap[c][1] + 4 * apPos[1];
            const float o1 = LdF(p1);
            const float n1 = Add(out0, Mul(o1, apCoef));
            StF(p1, n1);
            const float out1 = Sub(o1, Mul(n1, apCoef));

            const float lp = Add(Mul(oneMinusLpf, out1), Mul(lpf, lastLpf[c]));
            lastLpf[c] = lp;

            uint8_t* pl = last[c] + 4 * lastPos[c];
            const float ol = LdF(pl);
            const float nl = Add(lp, Mul(ol, apCoef));
            StF(pl, nl);
            const float fusedOut = Sub(ol, Mul(nl, apCoef));
            if (++lastPos[c] >= lastLen[c]) lastPos[c] = 0;

            mix[c] = Add(Mul(fusedOut, fused), earlyOut);
        }

        const float l = mix[0], r = mix[1], s = mix[2];
        const float outL = Add(l, Mul(Add(r, s), cross));
        const float outR = Add(r, Mul(Add(l, s), cross));
        const float outS = Add(s, Mul(Add(l, r), cross));
        St32(in[0] + 4 * i, Fctiwz(Mul(outL, outGain)));
        St32(in[1] + 4 * i, Fctiwz(Mul(outR, outGain)));
        St32(in[2] + 4 * i, Fctiwz(Mul(outS, outGain)));
        if (busOut[0]) {
            St32(busOut[0] + 4 * i, Fctiwz(Mul(outL, sendGain)));
            St32(busOut[1] + 4 * i, Fctiwz(Mul(outR, sendGain)));
            St32(busOut[2] + 4 * i, Fctiwz(Mul(outS, sendGain)));
        }

        for (int k = 0; k < 3; ++k) {
            if (++earlyPos[k] >= earlyLen) earlyPos[k] = 0;
        }
        if (preLen && ++prePos >= preLen) prePos = 0;
        for (int k = 0; k < 3; ++k) {
            if (++combPos[k] >= combLen[k]) combPos[k] = 0;
        }
        for (int k = 0; k < 2; ++k) {
            if (++apPos[k] >= apLen[k]) apPos[k] = 0;
        }
    }

    for (int k = 0; k < 3; ++k) {
        St32(fx + 0x0C + 4 * k, earlyPos[k]);
        St32(fx + 0x68 + 4 * k, combPos[k]);
        St32(fx + 0xD4 + 4 * k, lastPos[k]);
        StF(fx + 0xFC + 4 * k, lastLpf[k]);
    }
    for (int k = 0; k < 2; ++k) St32(fx + 0xB0 + 4 * k, apPos[k]);
    if (preLen) St32(fx + 0x38, prePos);
    return true;
}

bool CheckEnabled() {
    static const bool enabled = [] {
#if defined(__ANDROID__)
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.brawl.reverb_check", value) > 0 && value[0] == '1') return true;
#endif
        return std::getenv("BRAWL_REVERB_CHECK") != nullptr;
    }();
    return enabled;
}

// Check mode: the native loop and the interpreter on the same state, every byte either writes compared. The
// interpreter's result is the one kept.
bool RunChecked(CpuContext* ctx, uint32_t updateAddr, uint32_t fxAddr) {
    static uint64_t calls = 0, badCalls = 0, badBytes = 0;
    Regions regions;
    if (!Run(updateAddr, fxAddr, &regions, true)) return false;
    std::vector<std::vector<uint8_t>> before, native;
    for (const auto& [addr, n] : regions.list) {
        const uint8_t* p = Resolve(addr, n);
        before.emplace_back(p, p + n);
    }
    if (!Run(updateAddr, fxAddr, nullptr, false)) return false;
    for (size_t i = 0; i < regions.list.size(); ++i) {
        uint8_t* p = Resolve(regions.list[i].first, regions.list[i].second);
        native.emplace_back(p, p + regions.list[i].second);
    }
    for (size_t i = regions.list.size(); i-- > 0;) {  // reverse: overlapping regions end at their first state
        std::memcpy(Resolve(regions.list[i].first, regions.list[i].second), before[i].data(), before[i].size());
    }
    PpcInterpreter::Run(ctx, kAddress);
    uint64_t bad = 0;
    uint32_t firstBad = 0;
    for (size_t i = 0; i < regions.list.size(); ++i) {
        const uint8_t* p = Resolve(regions.list[i].first, regions.list[i].second);
        for (uint32_t j = 0; j < regions.list[i].second; ++j) {
            if (p[j] != native[i][j]) {
                if (bad++ == 0) firstBad = regions.list[i].first + j;
                if (badCalls < 5 && bad <= 3) {
                    const uint32_t w = j & ~3u;
                    RT_LOGF(RT_TAG_MOD, "[reverb]   region %zu (0x%08X+%u): before %08X native %08X interp %08X\n", i,
                            regions.list[i].first, w, Ld32(before[i].data() + w), Ld32(native[i].data() + w), Ld32(p + w));
                }
            }
        }
    }
    ++calls;
    if (bad) {
        if (badCalls++ < 5) {
            RT_LOGF(RT_TAG_MOD, "[reverb] native differs from the interpreter: %llu byte(s), first at 0x%08X\n",
                    static_cast<unsigned long long>(bad), firstBad);
        }
        badBytes += bad;
    }
    if (calls % 2000 == 0) {
        RT_LOGF(RT_TAG_MOD, "[reverb] check: %llu calls, %llu differed (%llu bytes)\n",
                static_cast<unsigned long long>(calls), static_cast<unsigned long long>(badCalls),
                static_cast<unsigned long long>(badBytes));
    }
    return true;
}

} // namespace ReverbHi
} // namespace
#pragma float_control(pop)

// The guard's stand-in (registered in guest_code_patch.cpp). False: the interpreter runs the guest function.
bool AXFXReverbHiExpCallback_Native(CpuContext* ctx) {
    if (!ctx) return false;
    // Checked every call (1.3 KB hash, ~1 us): a Gecko code may patch the function at any time.
    static std::atomic<int> last{-1};
    const int ok = ReverbHi::CodeIsGames() ? 1 : 0;
    if (last.exchange(ok, std::memory_order_relaxed) != ok) {
        RT_LOGF(RT_TAG_MOD, "[reverb] AXFXReverbHiExpCallback runs %s\n", ok ? "natively" : "in the interpreter (code differs)");
    }
    if (!ok) return false;
    if (ReverbHi::CheckEnabled()) return ReverbHi::RunChecked(ctx, ctx->gpr[3], ctx->gpr[4]);
    return ReverbHi::Run(ctx->gpr[3], ctx->gpr[4], nullptr, false);
}
