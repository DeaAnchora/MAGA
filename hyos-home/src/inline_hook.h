#pragma once
#include <cstdint>
#include <span>
struct Site {
    unsigned va, words[4];
    const uint8_t *begin, *end;
    unsigned alternate_va = 0; // 0 retains the original site+12 continuation
};
bool install(uintptr_t bias, std::span<const Site> sites);
