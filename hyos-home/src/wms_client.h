#pragma once
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstddef>
#define LOG(...) __android_log_print(ANDROID_LOG_INFO,"MagaHome",__VA_ARGS__)
// Keep these bits in sync with dart_trampolines.S.
constexpr uint32_t BIG_SINGLE_ICON=1u, FOLDER_RESIZE=2u, HIDE_BIG_ICON_TITLE=4u;
constexpr uint32_t UNIFIED_CORNER=8u, ICON_GLASS_BORDER=16u;
bool patches_intact();
struct State {
    std::atomic<uint32_t> enabled{}, samples{}, icons{}, commits{};
    std::atomic<uint64_t> pair{}; // 2x unsigned Q16.16
    uintptr_t bias{};
    std::atomic<uint32_t> handles{}, controllers{}, measures{}, rejected{}, handle_pos{};
    std::atomic<uint32_t> corner_radius_q16{}, folder_radii{}, icon_radii{}, glass_strokes{};
    std::atomic<uint32_t> obs_bloom_r_q16{}, obs_folder_r_q16{}, obs_painter_flags{};
    std::atomic<uint32_t> paint_nonnull{};
    std::atomic<uint32_t> obs_paint_w_q16{};
    std::atomic<uint32_t> obs_paint_h_q16{};
    std::atomic<uint32_t> obs_paint_max_w_q16{};
    std::atomic<uint32_t> obs_paint_max_h_q16{};
    std::atomic<uint32_t> obs_paint_plain{};
    std::atomic<uint32_t> obs_paint_token{};
    std::atomic<uint32_t> light_true{};
    std::atomic<uint32_t> light_false{};
    std::atomic<uint32_t> glass_style{}, bg_shown{}, inset_hits{}, drop_kept{}, drop_styled{};
    std::atomic<uint32_t> madvise_guarded{};
};
static_assert(offsetof(State,enabled)==0 && offsetof(State,samples)==4 &&
              offsetof(State,icons)==8 && offsetof(State,commits)==12 &&
              offsetof(State,pair)==16 && offsetof(State,bias)==24 &&
              offsetof(State,handles)==32 && offsetof(State,controllers)==36 &&
              offsetof(State,measures)==40 && offsetof(State,rejected)==44 &&
              offsetof(State,handle_pos)==48);
static_assert(offsetof(State,corner_radius_q16)==52 && offsetof(State,folder_radii)==56 &&
              offsetof(State,icon_radii)==60 && offsetof(State,glass_strokes)==64 &&
              offsetof(State,obs_bloom_r_q16)==68 && offsetof(State,obs_folder_r_q16)==72 &&
              offsetof(State,obs_painter_flags)==76);
static_assert(offsetof(State,paint_nonnull)==80);
static_assert(offsetof(State,obs_paint_w_q16)==84);
static_assert(offsetof(State,obs_paint_h_q16)==88);
static_assert(offsetof(State,obs_paint_max_w_q16)==92);
static_assert(offsetof(State,obs_paint_max_h_q16)==96);
static_assert(offsetof(State,obs_paint_plain)==100);
static_assert(offsetof(State,obs_paint_token)==104);
static_assert(offsetof(State,light_true)==108);
static_assert(offsetof(State,light_false)==112);
static_assert(offsetof(State,glass_style)==116);
static_assert(offsetof(State,bg_shown)==120);
static_assert(offsetof(State,inset_hits)==124);
static_assert(offsetof(State,drop_kept)==128);
static_assert(offsetof(State,drop_styled)==132);
static_assert(offsetof(State,madvise_guarded)==136);
inline State state;
int prepare_guard();
int hook_engine_plt(void*,void*,void**);
void start_client();
int install_home(uintptr_t bias);
