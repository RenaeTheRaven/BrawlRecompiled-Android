// android_bridge.cpp - JNI entry points the Android app (com.wither.nsmbw) calls into libmain.so.
#if defined(__ANDROID__)

#include "display_settings.h"
#include "graphics_info.h"
#include "runtime_config.h"
#include "settings_overlay.h"
#include "virtual_remote.h"
#include "touch_pad.h"
#include "input_bindings.h"
#include "memory.h"

#include "netplay/net_socket.h"
#include "netplay_session.h"
#include "netplay_start.h"
#include "netplay_ui.h"

#include <SDL3/SDL_system.h>
#include <jni.h>

#include <chrono>
#include <cstdint>
#include <cstring>
#include <string>
#include <thread>

namespace AndroidBridge {

// Network play: ask the activity to start the game again in a fresh process (GameActivity
// .restartForSession), then park this thread until Android ends the process.
bool RestartGame() {
    auto* env = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
    auto activity = static_cast<jobject>(SDL_GetAndroidActivity());
    if (env == nullptr || activity == nullptr) {
        return false;
    }
    jclass type = env->GetObjectClass(activity);
    jmethodID restart = type != nullptr ? env->GetMethodID(type, "restartForSession", "()V") : nullptr;
    if (restart == nullptr) {
        env->ExceptionClear();
        return false;
    }
    env->CallVoidMethod(activity, restart);
    env->DeleteLocalRef(activity);
    for (;;) {
        std::this_thread::sleep_for(std::chrono::seconds(1));
    }
}

} // namespace AndroidBridge

extern "C" {

// GameActivity.nativeSetTouchState: the on-screen remote (VirtualRemote::TouchButton bits) and the
// phone's motion (shake, tilt -1..1) for player 1. Called from the UI thread on every change.
JNIEXPORT void JNICALL Java_com_wither_nsmbw_GameActivity_nativeSetTouchState(
    JNIEnv*, jclass, jint buttons, jboolean shake, jfloat tilt)
{
    VirtualRemote::SetTouchState(static_cast<uint32_t>(buttons), shake == JNI_TRUE, tilt);
}

// GameActivity.nativeSetTouchPad: the on-screen GameCube controller for port 1 (PAD_* button bits, sticks
// -100..100 with up positive). shown keeps the port connected while the overlay is up. UI thread, on every change.
JNIEXPORT void JNICALL Java_com_wither_nsmbw_GameActivity_nativeSetTouchPad(
    JNIEnv*, jclass, jboolean shown, jint buttons, jint stickX, jint stickY, jint cStickX, jint cStickY)
{
    const auto axis = [](jint v) { return static_cast<int8_t>(v < -100 ? -100 : v > 100 ? 100 : v); };
    TouchPad::Set(shown == JNI_TRUE, static_cast<uint16_t>(buttons), axis(stickX), axis(stickY), axis(cStickX),
                  axis(cStickY));
}

// GameActivity.nativeOverlayOpen: the game's settings window is up and takes the screen's touches.
JNIEXPORT jboolean JNICALL Java_com_wither_nsmbw_GameActivity_nativeOverlayOpen(JNIEnv*, jclass)
{
    return InputBindings::InputBlocked() ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativeApplyDisplaySettings: the Display menu. The aspect (0 original 4:3, 1 16:9,
// 2 fill the screen) and the render scale (480 lines per 1x) apply at the next frame; 4:3 versus a
// widescreen mode only at the next start, since the game reads it at boot.
JNIEXPORT void JNICALL Java_com_wither_nsmbw_GameActivity_nativeApplyDisplaySettings(
    JNIEnv*, jclass, jint aspect, jfloat renderScale, jboolean showFps)
{
    // Through the settings overlay, so the game's own settings window shows the same choice. A scale
    // of 0 is "match the screen" up to 1080p, -1 the full screen.
    settings_overlay::SetAspect(aspect < 0 || aspect > 3 ? DisplaySettings::kAspectFill : static_cast<int32_t>(aspect));
    settings_overlay::SetRenderScale(renderScale >= 0.0f || renderScale == -1.0f ? renderScale : 1.0f);
    settings_overlay::SetShowFps(showFps == JNI_TRUE);
}

// GameActivity.nativeGraphicsInfo: the GPU the game is drawing with and whether the GPU
// compatibility fixes are on, as "<name>\n<1|0>"; empty until the renderer has started.
JNIEXPORT jstring JNICALL Java_com_wither_nsmbw_GameActivity_nativeGraphicsInfo(JNIEnv* env, jclass)
{
    const std::string name = GraphicsInfo::Name();
    if (name.empty()) {
        return env->NewStringUTF("");
    }
    const std::string info = name + "\n" + (GraphicsInfo::CompatActive() ? "1" : "0");
    return env->NewStringUTF(info.c_str());
}

// GameActivity.nativeSetDeviceName: what this phone is called in room lists.
JNIEXPORT void JNICALL Java_com_wither_nsmbw_GameActivity_nativeSetDeviceName(JNIEnv* env, jclass, jstring name)
{
    if (name == nullptr) {
        return;
    }
    const char* utf8 = env->GetStringUTFChars(name, nullptr);
    if (utf8 != nullptr) {
        Netplay::SetDeviceName(utf8);
        env->ReleaseStringUTFChars(name, utf8);
    }
}

// GameActivity.nativeSessionActive: whether this run is a LAN session (the menu offers to leave it).
JNIEXPORT jboolean JNICALL Java_com_wither_nsmbw_GameActivity_nativeSessionActive(JNIEnv*, jclass)
{
    return NetplaySession::Active() ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativePrepareToLeave: the menu's "Leave LAN game", before the app restarts the game.
JNIEXPORT void JNICALL Java_com_wither_nsmbw_GameActivity_nativePrepareToLeave(JNIEnv*, jclass)
{
    NetplayStart::PrepareToLeave();
}

// GameActivity.nativeTap: a tap on the game's menus, as fractions of the screen (netplay_ui.h).
JNIEXPORT void JNICALL Java_com_wither_nsmbw_GameActivity_nativeTap(JNIEnv*, jclass, jfloat x, jfloat y)
{
    NetplayUi::Tap(x, y);
}

// GameActivity.nativeTakeSettings: {render scale, show FPS 1/0, aspect, spinning coins 1/0, frame graph 1/0} when the game's settings
// window changed them since the last call, else null; the app saves them for the next start.
JNIEXPORT jfloatArray JNICALL Java_com_wither_nsmbw_GameActivity_nativeTakeSettings(JNIEnv* env, jclass)
{
    float scale = 1.0f;
    bool showFps = false;
    int aspect = DisplaySettings::kAspectFill;
    bool spinningCoins = true;
    bool frameGraph = false;
    if (!NetplayUi::TakeSettingsChange(scale, showFps, aspect, spinningCoins, frameGraph)) {
        return nullptr;
    }
    jfloatArray result = env->NewFloatArray(5);
    const jfloat values[5] = {scale, showFps ? 1.0f : 0.0f, static_cast<jfloat>(aspect), spinningCoins ? 1.0f : 0.0f,
                              frameGraph ? 1.0f : 0.0f};
    env->SetFloatArrayRegion(result, 0, 5, values);
    return result;
}

// GameActivity.nativeTapScreen: whether a menu that taps drive is up (the app hides its remote).
JNIEXPORT jboolean JNICALL Java_com_wither_nsmbw_GameActivity_nativeTapScreen(JNIEnv*, jclass)
{
    return NetplayUi::TapScreenUp() ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativeMatchHud: the match running now, for the bottom-screen companion.
// Brawl (RSBE01 rev 1, modules at their fixed build_modules.py addresses), read straight from guest RAM:
//   g_ftManager 0x80B87C28 -> +0x154 ftEntryManager* -> +0 ftEntry[] (0x244 bytes each), +4 entry count
//   ftEntry: +0x04 entryId (-1 when free), +0x0A active instance, +0x28 ftOwner*, +0x30 {ftKind, Fighter*}[4], +0x58 playerNo
//   (ftKind: Brawl's run to 0x31; BrawlEx mods such as REX add fighters with ids up to 0xFF)
//   ftOwner: +0 ftOwnerData*; data +0x24 damage % (float; checked against the in-game HUD), +0x34 stocks (getStockCount; -1 in timed matches)
//   g_GameGlobal 0x805A00E0 -> +8 gmGlobalModeMelee: +0x20 time limit in frames (0 = none),
//     +0x98 gmPlayerInitData[4] (0x5C each): +1 state (0 human, 1 CPU, 3 off)
//   rule operator (stOperatorRuleMelee) pointer 0x80B8A768: +0xE0 frames left, +0xE4 frames elapsed (found by diffing RAM
//   against the on-screen clock)
// Returns {frames left (-1 = no limit), frames elapsed, time limit} then 6 ints per fighter
// {playerNo, ftKind, stocks, damage x10, entry index, 1 if CPU}; an empty array when no match runs.
// Read from the UI thread while the game runs: a racy but read-only snapshot, every pointer checked first.
namespace {
bool GuestPtr(uint32_t p) {
    return (p >= 0x80000000u && p < 0x81800000u) || (p >= 0x90000000u && p < 0x94000000u);
}
bool Rd(uint32_t addr, uint32_t& v) { return GuestPtr(addr) && Memory::TryRead32(addr, v); }
uint8_t Rd8(uint32_t addr) {
    uint32_t w = 0;
    if (!Rd(addr & ~3u, w)) return 0xFF;
    return static_cast<uint8_t>(w >> (8 * (3 - (addr & 3))));  // guest words are big-endian
}
} // namespace

JNIEXPORT jintArray JNICALL Java_com_wither_nsmbw_GameActivity_nativeMatchHud(JNIEnv* env, jclass)
{
    constexpr int kHead = 3, kRow = 6;
    int32_t out[kHead + 8 * kRow];
    int n = 0;
    uint32_t gg = 0, modeMelee = 0;
    const bool haveMode = Rd(0x805A00E0u, gg) && Rd(gg + 8, modeMelee) && GuestPtr(modeMelee);
    uint32_t mgr = 0, em = 0, entries = 0, count = 0;
    const bool okMgr = Rd(0x80B87C28u, mgr);
    if (okMgr && GuestPtr(mgr)) { Rd(mgr + 0x154, em); }
    if (GuestPtr(em)) { Rd(em, entries); Rd(em + 4, count); }
    if (GuestPtr(mgr) && GuestPtr(em) && GuestPtr(entries) && count > 0 && count <= 16) {
        for (uint32_t i = 0; i < count && n < 8; ++i) {
            const uint32_t e = entries + i * 0x244;
            uint32_t entryId = 0, word8 = 0, owner = 0, data = 0, playerNo = 0, stocks = 0, dmgBits = 0, kind = 0;
            if (!Rd(e + 4, entryId) || static_cast<int32_t>(entryId) < 0) continue;
            const bool okOwner = Rd(e + 8, word8) && Rd(e + 0x28, owner) && GuestPtr(owner) && Rd(owner, data) && GuestPtr(data);
            if (!okOwner) continue;
            int active = static_cast<int8_t>((word8 >> 8) & 0xFF);  // byte +0x0A (big-endian word at +8)
            if (active < 0 || active > 3) active = 0;
            if (!Rd(e + 0x30 + active * 8, kind) || !Rd(e + 0x58, playerNo) || !Rd(data + 0x34, stocks) ||
                !Rd(data + 0x24, dmgBits)) continue;
            float damage;
            std::memcpy(&damage, &dmgBits, sizeof damage);
            if (static_cast<int32_t>(stocks) < 0 || stocks > 99) stocks = 0;  // timed matches keep no stock count
            if (kind > 0xFF || playerNo > 7 || !(damage >= 0.0f && damage <= 999.9f)) continue;
            int32_t* row = out + kHead + n * kRow;
            row[0] = static_cast<int32_t>(playerNo);
            row[1] = static_cast<int32_t>(kind);
            row[2] = static_cast<int32_t>(stocks);
            row[3] = static_cast<int32_t>(damage * 10.0f + 0.5f);
            row[4] = static_cast<int32_t>(i);
            row[5] = haveMode && playerNo < 4 && Rd8(modeMelee + 0x98 + playerNo * 0x5C + 1) == 1 ? 1 : 0;
            ++n;
        }
    }
    if (n == 0) return env->NewIntArray(0);
    // The clock: frames left against the rule's time limit; no limit (most stock matches) counts up instead.
    uint32_t limit = 0, op = 0, left = 0, elapsed = 0;
    if (haveMode) Rd(modeMelee + 0x20, limit);
    const bool haveClock = Rd(0x80B8A768u, op) && GuestPtr(op) && Rd(op + 0xE0, left) && Rd(op + 0xE4, elapsed);
    if (static_cast<int32_t>(limit) < 0 || limit > 100u * 60 * 60) limit = 0;
    out[0] = haveClock && limit > 0 && left <= limit ? static_cast<int32_t>(left) : -1;
    out[1] = haveClock && elapsed < 100u * 60 * 60 ? static_cast<int32_t>(elapsed) : -1;
    out[2] = static_cast<int32_t>(limit);
    const int len = kHead + n * kRow;
    jintArray result = env->NewIntArray(len);
    env->SetIntArrayRegion(result, 0, len, out);
    return result;
}

} // extern "C"

#endif // __ANDROID__
