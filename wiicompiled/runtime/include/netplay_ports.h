#pragma once

#include <cstdint>

namespace Netplay {

// A device owns consecutive player slots, starting at each set bit. For
// example 0101 means P1/P2 host, P3/P4 guest. Zero preserves legacy sessions.
struct Ports {
    uint8_t starts = 0;

    int Owner(int slot) const {
        while (starts && slot > 0 && !(starts & (1u << slot))) --slot;
        return slot;
    }

    int Count(int first, int players) const {
        int end = first;
        while (end < players && Owner(end) == first) ++end;
        return end - first;
    }

    bool Valid(int players, int first) const {
        if (players < 2 || players > 4 || first < 0 || first >= players) return false;
        if (!starts) return true;
        return (starts & 1) && starts > 1 && starts < (1u << players) && Owner(first) == first;
    }
};

} // namespace Netplay
