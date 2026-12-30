cmake_minimum_required(VERSION 3.22.1)
project(maga_interconnect LANGUAGES CXX)

add_library(maga_interconnect SHARED
    region_patcher.cpp
)

target_compile_features(maga_interconnect PRIVATE cxx_std_20)
target_compile_options(maga_interconnect PRIVATE
    -O2
    -Wall
    -Wextra
    -fvisibility=hidden
    -fno-exceptions
    -fno-rtti
    -ffunction-sections
    -fdata-sections
)
target_link_options(maga_interconnect PRIVATE
    -Wl,--gc-sections
    -Wl,--exclude-libs,ALL
    -Wl,-z,max-page-size=16384
)
target_link_libraries(maga_interconnect PRIVATE log dl)
