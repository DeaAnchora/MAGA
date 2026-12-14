#pragma once
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstddef>
#define LOG(...) __android_log_print(ANDROID_LOG_INFO,"MagaHome",__VA_ARGS__)
// Keep these bits in sync with dart_trampolines.S.
constexpr uint32_t BIG_SINGLE_ICON=1u, FOLDER_RESIZE=2u, HIDE_BIG_ICON_TITLE=4u;
struct State {
    std::atomic<uint32_t> enabled{}, samples{}, icons{}, commits{};
    std::atomic<uint64_t> pair{}; // 2x unsigned Q16.16
    uintptr_t bias{};
    std::atomic<uint32_t> handles{}, controllers{}, measures{}, rejected{}, handle_pos{};
};
static_assert(offsetof(State,enabled)==0 && offsetof(State,samples)==4 &&
              offsetof(State,icons)==8 && offsetof(State,commits)==12 &&
              offsetof(State,pair)==16 && offsetof(State,bias)==24 &&
              offsetof(State,handles)==32 && offsetof(State,controllers)==36 &&
              offsetof(State,measures)==40 && offsetof(State,rejected)==44 &&
              offsetof(State,handle_pos)==48);
inline State state;
void start_client();
int install_home(uintptr_t bias);
