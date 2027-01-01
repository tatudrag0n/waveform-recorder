cmake_minimum_required(VERSION 3.22)
project(utaite_whisper C CXX)

# whisper.cpp (MIT, ggml-org) を同梱。CPUバックエンドのみ。
# 由来と更新手順は whisper/VENDOR.md。
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
add_subdirectory(whisper)

add_library(utaite_whisper SHARED whisper_jni.cpp)
target_link_libraries(utaite_whisper PRIVATE whisper log)
