cmake_minimum_required(VERSION 3.22)
project(homepod_bridge LANGUAGES C CXX)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    add_executable(homepod_period_tool ../../../../tools/native/period_trace.c)
    set_target_properties(homepod_period_tool PROPERTIES OUTPUT_NAME "libhomepod_period_tool.so"
        RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    target_compile_options(homepod_period_tool PRIVATE -O2 -Wall -Wextra -Werror -mbranch-protection=standard)
    target_link_options(homepod_period_tool PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,force-bti")
endif()
# 未使用セクションのリンク時除去・非JNIシンボルの隠蔽・リリース時の-O3最適化を有効化する。
add_compile_options(
    -ffunction-sections
    -fdata-sections
    -fvisibility=hidden
    $<$<COMPILE_LANGUAGE:CXX>:-fvisibility-inlines-hidden>
    $<$<NOT:$<CONFIG:Debug>>:-O3>
)
add_library(homepod_hal SHARED hal_probe.c output_period_probe.c)
target_link_libraries(homepod_hal PRIVATE dl)
add_library(homepod_fmq_probe SHARED fmq_probe.cpp)
target_link_libraries(homepod_fmq_probe PRIVATE android)
target_compile_options(homepod_fmq_probe PRIVATE -Wall -Wextra -Werror)
target_link_options(homepod_fmq_probe PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL")
target_compile_options(homepod_hal PRIVATE -Wall -Wextra -Werror)
target_link_options(homepod_hal PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL")
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(AIRPLAY_BUILD_EXAMPLE OFF CACHE BOOL "" FORCE)
set(AIRPLAY_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(AIRPLAY_BUILD_QT_HOST OFF CACHE BOOL "" FORCE)
add_subdirectory(../../../../third_party/airplay2-sender-cpp airplay)
add_library(homepod_bridge SHARED bridge.cpp)
target_link_libraries(homepod_bridge PRIVATE raop_sender log)
target_link_options(homepod_bridge PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL")
target_compile_options(homepod_bridge PRIVATE -Wall -Wextra -Werror)
