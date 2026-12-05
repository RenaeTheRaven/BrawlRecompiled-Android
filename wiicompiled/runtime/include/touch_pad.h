#pragma once

#include <cstdint>

// The on-screen GameCube controller (Android's TouchControlsView): player 1's port, merged over whatever
// else drives it. Set from the UI thread, read when the game polls its pads (hle/input/pad.cpp).
namespace TouchPad {

// shown: the overlay is on screen, so port 1 reports a controller even with nothing held.
// buttons: PAD_BUTTON_* / PAD_TRIGGER_* bits. Sticks: -100..100, up positive.
void Set(bool shown, uint16_t buttons, int8_t stickX, int8_t stickY, int8_t cStickX, int8_t cStickY) noexcept;

// The buttons held on the on-screen controller now (0 while it is hidden), for screens that read input outside
// the game's pad stream (the title card).
uint16_t HeldButtons() noexcept;

} // namespace TouchPad
